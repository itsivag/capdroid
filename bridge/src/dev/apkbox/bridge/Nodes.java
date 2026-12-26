package dev.apkbox.bridge;

import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.LongSparseArray;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What this app shows, as accessibility tells it, which is what Android's uiautomator reads: every window's views, and what a
 * view tells of things that it draws itself (a web page, Compose). uiautomator.py asks for it. Passwords are not in it.
 */
final class Nodes {
    private static final int MOST = 20000, DEEPEST = 200;
    private int count;
    private boolean unread; // a web page whose tree is not there yet

    private static <T> T main(java.util.concurrent.Callable<T> work) throws Exception {
        FutureTask<T> task = new FutureTask<>(work);
        new Handler(Looper.getMainLooper()).post(task);
        return task.get(5, TimeUnit.SECONDS);
    }

    static JSONObject read() throws Exception {
        boolean switched = false;
        try {
            for (int i = 0; ; i++) {
                Nodes walk = new Nodes();
                JSONObject all = main(walk::windows);
                if (!walk.unread || i == 12) return all;
                // Chromium builds a page's tree only while accessibility is on, as it is while Android's uiautomator runs.
                if (!switched) switched = main(() -> accessibility(true));
                Thread.sleep(150);
            }
        } finally {
            if (switched) main(() -> accessibility(false));
        }
    }

