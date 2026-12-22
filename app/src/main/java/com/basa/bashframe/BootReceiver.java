package com.basa.bashframe;

import android.content.*;

public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) return;
        if (Prefs.sp(c).getBoolean("on", false) && !MainActivity.isTv(c))
            try { ServeService.start(c); } catch (RuntimeException ignored) {}
    }
}
