package dev.apkbox.bridge;

import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.view.inspector.InspectionCompanion;
import android.view.inspector.PropertyMapper;
import android.view.inspector.PropertyReader;
import android.view.inspector.StaticInspectionCompanionProvider;
import android.view.inspector.WindowInspector;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What `capdroid inspect` shows of each view besides what apksim's dump-views says: see bridge/inspector.py. Nothing here runs
 * until that asks. A length in pixels is {"px": n}, or {"px": [left, top, right, bottom]}, so that the page can show it in dp.
 */
final class Inspect {
    private static int virtuals; // how many more virtual views this answer may hold

    /** Adds "windows": one for each window, with the views in the order of their parents' children, as dump-views has them. */
    static void answer(JSONObject answer) throws JSONException {
        FutureTask<JSONArray> task = new FutureTask<>(Inspect::windows);
        new Handler(Looper.getMainLooper()).post(task);
        try {
            answer.put("windows", task.get(4, TimeUnit.SECONDS));
        } catch (Exception e) { // the app's main thread is busy, or one of its views failed
            task.cancel(false);
            answer.put("error", "the app did not say: " + e);
        }
    }

    private static JSONArray windows() throws JSONException {
        virtuals = 3000;
        JSONArray all = new JSONArray();
        for (View root : WindowInspector.getGlobalWindowViews()) {
            int[] at = new int[2];
            root.getLocationOnScreen(at);
            all.put(new JSONObject().put("name", String.valueOf(root.getParent())).put("root", view(root, at)));
        }
        return all;
    }

    private static JSONObject view(View view, int[] window) throws JSONException {
        JSONObject node = new JSONObject().put("class", view.getClass().getName());
        try {
            Rect seen = new Rect();
            if (view.getGlobalVisibleRect(seen)) {
                seen.offset(window[0], window[1]);
                node.put("seen", array(seen.left, seen.top, seen.right, seen.bottom));
            } else {
                node.put("seen", array(0, 0, 0, 0));
            }
            node.put("layout", layout(view)).put("look", look(view));
            if (view instanceof TextView) node.put("text", text((TextView) view));
            node.put("all", everything(view));
            AccessibilityNodeProvider provider = view.getAccessibilityNodeProvider();
            if (provider != null) { // what Compose, and views that draw their own parts, tell screen readers
                JSONArray parts = parts(provider, View.NO_ID, 0);
                if (parts.length() > 0) node.put("virtual", parts);
            }
        } catch (RuntimeException | LinkageError e) { // an app's own view may do anything
            node.put("problem", e.toString());
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            JSONArray children = new JSONArray();
            for (int i = 0; i < group.getChildCount(); i++) children.put(view(group.getChildAt(i), window));
            node.put("children", children);
        }
        return node;
    }

