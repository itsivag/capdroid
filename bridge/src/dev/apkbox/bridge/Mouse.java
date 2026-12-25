package dev.apkbox.bridge;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import java.util.List;

/**
 * What a mouse does beyond a finger, for apps in windows on the desktop: a click with the other button, and moving without one. apksim has
 * neither, so the events go to the app's window from here, as Android's own would.
 */
final class Mouse {
    static final int SECONDARY = 5, HOVER = 6, LEAVE = 7; // Touch.Kind in screen/direct.swift
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static View over;       // the window that the pointer is on
    private static float x, y;
    private static boolean waits;   // a movement is on its way; only the newest place matters

    static void act(int kind, float atX, float atY) {
        if (kind == HOVER) {
            synchronized (Mouse.class) {
                x = atX;
                y = atY;
                if (waits) return;
                waits = true;
            }
            main.post(() -> {
                synchronized (Mouse.class) { waits = false; atXY[0] = x; atXY[1] = y; }
                run(() -> hover(atXY[0], atXY[1]));
            });
        } else main.post(() -> run(kind == SECONDARY ? () -> click(atX, atY) : () -> leave(atX, atY)));
    }

    private static final float[] atXY = new float[2];

    private static void run(Runnable work) {
        try { work.run(); } catch (LinkageError | RuntimeException e) { Bridge.log("the mouse did not get through", e); }
    }

    /** The window here, as Android would choose it: the last one on top that takes touches. */
    private static View under(float x, float y) {
        Object global = Hidden.run(Hidden.type("android.view.WindowManagerGlobal"), "getInstance");
        List<?> views = (List<?>) Hidden.run(global, "getWindowViews");
        int[] at = new int[2];
        for (int i = views.size() - 1; i >= 0; i--) {
            View view = (View) views.get(i);
            if (view.getVisibility() != View.VISIBLE || !(view.getLayoutParams() instanceof WindowManager.LayoutParams)) continue;
            int flags = ((WindowManager.LayoutParams) view.getLayoutParams()).flags;
            if ((flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) continue;
            view.getLocationOnScreen(at);
            boolean inside = x >= at[0] && y >= at[1] && x < at[0] + view.getWidth() && y < at[1] + view.getHeight();
            // A window that is modal has everything beside it too.
            if (inside || (flags & (WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)) == 0) return view;
        }
        return null;
    }

    private static void send(View window, int action, long down, float x, float y, int buttons, int button) {
        MotionEvent.PointerProperties[] who = {new MotionEvent.PointerProperties()};
        MotionEvent.PointerCoords[] where = {new MotionEvent.PointerCoords()};
        who[0].id = 0; // it has none by itself, and Android aborts the app then
        who[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        where[0].x = x;
        where[0].y = y;
        where[0].pressure = buttons == 0 ? 0 : 1;
        where[0].size = 1;
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, who, where, 0, buttons, 1, 1, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        if (button != 0) Hidden.call(MotionEvent.class, "setActionButton", event, new Class<?>[] {int.class}, button);
        int[] at = new int[2];
        window.getLocationOnScreen(at);
        event.offsetLocation(-at[0], -at[1]);
        Hidden.run(Hidden.call(View.class, "getViewRootImpl", window, new Class<?>[0]), "dispatchInputEvent", event);
    }

    private static void click(float x, float y) {
        View window = under(x, y);
        if (window == null) return;
        leave(x, y);
        long now = SystemClock.uptimeMillis();
        int button = MotionEvent.BUTTON_SECONDARY;
        send(window, MotionEvent.ACTION_DOWN, now, x, y, button, 0);
        send(window, MotionEvent.ACTION_BUTTON_PRESS, now, x, y, button, button);
        send(window, MotionEvent.ACTION_BUTTON_RELEASE, now, x, y, 0, button);
        send(window, MotionEvent.ACTION_UP, now, x, y, 0, 0);
    }

    private static void hover(float x, float y) {
        View window = under(x, y);
        if (window != over) leave(x, y);
        if (window == null) return;
        send(window, over == null ? MotionEvent.ACTION_HOVER_ENTER : MotionEvent.ACTION_HOVER_MOVE, SystemClock.uptimeMillis(), x, y, 0, 0);
        over = window;
    }

    private static void leave(float x, float y) {
        View window = over;
        over = null;
        if (window != null && window.isAttachedToWindow()) send(window, MotionEvent.ACTION_HOVER_EXIT, SystemClock.uptimeMillis(), x, y, 0, 0);
    }
}
