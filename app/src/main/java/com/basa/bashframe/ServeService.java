package com.basa.bashframe;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.graphics.*;
import android.net.wifi.WifiManager;
import android.os.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Mobitel: drži vezu s TV-om i kad je ekran ugašen. */
public class ServeService extends Service implements Server.Backend {
    static final class Ask {
        String tv, name, code;
        final CountDownLatch done = new CountDownLatch(1);
        volatile boolean yes;
        void answer(boolean y) { yes = y; done.countDown(); }
    }

    static volatile Ask ask;
    static volatile boolean running;
    static volatile String error, direct;
    static final Map<String, Long> seen = new ConcurrentHashMap<>();

    private Server server;
    private Direct p2p;
    private WifiManager.WifiLock wifi;
    private WifiManager.MulticastLock multi;
    private PowerManager.WakeLock cpu;

    private Media.Show show;
    private Set<Long> allowed = new HashSet<>();
    private long showAt;

    static void start(Context c) {
        Intent i = new Intent(c, ServeService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent in, int flags, int id) {
        String a = in == null ? null : in.getAction();
        Ask k = ask;
        if (k != null && ("yes" + k.code).equals(a)) k.answer(true);
        if (k != null && ("no" + k.code).equals(a)) k.answer(false);
        if (server != null) {
            if ("direct".equals(a)) direct();
            if ("stop".equals(a)) {
                Prefs.sp(this).edit().putBoolean("on", false).apply();
                stopSelf();
            }
            return START_STICKY;
        }
        channels();
        Notification n = status();
        try {
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            else startForeground(1, n);
        } catch (RuntimeException e) {
            error = "Android nije dozvolio rad u pozadini. Otvori aplikaciju i uključi ponovo.";
            stopSelf();
            return START_NOT_STICKY;
        }
        if ("stop".equals(a)) { stopSelf(); return START_NOT_STICKY; }
        Server s = new Server(this);
        try {
            s.start();
        } catch (IOException e) {
            error = "Ne mogu pokrenuti dijeljenje: " + e.getMessage();
            s = null;
            stopSelf();
            return START_NOT_STICKY;
        }
        server = s;
        error = null;
        running = true;
        WifiManager w = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        wifi = w.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "bashframe");
        multi = w.createMulticastLock("bashframe");
        cpu = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bashframe:tv");
        wifi.acquire();
        multi.acquire();
        cpu.acquire();
        direct();
        return START_STICKY;
    }

    /** Uključi ili isključi direktnu vezu prema postavci. */
    private void direct() {
        boolean on = Prefs.sp(this).getBoolean("direct", false) && Direct.allowed(this);
        if (!on) {
            if (p2p != null) p2p.unhost();
            p2p = null;
            direct = null;
            return;
        }
        if (p2p != null) p2p.close();
        p2p = new Direct(this);
        direct = "Pokrećem direktnu vezu…";
        p2p.host((ok, text) -> direct = ok ? "Direktna veza je spremna. Na TV-u izaberi „Bez rutera“." : text);
    }

    @Override public void onDestroy() {
        running = false;
        if (p2p != null) p2p.unhost();
        p2p = null;
        direct = null;
        Ask k = ask;
        if (k != null) k.answer(false);
        if (server != null) {
            server.stop();
            wifi.release();
            multi.release();
            cpu.release();
        }
        super.onDestroy();
    }

    private void channels() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager m = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        m.createNotificationChannel(new NotificationChannel("rad", "Dijeljenje na TV", NotificationManager.IMPORTANCE_LOW));
        m.createNotificationChannel(new NotificationChannel("par", "Novi TV", NotificationManager.IMPORTANCE_HIGH));
    }

    private Notification.Builder builder(String ch) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, ch) : new Notification.Builder(this);
        return b.setSmallIcon(R.drawable.ic_notif).setColor(0xFF7C8CFF).setContentIntent(PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE));
    }

    private PendingIntent act(String a) {
        return PendingIntent.getService(this, 0, new Intent(this, ServeService.class).setAction(a), PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification status() {
        return builder("rad").setContentTitle("Bash Frame").setContentText("Slike su dostupne tvom TV-u")
                .setOngoing(true).addAction(new Notification.Action.Builder(null, "Isključi", act("stop")).build()).build();
    }

    // --- Server.Backend ---
    @Override public String phoneId() { return Prefs.id(this); }
    @Override public String phoneName() { return Build.MODEL; }
    @Override public byte[] key(String tv) { return Prefs.tvKey(this, tv); }
    @Override public void seen(String tv) { seen.put(tv, System.currentTimeMillis()); }
    @Override public void paired(String tv, String name, byte[] key) { Prefs.addTv(this, tv, name, key); }

    @Override public boolean askPair(String tv, String name, String code) {
        Ask k = new Ask();
        k.tv = tv; k.name = name; k.code = code;
        ask = k;
        NotificationManager m = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        try {
            m.notify(2, builder("par").setContentTitle("TV traži slike: " + name)
                    .setContentText("Dozvoli samo ako na TV-u piše " + code)
                    .setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL)
                    .addAction(new Notification.Action.Builder(null, "Odbij", act("no" + code)).build())
                    .addAction(new Notification.Action.Builder(null, "Dozvoli", act("yes" + code)).build()).build());
            return k.done.await(120, TimeUnit.SECONDS) && k.yes;
        } catch (InterruptedException e) {
            return false;
        } finally {
            ask = null;
            m.cancel(2);
        }
    }

    private synchronized Media.Show fresh() {
        long now = SystemClock.elapsedRealtime();
        if (show == null || now - showAt > 5000) {
            show = Media.show(this);
            showAt = now;
            Set<Long> s = new HashSet<>();
            for (Media.Item i : show.items) s.add(i.id);
            allowed = s;
        }
        return show;
    }

    private synchronized boolean may(long id) { fresh(); return allowed.contains(id); }

    @Override public InputStream open(String cmd) throws IOException {
        String[] p = cmd.split(" ");
        if (p[0].equals("ver")) return text(Integer.toHexString(fresh().text().hashCode()));
        if (p[0].equals("list")) return text(fresh().text());
        if (p.length < 2) return null;
        long n = Long.parseLong(p[1]);
        if (p[0].equals("mus")) {
            List<android.net.Uri> m = Prefs.music(this);
            return n < 0 || n >= m.size() ? null : getContentResolver().openInputStream(m.get((int) n));
        }
        if (!may(n)) return null;
        if (p[0].equals("img")) return getContentResolver().openInputStream(Media.uri(n));
        if (p[0].equals("jpg")) return jpeg(n);
        return null;
    }

    private static InputStream text(String s) { return new ByteArrayInputStream(s.getBytes(Proto.U8)); }

    /** Samo za TV koji ne zna HEIC: JPEG kvaliteta 100. */
    private InputStream jpeg(long id) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        try (InputStream in = getContentResolver().openInputStream(Media.uri(id))) {
            if (in == null) return null;
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        }
        Bitmap b = Pics.decode(o.toByteArray(), 0, 3840, 3840, false);
        if (b == null) return null;
        o.reset();
        b.compress(Bitmap.CompressFormat.JPEG, 100, o);
        b.recycle();
        return new ByteArrayInputStream(o.toByteArray());
    }
}
