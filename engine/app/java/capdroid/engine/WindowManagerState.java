package capdroid.engine;

import android.app.WindowConfiguration;
import android.app.servertransaction.ClientTransactionItem;
import android.app.servertransaction.WindowStateResizeItem;
import android.content.res.Configuration;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.IBinder;
import android.os.RemoteException;
import android.view.IRotationWatcher;
import android.view.IWindow;
import android.view.IWindowManager;
import android.view.IWindowSession;
import android.view.InputChannel;
import android.view.InsetsSource;
import android.view.InsetsState;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewRootImpl;
import android.view.WindowInsets;
import android.view.WindowLayout;
import android.view.WindowManager;
import android.view.WindowManagerGlobal;
import android.view.WindowRelayoutResult;
import android.window.WindowContextInfo;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The app's windows on the phone's one screen. CapDroid's bridge uses it by these names. */
class WindowManagerState {
    private static final WindowManagerState one = new WindowManagerState();
    /** Android's own rules for the place of a window. */
    WindowLayout mWindowLayout = new WindowLayout();
    private final Map<IBinder, WindowState> all = new LinkedHashMap<>();
    private final List<IRotationWatcher> watchers = new ArrayList<>();
    private int next, lastIme;
    private float[] scales = {1, 1, 1};
    final Service session = new Service(IWindowSession.class)
            .on("addToDisplay", a -> add((IWindow) a[0], (WindowManager.LayoutParams) a[1], (Integer) a[2], (Integer) a[4], (InputChannel) a[5], (WindowRelayoutResult) a[6]))
            .on("addToDisplayAsUser", a -> add((IWindow) a[0], (WindowManager.LayoutParams) a[1], (Integer) a[2], (Integer) a[5], (InputChannel) a[6], (WindowRelayoutResult) a[7]))
            .on("addToDisplayWithoutInputChannel", a -> add((IWindow) a[0], (WindowManager.LayoutParams) a[1], (Integer) a[2], -1, null, (WindowRelayoutResult) a[4]))
            .on("relayout", a -> lay((IWindow) a[0], (WindowManager.LayoutParams) a[1], (Integer) a[2], (Integer) a[3], (Integer) a[4], (WindowRelayoutResult) a[8], (SurfaceControl) a[9]))
            .on("relayout2", a -> lay((IWindow) a[0], (WindowManager.LayoutParams) a[1], (Integer) a[2], (Integer) a[3], (Integer) a[4], (WindowRelayoutResult) a[9], (SurfaceControl) a[8]))
            .on("relayoutAsync", a -> lay((IWindow) a[0], (WindowManager.LayoutParams) a[1], (Integer) a[2], (Integer) a[3], (Integer) a[4], null, null))
            .on("relayoutAsync2", a -> lay((IWindow) a[0], (WindowManager.LayoutParams) a[1], (Integer) a[2], (Integer) a[3], (Integer) a[4], null, null))
            .on("finishDrawing", a -> {
                WindowState w = forClient(((IWindow) a[0]).asBinder());
                if (w != null) {
                    if (w.drawn++ == 0) {
                        w.since = android.os.SystemClock.uptimeMillis();
                    }
                }
                if (a[1] != null) {
                    ((SurfaceControl.Transaction) a[1]).apply();
                }
                return null;
            })
            .on("remove", a -> remove((IBinder) a[0]))
            .on("updateRequestedVisibleTypes", a -> {
                WindowState w = forClient(((IWindow) a[0]).asBinder());
                if (w != null) {
                    int changed = w.requestedVisibleTypes ^ (Integer) a[1];
                    w.requestedVisibleTypes = (Integer) a[1];
                    if ((changed & WindowInsets.Type.ime()) != 0 && w == focused()
                            && w.attrs.type <= WindowManager.LayoutParams.LAST_APPLICATION_WINDOW) {
                        InputMethods.get().imeVisible(w.token(), (w.requestedVisibleTypes & WindowInsets.Type.ime()) != 0);
                    }
                }
                return null;
            })
            .on("setInsets", a -> insets((IWindow) a[0], (Integer) a[1], (Rect) a[2], (Rect) a[3], (Region) a[4]))
            .on("clearTouchableRegion", a -> touchable((IWindow) a[0], 0, null, null))
            .on("onRectangleOnScreenRequested", a -> null)
            .on("reportSystemGestureExclusionChanged", a -> null)
            .on("reportDecorViewGestureInterceptionChanged", a -> null)
            .on("reportKeepClearAreasChanged", a -> null)
            .on("setOnBackInvokedCallbackInfo", a -> null)
            .on("performHapticFeedback", a -> null)
            .on("performHapticFeedbackAsync", a -> null)
            .on("pokeDrawLock", a -> null);
    final Service manager = new Service(IWindowManager.class)
            .on("openSession", a -> session.proxy)
            .on("getInitialDisplaySize", a -> size((Point) a[1]))
            .on("getBaseDisplaySize", a -> size((Point) a[1]))
            .on("getInitialDisplayDensity", a -> DeviceConfiguration.density)
            .on("getBaseDisplayDensity", a -> DeviceConfiguration.density)
            .on("getCurrentAnimatorScale", a -> scales[2])
            .on("getAnimationScale", a -> scales[(Integer) a[0]])
            .on("getAnimationScales", a -> scales.clone())
            .on("hasNavigationBar", a -> DeviceConfiguration.navigationBarPx() > 0)
            .on("isKeyguardLocked", a -> false)
            .on("isKeyguardSecure", a -> false)
            .on("isInTouchMode", a -> true)
            .on("watchRotation", a -> {
                synchronized (watchers) {
                    watchers.add((IRotationWatcher) a[0]);
                }
                return DeviceConfiguration.rotation();
            })
            .on("removeRotationWatcher", a -> {
                synchronized (watchers) {
                    return watchers.removeIf(w -> w.asBinder() == ((IRotationWatcher) a[0]).asBinder());
                }
            })
            .on("getDefaultDisplayRotation", a -> DeviceConfiguration.rotation())
            .on("getWindowInsets", a -> {
                ((InsetsState) a[2]).set(SystemBars.insetsState(), true);
                return null;
            })
            .on("getStableInsets", a -> {
                ((Rect) a[1]).set(0, DeviceConfiguration.statusBarPx(), 0, DeviceConfiguration.navigationBarPx());
                return null;
            })
            .on("attachWindowContextToDisplayArea", a -> new WindowContextInfo(DeviceConfiguration.global(), (Integer) a[3]))
            .on("attachWindowContextToWindowToken", a -> new WindowContextInfo(DeviceConfiguration.global(), 0))
            .on("attachWindowContextToDisplayContent", a -> new WindowContextInfo(DeviceConfiguration.global(), (Integer) a[2]));

