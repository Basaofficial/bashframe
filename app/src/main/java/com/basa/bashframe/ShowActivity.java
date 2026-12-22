package com.basa.bashframe;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

/** Prikaz slika: na TV-u preko Wi-Fi-ja, a na mobitelu i DeX-u direktno iz galerije. */
public class ShowActivity extends Activity {
    private final Handler h = new Handler(Looper.getMainLooper());
    private ExecutorService loader, net;
    private volatile boolean alive;
    private boolean local;

    // veza (TV)
    private volatile String host, phoneId;
    private volatile byte[] key;

    private Direct p2p;

    // slike; mijenja se samo na glavnoj niti
    private Media.Show show;
    private List<Media.Item> order = new ArrayList<>();
    private int pos = -1;
    private boolean paused;
    private volatile Set<Long> wanted = Collections.emptySet();
    private final Map<Long, Bitmap> cache = new ConcurrentHashMap<>();
    private final Set<Long> bad = Collections.newSetFromMap(new ConcurrentHashMap<Long, Boolean>());
    private long onScreen = -1;
    private volatile int boxW, boxH;

    private FrameLayout root;
    private ImageView back, frontA, frontB;
    private TextView clock, date, caption, msgTitle, msgText, toast;
    private LinearLayout info, msg;
    private boolean infoOn = true, saidLost, manual;

    private MediaPlayer player;
    private int song;
    private boolean musicOn = true;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        local = getIntent().getBooleanExtra("local", false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        musicOn = Prefs.sp(this).getBoolean("musicOn", true);
        ui();
    }

    private ImageView image(ImageView.ScaleType t) {
        ImageView v = new ImageView(this);
        v.setScaleType(t);
        root.addView(v, new FrameLayout.LayoutParams(-1, -1));
        return v;
    }

    private TextView shade(TextView t) { t.setShadowLayer(14, 0, 2, 0xB0000000); return t; }

