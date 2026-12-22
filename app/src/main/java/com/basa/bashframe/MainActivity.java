package com.basa.bashframe;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Mobitel: izbor albuma i postavke. Na TV-u odmah otvara prikaz. */
public class MainActivity extends Activity {
    private final Handler h = new Handler(Looper.getMainLooper());
    private LinearLayout box;
    private TextView status;
    private AlertDialog dialog;
    private ServeService.Ask shown;

    static boolean isTv(Context c) {
        String r = Prefs.sp(c).getString("role", "");
        if (!r.isEmpty()) return r.equals("tv");
        UiModeManager m = (UiModeManager) c.getSystemService(UI_MODE_SERVICE);
        PackageManager p = c.getPackageManager();
        return m.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION
                || p.hasSystemFeature("android.software.leanback")
                || !p.hasSystemFeature("android.hardware.touchscreen");
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (isTv(this)) {
            startActivity(new Intent(this, ShowActivity.class));
            finish();
            return;
        }
        ScrollView s = new ScrollView(this);
        s.setBackground(Ui.night());
        s.setFillViewport(true);
        s.setFitsSystemWindows(true);
        FrameLayout wrap = new FrameLayout(this);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 18);
        box.setPadding(p, p, p, p);
        // U DeX-u je prozor širok: drži sadržaj u sredini
        int w = Math.min(getResources().getDisplayMetrics().widthPixels, Ui.dp(this, 620));
        wrap.addView(box, new FrameLayout.LayoutParams(w, -2, Gravity.CENTER_HORIZONTAL));
        s.addView(wrap);
        setContentView(s);
    }

    private boolean canRead() {
        return checkSelfPermission0(Media.permissions()[0]);
    }

    private boolean checkSelfPermission0(String p) {
        return Build.VERSION.SDK_INT < 23 || checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    @Override protected void onResume() {
        super.onResume();
        if (box == null) return;
        build();
        h.post(tick);
    }

    @Override protected void onPause() {
        super.onPause();
        h.removeCallbacks(tick);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refresh();
            h.postDelayed(this, 700);
        }
    };

    private void refresh() {
        String t;
        if (!ServeService.running) t = ServeService.error != null ? ServeService.error : "Isključeno";
        else {
            java.util.List<String> ip = Client.addresses();
            t = ip.isEmpty() ? "Mobitel nije na Wi-Fi-ju. Spoji ga na istu mrežu kao TV."
                    : "Uključeno. Otvori Bash Frame na TV-u.\nAdresa mobitela: " + android.text.TextUtils.join(" ili ", ip);
            if (ServeService.direct != null) t = ServeService.direct;
            long now = System.currentTimeMillis();
            for (Map.Entry<String, Long> e : ServeService.seen.entrySet())
                if (now - e.getValue() < 30000)
                    t = "Povezan: " + Prefs.sp(this).getString("tvname_" + e.getKey(), "TV");
        }
        status.setText(t);
        final ServeService.Ask k = ServeService.ask;
        if (k == shown) return;
        shown = k;
        if (dialog != null) { dialog.dismiss(); dialog = null; }
        if (k == null) { build(); return; }
        dialog = new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Spojiti TV: " + k.name + "?")
                .setMessage("Na TV-u mora pisati isti kod:\n\n" + k.code
                        + "\n\nAko ne piše ili ne vidiš TV, odbij.")
                .setPositiveButton("Dozvoli", (d, x) -> k.answer(true))
                .setNegativeButton("Odbij", (d, x) -> k.answer(false))
                .setCancelable(false).show();
    }

    private void head(LinearLayout to, String s) {
        TextView t = Ui.text(this, s, 18, Ui.INK, true);
        t.setPadding(0, 0, 0, Ui.dp(this, 8));
        to.addView(t);
    }

    private void build() {
        final SharedPreferences sp = Prefs.sp(this);
        box.removeAllViews();
        box.addView(Ui.text(this, "Bash Frame", 32, Ui.INK, true));
        TextView sub = Ui.text(this, "Tvoje slike na TV-u, a ostaju na mobitelu", 15, Ui.SOFT, false);
        sub.setPadding(0, 0, 0, Ui.dp(this, 18));
        box.addView(sub);

        if (!canRead()) {
            LinearLayout c = Ui.card(this);
            head(c, "Dozvoli pristup slikama");
            c.addView(Ui.text(this, "Izaberi „Dozvoli sve“. Na TV idu samo albumi koje poslije označiš.", 15, Ui.SOFT, false));
            c.addView(Ui.button(this, "Dozvoli", true, () -> requestPermissions(Media.permissions(), 1)));
            c.addView(Ui.button(this, "Otvori postavke aplikacije", false, () -> startActivity(new Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())))));
            box.addView(c);
        }

        LinearLayout c = Ui.card(this);
        c.addView(Ui.toggle(this, "Dijeli na TV preko Wi-Fi-ja", null, sp.getBoolean("on", false), on -> {
            sp.edit().putBoolean("on", on).commit();
            if (on) ServeService.start(this); else stopService(new Intent(this, ServeService.class));
        }));
        status = Ui.text(this, "", 14, Ui.SOFT, false);
        c.addView(status);
        if (Direct.supported(this)) c.addView(Ui.toggle(this, "Direktna veza s TV-om",
                "Kad ruter ne da uređajima da se vide", sp.getBoolean("direct", false) && Direct.allowed(this), on -> {
            sp.edit().putBoolean("direct", on).commit();
            if (on && !Direct.allowed(this)) requestPermissions(Build.VERSION.SDK_INT >= 33
                    ? new String[]{Direct.permission()}
                    : new String[]{Direct.permission(), "android.permission.ACCESS_COARSE_LOCATION"}, 3);
            else applyDirect();
        }));
        if (Build.VERSION.SDK_INT >= 23 && !((PowerManager) getSystemService(POWER_SERVICE))
                .isIgnoringBatteryOptimizations(getPackageName()))
            c.addView(Ui.button(this, "Radi i kad je ekran ugašen", false, () -> {
                try {
                    startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:" + getPackageName())));
                } catch (ActivityNotFoundException e) {
                    startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                }
            }));
        box.addView(c);

        c = Ui.card(this);
        head(c, "DeX ili ovaj ekran");
        c.addView(Ui.text(this, "Kad je DeX spojen na TV, slike idu na TV i bez aplikacije na njemu.", 14, Ui.SOFT, false));
        c.addView(Ui.button(this, "Pokreni prikaz", true, this::play));
        box.addView(c);

        c = Ui.card(this);
        head(c, "Albumi za TV");
        if (canRead()) {
            Set<String> on = Prefs.set(this, "albums");
            List<Media.Album> all = Media.albums(this);
            if (all.isEmpty()) c.addView(Ui.text(this, "Nema slika u galeriji.", 14, Ui.SOFT, false));
            for (final Media.Album a : all)
                c.addView(Ui.toggle(this, a.name, "Slika: " + a.count, on.contains(a.id),
                        v -> Prefs.toggle(this, "albums", a.id, v)));
        } else c.addView(Ui.text(this, "Prvo dozvoli pristup slikama.", 14, Ui.SOFT, false));
        box.addView(c);

        c = Ui.card(this);
        head(c, "Prikaz");
        final int[] secs = {5, 8, 15, 30, 60};
        c.addView(Ui.button(this, "Svaka slika: " + sp.getInt("seconds", 8) + " s", false, () -> {
            String[] n = new String[secs.length];
            for (int i = 0; i < n.length; i++) n[i] = secs[i] + " sekundi";
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Trajanje slike")
                    .setItems(n, (d, i) -> { sp.edit().putInt("seconds", secs[i]).commit(); build(); }).show();
        }));
        c.addView(Ui.toggle(this, "Popuni cijeli ekran", "Isključeno: cijela slika, sa zamućenom pozadinom",
                sp.getBoolean("fill", false), v -> sp.edit().putBoolean("fill", v).commit()));
        c.addView(Ui.toggle(this, "Sat i datum", null, sp.getBoolean("clock", true),
                v -> sp.edit().putBoolean("clock", v).commit()));
        c.addView(Ui.toggle(this, "Izmiješaj slike", null, sp.getBoolean("shuffle", true),
                v -> sp.edit().putBoolean("shuffle", v).commit()));
        box.addView(c);

        c = Ui.card(this);
        head(c, "Muzika");
        int songs = Prefs.music(this).size();
        c.addView(Ui.text(this, songs == 0 ? "Bez muzike" : "Pjesama: " + songs, 14, Ui.SOFT, false));
        c.addView(Ui.button(this, "Izaberi MP3 s mobitela", false, () -> startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*")
                        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), 2)));
        if (songs > 0) c.addView(Ui.button(this, "Ukloni muziku", false, () -> {
            sp.edit().remove("music").commit();
            build();
        }));
        box.addView(c);

        Set<String> tvs = Prefs.set(this, "tvs");
        if (!tvs.isEmpty()) {
            c = Ui.card(this);
            head(c, "Spojeni TV-i");
            for (final String tv : tvs)
                c.addView(Ui.button(this, "Ukloni: " + sp.getString("tvname_" + tv, "TV"), false, () -> {
                    Prefs.removeTv(this, tv);
                    build();
                }));
            box.addView(c);
        }
        box.addView(Ui.button(this, "Ovaj uređaj je TV", false, () -> {
            sp.edit().putString("role", "tv").putBoolean("on", false).commit();
            stopService(new Intent(this, ServeService.class));
            recreate();
        }));
        refreshStatusOnly();
    }

    private void applyDirect() {
        Prefs.sp(this).edit().putBoolean("on", Prefs.sp(this).getBoolean("direct", false) || ServeService.running).commit();
        if (ServeService.running) startService(new Intent(this, ServeService.class).setAction("direct"));
        else if (Prefs.sp(this).getBoolean("direct", false)) ServeService.start(this);
        h.post(this::build);
    }

    private void refreshStatusOnly() { if (!ServeService.running) status.setText("Isključeno"); }

    /** Ako postoji drugi ekran (DeX, kabl, Smart View), otvori prikaz na njemu, a mobitel ostaje slobodan. */
    private void play() {
        if (Prefs.set(this, "albums").isEmpty()) {
            Toast.makeText(this, "Prvo označi bar jedan album.", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(this, ShowActivity.class).putExtra("local", true);
        if (Build.VERSION.SDK_INT >= 26) {
            int here = getWindowManager().getDefaultDisplay().getDisplayId();
            Display[] ds = ((DisplayManager) getSystemService(DISPLAY_SERVICE)).getDisplays();
            for (Display d : ds) {
                if (here != Display.DEFAULT_DISPLAY || d.getDisplayId() == Display.DEFAULT_DISPLAY) continue;
                try {
                    startActivity(new Intent(i).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            ActivityOptions.makeBasic().setLaunchDisplayId(d.getDisplayId()).toBundle());
                    return;
                } catch (RuntimeException ignored) {} // sistem ne da na taj ekran: prikaži ovdje
            }
        }
        startActivity(i);
    }

    @Override public void onRequestPermissionsResult(int r, String[] p, int[] g) {
        super.onRequestPermissionsResult(r, p, g);
        if (box == null) return;
        if (r == 3) {
            if (!Direct.allowed(this)) {
                Prefs.sp(this).edit().putBoolean("direct", false).commit();
                Toast.makeText(this, "Bez te dozvole direktna veza ne radi.", Toast.LENGTH_LONG).show();
            }
            applyDirect();
        } else build();
    }

    @Override protected void onActivityResult(int r, int res, Intent d) {
        super.onActivityResult(r, res, d);
        if (r != 2 || res != RESULT_OK || d == null) return;
        List<Uri> l = new ArrayList<>();
        if (d.getClipData() != null)
            for (int i = 0; i < d.getClipData().getItemCount(); i++) l.add(d.getClipData().getItemAt(i).getUri());
        else if (d.getData() != null) l.add(d.getData());
        StringBuilder s = new StringBuilder();
        for (Uri u : l) {
            try {
                getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                s.append(u).append('\n');
            } catch (SecurityException ignored) {}
        }
        Prefs.sp(this).edit().putString("music", s.toString().trim()).commit();
    }
}