    static WindowManagerState get() {
        return one;
    }

    private Object size(Point out) {
        int[] size = DeviceConfiguration.displaySizePx();
        out.set(size[0], size[1]);
        return null;
    }

    // ---- the windows -------------------------------------------------------------------------------------------------------------

    synchronized WindowState forClient(IBinder token) {
        return all.get(token);
    }

    /** All windows, each after the one that it is attached to. */
    synchronized List<WindowState> windows() {
        return new ArrayList<>(all.values());
    }

    /** All windows, the lowest first. */
    synchronized List<WindowState> stackingOrder() {
        List<WindowState> sorted = new ArrayList<>(all.values());
        sorted.sort(java.util.Comparator.comparingInt(this::layer));
        return sorted;
    }

    /** Windows of an app lie under its dialogs, those under its menus and toasts, and among equals the later one is on top. */
    private int layer(WindowState w) {
        if (w.parent != null) {
            int type = w.attrs.type;
            boolean below = type == WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA || type == WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA_OVERLAY;
            return layer(w.parent) + (below ? -4 : 5);
        }
        int type = w.attrs.type, level = type == WindowManager.LayoutParams.TYPE_TOAST ? 3 : type >= WindowManager.LayoutParams.FIRST_SYSTEM_WINDOW ? 2 : 1;
        ActivityRecord r = w.activity;
        int depth = r == null ? 0 : ActivityTasks.get().activities().indexOf(r) + 1;
        // An activity's own window comes after the dialogs that onCreate() opened, and still lies under them
        int place = r != null && type == WindowManager.LayoutParams.TYPE_BASE_APPLICATION ? 0 : w.order % 10_000 + 1;
        return level * 100_000_000 + depth * 1_000_000 + place * 20;
    }

    /** CapDroid's own sheets, such as the fingerprint prompt, stand for the system's: the app needs no permission for them. */
    private static boolean capdroids() {
        return java.util.Arrays.stream(Thread.currentThread().getStackTrace()).anyMatch(f -> f.getClassName().startsWith("dev.apkbox.bridge."));
    }

