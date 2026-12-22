package com.basa.bashframe;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.util.*;

final class Prefs {
    static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("okvir", Context.MODE_PRIVATE);
    }

    static synchronized String id(Context c) {
        String s = sp(c).getString("id", null);
        if (s == null) sp(c).edit().putString("id", s = Proto.hex(Proto.random(8))).commit();
        return s;
    }

    static Set<String> set(Context c, String k) {
        return new LinkedHashSet<>(sp(c).getStringSet(k, Collections.<String>emptySet()));
    }

    static synchronized void toggle(Context c, String k, String v, boolean on) {
        Set<String> s = set(c, k);
        if (on) s.add(v); else s.remove(v);
        sp(c).edit().putStringSet(k, s).commit();
    }

    static List<Uri> music(Context c) {
        List<Uri> r = new ArrayList<>();
        for (String s : sp(c).getString("music", "").split("\n")) if (!s.isEmpty()) r.add(Uri.parse(s));
        return r;
    }

    // --- upareni TV-i (na mobitelu) ---
    static byte[] tvKey(Context c, String tv) {
        String s = sp(c).getString("tvkey_" + tv, null);
        return s == null ? null : Proto.unhex(s);
    }

    static void addTv(Context c, String tv, String name, byte[] key) {
        sp(c).edit().putString("tvkey_" + tv, Proto.hex(key)).putString("tvname_" + tv, name).commit();
        toggle(c, "tvs", tv, true);
    }

    static void removeTv(Context c, String tv) {
        sp(c).edit().remove("tvkey_" + tv).remove("tvname_" + tv).commit();
        toggle(c, "tvs", tv, false);
    }

    private Prefs() {}
}
