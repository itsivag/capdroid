package dev.apkbox.bridge;

import android.content.Context;
import android.graphics.Insets;
import android.graphics.Point;
import android.graphics.Rect;
import android.media.AudioManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.SurfaceControl;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import java.lang.reflect.Proxy;
import java.util.List;

/**
 * The status bar, the navigation bar and the volume panel, as far as apps have to do with them. apksim covers the
 * places of the bars with plain strips and lets no window control them. Here, apps draw behind the bars, and the window
 * in use hides and shows them, as Android's own window manager has it. capdroid's window draws what is on the bars, with
 * the look that the app asks for: see `flags`.
 */
final class Bars {
    // What capdroid's window learns with every picture. The numbers are also in screen/main.swift.
    private static final int KNOWN = 4, NO_STATUS = 8, NO_NAVIGATION = 16, DARK_STATUS_ICONS = 32, DARK_BUTTONS = 64, BY_SWIPE = 128, DIMMED = 256;

    private static final int STATUS = WindowInsets.Type.statusBars(), NAVIGATION = WindowInsets.Type.navigationBars();
    private static final int LIGHT_STATUS = 8, LIGHT_NAVIGATION = 16, LOW_PROFILE = 4;  // WindowInsetsController.APPEARANCE_...
    private static final int SUPPRESS_SCRIM = 1;    // InsetsSource.FLAG_SUPPRESS_SCRIM
    private static final int GESTURES = 32, SIDES = 30; // dp: at the bottom and at the sides, with gestures instead of buttons

    private static Class<?> system, device, states, source, control, controls, manager;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static SurfaceControl[] leashes;    // what apps move when they hide a bar. Nothing is drawn there.
    private static Object target;               // the window that decides on the bars
    private static volatile int asked = STATUS | NAVIGATION;
    private static String display = "";
    private static boolean on;

    static void install() {
        system = Hidden.type("com.droidsim.wm.SystemBars");
        device = Hidden.type("com.droidsim.am.DeviceConfiguration");
        manager = Hidden.type("com.droidsim.wm.WindowManagerState");
        states = Hidden.type("com.droidsim.wm.WindowState");
        source = Hidden.type("android.view.InsetsSource");
        control = Hidden.type("android.view.InsetsSourceControl");
        controls = Hidden.type("android.view.InsetsSourceControl$Array");
        Hidden.field(system, "sLayersCreated"); // look before changing anything
        Class<?> global = Hidden.type("android.view.WindowManagerGlobal");
        if (Hidden.get(global, "sWindowSession", null) != null) throw new IllegalStateException("the app has windows already");
        Object front = Hooks.service("window", "android.view.IWindowManager", (method, args) -> {
            switch (method.getName()) {
                case "openSession": return session(Hidden.invoke(method, own("window"), args));
                case "isKeyguardSecure": return Finger.locks();
                case "getWindowInsets": // for WindowMetrics; apksim says nothing
                    if (args[0].equals(0)) Hidden.call(args[2].getClass(), "set", args[2], new Class<?>[] {args[2].getClass(), boolean.class}, state(), true);
                    return DONE;
                case "getPossibleDisplayInfo":
                    return List.of(Hidden.run(Hidden.run(Hidden.type("android.hardware.display.DisplayManagerGlobal"), "getInstance"), "getDisplayInfo", 0));
                default: return null;
            }
        });
        Hidden.set(global, "sWindowManagerService", null, front);
        Hidden.set(system, "sLayersCreated", null, true); // so apksim leaves its strips out
        Hidden.set(manager, "mWindowLayout", Hidden.run(manager, "get"), new Layout());
        on = true;
    }

    private static final java.util.Map<String, Object> owns = new java.util.concurrent.ConcurrentHashMap<>();
    static void keep(String name, Object own) { owns.put(name, own); }
    static Object own(String name) { return owns.get(name); }

    // Windows