    private synchronized Object add(IWindow window, WindowManager.LayoutParams attributes, int visibility, int types, InputChannel input, WindowRelayoutResult result) {
        if (all.containsKey(window.asBinder())) {
            return WindowManagerGlobal.ADD_DUPLICATE_ADD;
        }
        WindowState parent = null;
        if (attributes.type >= WindowManager.LayoutParams.FIRST_SUB_WINDOW && attributes.type <= WindowManager.LayoutParams.LAST_SUB_WINDOW) {
            parent = all.get(attributes.token);
            if (parent == null) {
                return WindowManagerGlobal.ADD_BAD_SUBWINDOW_TOKEN;
            }
        } else if (attributes.type <= WindowManager.LayoutParams.LAST_APPLICATION_WINDOW) {
            ActivityRecord r = attributes.token == null ? null : ActivityTasks.get().forToken(attributes.token);
            if (r == null) {
                return attributes.token == null ? WindowManagerGlobal.ADD_NOT_APP_TOKEN : WindowManagerGlobal.ADD_BAD_APP_TOKEN;
            }
        } else if (attributes.type != WindowManager.LayoutParams.TYPE_TOAST && attributes.type != WindowManager.LayoutParams.TYPE_PRIVATE_PRESENTATION
                && attributes.type != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                && attributes.type != WindowManager.LayoutParams.TYPE_INPUT_METHOD
                && attributes.type != WindowManager.LayoutParams.TYPE_INPUT_METHOD_DIALOG
                && InstalledPackages.current().check(AppRunner.app, android.Manifest.permission.SYSTEM_ALERT_WINDOW) != 0 && !capdroids()) {
            return WindowManagerGlobal.ADD_PERMISSION_DENIED;
        }
        WindowState w = new WindowState(window, parent, next++);
        w.attrs.copyFrom(attributes);
        w.activity = parent != null ? parent.activity : attributes.token == null ? null : ActivityTasks.get().forToken(attributes.token);
        w.viewVisibility = View.GONE;   // until its first layout
        w.requestedVisibleTypes = types;
        w.width = w.height = -1;
        all.put(window.asBinder(), w);
        if (input != null && (attributes.inputFeatures & WindowManager.LayoutParams.INPUT_FEATURE_NO_INPUT_CHANNEL) == 0) {
            InputChannel[] pair = InputChannel.openInputChannelPair(String.valueOf(attributes.getTitle()));
            w.channel = pair[0];
            pair[1].copyTo(input);
        }
        fillResult(w, result);
        return WindowManagerGlobal.ADD_FLAG_APP_VISIBLE | WindowManagerGlobal.ADD_FLAG_IN_TOUCH_MODE;
    }

    /** Works out where a window lies now, and what it gets to know. */
    synchronized void fillResult(WindowState w, WindowRelayoutResult result) {
        InsetsState insets = SystemBars.insetsState();
        // The keyboard provides the IME inset. Feeding its own inset back
        // into its layout makes its measurement depend on its previous size.
        if (w.attrs.type == WindowManager.LayoutParams.TYPE_INPUT_METHOD
                || w.attrs.type == WindowManager.LayoutParams.TYPE_INPUT_METHOD_DIALOG) {
            insets.removeSource(InsetsSource.ID_IME);
        }
        Rect screen = DeviceConfiguration.screen();
        ActivityRecord r = w.activity;
        w.frames.attachedFrame = w.parent == null ? null : w.parent.frame();
        mWindowLayout.computeFrames(w.attrs, insets, new Rect(screen), screen, WindowConfiguration.WINDOWING_MODE_FULLSCREEN,
                w.width < 0 ? -1 : w.width, w.height < 0 ? -1 : w.height, w.requestedVisibleTypes, 1f, w.frames);
        if (result != null) {
            result.frames.setTo(w.frames);
            result.mergedConfiguration.setConfiguration(DeviceConfiguration.global(), r == null ? new Configuration() : r.overrideConfig);
            result.insetsState.set(insets, true);
            if (result.activityWindowInfo != null) {
                result.activityWindowInfo.set(false, screen, screen);
            }
        }
    }

