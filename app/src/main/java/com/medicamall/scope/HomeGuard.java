package com.medicamall.scope;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityEvent;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Keeps the Medica Mall home screen in front on boxes whose firmware will not let another app
 * become the default home: whenever the box's original launcher comes to the front, it opens
 * Medica Mall's home screen (logo + icon) instead. Only active in home mode, and paused for a
 * few minutes when the technician deliberately opens the original launcher.
 */
public class HomeGuard extends AccessibilityService {

    private static final String KEY_PAUSE_UNTIL = "guard_pause_until";
    private static final long PAUSE_MS = 10 * 60 * 1000;

    private final Set<String> launchers = new HashSet<>();
    private long lastLaunch = 0;

    static boolean isEnabled(Context c) {
        String on = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtils.isEmpty(on)) return false;
        String me = new ComponentName(c, HomeGuard.class).flattenToString();
        String meShort = new ComponentName(c, HomeGuard.class).flattenToShortString();
        for (String s : on.split(":")) if (s.equalsIgnoreCase(me) || s.equalsIgnoreCase(meShort)) return true;
        return false;
    }

    /** Technician opened the original launcher on purpose: leave it alone for a while. */
    static void pause(Context c) {
        BoxMode.prefs(c).edit().putLong(KEY_PAUSE_UNTIL, System.currentTimeMillis() + PAUSE_MS).apply();
    }

    static void resume(Context c) {
        BoxMode.prefs(c).edit().remove(KEY_PAUSE_UNTIL).apply();
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        loadLaunchers();
        // Right after the box powers on, Android 13 often blocks the boot receiver from opening the app,
        // but an accessibility service may: open the Medica Mall logo screen ourselves.
        if (SystemClock.elapsedRealtime() < 5 * 60 * 1000 && BoxMode.autoStart(this) && BoxMode.homeMode(this)
                && System.currentTimeMillis() >= BoxMode.prefs(this).getLong(KEY_PAUSE_UNTIL, 0)) {
            try {
                Intent i = new Intent(this, HomeActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                startActivity(i);
                lastLaunch = SystemClock.uptimeMillis();
            } catch (Throwable ignored) { }
        }
    }

    private void loadLaunchers() {
        launchers.clear();
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        try {
            List<ResolveInfo> all = getPackageManager().queryIntentActivities(home, PackageManager.MATCH_ALL);
            for (ResolveInfo ri : all) {
                if (ri.activityInfo == null) continue;
                String p = ri.activityInfo.packageName;
                if (!getPackageName().equals(p) && !p.contains("settings")) launchers.add(p);
            }
        } catch (Throwable ignored) { }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null || e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkg = e.getPackageName();
        if (pkg == null || !launchers.contains(pkg.toString())) return;
        if (!BoxMode.homeMode(this) || BoxMode.isDefaultHome(this)) return;
        if (System.currentTimeMillis() < BoxMode.prefs(this).getLong(KEY_PAUSE_UNTIL, 0)) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastLaunch < 1500) return;
        lastLaunch = now;
        try {
            Intent i = new Intent(this, HomeActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
        } catch (Throwable ignored) { }
    }

    @Override
    public void onInterrupt() { }
}
