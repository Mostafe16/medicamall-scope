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
    static final String RESET_ALIAS = "com.medicamall.scope.ScopeHomeReset";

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
        if (homeAskedThisRun || !homeMode(a)) return;
        if (isDefaultHome(a)) {
            // ZR200: Android reports Medica Mall as home, yet the box's own launcher still comes up at boot.
            // The guard (accessibility) is what reliably brings Medica Mall back there.
            if (!HomeGuard.isEnabled(a)) { homeAskedThisRun = true; askGuard(a); }
            return;
        }
        homeAskedThisRun = true;
        // the home chooser was already offered on an earlier start and the box kept its own launcher:
        // offer the guard instead (works on boxes that do not let another app become the home screen)
        if (prefs(a).getBoolean(KEY_CHOOSER_TRIED, false) && !HomeGuard.isEnabled(a)) {
            askGuard(a);
            return;
        }
        prefs(a).edit().putBoolean(KEY_CHOOSER_TRIED, true).apply();
        makeDefaultHome(a);
    }

    private static final String KEY_CHOOSER_TRIED = "home_chooser_tried";

    private static void askGuard(Activity a) {
        if (a.isFinishing()) return;
        new AlertDialog.Builder(a)
                .setTitle("علشان الجهاز يفضل على شاشة Medica Mall")
                .setMessage("الجهاز ده بيرجع لواجهته الأصلية. في الشاشة الجاية افتح «" + a.getString(R.string.mm_guard_label)
                        + "» وفعّله (تشغيل / ON)، وبعدين ارجع بزرار الرجوع.")
                .setPositiveButton("تمام", (d, w) -> openGuardSettings(a))
                .setNegativeButton("بعدين", null)
                .show();
    }

    static void openGuardSettings(Activity a) {
        if (HomeGuard.isEnabled(a)) { toast(a, "التثبيت متفعّل بالفعل"); return; }
        toast(a, "افتح «" + a.getString(R.string.mm_guard_label) + "» وفعّله");
        if (safeStart(a, new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))) return;
        // TV boxes often hide the direct screen: try the known Settings pages, then plain Settings
        String[][] alt = {
                { "com.android.tv.settings", "com.android.tv.settings.accessibility.AccessibilityActivity" },
                { "com.android.tv.settings", "com.android.tv.settings.MainSettings" },
                { "com.android.settings", "com.android.settings.Settings$AccessibilitySettingsActivity" } };
        for (String[] c : alt) if (safeStart(a, new Intent().setClassName(c[0], c[1]))) {
            toast(a, "الإعدادات ← تفضيلات الجهاز / Device Preferences ← (آخر القايمة) إمكانية الوصول / Accessibility ← «" + a.getString(R.string.mm_guard_label) + "» ← ON");
            return;
        }
        if (safeStart(a, new Intent(Settings.ACTION_SETTINGS)))
            toast(a, "الإعدادات ← تفضيلات الجهاز / Device Preferences ← (آخر القايمة) إمكانية الوصول / Accessibility ← «" + a.getString(R.string.mm_guard_label) + "» ← ON");
        else toast(a, "الجهاز ده مفيهوش إعدادات إمكانية الوصول");
    }


    /**
     * Makes Android ask again which home screen to use. Plain HOME goes straight to the old launcher
     * once it was picked with «Always»; briefly adding a second Medica Mall home entry resets that choice.
     */
    static void makeDefaultHome(Activity a) {
        if (isDefaultHome(a)) { toast(a, "Medica Mall هي الشاشة الرئيسية بالفعل"); return; }
        toast(a, "اختار «Medica Mall» ثم «دايماً / Always» علشان الجهاز يفتح عليها على طول");
        PackageManager pm = a.getPackageManager();
        ComponentName reset = new ComponentName(a, RESET_ALIAS);
        try {
            pm.setComponentEnabledSetting(reset, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
            pm.setComponentEnabledSetting(reset, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
        } catch (Throwable ignored) { }
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        if (!safeStart(a, home)) openHomeChooser(a);
    }

    /** Android 10+: an app may open itself after boot only with «display over other apps». */
    static boolean canOpenAfterBoot(Context c) {
        return Build.VERSION.SDK_INT < 29 || Settings.canDrawOverlays(c);
    }

    private static boolean overlayAskedThisRun = false;

    static void ensureOpenAfterBoot(Activity a) {
        if (overlayAskedThisRun || !autoStart(a) || canOpenAfterBoot(a) || a.isFinishing()) return;
        if (!HomeGuard.isEnabled(a) && isDefaultHome(a)) return;   // ask for the guard first; this one comes on a later start
        overlayAskedThisRun = true;
        new AlertDialog.Builder(a)
                .setTitle("علشان الجهاز يفتح على Medica Mall لوحده")
                .setMessage("في الشاشة الجاية فعّل «الظهور فوق التطبيقات / Display over other apps» لـ Medica Mall، وبعدين ارجع بزرار الرجوع.")
                .setPositiveButton("تمام", (d, w) -> openOverlaySettings(a))
                .setNegativeButton("بعدين", null)
                .show();
    }

    static void openOverlaySettings(Activity a) {
        if (Build.VERSION.SDK_INT < 23) return;
        if (safeStart(a, new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:" + a.getPackageName())))) return;
        if (safeStart(a, new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))) return;
        String[][] alt = {
                { "com.android.tv.settings", "com.android.tv.settings.device.apps.specialaccess.SpecialAppAccessActivity" },
                { "com.android.tv.settings", "com.android.tv.settings.MainSettings" } };
        for (String[] c : alt) if (safeStart(a, new Intent().setClassName(c[0], c[1]))) {
            toast(a, "من الإعدادات: التطبيقات ← وصول خاص ← الظهور فوق التطبيقات ← Medica Mall ← ON");
            return;
        }
        if (safeStart(a, new Intent(Settings.ACTION_SETTINGS)))
            toast(a, "من الإعدادات: التطبيقات ← وصول خاص ← الظهور فوق التطبيقات ← Medica Mall ← ON");
        else toast(a, "الجهاز ده مفيهوش الإعداد ده");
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

    /** Opens the technician menu without asking for the PIN (caller already checked it). */
    static void techMenuDirect(Activity a, Runnable onExitApp) {
        techMenu(a, onExitApp);
    }

    private static void techMenu(Activity a, Runnable onExitApp) {
        if (a.isFinishing()) return;
        final boolean auto = autoStart(a);
        final boolean home = homeMode(a);
        final java.util.List<String> labels = new java.util.ArrayList<>();
        final java.util.List<Runnable> actions = new java.util.ArrayList<>();

        if (home) {
            boolean def = isDefaultHome(a);
            labels.add((def ? "✅ " : "⭐ ") + "اجعل Medica Mall الشاشة الرئيسية للجهاز"
                    + (def ? " (متظبطة)" : ""));
            actions.add(() -> makeDefaultHome(a));
            if (!def) {
                boolean g = HomeGuard.isEnabled(a);
                labels.add((g ? "✅ " : "⭐ ") + "ثبّت شاشة Medica Mall (لو الجهاز بيرجع لواجهته الأصلية)"
                        + (g ? " (متفعّل)" : ""));
                actions.add(() -> openGuardSettings(a));
            }
        }
        labels.add("عرض شاشة Medica Mall الرئيسية (اللوجو والأيقونة)");
        actions.add(() -> {
            Intent h = new Intent(a, HomeActivity.class);
            h.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
            safeStart(a, h);
        });
        if (auto && !canOpenAfterBoot(a)) {
            labels.add("⭐ اسمح لـ Medica Mall تفتح لوحدها بعد التشغيل");
            actions.add(() -> openOverlaySettings(a));
        }

        labels.add("فتح شاشة الجهاز الأصلية (مؤقتاً)");
        actions.add(() -> {
            HomeGuard.pause(a); // 10 minutes on the original launcher
            if (!openOtherLauncher(a)) toast(a, "مفيش شاشة رئيسية تانية على الجهاز");
        });

        labels.add("إعدادات أندرويد (واي فاي، الصوت، …)");
        actions.add(() -> {
            if (!openAndroidSettings(a)) toast(a, "مش لاقي إعدادات الجهاز");
        });

        labels.add((auto ? "✅ " : "⬜ ") + "يفتح لوحده بعد تشغيل الجهاز");
        actions.add(() -> {
            setAutoStart(a, !auto);
            toast(a, !auto ? "هيفتح لوحده بعد التشغيل" : "اتلغى الفتح التلقائي");
            techMenu(a, onExitApp);
        });

        if (home) {
            labels.add("⛔ إلغاء وضع Medica Mall (رجوع لواجهة الجهاز العادية)");
            actions.add(() -> {
                setHomeMode(a, false);
                toast(a, "اتلغى وضع Medica Mall • لو الجهاز سأل، اختار الواجهة الأصلية ثم «دايماً»");
                if (!openOtherLauncher(a)) openHomeChooser(a);
                if (!(a instanceof MainActivity)) a.finish();
            });
        } else {
            labels.add("✅ تشغيل وضع Medica Mall (الجهاز يفتح على اللوجو والأيقونة)");
            actions.add(() -> {
                setHomeMode(a, true);
                HomeGuard.resume(a);
                homeAskedThisRun = false;
                makeDefaultHome(a);
            });
        }

        labels.add("تغيير كود الفني");
        actions.add(() -> changePin(a));

        if (onExitApp != null) {
            labels.add("قفل شاشة المنظار");
            actions.add(onExitApp);
        }

        new AlertDialog.Builder(a)
                .setTitle("إعدادات الفني • Medica Mall • نسخة " + Updates.currentVersion(a))
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    d.dismiss();
                    // run after the list closes so a new screen / dialog is not swallowed
                    a.getWindow().getDecorView().post(actions.get(which));
                })
                .setNegativeButton("رجوع", null)
                .show();
    }

    /** Starts the box's original launcher directly (works even where the home chooser does not). */
    static boolean openOtherLauncher(Activity a) {
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        java.util.List<android.content.pm.ResolveInfo> all =
                a.getPackageManager().queryIntentActivities(home, 0);
        android.content.pm.ResolveInfo best = null;
        for (android.content.pm.ResolveInfo ri : all) {
            if (ri.activityInfo == null || a.getPackageName().equals(ri.activityInfo.packageName)) continue;
            String pkg = ri.activityInfo.packageName;
            if (pkg.contains("fallback")) { if (best == null) best = ri; continue; }
            best = ri;
            break;
        }
        if (best == null) return false;
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_HOME);
        i.setClassName(best.activityInfo.packageName, best.activityInfo.name);
        return safeStart(a, i);
    }

    static boolean openAndroidSettings(Activity a) {
        if (safeStart(a, new Intent(Settings.ACTION_SETTINGS))) return true;
        String[] pkgs = {"com.android.tv.settings", "com.droidlogic.tvsettings", "com.android.settings"};
        for (String p : pkgs) {
            Intent i = a.getPackageManager().getLaunchIntentForPackage(p);
            if (i != null && safeStart(a, i)) return true;
        }
        return false;
    }

    private static void goHome(Activity a) {
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_HOME);
        safeStart(a, i);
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