    private synchronized Object lay(IWindow window, WindowManager.LayoutParams attributes, int width, int height, int visibility, WindowRelayoutResult result, SurfaceControl surface) {
        WindowState w = all.get(window.asBinder());
        if (w == null) {
            return 0;
        }
        if (attributes != null) {
            w.attrs.copyFrom(attributes);
        }
        boolean was = w.viewVisibility == View.VISIBLE, show = visibility == View.VISIBLE && !w.removed;
        if (visibility != View.GONE) {
            w.width = width;
            w.height = height;
        }
        w.viewVisibility = visibility;
        fillResult(w, result);
        int flags = 0;
        if (show && w.surface == null) {
            SurfaceControl.Builder made = new SurfaceControl.Builder().setName(String.valueOf(w.attrs.getTitle())).setBufferSize(w.frames.frame.width(), w.frames.frame.height())
                    .setFlags((w.attrs.flags & WindowManager.LayoutParams.FLAG_SECURE) != 0 ? SurfaceControl.SECURE : 0).setCallsite("capdroid");
            if (w.attrs.type == WindowManager.LayoutParams.TYPE_INPUT_METHOD
                    || w.attrs.type == WindowManager.LayoutParams.TYPE_INPUT_METHOD_DIALOG) {
                made.setFormat(android.graphics.PixelFormat.TRANSLUCENT).setOpaque(false);
            }
            w.surface = made.build();
            flags |= WindowManagerGlobal.RELAYOUT_RES_SURFACE_CHANGED;
        }
        if (!was && show) {
            flags |= WindowManagerGlobal.RELAYOUT_RES_FIRST_TIME;
        }
        if (surface != null) {
            if (show) {
                surface.copyFrom(w.surface, "capdroid");
            } else {
                surface.release();
            }
        }
        stack();
        if (!show && w.surface != null) {
            new SurfaceControl.Transaction().remove(w.surface).apply();
            w.surface = null;
        }
        focus();
        if (w.attrs.type == WindowManager.LayoutParams.TYPE_INPUT_METHOD
                || w.attrs.type == WindowManager.LayoutParams.TYPE_INPUT_METHOD_DIALOG) {
            imeInsets();
        }
        return flags;
    }

    /** How tall the on-screen keyboard is now, or 0 when it is hidden. */
    synchronized int imeHeight() {
        for (WindowState w : all.values()) {
            if (w.attrs.type == WindowManager.LayoutParams.TYPE_INPUT_METHOD && w.shown() && w.hasGivenInsets) {
                Rect frame = w.frames.frame;
                int top = w.contentInsets.top;
                if (top >= 0 && top < frame.height()) {
                    Rect screen = DeviceConfiguration.screen();
                    return Math.max(0, Math.min(screen.height(), screen.bottom - frame.top - top));
                }
            }
        }
        return 0;
    }

    /** The keyboard changed size: every window hears the new insets. */
    private void imeInsets() {
        int now = imeHeight();
        if (now != lastIme) {
            lastIme = now;
            dispatchWindowResizes(false);
        }
    }

    /** Puts all windows where they belong, with the shade behind those that want one. */
    private void stack() {
        SurfaceControl.Transaction t = new SurfaceControl.Transaction();
        Rect screen = DeviceConfiguration.screen();
        int z = 1;
        for (WindowState w : stackingOrder()) {
            z += 2;
            boolean dims = w.shown() && w.has(WindowManager.LayoutParams.FLAG_DIM_BEHIND) && w.attrs.dimAmount > 0;
            if (dims && w.dim == null) {
                w.dim = new SurfaceControl.Builder().setName("dim").setColorLayer().setCallsite("capdroid").build();
            } else if (!dims && w.dim != null) {
                t.remove(w.dim);
                w.dim = null;
            }
            if (dims) {
                t.setColor(w.dim, new float[] {0, 0, 0}).setAlpha(w.dim, w.attrs.dimAmount).setLayer(w.dim, z).setCrop(w.dim, screen).show(w.dim);
            }
            if (w.surface != null) {
                Rect at = w.frames.frame, more = w.attrs.surfaceInsets;
                t.setPosition(w.surface, at.left - more.left, at.top - more.top).setLayer(w.surface, z + 1).setVisibility(w.surface, w.shown());
                if (w.attrs.type == WindowManager.LayoutParams.TYPE_INPUT_METHOD) {
                    int top = w.hasGivenInsets ? Math.max(0, Math.min(at.height(), w.visibleInsets.top)) : 0;
                    t.setCrop(w.surface, new Rect(0, top, at.width(), at.height()));
                }
            }
        }
        t.apply();
    }

    private synchronized Object remove(IBinder token) {
        WindowState w = all.remove(token);
        if (w != null) {
            for (WindowState child : windows()) {
                if (child.parent == w) {
                    remove(child.token());
                }
            }
            w.removed = true;
            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            if (w.surface != null) {
                t.remove(w.surface);
            }
            if (w.dim != null) {
                t.remove(w.dim);
            }
            t.apply();
            if (w.channel != null) {
                w.channel.dispose();
            }
            focus();
            if (w.attrs.type == WindowManager.LayoutParams.TYPE_INPUT_METHOD) imeInsets();
        }
        return null;
    }

