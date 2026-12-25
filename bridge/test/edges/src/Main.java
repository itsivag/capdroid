package dev.apkbox.edges;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import java.util.ArrayList;
import java.util.List;

/** Tells what the app knows of the edges of the screen. The test on the Mac says by a key what comes next. */
public class Main extends Activity {
    private View view, inside;
    private Dialog dialog;
    private DisplayCutout given;    // what Android hands to views

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        view = new View(this);
        view.setBackgroundColor(Color.rgb(0, 200, 0));
        view.setOnApplyWindowInsetsListener((v, insets) -> { given = insets.getDisplayCutout(); return insets; });
        setContentView(view);
        view.setFocusableInTouchMode(true);
        view.requestFocus();
    }

    private static String text(Insets i) { return i.left + "," + i.top + "," + i.right + "," + i.bottom; }
    private static String text(Rect i) { return i.left + "," + i.top + "," + i.right + "," + i.bottom; }

    /** Safe insets / the bounding rectangles of the four edges / the waterfall. */
    private static String text(DisplayCutout it) {
        if (it == null) return "none";
        return it.getSafeInsetLeft() + "," + it.getSafeInsetTop() + "," + it.getSafeInsetRight() + "," + it.getSafeInsetBottom() + "/" + text(it.getBoundingRectLeft()) + "/" + text(it.getBoundingRectTop())
                + "/" + text(it.getBoundingRectRight()) + "/" + text(it.getBoundingRectBottom()) + (it.getWaterfallInsets().equals(Insets.NONE) ? "" : "/waterfall");
    }

    private static String place(View view) {
        int[] at = new int[2];
        view.getLocationOnScreen(at);
        return at[0] + "," + at[1] + "," + (at[0] + view.getWidth()) + "," + (at[1] + view.getHeight());
    }

    private void say(String what) {
        WindowInsets i = getWindow().getDecorView().getRootWindowInsets(), all = getWindowManager().getCurrentWindowMetrics().getWindowInsets();
        DisplayCutout ours = getDisplay().getCutout();
        RectF path = new RectF();
        if (ours != null && ours.getCutoutPath() != null) ours.getCutoutPath().computeBounds(path, true);
        Rect hole = new Rect();
        path.round(hole);
        Log.i("EDGES", what + " window=" + place(getWindow().getDecorView()) + " view=" + place(view) + " root=" + text(i.getDisplayCutout()) + " given=" + text(given) + " display=" + text(ours)
                + " path=" + text(hole) + " metrics=" + text(all.getDisplayCutout()) + " bars=" + text(all.getInsets(WindowInsets.Type.systemBars())) + " insets=" + text(i.getInsets(WindowInsets.Type.displayCutout()))
                + " gestures=" + text(i.getInsets(WindowInsets.Type.systemGestures())) + " mandatory=" + text(i.getInsets(WindowInsets.Type.mandatorySystemGestures()))
                + " dialog=" + (dialog == null ? "none" : place(inside)) + " rotation=" + getDisplay().getRotation());
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int step = event.getKeyCode() - KeyEvent.KEYCODE_A;
        if (event.getAction() == KeyEvent.ACTION_DOWN && step >= 0 && step < 26) { step((char) ('A' + step)); return true; }
        return super.dispatchKeyEvent(event);
    }

    private void mode(int mode) {
        WindowManager.LayoutParams its = getWindow().getAttributes();
        its.layoutInDisplayCutoutMode = mode;
        getWindow().setAttributes(its);
        view.requestApplyInsets();  // Android sends them by itself only if the window changes its place
    }

    private void keep(Rect... areas) { view.setSystemGestureExclusionRects(new ArrayList<>(List.of(areas))); }

    private void step(char step) {
        Window window = getWindow();
        WindowInsetsController c = window.getInsetsController();
        int wide = view.getWidth();
        switch (step) {
            case 'A': mode(WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT); break;
            case 'B': mode(WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES); break;
            case 'C': mode(WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER); break;
            case 'D': mode(WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS); break;
            case 'E': c.hide(WindowInsets.Type.systemBars()); break;
            case 'F': c.show(WindowInsets.Type.systemBars()); break;
            case 'G': // at the top, between the bars, and without the keys, so that the activity decides on the bars
                dialog = new Dialog(this);
                inside = new View(this);
                dialog.setContentView(inside, new android.view.ViewGroup.LayoutParams(300, 300));
                dialog.getWindow().setGravity(Gravity.TOP);
                dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
                dialog.show();
                break;
            case 'H': dialog.dismiss(); dialog = null; break;
            case 'I': keep(new Rect(0, 400, 200, 600), new Rect(wide - 20, 300, wide, 400), new Rect(300, 300, 400, 400)); break; // less than allowed, and one in the middle
            case 'J': keep(new Rect(0, 0, wide, 3000)); break;
            case 'K': keep(); break;
            case 'L': c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE); c.hide(WindowInsets.Type.systemBars()); break;
            case 'N': window.setDecorFitsSystemWindows(false); break;
            case 'M': c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_DEFAULT); c.show(WindowInsets.Type.systemBars()); break;
        }
        new Handler().postDelayed(() -> say("after " + step), 600);
    }
}