    private static Object session(Object own) {
        Class<?> face = Hidden.type("android.view.IWindowSession");
        return Proxy.newProxyInstance(Bars.class.getClassLoader(), new Class<?>[] {face}, (it, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return method.getName().equals("equals") ? it == args[0] : method.getName().equals("hashCode") ? System.identityHashCode(it) : (Object) "apkbox window session";
            }
            Object answer = Hidden.invoke(method, own, args);
            String name = method.getName();
            if (name.equals("reportSystemGestureExclusionChanged")) Exclusion.ask(((IInterface) args[0]).asBinder(), args[1]);
            if (name.equals("remove")) Exclusion.forget((IBinder) args[0]);
            if (name.equals("reportSystemGestureExclusionChanged")) Screen.look();
            if (name.startsWith("addToDisplay") || name.startsWith("relayout") || name.equals("remove") || name.equals("updateRequestedVisibleTypes")) {
                try {
                    if (!name.equals("remove")) for (Object arg : args) if (arg != null && arg.getClass().getName().equals("android.view.WindowRelayoutResult")) dress(((IInterface) args[0]).asBinder(), arg);
                    look();
                    Screen.look();
                } catch (LinkageError | RuntimeException e) { // a new version of apksim, perhaps
                    Bridge.log("the bars do not follow the app", e);
                }
            }
            return answer;
        });
    }

    /** What the window manager tells a window about the bars, corrected. */
    private static void dress(IBinder client, Object result) {
        Object window = Hidden.run(Hidden.run(manager, "get"), "forClient", client);
        synchronized (Bars.class) {
            choose();
            Class<?> type = result.getClass();
            Object into = Hidden.get(type, "insetsState", result);
            Hidden.call(into.getClass(), "set", into, new Class<?>[] {into.getClass(), boolean.class}, state(), true);
            Hidden.set(type, "activeControls", result, controls(window));
        }
    }

    static Object of(Object window, String field) { return Hidden.get(states, field, window); }
    static Object client(Object window) { return of(window, "client"); }
    static int number(Object window, String field) { return (Integer) of(window, field); }
    static WindowManager.LayoutParams attributes(Object window) { return (WindowManager.LayoutParams) of(window, "attrs"); }

    static boolean shows(Object window) {
        for (Object it = window; it != null; it = Hidden.get(states, "parent", it)) {
            if (number(it, "viewVisibility") != View.VISIBLE || (Boolean) Hidden.get(states, "removed", it) || (Boolean) Hidden.get(states, "permanentlyHidden", it)) return false;
        }
        return true;
    }

    /** All windows, the top one first. */
    static Object[] windows() {
        List<?> all = (List<?>) Hidden.run(Hidden.run(manager, "get"), "stackingOrder");
        Object[] turned = new Object[all.size()];
        for (int i = 0; i < turned.length; i++) turned[i] = all.get(turned.length - 1 - i);
        return turned;
    }

    /** The window that has the keys also has the bars. True if something changed. */
    private static boolean choose() {
        Object top = null;
        for (Object window : windows()) {
            if ((attributes(window).flags & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0 && shows(window)) { top = window; break; }
        }
        int types = top == null ? asked : number(top, "requestedVisibleTypes") & (STATUS | NAVIGATION);
        int[] size = (int[]) Hidden.run(device, "displaySizePx");
        String now = size[0] + "x" + size[1];
        boolean changed = top != target && top != null || types != asked || !now.equals(display);
        if (top != null) target = top;
        asked = types;
        display = now;
        return changed;
    }

    static int dp(int dp) { return (Integer) Hidden.run(device, "dpToPx", dp); }
    private static int status() { return (Integer) Hidden.run(device, "statusBarPx"); }
    private static int navigation() { return (Integer) Hidden.run(device, "navigationBarPx"); }
    private static boolean gestures() { return navigation() > 0 && navigation() < dp(40); }

    /** On a phone that lies on its side, Android has the three buttons at what is the bottom of the phone when it stands. */
    private static boolean atSide() {
        int[] size = (int[]) Hidden.run(device, "displaySizePx");
        return navigation() > 0 && !gestures() && size[0] > size[1] && size[1] < dp(600);
    }

    private static Object state() {
        Object state = Hidden.run(system, "insetsState");
        correct(state);
        return state;
    }

    /** Makes of what apksim says about the edges of the screen what is really there. May take no locks, see Layout. */
    static void correct(Object state) {
        if (Pip.on) { // no bar is over the small picture
            int count = (Integer) Hidden.run(state, "sourceSize");
            for (int i = count - 1; i >= 0; i--) Hidden.run(state, "removeSourceAt", i);
            return;
        }
        boolean gestures = gestures(), atSide = atSide();
        android.view.DisplayCutout hole = Cutout.now();
        Hidden.run(state, "setDisplayCutout", hole);
        for (int i = (Integer) Hidden.run(state, "sourceSize") - 1; i >= 0; i--) {
            Object it = Hidden.run(state, "sourceAt", i);
            int type = (Integer) Hidden.run(it, "getType");
            Rect frame = (Rect) Hidden.run(it, "getFrame");
            boolean top = frame.top == 0;
            if (!top && atSide) {
                frame = new Rect(frame.right - frame.height(), 0, frame.right, frame.bottom);
                Hidden.call(source, "setFrame", it, new Class<?>[] {Rect.class}, frame);
            }
            if (type == STATUS || type == NAVIGATION) Hidden.run(it, "setVisible", (asked & type) != 0);
            if (type == NAVIGATION && gestures) Hidden.call(source, "setFlags", it, new Class<?>[] {int.class}, SUPPRESS_SCRIM);
            if (type == WindowInsets.Type.tappableElement()) { // a handle for gestures is nothing to tap
                if (!top && gestures) Hidden.run(state, "removeSourceAt", i);
                else Hidden.run(it, "setVisible", (asked & (top ? STATUS : NAVIGATION)) != 0);
            }
            if (type == WindowInsets.Type.mandatorySystemGestures() && !top && gestures) {
                Hidden.call(source, "setFrame", it, new Class<?>[] {Rect.class}, new Rect(frame.left, frame.bottom - dp(GESTURES), frame.right, frame.bottom));
            }
        }
        Rect all = (Rect) Hidden.run(state, "getDisplayFrame");
        int[] safe = {hole.getSafeInsetLeft(), hole.getSafeInsetTop(), hole.getSafeInsetRight(), hole.getSafeInsetBottom()};
        for (int i = 0, type = WindowInsets.Type.displayCutout(); i < 4; i++) {
            if (safe[i] == 0) continue;
            Object it = Hidden.run(state, "getOrCreateSource", Hidden.call(source, "createId", null, new Class<?>[] {Object.class, int.class, int.class}, null, i, type), type);
            Hidden.call(source, "setFrame", it, new Class<?>[] {Rect.class}, new Rect(i == 2 ? all.right - safe[i] : all.left, i == 3 ? all.bottom - safe[i] : all.top,
                    i == 0 ? all.left + safe[i] : all.right, i == 1 ? all.top + safe[i] : all.bottom));
            Hidden.run(it, "setVisible", true);
        }
        if (gestures) {
            int type = WindowInsets.Type.systemGestures();
            for (int side = 0; side < 2; side++) {
                int id = (Integer) Hidden.call(source, "createId", null, new Class<?>[] {Object.class, int.class, int.class}, "apkbox:sides", side, type);
                Object it = Hidden.run(state, "getOrCreateSource", id, type);
                Hidden.call(source, "setFrame", it, new Class<?>[] {Rect.class}, side == 0 ? new Rect(all.left, all.top, all.left + dp(SIDES), all.bottom)
                        : new Rect(all.right - dp(SIDES), all.top, all.right, all.bottom));
                Hidden.run(it, "setVisible", true);
            }
        }
    }

    /** With these, Android's code in the app hides and shows the bars, animates that, and tells the app. */
    private static Object controls(Object window) {
        Object all = Hidden.make(controls);
        if (window == null || window != target || status() + navigation() == 0) return all;
        if (leashes == null) {
            leashes = new SurfaceControl[2];
            for (int i = 0; i < 2; i++) {
                SurfaceControl.Builder builder = new SurfaceControl.Builder().setName(i == 0 ? "apkbox status bar" : "apkbox navigation bar");
                Hidden.run(builder, "setContainerLayer");
                leashes[i] = builder.build();
            }
        }
        Object state = state();
        Object list = java.lang.reflect.Array.newInstance(control, (status() > 0 ? 1 : 0) + (navigation() > 0 ? 1 : 0));
        for (int i = 0, n = 0; i < (Integer) Hidden.run(state, "sourceSize"); i++) {
            Object it = Hidden.run(state, "sourceAt", i);
            int type = (Integer) Hidden.run(it, "getType");
            if (type != STATUS && type != NAVIGATION) continue;
            Rect frame = (Rect) Hidden.run(it, "getFrame");
            Insets hint = type == STATUS ? Insets.of(0, frame.height(), 0, 0) : atSide() ? Insets.of(0, 0, frame.width(), 0) : Insets.of(0, 0, 0, frame.height());
            java.lang.reflect.Array.set(list, n++, Hidden.make(control, Hidden.run(it, "getId"), type,
                    Hidden.make(SurfaceControl.class, leashes[type == STATUS ? 0 : 1], "apkbox"), (asked & type) != 0, new Point(frame.left, frame.top), hint));
        }
        Hidden.run(all, "set", list, true);
        return all;
    }

    /** Tells every window when the bars have changed, or who decides on them. */
    private static void look() {
        synchronized (Bars.class) {
            if (!choose()) return;
        }
        main.post(Bars::tell);
    }

    private static void tell() {
        try {
            for (Object window : windows()) {
                Object client = Hidden.get(states, "client", window), state, controls;
                if ((Boolean) Hidden.get(states, "removed", window)) continue;
                synchronized (Bars.class) {
                    state = state();
                    controls = controls(window);
                }
                Hidden.run(client, "insetsControlChanged", state, controls);
            }
            for (Object window : (List<?>) Hidden.run(Hidden.run(manager, "get"), "windows")) place(window); // those that others are attached to come first
        } catch (LinkageError | RuntimeException e) {
            Bridge.log("an app was not told about the bars", e);
        }
    }

    /** A dialog keeps clear of the bars, so it may have another place now. */
    private static void place(Object window) {
        Class<?> type = Hidden.type("android.view.WindowRelayoutResult"), any = Hidden.type("android.app.servertransaction.ClientTransactionItem");
        Object result = Hidden.make(type), frames;
        synchronized (window) {
            if ((Boolean) of(window, "removed")) return;
            Rect before = (Rect) Hidden.run(window, "frame");
            Hidden.run(Hidden.run(manager, "get"), "fillResult", window, result);
            if (before.equals(Hidden.run(window, "frame"))) return;
        }
        frames = Hidden.get(type, "frames", result);
        Object items = java.lang.reflect.Array.newInstance(any, 1), tasks = Hidden.run(Hidden.type("com.droidsim.am.ActivityTasks"), "get");
        java.lang.reflect.Array.set(items, 0, Hidden.make(Hidden.type("android.app.servertransaction.WindowStateResizeItem"), client(window), frames, false,
                Hidden.get(type, "mergedConfiguration", result), Hidden.get(type, "insetsState", result), true, 0, 0, false, false, Hidden.get(type, "activityWindowInfo", result)));
        Hidden.run(tasks, "scheduleProcess", "resized " + window, items);
    }

    // The window on the Mac

    /** Where the app keeps the gesture for Back from the sides. */
    static List<Rect> excluded() {
        if (!on || Pip.on || !Exclusion.any()) return List.of();
        int[] size = (int[]) Hidden.run(device, "displaySizePx");
        return Exclusion.now(gestures() ? dp(SIDES) : 0, size[0], size[1]);
    }

    /** How the bars are now. */
    static int flags() {
        if (!on) return 0;
        try {
            look(); // the display may have turned
            Object it;
            int types;
            synchronized (Bars.class) {
                it = target;
                types = asked;
            }
            if (it == null) return 0;
            int behaviour = behaviour(it), above = appearance(true), below = appearance(false);
            return KNOWN | ((types & STATUS) == 0 ? NO_STATUS : 0) | ((types & NAVIGATION) == 0 ? NO_NAVIGATION : 0)
                    | ((above & LIGHT_STATUS) != 0 ? DARK_STATUS_ICONS : 0) | ((below & LIGHT_NAVIGATION) != 0 ? DARK_BUTTONS : 0)
                    | (behaviour == WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE ? BY_SWIPE : 0) | ((above & LOW_PROFILE) != 0 ? DIMMED : 0);
        } catch (LinkageError | RuntimeException e) {
            on = false;
            Bridge.log("the bars do not follow the app", e);
            return 0;
        }
    }

    private static Object wishes(Object window) { return Hidden.get(WindowManager.LayoutParams.class, "insetsFlags", attributes(window)); }
    static int behaviour(Object window) { Object it = wishes(window); return (Integer) Hidden.get(it.getClass(), "behavior", it); }

    /** The look that the window behind a bar asks for. What a dialog dims gets light icons. */
    private static int appearance(boolean above) {
        for (Object window : windows()) {
            WindowManager.LayoutParams its = attributes(window);
            if (its.type > WindowManager.LayoutParams.LAST_APPLICATION_WINDOW || !shows(window)) continue;
            Rect frame = (Rect) Hidden.run(window, "frame");
            int[] size = (int[]) Hidden.run(device, "displaySizePx");
            if (frame.width() >= size[0] && (above ? frame.top <= 0 : frame.bottom >= size[1])) {
                Object wishes = wishes(window);
                return (Integer) Hidden.get(wishes.getClass(), "appearance", wishes);
            }
            if ((its.flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0 && its.dimAmount > 0) return 0;
        }
        return 0;
    }

    /** The user swiped from an edge where a bar is hidden, and the app wants the bars back for good then. */
    static void show(int types) {
        Object it;
        synchronized (Bars.class) { it = target; }
        if (!on || it == null) return;
        Hidden.run(Hidden.get(states, "client", it), "showInsets", types & (STATUS | NAVIGATION), null);
    }

    // Volume

    interface Heard { void volume(int stream, int now, int most, boolean show); }
    static final java.util.List<Heard> heard = new java.util.concurrent.CopyOnWriteArrayList<>();    // the window, and what shows the phone elsewhere
    private static final ThreadLocal<Boolean> quiet = new ThreadLocal<>();

    static void installVolume() {
        Object front = Hooks.service("audio", "android.media.IAudioService", (method, args) -> {
            String name = method.getName();
            int stream, flags;
            if (name.equals("adjustSuggestedStreamVolume")) { stream = (Integer) args[1]; flags = (Integer) args[2]; }
            else if (name.equals("adjustStreamVolume") || name.equals("setStreamVolume") || name.startsWith("adjustStreamVolumeWith") || name.startsWith("setStreamVolumeWith")) {
                stream = (Integer) args[0];
                flags = (Integer) args[2];
            } else return null;
            Hidden.invoke(method, owns.get("audio"), args);
            tell(stream, (flags & AudioManager.FLAG_SHOW_UI) != 0);
            return DONE;
        });
        Hidden.set(AudioManager.class, "sService", null, front);
        Class<?> media = Hidden.type("com.droidsim.services.MediaSessionService");
        Hooks.service(Context.MEDIA_SESSION_SERVICE, "android.media.session.ISessionManager", (method, args) -> {
            boolean key = method.getName().equals("dispatchVolumeKeyEvent");
            if (!key && !method.getName().equals("dispatchAdjustVolume")) return null;
            Hidden.invoke(method, owns.get(Context.MEDIA_SESSION_SERVICE), args);
            int stream = AudioManager.USE_DEFAULT_STREAM_TYPE;
            boolean show;
            if (key) {
                show = args[3] != null && ((KeyEvent) args[3]).getAction() == KeyEvent.ACTION_DOWN;
                stream = (Integer) args[4];
            } else {
                stream = (Integer) args[2];
                show = ((Integer) args[4] & AudioManager.FLAG_SHOW_UI) != 0;
            }
            if (!show && key) return DONE;
            int its = stream;
            boolean up = show;
            Object own = Hidden.get(media, "sInstance", null);
            Handler handler = own == null ? main : (Handler) Hidden.run(own, "handler");
            // apksim changes the volume a moment later, on this thread.
            handler.post(() -> tell(its, up));
            return DONE;
        });
    }

    static final Object DONE = new Object();

    private static void tell(int stream, boolean show) {
        if (heard.isEmpty() || quiet.get() != null) return;
        if (stream < 0 || stream > 11) stream = AudioManager.STREAM_MUSIC;
        try {
            Object audio = owns.get("audio");
            int now = (Integer) Hidden.run(audio, "getStreamVolume", stream), most = (Integer) Hidden.run(audio, "getStreamMaxVolume", stream);
            for (Heard each : heard) each.volume(stream, now, most, show);
        } catch (LinkageError | RuntimeException e) {
            Bridge.log("the volume is not shown", e);
        }
    }

    static void setVolume(int stream, int volume) {
        try {
            quietly(() -> Hidden.app().getSystemService(AudioManager.class).setStreamVolume(stream, volume, 0));
        } catch (LinkageError | RuntimeException e) {
            Bridge.log("the volume stays as it is", e);
        }
    }

    /** For changes that come from the Mac, which knows them already. */
    static void quietly(Runnable change) {
        quiet.set(true);
        try { change.run(); } finally { quiet.remove(); }
    }
}
