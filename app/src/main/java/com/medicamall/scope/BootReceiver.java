package com.medicamall.scope;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Scope Box: open the exam screen as soon as the TV box finishes booting. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        String a = intent == null ? null : intent.getAction();
        if (a == null) return;
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(a)
                && !"com.htc.intent.action.QUICKBOOT_POWERON".equals(a)) return;
        if (!BoxMode.autoStart(c)) return;
        // Even when Android lists Medica Mall as home, the ZR200 brings up its own launcher at boot
        // (it reports Android 13 but looks like Android TV 9, where opening from here is allowed).
        // Open now, and again a few seconds later in case the box's launcher came up on top.
        final Context app = c.getApplicationContext();
        open(app);
        final PendingResult pr = goAsync();
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            open(app);
            pr.finish();
        }, 6000);
    }

    private static void open(Context c) {
        try {
            Intent open = new Intent(c, BoxMode.homeMode(c) ? HomeActivity.class : MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            c.startActivity(open);
        } catch (Throwable ignored) {
            // Android 10+ blocks this unless «display over other apps» is allowed (asked from the app).
        }
    }
}
