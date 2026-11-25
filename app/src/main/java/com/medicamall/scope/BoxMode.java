package com.medicamall.scope;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.view.Window;
import android.widget.Toast;

/**
 * Scope Box: turns any HDMI screen + Android TV box into a dedicated scope display.
 *  - auto-start after boot (BootReceiver)
 *  - optional "box mode": the app registers as the box's home screen (ScopeHome alias)
 *  - always full screen
 *  - hidden technician menu («خروج» or BACK x3, PIN pad usable with the remote) to get back to Android
 */
final class BoxMode {
    private BoxMode() { }

    static final String PREFS = "scope_box";
    static final String KEY_AUTOSTART = "autostart";
    static final String KEY_PIN = "tech_pin";
    static final String DEFAULT_PIN = "2580";
    static final String HOME_ALIAS = "com.medicamall.scope.ScopeHome";

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean autoStart(Context c) {
        return prefs(c).getBoolean(KEY_AUTOSTART, true);
    }

    static void setAutoStart(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_AUTOSTART, on).apply();
    }

    /** Home mode is on unless the technician switched it off (manifest default = enabled). */
    static boolean homeMode(Context c) {
        int s = c.getPackageManager().getComponentEnabledSetting(new ComponentName(c, HOME_ALIAS));
        return s != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                && s != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER;
    }

    /** True when this app is already the box's default home screen. */
    static boolean isDefaultHome(Context c) {
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        android.content.pm.ResolveInfo ri =
                c.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
        return ri != null && ri.activityInfo != null
                && c.getPackageName().equals(ri.activityInfo.packageName);
    }

    private static boolean homeAskedThisRun = false;

    /**
     * First launch in home mode: Android needs the user to confirm the launcher once,
     * so open the home chooser (once per app start) until Medica Mall is the default.
     */
    static void ensureDefaultHome(Activity a) {
        if (homeAskedThisRun || !homeMode(a) || isDefaultHome(a)) return;
        homeAskedThisRun = true;
        toast(a, "اختار «Medica Mall Scope TV» ثم «دايماً» علشان الجهاز يفتح عليها على طول");
        openHomeChooser(a);
    }

    static void setHomeMode(Context c, boolean on) {
        c.getPackageManager().setComponentEnabledSetting(
                new ComponentName(c, HOME_ALIAS),
                on ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                   : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP);
    }

    /** Full screen with no status / navigation bar; bars come back briefly on a swipe only. */
    @SuppressWarnings("deprecation")
    static void immersive(Activity a) {
        Window w = a.getWindow();
        if (w == null) return;
        w.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    // ---------------- technician menu ----------------

    static void askPin(Activity a, Runnable onExitApp) {
        String want = prefs(a).getString(KEY_PIN, DEFAULT_PIN);
        pinPad(a, "إعدادات الفني • ادخل الكود", want.length(), entered -> {
            if (want.equals(entered)) {
                techMenu(a, onExitApp);
                return true;
            }
            Toast.makeText(a, "الكود غلط", Toast.LENGTH_SHORT).show();
            return false;
        });
    }

    interface PinCallback { boolean onPin(String pin); }

    /**
     * Remote-friendly PIN pad: on-screen 0-9 keys reachable with the D-pad (no keyboard needed),
     * plus the remote's own number keys. Submits on ✓, or automatically once autoLen digits
     * are typed (autoLen &lt;= 0 = only on ✓). Callback returns false to clear and try again.
     */
    static void pinPad(Activity a, String title, int autoLen, PinCallback cb) {
        final StringBuilder entered = new StringBuilder();
        final float dp = a.getResources().getDisplayMetrics().density;

        android.widget.LinearLayout root = new android.widget.LinearLayout(a);
        root.setOrientation(android.widget.LinearLayout.VERTICAL);
        root.setPadding((int) (16 * dp), (int) (8 * dp), (int) (16 * dp), (int) (8 * dp));
        root.setGravity(android.view.Gravity.CENTER_HORIZONTAL);

        final android.widget.TextView dots = new android.widget.TextView(a);
        dots.setTextSize(28);
        dots.setGravity(android.view.Gravity.CENTER);
        dots.setText("– – – –");
        dots.setPadding(0, 0, 0, (int) (8 * dp));
        root.addView(dots, new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));

        android.widget.GridLayout grid = new android.widget.GridLayout(a);
        grid.setColumnCount(3);
        grid.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        root.addView(grid);

        final AlertDialog dlg = new AlertDialog.Builder(a)
                .setTitle(title)
                .setView(root)
                .setNegativeButton("إلغاء", null)
                .create();

        final Runnable refresh = () -> {
            if (entered.length() == 0) { dots.setText("– – – –"); return; }
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < entered.length(); i++) b.append(i == 0 ? "●" : " ●");
            dots.setText(b.toString());
        };
        final Runnable submit = () -> {
            if (entered.length() == 0) return;
            String pin = entered.toString();
            if (cb.onPin(pin)) {
                dlg.dismiss();
            } else {
                entered.setLength(0);
                refresh.run();
            }
        };
        final java.util.function.Consumer<String> press = k -> {
            if ("⌫".equals(k)) {
                if (entered.length() > 0) entered.setLength(entered.length() - 1);
                refresh.run();
            } else if ("✓".equals(k)) {
                submit.run();
            } else if (entered.length() < 8) {
                entered.append(k);
                refresh.run();
                if (autoLen > 0 && entered.length() == autoLen) submit.run();
            }
        };

        String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "✓"};
        android.widget.Button first = null;
        for (String k : keys) {
            final android.widget.Button btn = new android.widget.Button(a);
            btn.setText(k);
            btn.setTextSize(22);
            btn.setAllCaps(false);
            btn.setFocusable(true);
            btn.setTextColor(0xFF116EB5);
            btn.setBackground(keyBg(false, dp));
            btn.setOnFocusChangeListener((v, f) -> {
                btn.setBackground(keyBg(f, dp));
                btn.setTextColor(f ? 0xFFFFFFFF : 0xFF116EB5);
            });
            btn.setOnClickListener(v -> press.accept(k));
            android.widget.GridLayout.LayoutParams lp = new android.widget.GridLayout.LayoutParams();
            lp.width = (int) (72 * dp);
            lp.height = (int) (56 * dp);
            int m = (int) (4 * dp);
            lp.setMargins(m, m, m, m);
            grid.addView(btn, lp);
            if (first == null) first = btn;
        }

        // remote number keys / delete work wherever the focus is
        dlg.setOnKeyListener((d, keyCode, ev) -> {
            if (ev.getAction() != android.view.KeyEvent.ACTION_DOWN) return false;
            if (keyCode >= android.view.KeyEvent.KEYCODE_0 && keyCode <= android.view.KeyEvent.KEYCODE_9) {
                press.accept(String.valueOf(keyCode - android.view.KeyEvent.KEYCODE_0));
                return true;
            }
            if (keyCode >= android.view.KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= android.view.KeyEvent.KEYCODE_NUMPAD_9) {
                press.accept(String.valueOf(keyCode - android.view.KeyEvent.KEYCODE_NUMPAD_0));
                return true;
            }
            if (keyCode == android.view.KeyEvent.KEYCODE_DEL) {
                press.accept("⌫");
                return true;
            }
            return false;
        });

        final android.widget.Button focusFirst = first;
        dlg.setOnShowListener(d -> {
            if (focusFirst != null) focusFirst.requestFocus();
        });
        dlg.show();
    }

    private static android.graphics.drawable.GradientDrawable keyBg(boolean focused, float dp) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setCornerRadius(12 * dp);
        g.setColor(focused ? 0xFF116EB5 : 0xFFEAF3FB);
        g.setStroke((int) (2 * dp), 0xFF116EB5);
        return g;
    }

    private static void techMenu(Activity a, Runnable onExitApp) {
        boolean auto = autoStart(a);
        boolean home = homeMode(a);
        String[] items = {
                (auto ? "✅ " : "⬜ ") + "يفتح لوحده بعد تشغيل الجهاز",
                (home ? "✅ " : "⬜ ") + "وضع الجهاز المخصص (شاشة رئيسية)",
                "اختيار الشاشة الرئيسية للجهاز",
                "إعدادات أندرويد",
                "تغيير كود الفني",
                "خروج من البرنامج",
        };
        new AlertDialog.Builder(a)
                .setTitle("إعدادات الفني • Scope TV")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            setAutoStart(a, !auto);
                            toast(a, !auto ? "هيفتح لوحده بعد التشغيل" : "اتلغى الفتح التلقائي");
                            techMenu(a, onExitApp);
                            break;
                        case 1:
                            setHomeMode(a, !home);
                            if (!home) {
                                toast(a, "اضغط HOME واختار «Medica Mall Scope TV» ثم «دايماً»");
                                openHomeChooser(a);
                            } else {
                                toast(a, "اتلغى وضع الجهاز المخصص • اضغط HOME واختار الواجهة الأصلية");
                                openHomeChooser(a);
                            }
                            break;
                        case 2:
                            openHomeChooser(a);
                            break;
                        case 3:
                            safeStart(a, new Intent(Settings.ACTION_SETTINGS));
                            break;
                        case 4:
                            changePin(a);
                            break;
                        default:
                            if (homeMode(a)) {
                                toast(a, "وضع الجهاز المخصص شغال • البرنامج هيرجع لوحده. اقفل الوضع الأول");
                            } else if (onExitApp != null) {
                                onExitApp.run();
                            }
                    }
                })
                .setNegativeButton("رجوع", null)
                .show();
    }

    private static void changePin(Activity a) {
        pinPad(a, "كود جديد (4 أرقام أو أكتر) ثم ✓", 0, p -> {
            if (p.length() < 4) { toast(a, "الكود لازم 4 أرقام على الأقل"); return false; }
            prefs(a).edit().putString(KEY_PIN, p).apply();
            toast(a, "اتحفظ الكود الجديد");
            return true;
        });
    }

    private static void openHomeChooser(Activity a) {
        if (Build.VERSION.SDK_INT >= 21 && safeStart(a, new Intent(Settings.ACTION_HOME_SETTINGS))) return;
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        safeStart(a, Intent.createChooser(home, "الشاشة الرئيسية"));
    }

    private static boolean safeStart(Activity a, Intent i) {
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(i);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void toast(Context c, String m) {
        Toast.makeText(c, m, Toast.LENGTH_LONG).show();
    }
}