    private static JSONObject layout(View view) throws JSONException {
        JSONObject out = new JSONObject();
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params != null) {
            out.put("layout width", size(params.width)).put("layout height", size(params.height));
            if (params instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) params;
                out.put("margin", sides(m.leftMargin, m.topMargin, m.rightMargin, m.bottomMargin));
            }
            if (params instanceof LinearLayout.LayoutParams) out.put("weight", number(((LinearLayout.LayoutParams) params).weight));
            out.put("layout params", params.getClass().getName().replace('$', '.'));
        }
        out.put("padding", sides(view.getPaddingLeft(), view.getPaddingTop(), view.getPaddingRight(), view.getPaddingBottom()));
        return out;
    }

    private static JSONObject look(View view) throws JSONException {
        JSONObject out = new JSONObject();
        out.put("alpha", number(view.getAlpha())).put("elevation", px(view.getElevation()));
        out.put("translation x", px(view.getTranslationX())).put("translation y", px(view.getTranslationY())).put("translation z", px(view.getTranslationZ()));
        if (view.getRotation() != 0) out.put("rotation", number(view.getRotation()));
        if (view.getScaleX() != 1 || view.getScaleY() != 1) out.put("scale", number(view.getScaleX()) + " × " + number(view.getScaleY()));
        Drawable background = view.getBackground();
        out.put("background", background == null ? "none" : drawable(background));
        if (view.getForeground() != null) out.put("foreground", drawable(view.getForeground()));
        if (view.getTag() instanceof CharSequence || view.getTag() instanceof Number) out.put("tag", cut(view.getTag().toString()));
        out.put("long clickable", view.isLongClickable()).put("selected", view.isSelected()).put("activated", view.isActivated());
        if (view instanceof ImageView) {
            ImageView image = (ImageView) view;
            out.put("scale type", String.valueOf(image.getScaleType()));
            Drawable it = image.getDrawable();
            if (it != null) out.put("image", drawable(it)).put("image size", it.getIntrinsicWidth() + " × " + it.getIntrinsicHeight() + " px");
        }
        return out;
    }

    private static String drawable(Drawable it) {
        if (it instanceof ColorDrawable) return color(((ColorDrawable) it).getColor());
        if (it instanceof GradientDrawable && ((GradientDrawable) it).getColor() != null) return color(((GradientDrawable) it).getColor().getDefaultColor());
        if (it instanceof RippleDrawable && ((RippleDrawable) it).getNumberOfLayers() > 0) return drawable(((RippleDrawable) it).getDrawable(0)) + " with ripple";
        return it.getClass().getName().replace('$', '.');
    }

    private static JSONObject text(TextView view) throws JSONException {
        JSONObject out = new JSONObject();
        float scaled = view.getResources().getDisplayMetrics().scaledDensity;
        out.put("text size", px(view.getTextSize())).put("text size in sp", number(view.getTextSize() / scaled));
        out.put("text colour", color(view.getCurrentTextColor()));
        if (view.getHint() != null) out.put("hint", cut(view.getHint().toString())).put("hint colour", color(view.getCurrentHintTextColor()));
        Typeface face = view.getTypeface();
        if (face != null) out.put("weight of the font", face.getWeight()).put("italic", face.isItalic());
        out.put("lines", view.getLineCount());
        if (view.getMaxLines() >= 0 && view.getMaxLines() != Integer.MAX_VALUE) out.put("max lines", view.getMaxLines());
        if (view.getEllipsize() != null) out.put("ellipsize", String.valueOf(view.getEllipsize()));
        return out;
    }

    // Android's own list of a view's attributes, which Android Studio shows too

    private static final class Property {
        String name;
        String kind;
        Object names; // of the values of an enum or of flags
    }

    private static final class Companion {
        InspectionCompanion<View> reads;
        final List<Property> properties = new ArrayList<>();
    }

    private static final Map<Class<?>, Companion> companions = new ConcurrentHashMap<>();

    @SuppressWarnings("unchecked")
    private static Companion companion(Class<?> type) {
        return companions.computeIfAbsent(type, key -> {
            Companion out = new Companion();
            InspectionCompanion<View> found = (InspectionCompanion<View>) new StaticInspectionCompanionProvider().provide(type);
            if (found == null) return out;
            found.mapProperties((PropertyMapper) Proxy.newProxyInstance(PropertyMapper.class.getClassLoader(), new Class<?>[] {PropertyMapper.class}, (proxy, method, args) -> {
                Property property = new Property();
                property.name = (String) args[0];
                property.kind = method.getName().substring(3);
                if (args.length > 2) property.names = args[2];
                out.properties.add(property);
                return out.properties.size() - 1;
            }));
            out.reads = found;
            return out;
        });
    }

    @SuppressWarnings("unchecked")
    private static JSONObject everything(View view) throws JSONException {
        JSONObject out = new JSONObject();
        for (Class<?> type = view.getClass(); View.class.isAssignableFrom(type); type = type.getSuperclass()) {
            try {
                Companion companion = companion(type);
                if (companion.reads == null) continue;
                Object[] values = new Object[companion.properties.size()];
                companion.reads.readProperties(view, (PropertyReader) Proxy.newProxyInstance(PropertyReader.class.getClassLoader(), new Class<?>[] {PropertyReader.class},
                        (proxy, method, args) -> {
                            values[(Integer) args[0]] = args[1];
                            return null;
                        }));
                for (int i = 0; i < values.length; i++) {
                    Property property = companion.properties.get(i);
                    if (!out.has(property.name)) out.put(property.name, value(property, values[i]));
                }
            } catch (RuntimeException | LinkageError e) {
                out.put(type.getName(), "cannot be read: " + e);
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Object value(Property property, Object value) {
        if (value == null) return "null";
        if (value instanceof Color) return color(((Color) value).toArgb());
        if (property.kind.equals("Color")) return color((int) ((Number) value).longValue());
        if (property.kind.equals("IntEnum")) return String.valueOf(((IntFunction<String>) property.names).apply((Integer) value));
        if (property.kind.equals("IntFlag")) return String.valueOf(((IntFunction<Object>) property.names).apply((Integer) value));
        if (value instanceof Float || value instanceof Double) return number(((Number) value).floatValue());
        if (value instanceof Number || value instanceof Boolean) return value;
        if (value instanceof Drawable) return drawable((Drawable) value);
        return cut(value.toString());
    }

    // Virtual views: parts that one view draws and describes itself

    private static JSONArray parts(AccessibilityNodeProvider provider, int of, int depth) throws JSONException {
        JSONArray out = new JSONArray();
        AccessibilityNodeInfo info = provider.createAccessibilityNodeInfo(of);
        if (info == null || depth > 60) return out;
        for (int i = 0; i < info.getChildCount() && virtuals > 0; i++) {
            int id = (int) ((long) (Long) Hidden.run(info, "getChildId", i) >>> 32);
            if (id == of) continue;
            AccessibilityNodeInfo child = provider.createAccessibilityNodeInfo(id);
            if (child == null) continue; // a real view among them, which is in the tree anyway
            virtuals--;
            out.put(part(provider, id, child).put("virtualId", id).put("children", parts(provider, id, depth + 1)));
        }
        return out;
    }

    private static JSONObject part(AccessibilityNodeProvider provider, int id, AccessibilityNodeInfo info) throws JSONException {
        Rect at = new Rect();
        info.getBoundsInScreen(at);
        JSONObject out = new JSONObject().put("class", String.valueOf(info.getClassName())).put("bounds", array(at.left, at.top, at.right, at.bottom));
        if (info.getViewIdResourceName() != null) out.put("resourceId", info.getViewIdResourceName());
        if (info.getText() != null) out.put("text", cut(info.getText().toString()));
        if (info.getContentDescription() != null) out.put("desc", cut(info.getContentDescription().toString()));
        out.put("enabled", info.isEnabled()).put("clickable", info.isClickable()).put("shown", info.isVisibleToUser());
        JSONObject more = new JSONObject();
        more.put("focusable", info.isFocusable()).put("focused", info.isFocused()).put("selected", info.isSelected()).put("scrollable", info.isScrollable());
        more.put("long clickable", info.isLongClickable()).put("heading", info.isHeading());
        if (info.isCheckable()) more.put("checked", info.isChecked());
        if (info.getHintText() != null) more.put("hint", cut(info.getHintText().toString()));
        if (info.getStateDescription() != null) more.put("state", cut(info.getStateDescription().toString()));
        if (info.getPaneTitle() != null) more.put("pane title", cut(info.getPaneTitle().toString()));
        String tag = "androidx.compose.ui.semantics.testTag";
        if (info.getAvailableExtraData().contains(tag)) {
            provider.addExtraDataToAccessibilityNodeInfo(id, info, tag, new Bundle());
            if (info.getExtras().getCharSequence(tag) != null) more.put("test tag", cut(info.getExtras().getCharSequence(tag).toString()));
        }
        return out.put("semantics", more);
    }

    private static String color(int argb) { return String.format("#%08X", argb); }

    private static JSONObject px(float length) throws JSONException { return new JSONObject().put("px", number(length)); }

    private static JSONObject sides(int left, int top, int right, int bottom) throws JSONException { return new JSONObject().put("px", array(left, top, right, bottom)); }

    private static Object size(int length) throws JSONException {
        return length == ViewGroup.LayoutParams.MATCH_PARENT ? "match_parent" : length == ViewGroup.LayoutParams.WRAP_CONTENT ? "wrap_content" : px(length);
    }

    /** JSON has no infinity, and a float's own digits are noise. */
    private static Object number(float it) { return Float.isNaN(it) || Float.isInfinite(it) ? String.valueOf(it) : Math.round(it * 100d) / 100d; }

    private static JSONArray array(int... numbers) {
        JSONArray out = new JSONArray();
        for (int each : numbers) out.put(each);
        return out;
    }

    private static String cut(String it) { return it.length() > 500 ? it.substring(0, 500) + "…" : it; }
}
