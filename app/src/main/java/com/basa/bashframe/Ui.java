package com.basa.bashframe;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;

final class Ui {
    static final int INK = 0xFFFFFFFF, SOFT = 0xB3FFFFFF, ACC = 0xFF7C8CFF;

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        return t;
    }

    static GradientDrawable glass(Context c, int fill, float r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, r));
        g.setStroke(Math.max(1, dp(c, 1)), 0x33FFFFFF);
        return g;
    }

    static Drawable night() {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF1B1F4A, 0xFF0B0D1C, 0xFF2A1440});
        return g;
    }

    static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = dp(c, 18);
        l.setPadding(p, p, p, p);
        l.setBackground(glass(c, 0x1FFFFFFF, 24));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(c, 14);
        l.setLayoutParams(lp);
        return l;
    }

    static TextView button(Context c, String s, boolean main, Runnable r) {
        TextView t = text(c, s, 16, INK, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(c, 50));
        t.setPadding(dp(c, 18), dp(c, 10), dp(c, 18), dp(c, 10));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), glass(c, main ? ACC : 0x26FFFFFF, 25), null));
        t.setClickable(true);
        t.setFocusable(true);
        t.setOnClickListener(v -> r.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(c, 10);
        t.setLayoutParams(lp);
        return t;
    }

    interface Bool { void set(boolean b); }

    static LinearLayout toggle(Context c, String title, String sub, boolean on, Bool f) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(c, 52));
        LinearLayout tx = new LinearLayout(c);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(text(c, title, 16, INK, false));
        if (sub != null) tx.addView(text(c, sub, 13, SOFT, false));
        row.addView(tx, new LinearLayout.LayoutParams(0, -2, 1));
        Switch s = new Switch(c);
        s.setChecked(on);
        s.setContentDescription(title);
        s.setOnCheckedChangeListener((v, b) -> f.set(b));
        row.addView(s);
        row.setOnClickListener(v -> s.toggle());
        return row;
    }

    private Ui() {}
}