    private void ui() {
        root = new FrameLayout(this);
        root.setBackground(Ui.night());
        back = image(ImageView.ScaleType.CENTER_CROP);
        back.setColorFilter(0x73000000, PorterDuff.Mode.SRC_ATOP);
        frontA = image(ImageView.ScaleType.FIT_CENTER);
        frontB = image(ImageView.ScaleType.FIT_CENTER);

        info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        clock = shade(Ui.text(this, "", 56, Ui.INK, false));
        clock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        date = shade(Ui.text(this, "", 20, Ui.INK, false));
        caption = shade(Ui.text(this, "", 15, Ui.SOFT, false));
        info.addView(clock);
        info.addView(date);
        info.addView(caption);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        lp.setMargins(Ui.dp(this, 48), 0, 0, Ui.dp(this, 32));
        root.addView(info, lp);
        info.setVisibility(View.GONE);

        msg = new LinearLayout(this);
        msg.setOrientation(LinearLayout.VERTICAL);
        msg.setGravity(Gravity.CENTER);
        int p = Ui.dp(this, 32);
        msg.setPadding(p, p, p, p);
        msg.setBackground(Ui.glass(this, 0x33FFFFFF, 28));
        msgTitle = Ui.text(this, "", 30, Ui.INK, true);
        msgText = Ui.text(this, "", 18, Ui.SOFT, false);
        msgTitle.setGravity(Gravity.CENTER);
        msgText.setGravity(Gravity.CENTER);
        msg.addView(msgTitle);
        msg.addView(msgText);
        FrameLayout.LayoutParams mp = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        mp.setMargins(p, p, p, p);
        root.addView(msg, mp);

        toast = Ui.text(this, "", 17, Ui.INK, true);
        toast.setPadding(Ui.dp(this, 20), Ui.dp(this, 10), Ui.dp(this, 20), Ui.dp(this, 10));
        toast.setBackground(Ui.glass(this, 0x99000000, 24));
        toast.setAlpha(0);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        tp.topMargin = Ui.dp(this, 32);
        root.addView(toast, tp);

        // Dodir (mobitel, DeX miš): lijevo / sredina / desno
        root.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_UP) {
                float x = e.getX() / v.getWidth();
                if (x < 0.3f) step(-1); else if (x > 0.7f) step(1); else if (!local && host == null && onScreen < 0) choose(); else pause();
            }
            return true;
        });
        setContentView(root);
    }

    @Override public void onWindowFocusChanged(boolean f) {
        super.onWindowFocusChanged(f);
        if (f) root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    @Override protected void onStart() {
        super.onStart();
        alive = true;
        manual = false;
        Point s = new Point();
        getWindowManager().getDefaultDisplay().getRealSize(s);
        boxW = Math.max(1280, s.x);
        boxH = Math.max(720, s.y);
        loader = Executors.newSingleThreadExecutor();
        net = Executors.newSingleThreadExecutor();
        message("Bash Frame", local ? "Učitavam slike…" : "Tražim mobitel…");
        net.execute(local ? this::localLoop : this::tvLoop);
        h.post(tickClock);
    }

    @Override protected void onStop() {
        super.onStop();
        alive = false;
        if (p2p != null) p2p.close();
        p2p = null;
        h.removeCallbacksAndMessages(null);
        loader.shutdownNow();
        net.shutdownNow();
        stopMusic();
        cache.clear();
        show = null;
        onScreen = -1;
    }

    private final Runnable tickClock = new Runnable() {
        @Override public void run() {
            Date d = new Date();
            clock.setText(new SimpleDateFormat("HH:mm", Locale.ROOT).format(d));
            String[] days = {"nedjelja", "ponedjeljak", "utorak", "srijeda", "četvrtak", "petak", "subota"};
            Calendar c = Calendar.getInstance();
            date.setText(days[c.get(Calendar.DAY_OF_WEEK) - 1] + ", " + dateText(d.getTime()));
            h.postDelayed(this, 60000 - d.getTime() % 60000 + 50);
        }
    };

    private static String dateText(long t) {
        String[] m = {"januar", "februar", "mart", "april", "maj", "juni", "juli", "august", "septembar", "oktobar",
                "novembar", "decembar"};
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(t);
        return c.get(Calendar.DAY_OF_MONTH) + ". " + m[c.get(Calendar.MONTH)] + " " + c.get(Calendar.YEAR) + ".";
    }

    // ---------- izvor: ovaj uređaj ----------
    private void localLoop() {
        String last = "";
        while (alive) {
            Media.Show s = Media.show(this);
            String t = s.text();
            if (!t.equals(last)) { last = t; post(() -> apply(s)); }
            if (!sleep(5000)) return;
        }
    }

    // ---------- izvor: mobitel preko Wi-Fi-ja ----------
    private void tvLoop() {
        SharedPreferences sp = Prefs.sp(this);
        phoneId = sp.getString("phone", null);
        String k = sp.getString("phonekey", null);
        key = k == null ? null : Proto.unhex(k);
        String me = Prefs.id(this), last = "";
        int fails = 0;
        while (alive) {
            if (host == null) {
                Client.Phone p = Client.find(sp.getString("host", null), key == null ? null : phoneId, fails % 3 == 1);
                if (!alive) return;
                if (p == null) {
                    fails++;
                    if (fails == 1 || fails % 10 == 0) post(this::rejoin);
                    post(() -> lost());
                    if (!sleep(3000)) return;
                    continue;
                }
                fails = 0;
                if (key == null && !pair(p, me)) { if (!sleep(4000)) return; continue; }
                sp.edit().putString("host", p.host).apply();
                host = p.host;
            }
            String at = host;
            byte[] with = key;
            if (at == null || with == null) { host = null; continue; }
            try {
                String v = new String(Client.get(at, me, with, "ver"), Proto.U8);
                if (!v.equals(last) || show == null) {
                    final Media.Show s = Media.Show.parse(new String(Client.get(at, me, with, "list"), Proto.U8));
                    last = v;
                    post(() -> apply(s));
                } else post(() -> { saidLost = false; if (onScreen >= 0) msg.setVisibility(View.GONE); });
                fails = 0;
                if (!sleep(8000)) return;
            } catch (Client.Denied e) { // TV je uklonjen na mobitelu
                forget();
                last = "";
            } catch (IOException | RuntimeException e) {
                if (++fails >= 2) { host = null; fails = 0; }
                if (!sleep(1500)) return;
            }
        }
    }

    private boolean pair(Client.Phone p, String me) {
        post(() -> message("Spajam se: " + p.name, "Samo trenutak…"));
        try {
            byte[] k = Client.pair(p.host, me, Build.MANUFACTURER + " " + Build.MODEL,
                    code -> post(() -> message(code.substring(0, 3) + " " + code.substring(3),
                            "Na mobitelu „" + p.name + "“ provjeri da piše isti kod\ni klikni Dozvoli")));
            if (k == null) {
                post(() -> message("Mobitel nije dozvolio", "Pokušavam ponovo…"));
                return false;
            }
            key = k;
            phoneId = p.id;
            Prefs.sp(this).edit().putString("phone", p.id).putString("phonekey", Proto.hex(k)).commit();
            post(() -> message("Spojeno", "Učitavam slike…"));
            return true;
        } catch (Exception e) {
            post(() -> message("Spajanje nije uspjelo", "Pokušavam ponovo…"));
            return false;
        }
    }

    private void forget() {
        Prefs.sp(this).edit().remove("phone").remove("phonekey").remove("host").commit();
        key = null;
        phoneId = null;
        host = null;
        // Privatne slike ne ostaju na ekranu kad mobitel povuče dozvolu
        post(() -> {
            show = null;
            order.clear();
            clearScreen();
            message("Bash Frame", "Tražim mobitel…");
        });
    }

    private void lost() {
        if (onScreen >= 0) {
            if (!saidLost) toast("Mobitel nije na mreži. Čekam ga…");
            saidLost = true;
        } else if (!manual) {
            List<String> ip = Client.addresses();
            message("Tražim mobitel…", ip.isEmpty()
                    ? "TV nije spojen na mrežu.\nSpoji ga na isti Wi-Fi kao mobitel."
                    : "Na mobitelu otvori Bash Frame i uključi „Dijeli na TV“.\nAdresa ovog TV-a: " + ip.get(0)
                            + "\n\nNe nalazi ga? Pritisni OK.");
        }
    }

    private void choose() {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Kako spojiti mobitel?")
                .setItems(new String[]{"Bez rutera (direktna veza)", "Upiši adresu mobitela"},
                        (d, i) -> { if (i == 0) direct(); else askAddress(); }).show();
    }

    /** Wi-Fi Direct: TV i mobitel se spoje bez rutera. */
    private void direct() {
        if (!Direct.supported(this)) {
            hold("Ovaj TV nema Wi-Fi Direct", "Probaj Smart View ili DeX s mobitela.");
            return;
        }
        if (!Direct.allowed(this)) {
            manual = true;
            requestPermissions(Build.VERSION.SDK_INT >= 33 ? new String[]{Direct.permission()}
                    : new String[]{Direct.permission(), "android.permission.ACCESS_COARSE_LOCATION"}, 3);
            return;
        }
        if (Direct.locationOff(this)) {
            hold("Uključi lokaciju na TV-u", "Android je traži za pretragu uređaja.\nPostavke → Privatnost → Lokacija, pa probaj ponovo.");
            return;
        }
        manual = true;
        message("Tražim uređaje u blizini…", "Na mobitelu u Bash Frameu uključi „Direktna veza s TV-om“.");
        if (p2p != null) p2p.close();
        p2p = new Direct(this);
        p2p.search(l -> {
            if (!alive) return;
            if (l.isEmpty()) {
                hold("Nema uređaja u blizini", "Provjeri da je na mobitelu uključena „Direktna veza s TV-om“, pa pritisni OK.");
                return;
            }
            String[] n = new String[l.size()];
            for (int i = 0; i < n.length; i++) n[i] = l.get(i).deviceName == null || l.get(i).deviceName.isEmpty()
                    ? l.get(i).deviceAddress : l.get(i).deviceName;
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Izaberi svoj mobitel")
                    .setItems(n, (d, i) -> join(l.get(i).deviceAddress, n[i]))
                    .setOnCancelListener(d -> manual = false).show();
        }, (ok, text) -> hold("Direktna veza ne radi", text));
    }

    private void join(String mac, String name) {
        message("Spajam se: " + name, "Ako mobitel pita, prihvati zahtjev za spajanje.");
        p2p.connect(mac, (ok, text) -> {
            if (!alive) return;
            if (!ok) { hold("Spajanje nije uspjelo", text); return; }
            SharedPreferences.Editor e = Prefs.sp(this).edit().putString("p2p", mac);
            if (text != null) e.putString("host", text);
            e.commit();
            manual = false;
            message("Direktna veza radi", "Učitavam slike…");
        });
    }

    /** Kad se veza izgubi, TV se sam vrati na isti mobitel. */
    private void rejoin() {
        String mac = Prefs.sp(this).getString("p2p", null);
        if (mac == null || manual || host != null || !Direct.supported(this) || !Direct.allowed(this)
                || Direct.locationOff(this)) return;
        if (p2p != null) p2p.close();
        final Direct d = p2p = new Direct(this);
        d.search(l -> {
            for (android.net.wifi.p2p.WifiP2pDevice x : l)
                if (mac.equalsIgnoreCase(x.deviceAddress) && host == null && !manual)
                    d.connect(mac, (ok, text) -> {
                        if (ok && text != null) Prefs.sp(this).edit().putString("host", text).apply();
                    });
        }, (ok, text) -> {});
    }

    private void hold(String t, String s) {
        manual = true;
        message(t, s);
        h.postDelayed(() -> manual = false, 15000);
    }

    @Override public void onRequestPermissionsResult(int r, String[] p, int[] g) {
        super.onRequestPermissionsResult(r, p, g);
        if (r != 3) return;
        if (Direct.allowed(this)) direct();
        else hold("Nedostaje dozvola", "Bez nje TV ne može tražiti mobitel u blizini.");
    }

    /** Ručno spajanje: kaže tačno gdje zapinje. */
    private void askAddress() {
        final EditText in = new EditText(this);
        in.setSingleLine(true);
        in.setInputType(android.text.InputType.TYPE_CLASS_PHONE);
        List<String> ip = Client.addresses();
        String base = ip.isEmpty() ? "192.168." : ip.get(0).substring(0, ip.get(0).lastIndexOf('.') + 1);
        in.setText(base);
        in.setSelection(base.length());
        manual = true;
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Adresa mobitela")
                .setMessage("Piše na mobitelu u Bash Frameu, ispod prekidača.").setView(in)
                .setPositiveButton("Spoji", (d, x) -> {
                    final String a = in.getText().toString().trim();
                    if (!a.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
                        manual = false;
                        toast("Adresa nije potpuna");
                        return;
                    }
                    message("Provjeravam " + a, "Samo trenutak…");
                    new Thread(() -> {
                        final String r = Client.probe(a);
                        if (r.equals("ok")) {
                            Prefs.sp(this).edit().putString("host", a).commit();
                            post(() -> { manual = false; message("Mobitel je pronađen", "Spajam se…"); });
                            return;
                        }
                        post(() -> {
                            if (r.equals("off")) message("Mobitel se vidi, ali dijeljenje ne radi",
                                    "Na mobitelu isključi pa uključi „Dijeli na TV“.");
                            else message("Mobitel ne odgovara", "Adresa je pogrešna ili ruter ne dozvoljava da se uređaji vide."
                                    + "\nPritisni OK i izaberi „Bez rutera“.");
                            h.postDelayed(() -> manual = false, 15000);
                        });
                    }, "okvir-provjera").start();
                }).setOnCancelListener(d -> manual = false).show();
    }

    private boolean sleep(long ms) {
        try { Thread.sleep(ms); return alive; } catch (InterruptedException e) { return false; }
    }

    private void post(Runnable r) { h.post(() -> { if (alive) r.run(); }); }

    // ---------- redoslijed ----------
    private void apply(Media.Show s) {
        Media.Show old = show;
        show = s;
        boolean restart = old == null || old.shuffle != s.shuffle || order.isEmpty();
        if (old != null && old.fill != s.fill) { cache.clear(); restart = true; }
        if (restart) {
            order = new ArrayList<>(s.items);
            if (s.shuffle) Collections.shuffle(order);
            pos = 0;
            onScreen = -1;
        } else {
            // zadrži redoslijed, izbaci obrisane, a nove slike stavi odmah iza trenutne
            Map<Long, Media.Item> now = new LinkedHashMap<>();
            for (Media.Item i : s.items) now.put(i.id, i);
            long cur = current() == null ? -1 : current().id;
            List<Media.Item> keep = new ArrayList<>();
            int p = 0;
            for (int i = 0; i < order.size(); i++) {
                Media.Item n = now.remove(order.get(i).id);
                if (i == pos) p = keep.size();
                if (n != null) keep.add(n);
            }
            List<Media.Item> fresh = new ArrayList<>(now.values());
            int at = Math.min(keep.size(), !keep.isEmpty() && p < keep.size() && keep.get(p).id == cur ? p + 1 : p);
            keep.addAll(at, fresh);
            order = keep;
            pos = order.isEmpty() ? 0 : p % order.size();
        }
        info.setVisibility(s.clock && infoOn && !order.isEmpty() ? View.VISIBLE : View.GONE);
        if (old == null || old.songs != s.songs) { stopMusic(); song = 0; music(); }
        if (order.isEmpty()) {
            clearScreen();
            message("Nema slika", "Na mobitelu u aplikaciji Bash Frame označi bar jedan album.");
            return;
        }
        want();
        display();
    }

    private Media.Item current() { return pos >= 0 && pos < order.size() ? order.get(pos) : null; }

    private void step(int d) {
        if (order.isEmpty()) return;
        pos = ((pos + d) % order.size() + order.size()) % order.size();
        if (pos == 0 && d > 0 && show != null && show.shuffle && order.size() > 2) Collections.shuffle(order);
        want();
        display();
    }

    private void pause() {
        paused = !paused;
        toast(paused ? "Pauza" : "Nastavljam");
        h.removeCallbacks(next);
        if (!paused) h.postDelayed(next, 1500);
    }

    private final Runnable next = () -> step(1);

    /** U memoriji samo trenutna i sljedeće dvije slike. */
    private void want() {
        final List<Media.Item> need = new ArrayList<>();
        Set<Long> ids = new HashSet<>();
        for (int i = 0; i < 3 && i < order.size(); i++) {
            Media.Item it = order.get((pos + i) % order.size());
            if (ids.add(it.id)) need.add(it);
        }
        wanted = ids;
        cache.keySet().retainAll(ids);
        final boolean fill = show.fill;
        for (final Media.Item it : need)
            loader.execute(() -> load(it, fill));
    }

    private void load(final Media.Item it, boolean fill) {
        if (!alive || !wanted.contains(it.id) || cache.containsKey(it.id) || bad.contains(it.id)) return;
        Bitmap b = null;
        boolean retry = false;
        try {
            byte[] d;
            boolean heicOk = Build.VERSION.SDK_INT >= 28;
            if (local) {
                b = Pics.decode(readAll(Media.uri(it.id)), it.rot, boxW, boxH, fill);
            } else {
                String at = host;
                byte[] k = key;
                if (at == null || k == null) throw new IOException("nema veze");
                if (!it.heic || heicOk) {
                    d = Client.get(at, Prefs.id(this), k, "img " + it.id); // original, bez smanjivanja
                    b = Pics.decode(d, it.rot, boxW, boxH, fill);
                }
                if (b == null) b = Pics.decode(Client.get(at, Prefs.id(this), k, "jpg " + it.id), 0, boxW, boxH, fill);
            }
        } catch (Client.Missing e) {
            b = null;
        } catch (IOException e) {
            retry = !local;
        } catch (OutOfMemoryError | RuntimeException e) {
            b = null;
        }
        if (!alive) return;
        final Bitmap r = b;
        final boolean again = retry;
        h.post(() -> {
            if (!alive) return;
            if (r != null) {
                if (wanted.contains(it.id)) cache.put(it.id, r);
            } else if (again) {
                h.postDelayed(() -> { if (alive && wanted.contains(it.id) && show != null) loader.execute(() -> load(it, show == null || show.fill)); }, 3000);
                return;
            } else bad.add(it.id);
            Media.Item c = current();
            if (c != null && c.id == it.id) display();
        });
    }

    private byte[] readAll(Uri u) throws IOException {
        try (InputStream in = getContentResolver().openInputStream(u)) {
            if (in == null) throw new IOException();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    // ---------- prikaz ----------
    private void display() {
        Media.Item it = current();
        if (it == null) return;
        h.removeCallbacks(next);
        if (bad.contains(it.id)) {
            for (Media.Item i : order) if (!bad.contains(i.id)) { h.postDelayed(next, 50); return; }
            message("Ne mogu prikazati slike", "TV ne podržava format ovih slika.");
            return;
        }
        Bitmap b = cache.get(it.id);
        if (b == null) return; // javi se kad stigne
        if (onScreen != it.id) {
            onScreen = it.id;
            msg.setVisibility(View.GONE);
            ImageView in = frontA.getAlpha() > 0.5f && frontA.getDrawable() != null ? frontB : frontA;
            final ImageView out = in == frontA ? frontB : frontA;
            in.animate().cancel();
            out.animate().cancel();
            in.setScaleType(show.fill ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
            in.setImageBitmap(b);
            in.setAlpha(0f);
            in.setScaleX(1f);
            in.setScaleY(1f);
            in.bringToFront();
            info.bringToFront();
            msg.bringToFront();
            toast.bringToFront();
            in.animate().alpha(1f).setDuration(900).withEndAction(() -> {
                out.setImageDrawable(null);
                out.setAlpha(0f);
                // lagani zum samo kad slika popunjava ekran, da se cijela slika nikad ne odsiječe
                if (show != null && show.fill)
                    in.animate().scaleX(1.06f).scaleY(1.06f).setDuration(show.seconds * 1000L).start();
            }).start();
            out.animate().alpha(0f).setDuration(900).start();
            back.setImageBitmap(show.fill ? null : Pics.backdrop(b));
            caption.setText(it.album.isEmpty() ? dateText(it.taken) : it.album + " · " + dateText(it.taken));
        }
        if (!paused && order.size() > 1) h.postDelayed(next, show.seconds * 1000L);
    }

    private void clearScreen() {
        h.removeCallbacks(next);
        cache.clear();
        onScreen = -1;
        frontA.animate().cancel();
        frontB.animate().cancel();
        frontA.setImageDrawable(null);
        frontB.setImageDrawable(null);
        back.setImageDrawable(null);
        info.setVisibility(View.GONE);
    }

    private void message(String t, String s) {
        msgTitle.setText(t);
        msgText.setText(s);
        msg.setVisibility(View.VISIBLE);
    }

    private void toast(String s) {
        toast.setText(s);
        toast.animate().cancel();
        toast.setAlpha(1f);
        toast.animate().alpha(0f).setStartDelay(1800).setDuration(500).start();
    }

    // ---------- muzika ----------
    private void music() {
        if (!alive || !musicOn || show == null || show.songs == 0 || player != null) return;
        final int n = song % show.songs;
        final MediaPlayer m = new MediaPlayer();
        player = m;
        m.setOnCompletionListener(x -> { stopMusic(); song++; music(); });
        m.setOnErrorListener((x, a, b) -> { stopMusic(); song++; h.postDelayed(this::music, 5000); return true; });
        m.setOnPreparedListener(x -> { if (player == x) x.start(); });
        new Thread(() -> {
            File f = null;
            try {
                if (local) m.setDataSource(this, Prefs.music(this).get(n));
                else {
                    // privremeno, briše se čim je plejer otvori
                    f = File.createTempFile("pjesma", null, getCacheDir());
                    String at = host;
                    byte[] k = key;
                    if (at == null || k == null) throw new IOException();
                    try (OutputStream o = new BufferedOutputStream(new FileOutputStream(f))) {
                        Client.get(at, Prefs.id(this), k, "mus " + n, o);
                    }
                    try (FileInputStream in = new FileInputStream(f)) { m.setDataSource(in.getFD()); }
                }
                m.prepareAsync();
            } catch (Exception e) {
                post(() -> { if (player == m) { stopMusic(); song++; h.postDelayed(this::music, 5000); } });
            } finally { if (f != null) f.delete(); }
        }, "okvir-muzika").start();
    }

    private void stopMusic() {
        MediaPlayer m = player;
        player = null;
        if (m != null) m.release();
    }

    // ---------- daljinski ----------
    @Override public boolean onKeyDown(int c, KeyEvent e) {
        switch (c) {
            case KeyEvent.KEYCODE_DPAD_RIGHT: case KeyEvent.KEYCODE_MEDIA_NEXT: step(1); return true;
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_MEDIA_PREVIOUS: step(-1); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: if (e.getRepeatCount() == 0) { if (!local && host == null && onScreen < 0) choose(); else pause(); } return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                infoOn = !infoOn;
                info.setVisibility(infoOn && show != null && show.clock && !order.isEmpty() ? View.VISIBLE : View.GONE);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: case KeyEvent.KEYCODE_MENU: menu(); return true;
        }
        return super.onKeyDown(c, e);
    }

    private void menu() {
        List<String> n = new ArrayList<>();
        n.add(musicOn ? "Ugasi muziku" : "Upali muziku");
        n.add("Zatvori");
        if (!local) { n.add("Spoji drugi mobitel"); n.add("Bez rutera (direktna veza)"); n.add("Ovaj uređaj nije TV"); }
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Bash Frame")
                .setItems(n.toArray(new String[0]), (d, i) -> {
                    if (i == 0) {
                        musicOn = !musicOn;
                        Prefs.sp(this).edit().putBoolean("musicOn", musicOn).apply();
                        if (musicOn) music(); else stopMusic();
                    } else if (i == 1) finish();
                    else if (i == 2) forget();
                    else if (i == 3) direct();
                    else {
                        Prefs.sp(this).edit().putString("role", "phone").commit();
                        startActivity(new Intent(this, MainActivity.class));
                        finish();
                    }
                }).show();
    }
}