    /** The screen is different now: every window gets a new place and hears of it. */
    void onDisplayChanged(List<?> none) {
        dispatchWindowResizes(true);
    }

    private void dispatchWindowResizes(boolean displayChanged) {
        List<ClientTransactionItem> items = new ArrayList<>();
        synchronized (this) {
            for (WindowState w : windows()) {
                if (!displayChanged && (w.attrs.type == WindowManager.LayoutParams.TYPE_INPUT_METHOD
                        || w.attrs.type == WindowManager.LayoutParams.TYPE_INPUT_METHOD_DIALOG)) continue;
                WindowRelayoutResult result = new WindowRelayoutResult();
                fillResult(w, result);
                items.add(new WindowStateResizeItem(w.client, result.frames, false, result.mergedConfiguration, result.insetsState, displayChanged, 0, 0, false, false, result.activityWindowInfo));
            }
            stack();
        }
        if (!items.isEmpty()) {
            ActivityTasks.get().scheduleProcess("display", items.toArray(new ClientTransactionItem[0]));
        }
        if (displayChanged) synchronized (watchers) {
            for (IRotationWatcher w : watchers) {
                try {
                    w.onRotationChanged(DeviceConfiguration.rotation());
                } catch (RemoteException e) {
                    throw e.rethrowFromSystemServer();
                }
            }
        }
    }

    // ---- which window gets what --------------------------------------------------------------------------------------------------

    /** The window that a touch at this point goes to, the topmost first. */
    private synchronized Object insets(IWindow window, int what, Rect content, Rect visible, Region region) {
        WindowState w = all.get(window.asBinder());
        if (w != null) {
            w.hasGivenInsets = true;
            w.contentInsets.set(content == null ? new Rect() : content);
            w.visibleInsets.set(visible == null ? new Rect() : visible);
            touchable(window, what, what == 1 ? content : visible, region);
            if (w.attrs.type == WindowManager.LayoutParams.TYPE_INPUT_METHOD) {
                stack();
                imeInsets();
            }
        }
        return null;
    }

    private synchronized Object touchable(IWindow window, int what, Rect edges, Region region) {
        WindowState w = all.get(window.asBinder());
        if (w != null) {
            w.touchableInsets = what;
            w.touchableEdges.set(edges == null ? new Rect() : edges);
            w.touchableRegion.set(region == null ? new Region() : region);
        }
        return null;
    }

    synchronized WindowState at(float x, float y) {
        List<WindowState> order = stackingOrder();
        for (int i = order.size() - 1; i >= 0; i--) {
            WindowState w = order.get(i);
            if (w.shown() && !w.has(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) && w.touchable((int) x, (int) y)) {
                return w;
            }
        }
        return null;
    }

    synchronized WindowState focused() {
        List<WindowState> order = stackingOrder();
        for (int i = order.size() - 1; i >= 0; i--) {
            if (order.get(i).shown() && !order.get(i).has(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)) {
                return order.get(i);
            }
        }
        return null;
    }

    private WindowState told;

    /** Tells the app's windows which of them has the focus. Android's input service would do that through the input channel. */
    synchronized void focus() {
        WindowState now = focused();
        if (now == told) {
            return;
        }
        ViewRootImpl before = told == null ? null : root(told), after = now == null ? null : root(now);
        if (told != null && (now == null || now.attrs.type != WindowManager.LayoutParams.TYPE_INPUT_METHOD_DIALOG)) {
            InputMethods.get().windowLostFocus(told.token());
        }
        told = now != null && after == null ? null : now;
        if (before != null) {
            before.windowFocusChanged(false);
        }
        if (after != null) {
            after.windowFocusChanged(true);
        }
    }

    /** The app's own object behind a window. */
    static ViewRootImpl root(WindowState w) {
        for (ViewRootImpl r : roots()) {
            if (r.getWindowToken() == w.token()) {
                return r;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static List<ViewRootImpl> roots() {
        try {
            java.lang.reflect.Field field = WindowManagerGlobal.class.getDeclaredField("mRoots");
            field.setAccessible(true);
            return new ArrayList<>((List<ViewRootImpl>) field.get(WindowManagerGlobal.getInstance()));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    synchronized String describe() {
        StringBuilder s = new StringBuilder("WINDOW MANAGER WINDOWS (dumpsys window windows)\n");
        for (WindowState w : stackingOrder()) {
            s.append("  ").append(w).append(' ').append(w.frames.frame.toShortString()).append(w.shown() ? " shown" : " hidden").append('\n');
        }
        return s.append("  mCurrentFocus=").append(focused()).append('\n').toString();
    }
}