    /** Whether a window that is on screen must not be captured. */
    static boolean secure() throws Exception {
        return main(() -> {
            for (Window each : shown()) if ((each.params.flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) return true;
            return false;
        });
    }

    private static final class Window {
        final View root;
        final WindowManager.LayoutParams params;
        Window(View root, WindowManager.LayoutParams params) { this.root = root; this.params = params; }
    }

    private static List<Window> shown() {
        Class<?> type = Hidden.type("android.view.WindowManagerGlobal");
        Object global = Hidden.run(type, "getInstance");
        List<Window> all = new ArrayList<>();
        synchronized (Hidden.get(type, "mLock", global)) {
            List<?> views = (List<?>) Hidden.get(type, "mViews", global), params = (List<?>) Hidden.get(type, "mParams", global);
            for (int i = 0; i < views.size(); i++) {
                View root = (View) views.get(i);
                if (root.getVisibility() == View.VISIBLE && root.getWindowVisibility() == View.VISIBLE) all.add(new Window(root, (WindowManager.LayoutParams) params.get(i)));
            }
        }
        return all;
    }

    /** Says to this app that accessibility is on or off. False if it was so already. */
    private static boolean accessibility(boolean on) {
        AccessibilityManager it = Hidden.app().getSystemService(AccessibilityManager.class);
        if (it.isEnabled() == on) return false;
        synchronized (Hidden.get(AccessibilityManager.class, "mLock", it)) {
            Hidden.run(it, "setStateLocked", on ? 1 : 0); // STATE_FLAG_ACCESSIBILITY_ENABLED
        }
        return true;
    }

    private JSONObject windows() throws JSONException {
        JSONArray windows = new JSONArray();
        JSONObject all = new JSONObject().put("windows", windows);
        for (Window each : shown()) {
            View root = each.root;
            if (root.getDisplay() != null) all.put("rotation", root.getDisplay().getRotation());
            JSONObject node = view(root, 0);
            if (node == null) continue;
            int[] at = new int[2];
            root.getLocationOnScreen(at);
            windows.put(new JSONObject().put("focused", root.hasWindowFocus()).put("type", each.params.type).put("title", String.valueOf(each.params.getTitle()))
                    .put("bounds", bounds(new Rect(at[0], at[1], at[0] + root.getWidth(), at[1] + root.getHeight()))).put("root", node));
        }
        return all;
    }

    private JSONObject view(View view, int depth) throws JSONException {
        if (view.getVisibility() != View.VISIBLE || depth > DEEPEST || count >= MOST) return null;
        AccessibilityNodeProvider provider = view.getAccessibilityNodeProvider();
        AccessibilityNodeInfo info = view.createAccessibilityNodeInfo();
        if (info == null) { // a web page's answers null until it has its tree
            info = AccessibilityNodeInfo.obtain(view);
            view.onInitializeAccessibilityNodeInfo(info);
        }
        JSONObject node = null;
        if (provider != null) {
            AccessibilityNodeInfo host = provider.createAccessibilityNodeInfo(AccessibilityNodeProvider.HOST_VIEW_ID);
            if (host != null) {
                LongSparseArray<View> inside = new LongSparseArray<>();
                index(view, inside);
                node = virtual(view, provider, host, inside, depth);
            }
        }
        if (view instanceof android.webkit.WebView && (node == null || empty(node))) unread = true;
        if (node == null) {
            node = attributes(info);
            JSONArray children = new JSONArray();
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    JSONObject child = view(group.getChildAt(i), depth + 1);
                    if (child != null) children.put(child);
                }
            }
            node.put("children", children);
            if (info.isPassword()) hide(node);
        }
        String id = resource(view);
        if (id != null) node.put("id", id);
        node.put("important", view.isImportantForAccessibility()).put("shown", info.isVisibleToUser() || depth == 0);
        return node;
    }

    /** Whether a web page's node has nothing inside but the frame for it. */
    private static boolean empty(JSONObject node) {
        JSONArray children = node.optJSONArray("children");
        if (children == null || children.length() == 0) return true;
        JSONArray page = children.optJSONObject(0).optJSONArray("children");
        return children.length() == 1 && (page == null || page.length() == 0);
    }

    private JSONObject virtual(View host, AccessibilityNodeProvider provider, AccessibilityNodeInfo info, LongSparseArray<View> inside, int depth) throws JSONException {
        count++;
        JSONObject node = attributes(info);
        if (info.getViewIdResourceName() != null) node.put("id", info.getViewIdResourceName());
        JSONArray children = new JSONArray();
        node.put("children", children).put("important", true).put("shown", info.isVisibleToUser());
        long own = (Integer) Hidden.run(host, "getAccessibilityViewId");
        for (int i = 0; i < info.getChildCount() && depth < DEEPEST && count < MOST; i++) {
            long child = (Long) Hidden.run(info, "getChildId", i);
            long of = child & 0xFFFFFFFFL;
            int number = (int) (child >>> 32);
            if (of != own && inside.get(of) != null) { // a real view within what is drawn, as Compose's AndroidView
                JSONObject real = view(inside.get(of), depth + 1);
                if (real != null) children.put(real);
                continue;
            }
            AccessibilityNodeInfo next = number == AccessibilityNodeProvider.HOST_VIEW_ID ? null : provider.createAccessibilityNodeInfo(number);
            if (next != null) children.put(virtual(host, provider, next, inside, depth + 1));
        }
        if (info.isPassword()) hide(node);
        return node;
    }

    private static void hide(JSONObject node) throws JSONException {
        for (String key : new String[] {"text", "content-desc"}) {
            if (node.has(key)) node.put(key, node.getString(key).replaceAll("(?s).", "\u2022"));
        }
        JSONArray children = node.getJSONArray("children");
        for (int i = 0; i < children.length(); i++) hide(children.getJSONObject(i));
    }

    private static void index(View view, LongSparseArray<View> into) {
        into.put((Integer) Hidden.run(view, "getAccessibilityViewId"), view);
        if (!(view instanceof ViewGroup)) return;
        for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) index(((ViewGroup) view).getChildAt(i), into);
    }

    private static String resource(View view) {
        int id = view.getId();
        if (id == View.NO_ID || (id >>> 24) == 0) return null; // made by the app while it runs
        try {
            return view.getResources().getResourceName(id);
        } catch (android.content.res.Resources.NotFoundException e) {
            return null;
        }
    }

    private static String bounds(Rect r) { return "[" + r.left + "," + r.top + "][" + r.right + "," + r.bottom + "]"; }

    private static JSONObject attributes(AccessibilityNodeInfo info) throws JSONException {
        Rect r = new Rect();
        info.getBoundsInScreen(r);
        JSONObject node = new JSONObject().put("bounds", bounds(r));
        if (info.getText() != null) node.put("text", info.getText().toString());
        if (info.getContentDescription() != null) node.put("content-desc", info.getContentDescription().toString());
        if (info.getClassName() != null) node.put("class", info.getClassName().toString());
        if (info.getPackageName() != null) node.put("package", info.getPackageName().toString());
        return node.put("checkable", info.isCheckable()).put("checked", info.isChecked()).put("clickable", info.isClickable())
                .put("enabled", info.isEnabled()).put("focusable", info.isFocusable()).put("focused", info.isFocused())
                .put("scrollable", info.isScrollable()).put("long-clickable", info.isLongClickable())
                .put("password", info.isPassword()).put("selected", info.isSelected());
    }
}
