package com.basa.bashframe;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.wifi.WpsInfo;
import android.net.wifi.p2p.*;
import android.os.*;
import java.util.*;

/** Direktna veza mobitel - TV (Wi-Fi Direct), kad ruter ne da uređajima da se vide. */
@SuppressLint("MissingPermission")
final class Direct {
    interface Peers { void found(List<WifiP2pDevice> list); }
    interface Done { void result(boolean ok, String text); }

    private final Handler h = new Handler(Looper.getMainLooper());
    private final WifiP2pManager m;
    private final WifiP2pManager.Channel ch;
    private volatile boolean closed;

    Direct(Context c) {
        m = supported(c) ? (WifiP2pManager) c.getApplicationContext().getSystemService(Context.WIFI_P2P_SERVICE) : null;
        ch = m == null ? null : m.initialize(c.getApplicationContext(), Looper.getMainLooper(), null);
    }

    static boolean supported(Context c) {
        return c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT);
    }

    static String permission() {
        return Build.VERSION.SDK_INT >= 33 ? "android.permission.NEARBY_WIFI_DEVICES" : "android.permission.ACCESS_FINE_LOCATION";
    }

    static boolean allowed(Context c) {
        return Build.VERSION.SDK_INT < 23 || c.checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED;
    }

    /** Android 8-12 traži uključenu lokaciju da bi pretraga radila. */
    static boolean locationOff(Context c) {
        if (Build.VERSION.SDK_INT < 26 || Build.VERSION.SDK_INT >= 33) return false;
        LocationManager l = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        if (l == null) return false;
        if (Build.VERSION.SDK_INT >= 28) return !l.isLocationEnabled();
        return !l.isProviderEnabled(LocationManager.NETWORK_PROVIDER) && !l.isProviderEnabled(LocationManager.GPS_PROVIDER);
    }

    private static String why(int r) {
        return r == WifiP2pManager.P2P_UNSUPPORTED ? "Uređaj ne podržava Wi-Fi Direct."
                : r == WifiP2pManager.BUSY ? "Wi-Fi je zauzet. Isključi pa uključi Wi-Fi i probaj ponovo."
                : "Wi-Fi Direct se nije pokrenuo. Provjeri da je Wi-Fi uključen.";
    }

    void close() { closed = true; h.removeCallbacksAndMessages(null); }

    // --- mobitel ---
    void host(final Done d) {
        if (ch == null) { d.result(false, why(WifiP2pManager.P2P_UNSUPPORTED)); return; }
        try {
            m.requestGroupInfo(ch, g -> {
                if (closed) return;
                if (g != null && g.isGroupOwner()) { d.result(true, null); return; }
                m.createGroup(ch, new WifiP2pManager.ActionListener() {
                    @Override public void onSuccess() { d.result(true, null); }
                    @Override public void onFailure(int r) { d.result(false, why(r)); }
                });
            });
        } catch (SecurityException e) { d.result(false, "Nedostaje dozvola za uređaje u blizini."); }
    }

    void unhost() { if (ch != null) m.removeGroup(ch, null); close(); }

    // --- TV ---
    void search(final Peers p, final Done fail) {
        if (ch == null) { fail.result(false, why(WifiP2pManager.P2P_UNSUPPORTED)); return; }
        try {
            m.discoverPeers(ch, new WifiP2pManager.ActionListener() {
                @Override public void onSuccess() { h.postDelayed(() -> collect(p, 0), 7000); }
                @Override public void onFailure(int r) { if (!closed) fail.result(false, why(r)); }
            });
        } catch (SecurityException e) { fail.result(false, "Nedostaje dozvola za uređaje u blizini."); }
    }

    private void collect(final Peers p, final int round) {
        if (closed) return;
        m.requestPeers(ch, l -> {
            if (closed) return;
            List<WifiP2pDevice> r = new ArrayList<>(l.getDeviceList());
            if (r.isEmpty() && round < 5) { h.postDelayed(() -> collect(p, round + 1), 4000); return; }
            // mobitel koji je uključio direktnu vezu ide prvi
            Collections.sort(r, (a, b) -> (b.isGroupOwner() ? 1 : 0) - (a.isGroupOwner() ? 1 : 0));
            p.found(r);
        });
    }

    /** result(true, adresa mobitela) ili (true, null) kad adresu treba potražiti. */
    void connect(final String mac, final Done d) {
        if (ch == null) { d.result(false, why(WifiP2pManager.P2P_UNSUPPORTED)); return; }
        WifiP2pConfig c = new WifiP2pConfig();
        c.deviceAddress = mac;
        c.wps.setup = WpsInfo.PBC;
        c.groupOwnerIntent = 0;
        try {
            m.connect(ch, c, new WifiP2pManager.ActionListener() {
                @Override public void onSuccess() { waitGroup(d, 0); }
                @Override public void onFailure(int r) { if (!closed) d.result(false, why(r)); }
            });
        } catch (SecurityException e) { d.result(false, "Nedostaje dozvola za uređaje u blizini."); }
    }

    private void waitGroup(final Done d, final int n) {
        if (closed) return;
        m.requestConnectionInfo(ch, i -> {
            if (closed) return;
            if (i != null && i.groupFormed && i.groupOwnerAddress != null)
                d.result(true, i.isGroupOwner ? null : i.groupOwnerAddress.getHostAddress());
            else if (n < 40) h.postDelayed(() -> waitGroup(d, n + 1), 2000);
            else {
                m.cancelConnect(ch, null);
                d.result(false, "Na mobitelu nije prihvaćen zahtjev za spajanje.");
            }
        });
    }
}
