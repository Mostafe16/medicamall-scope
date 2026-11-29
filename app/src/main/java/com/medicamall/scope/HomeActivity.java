package com.medicamall.scope;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The box's own home screen (dedicated mode).
 *  - opens with the Medica Mall logo full screen (splash) every time the box starts
 *  - then shows a clean screen with ONE icon only: Medica Mall Scope (OK on the remote opens it)
 *  - hidden technician menu, PIN protected: MENU key, long-press OK on the icon,
 *    BACK three times, or simply typing the PIN with the remote's number keys
 */
public class HomeActivity extends Activity {

    private static final long SPLASH_MS = 2500;
    /** Splash only on a cold start (box boot / app update), not every time HOME is pressed. */
    private static boolean splashShown = false;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private View splash;
    private View home;
    private LinearLayout tile;

    private long backTapStart = 0;
    private int backTaps = 0;
    private final StringBuilder typed = new StringBuilder();
    private long lastDigitAt = 0;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        BoxMode.immersive(this);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);
        setContentView(root);

        home = buildHome();
        root.addView(home, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        if (!splashShown) {
            splashShown = true;
            splash = buildSplash();
            root.addView(splash, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            home.setVisibility(View.INVISIBLE);
            ui.postDelayed(this::endSplash, SPLASH_MS);
        } else {
            ui.post(() -> tile.requestFocus());
        }
    }

    // ---------------- views ----------------

    private View buildSplash() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setGravity(Gravity.CENTER);
        v.setBackgroundColor(Color.WHITE);
        v.setClickable(true);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int size = Math.min(getResources().getDisplayMetrics().widthPixels,
                getResources().getDisplayMetrics().heightPixels) * 55 / 100;
        v.addView(logo, new LinearLayout.LayoutParams(size, size));

        TextView name = new TextView(this);
        name.setText("Medica Mall");
        name.setTextSize(30);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextColor(0xFF116EB5);
        name.setGravity(Gravity.CENTER);
        name.setPadding(0, dp(12), 0, 0);
        v.addView(name);

        logo.setAlpha(0f);
        logo.setScaleX(0.85f);
        logo.setScaleY(0.85f);
        logo.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(700).start();
        return v;
    }

    private void endSplash() {
        if (splash == null) return;
        home.setVisibility(View.VISIBLE);
        tile.requestFocus();
        final View s = splash;
        splash = null;
        s.animate().alpha(0f).setDuration(400).withEndAction(() -> root.removeView(s)).start();
    }

    private View buildHome() {
        FrameLayout v = new FrameLayout(this);
        v.setBackgroundColor(Color.WHITE);

        tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(28), dp(24), dp(28), dp(20));
        tile.setFocusable(true);
        tile.setFocusableInTouchMode(true);
        tile.setClickable(true);
        tile.setBackground(tileBg(false));

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        tile.addView(icon, new LinearLayout.LayoutParams(dp(150), dp(150)));

        TextView label = new TextView(this);
        label.setText("Medica Mall Scope");
        label.setTextSize(22);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setTextColor(0xFF0A3F7D);
        label.setGravity(Gravity.CENTER);
        label.setPadding(0, dp(12), 0, 0);
        tile.addView(label);

        tile.setOnFocusChangeListener((t, f) -> {
            tile.setBackground(tileBg(f));
            tile.animate().scaleX(f ? 1.08f : 1f).scaleY(f ? 1.08f : 1f).setDuration(150).start();
        });
        tile.setOnClickListener(t -> openScope());
        tile.setOnLongClickListener(t -> { techMenu(); return true; });

        v.addView(tile, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        return v;
    }

    private GradientDrawable tileBg(boolean focused) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(24));
        g.setColor(focused ? 0xFFEAF3FB : Color.WHITE);
        g.setStroke(dp(focused ? 4 : 2), focused ? 0xFF116EB5 : 0xFFDCE6F0);
        return g;
    }

    // ---------------- actions ----------------

    private void openScope() {
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "مش قادر يفتح البرنامج", Toast.LENGTH_LONG).show();
        }
    }

    private void techMenu() {
        BoxMode.askPin(this, null);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(e);
        int k = e.getKeyCode();
        if (splash != null) {
            // any key skips the logo
            ui.removeCallbacksAndMessages(null);
            endSplash();
            return true;
        }
        if (k == KeyEvent.KEYCODE_MENU || k == KeyEvent.KEYCODE_SETTINGS) {
            techMenu();
            return true;
        }
        int digit = -1;
        if (k >= KeyEvent.KEYCODE_0 && k <= KeyEvent.KEYCODE_9) digit = k - KeyEvent.KEYCODE_0;
        else if (k >= KeyEvent.KEYCODE_NUMPAD_0 && k <= KeyEvent.KEYCODE_NUMPAD_9) digit = k - KeyEvent.KEYCODE_NUMPAD_0;
        if (digit >= 0) {
            long now = SystemClock.uptimeMillis();
            if (now - lastDigitAt > 4000) typed.setLength(0);
            lastDigitAt = now;
            typed.append(digit);
            if (typed.length() > 8) typed.delete(0, typed.length() - 8);
            String pin = BoxMode.prefs(this).getString(BoxMode.KEY_PIN, BoxMode.DEFAULT_PIN);
            if (typed.toString().endsWith(pin)) {
                typed.setLength(0);
                BoxMode.techMenuDirect(this, null);
            }
            return true;
        }
        if (k == KeyEvent.KEYCODE_BACK) {
            long t = SystemClock.uptimeMillis();
            if (t - backTapStart > 3000) { backTapStart = t; backTaps = 0; }
            if (++backTaps >= 3) {
                backTaps = 0;
                techMenu();
            }
            return true; // home screen: BACK never leaves
        }
        return super.dispatchKeyEvent(e);
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        // this is the box's home screen: BACK never closes it (handled in dispatchKeyEvent)
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // HOME pressed while already here: just put the focus back on the icon
        if (splash == null && tile != null) tile.requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        BoxMode.immersive(this);
        BoxMode.ensureDefaultHome(this);
        Updates.onResume(this);
        ui.postDelayed(() -> { if (!isFinishing() && splash == null) BoxMode.ensureOpenAfterBoot(HomeActivity.this); }, 3500);
        ui.postDelayed(() -> { if (!isFinishing()) Updates.checkAppSoon(HomeActivity.this); }, 4000);
        if (splash == null && tile != null) tile.requestFocus();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) BoxMode.immersive(this);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
