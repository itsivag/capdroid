package dev.apkbox.bars;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

/** Goes through what apps do with the bars. The test on the Mac says which step is next, by a key. */
public class Main extends Activity {
    private View view;
    private Dialog dialog;
    private boolean takesVolume;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        view = new View(this);
        view.setBackgroundColor(Color.rgb(0, 200, 0));
        view.setOnApplyWindowInsetsListener((v, insets) -> { say("insets"); return insets; });
        setContentView(view);
        view.setFocusableInTouchMode(true);
        view.requestFocus();
    }

    private static String text(Insets i) { return i.left + "," + i.top + "," + i.right + "," + i.bottom; }

    private void say(String what) {
        WindowInsets i = getWindow().getDecorView().getRootWindowInsets();
        int[] at = new int[2];
        view.getLocationOnScreen(at);
        if (i != null) Log.i("BARS", what + " status=" + text(i.getInsets(WindowInsets.Type.statusBars())) + " navigation=" + text(i.getInsets(WindowInsets.Type.navigationBars()))
                + " tappable=" + text(i.getInsets(WindowInsets.Type.tappableElement())) + " gestures=" + text(i.getInsets(WindowInsets.Type.systemGestures()))
                + " mandatory=" + text(i.getInsets(WindowInsets.Type.mandatorySystemGestures())) + " always=" + text(i.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars()))
                + " visible=" + i.isVisible(WindowInsets.Type.statusBars()) + "," + i.isVisible(WindowInsets.Type.navigationBars())
                + " content=" + at[1] + "," + (at[1] + view.getHeight()) + " ui=" + view.getWindowSystemUiVisibility());
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int step = event.getKeyCode() - KeyEvent.KEYCODE_A;
        if (event.getAction() == KeyEvent.ACTION_DOWN && step >= 0 && step < 26) { step((char) ('A' + step)); return true; }
        return super.dispatchKeyEvent(event);
    }

    @Override public boolean onKeyDown(int code, KeyEvent event) {
        if (takesVolume && code == KeyEvent.KEYCODE_VOLUME_UP) { Log.i("BARS", "the app has the volume key"); return true; }
        return super.onKeyDown(code, event);
    }

    private void step(char step) {
        Window window = getWindow();
        WindowInsetsController c = window.getInsetsController();
        int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS, buttons = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        switch (step) {
            case 'A': c.setSystemBarsAppearance(light | buttons, light | buttons); break;
            case 'B': c.setSystemBarsAppearance(0, light); break;
            case 'C': c.hide(WindowInsets.Type.statusBars()); break;
            case 'D': c.show(WindowInsets.Type.statusBars()); break;
            case 'E': c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE); c.hide(WindowInsets.Type.systemBars()); break;
            case 'F': c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_DEFAULT); break;
            case 'G': // a dialog of the usual kind
                c.setSystemBarsAppearance(light, light);
                dialog = new Dialog(this);
                dialog.setContentView(new View(this), new android.view.ViewGroup.LayoutParams(300, 300));
                dialog.setOnKeyListener((d, code, event) -> { if (code == KeyEvent.KEYCODE_H && event.getAction() == KeyEvent.ACTION_DOWN) step('H'); return true; });
                dialog.show();
                break;
            case 'H': dialog.dismiss(); break;
            case 'I': view.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY); break;
            case 'J': view.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR); break;
            case 'K': window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN); break;
            case 'L': window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN); break;
            case 'M': window.setStatusBarColor(Color.RED); window.setNavigationBarColor(Color.BLUE); break;
            case 'N': takesVolume = true; break;
            case 'O': takesVolume = false; break;
            case 'P': window.setDecorFitsSystemWindows(false); window.setStatusBarColor(0); window.setNavigationBarColor(0); break;
            case 'Q': getSystemService(android.media.AudioManager.class).adjustVolume(android.media.AudioManager.ADJUST_LOWER, android.media.AudioManager.FLAG_SHOW_UI); break;
        }
        new Handler().postDelayed(() -> say("after " + step), 600);
    }
}
