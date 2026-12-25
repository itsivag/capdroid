package dev.apkbox.bridge;

import static android.Manifest.permission.*;

import android.R;
import android.app.Activity;
import android.app.Application;
import android.content.ComponentCallbacks;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.ThumbnailUtils;
import android.text.Html;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Draws Android's questions about permissions, one group after the other, over the app that requests them. See Permits. */
final class Asks {
    static final class Question {
        final String group;
        final List<String> wanted;
        Question(String group, List<String> wanted) { this.group = group; this.wanted = wanted; }
    }

    final Deque<Question> questions = new ArrayDeque<>();
    private final String[] names;
    private Activity activity;
    private boolean dark, precise = true;
    private int text, quiet, card, accent, choice, onChoice;
    private List<Long> picked;      // while the user picks photos

    Asks(String[] names) { this.names = names; }

    void show(Activity in) {
        activity = in;
        if (questions.size() == 1 && questions.peek().wanted.equals(Collections.singletonList(Permits.LIMITED)) && Permits.limited()) picked = Photos.chosen();
        activity.setFinishOnTouchOutside(false);
        draw();
        Application app = activity.getApplication();
        app.registerComponentCallbacks(new ComponentCallbacks() {
            @Override public void onConfigurationChanged(Configuration now) {
                if (activity.isDestroyed()) app.unregisterComponentCallbacks(this);
                else activity.getMainExecutor().execute(() -> { if (!activity.isFinishing()) draw(); }); // once the activity has the new sizes, too
            }
            @Override public void onLowMemory() {}
        });
    }

    private void draw() {
        activity.setResult(Activity.RESULT_OK, Permits.result(names)); // also when the user goes back
        Question it = questions.peek();
        if (it == null) {
            activity.finish();
            return;
        }
        dark = (Hidden.app().getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        text = color(R.color.system_on_surface_light, R.color.system_on_surface_dark);
        quiet = color(R.color.system_on_surface_variant_light, R.color.system_on_surface_variant_dark);
        card = color(R.color.system_surface_container_high_light, R.color.system_surface_container_high_dark);
        accent = color(R.color.system_primary_light, R.color.system_primary_dark);
        choice = color(R.color.system_primary_container_light, R.color.system_primary_container_dark);
        onChoice = color(R.color.system_on_primary_container_light, R.color.system_on_primary_container_dark);
        activity.getWindow().setDecorFitsSystemWindows(false);
        activity.getWindow().setLayout(-1, -1);
        FrameLayout back = new FrameLayout(activity);
        back.setBackgroundColor(0x52000000);
        back.setClickable(true);
        View panel = picked != null ? photos(it) : question(it);
        boolean picking = picked != null;
        back.addView(panel);
        back.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            int width = activity.getResources().getDisplayMetrics().widthPixels - bars.left - bars.right;
            boolean wide = width >= dp(600);
            back.setPadding(bars.left, bars.top + dp(16), bars.right, picking ? 0 : bars.bottom + dp(16));
            if (picking) panel.setPadding(0, dp(8), 0, bars.bottom);
            panel.setLayoutParams(new FrameLayout.LayoutParams(Math.min(width - (picking ? 0 : dp(32)), dp(picking ? 640 : 400)), picking ? -1 : -2,
                    Gravity.CENTER_HORIZONTAL | (wide && !picking ? Gravity.CENTER_VERTICAL : Gravity.BOTTOM)));
            return insets;
        });
        activity.setContentView(back);
    }

    private void answer(Question it, String how) {
        if (it.group.equals(Permits.VISUAL)) Permits.photos(it.wanted, how);
        else Permits.set(it.wanted, how);
        next();
    }

    private void next() {
        questions.poll();
        picked = null;
        precise = true;
        draw();
    }

    // A question

    private View question(Question it) {
        LinearLayout panel = column();
        panel.setPadding(dp(24), dp(24), dp(24), dp(24));
        LinearLayout words = column();
        ImageView icon = new ImageView(activity);
        icon.setImageDrawable(icon(it.group));
        icon.setImageTintList(ColorStateList.valueOf(accent));
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(dp(28), dp(28));
        at.gravity = Gravity.CENTER_HORIZONTAL;
        words.addView(icon, at);
        TextView title = label("", 20, text);
        title.setText(Html.fromHtml(says(it), 0));
        title.setGravity(Gravity.CENTER);
        title.setLineSpacing(0, 1.1f);
        words.addView(title, row(16, 0));
        activity.setTitle(title.getText().toString());

        boolean near = it.group.equals(Permits.LOCATION), always = near && !it.wanted.contains(ACCESS_FINE_LOCATION) && !it.wanted.contains(ACCESS_COARSE_LOCATION);
        boolean more = near && !always && Permits.isGranted(ACCESS_COARSE_LOCATION);
        boolean choose = near && !always && !more && it.wanted.contains(ACCESS_FINE_LOCATION) && (it.wanted.contains(ACCESS_COARSE_LOCATION) || Permits.declares(ACCESS_COARSE_LOCATION));
        if (always) words.addView(centered("This app wants to access your location all the time, even when you\u2019re not using the app."), row(12, 0));
        if (it.group.equals(Permits.VISUAL) && Permits.limited()) words.addView(centered("You have allowed access to selected photos and videos."), row(12, 0));
        List<TextView> buttons = new ArrayList<>();
        if (always) {
            buttons.add(button("Allow all the time", () -> answer(it, "granted")));
            buttons.add(button("Keep \u201cWhile the app is in use\u201d", () -> answer(it, "denied")));
        } else if (near) {
            if (choose) words.addView(kinds(), row(20, 0));
            buttons.add(button(more ? "Change to precise location" : "While using the app", () -> locate(it, choose, "granted")));
            buttons.add(button("Only this time", () -> locate(it, choose, "once")));
            buttons.add(button(more ? "Keep approximate location" : "Don\u2019t allow", () -> answer(it, "denied")));
        } else if (it.group.equals("camera") || it.group.equals("microphone")) {
            buttons.add(button("While using the app", () -> answer(it, "granted")));
            buttons.add(button("Only this time", () -> answer(it, "once")));
            buttons.add(button("Don\u2019t allow", () -> answer(it, "denied")));
        } else if (it.group.equals(Permits.VISUAL) && Photos.on()) {
            boolean again = Permits.limited();
            buttons.add(button("Allow limited access", () -> { picked = Photos.chosen(); draw(); }));
            buttons.add(button("Allow all", () -> answer(it, "granted")));
            buttons.add(button(again ? "Don\u2019t allow more" : "Don\u2019t allow", () -> { if (again) next(); else answer(it, "denied"); }));
        } else {
            buttons.add(button("Allow", () -> answer(it, "granted")));
            buttons.add(button("Don\u2019t allow", () -> answer(it, "denied")));
        }
        ScrollView scroll = new ScrollView(activity);   // a phone on its side is low
        scroll.addView(words);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        for (int i = 0; i < buttons.size(); i++) {
            int top = i == 0 ? 20 : 4, bottom = i == buttons.size() - 1 ? 20 : 4;
            buttons.get(i).setBackground(new RippleDrawable(ColorStateList.valueOf(0x22888888), shape(choice, top, bottom), null));
            LinearLayout.LayoutParams line = row(i == 0 ? 24 : 2, 0);
            line.height = dp(52);
            panel.addView(buttons.get(i), line);
        }
        FrameLayout out = new FrameLayout(activity) {
            /** The words take what the buttons leave, but not more than they need. */
            @Override protected void onMeasure(int width, int height) {
                ((LinearLayout.LayoutParams) scroll.getLayoutParams()).weight = 0;
                scroll.getLayoutParams().height = -2;
                super.onMeasure(width, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                int most = View.MeasureSpec.getSize(height);
                if (View.MeasureSpec.getMode(height) == View.MeasureSpec.UNSPECIFIED || getMeasuredHeight() <= most) return;
                ((LinearLayout.LayoutParams) scroll.getLayoutParams()).weight = 1;
                scroll.getLayoutParams().height = 0;
                super.onMeasure(width, View.MeasureSpec.makeMeasureSpec(most, View.MeasureSpec.EXACTLY));
            }
        };
        out.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        out.setBackground(shape(card, 28, 28));
        return out;
    }

    private void locate(Question it, boolean chose, String how) {
        if (!chose || precise) {
            answer(it, how);
            return;
        }
        List<String> rest = new ArrayList<>(it.wanted);
        rest.remove(ACCESS_FINE_LOCATION);
        if (!rest.contains(ACCESS_COARSE_LOCATION)) rest.add(ACCESS_COARSE_LOCATION);
        Permits.set(rest, how);
        Permits.set(Collections.singletonList(ACCESS_FINE_LOCATION), "denied");
        next();
    }

    private String says(Question it) {
        String app = "<b>" + TextUtils.htmlEncode(Hidden.info().loadLabel(activity.getPackageManager()).toString()) + "</b>";
        boolean old = Permits.target() < 29;
        switch (it.group) {
            case Permits.LOCATION:
                if (!it.wanted.contains(ACCESS_FINE_LOCATION) && !it.wanted.contains(ACCESS_COARSE_LOCATION)) return "Allow " + app + " to access this device\u2019s location all the time?";
                if (Permits.isGranted(ACCESS_COARSE_LOCATION)) return "Change " + app + "\u2019s location access from approximate to precise?";
                return "Allow " + app + " to access this device\u2019s location?";
            case "contacts": return "Allow " + app + " to access your contacts?";
            case "calendar": return "Allow " + app + " to access your calendar?";
            case "sms": return "Allow " + app + " to send and view SMS messages?";
            case Permits.STORAGE: return "Allow " + app + " to access photos, " + (old ? "media, and files on your device?" : "videos, music, and audio on this device?");
            case "call_log": return "Allow " + app + " to access your phone call logs?";
            case "phone_calls": return "Allow " + app + " to make and manage phone calls?";
            case "microphone": return "Allow " + app + " to record audio?";
            case "activity_recognition": return "Allow " + app + " to access your physical activity?";
            case "camera": return "Allow " + app + " to take pictures and record video?";
            case "sensors": return "Allow " + app + " to access sensor data about your vital signs?";
            case "nearby_devices": return "Allow " + app + " to find, connect to, and determine the relative position of nearby devices?";
            case "notifications": return "Allow " + app + " to send you notifications?";
            case Permits.VISUAL: return "Allow " + app + " to access " + (Permits.limited() ? "more " : "") + "photos and videos on this device?";
            case "aural": return "Allow " + app + " to access music and audio on this device?";
            default: return "Allow " + app + " to " + TextUtils.htmlEncode(own(it.wanted.get(0))) + "?";
        }
    }

    /** What the app that defines a permission calls it, to go into a sentence. */
    private String own(String permission) {
        PermissionInfo info = Apps.definition(permission);
        CharSequence words = null;
        if (info != null) {
            PackageManager packages = activity.getPackageManager();
            words = info.nonLocalizedLabel != null ? info.nonLocalizedLabel : info.labelRes == 0 ? null : packages.getText(info.packageName, info.labelRes, null);
        }
        if (TextUtils.isEmpty(words)) return "use " + permission;
        String all = words.toString().trim();
        return Character.toLowerCase(all.charAt(0)) + all.substring(1).replaceAll("[.?]$", "");
    }

    private Drawable icon(String group) {
        int id = Resources.getSystem().getIdentifier("perm_group_" + (group.equals(Permits.VISUAL) || group.equals("aural") ? "read_media_" + group : group), "drawable", "android");
        // Notifications have no such picture, and neither have the permissions of other apps.
        return activity.getDrawable(id != 0 ? id : group.equals("notifications") ? R.drawable.ic_popup_reminder : R.drawable.ic_lock_lock);
    }

    // Precise or approximate location

    private View kinds() {
        LinearLayout both = new LinearLayout(activity);
        both.setBaselineAligned(false);
        View[] views = {kind("Precise", true), kind("Approximate", false)};
        for (int i = 0; i < 2; i++) {
            boolean exact = i == 0;
            views[i].setOnClickListener(view -> {
                precise = exact;
                for (int j = 0; j < 2; j++) views[j].setSelected(precise == (j == 0));
            });
            views[i].setSelected(precise == exact);
            both.addView(views[i], new LinearLayout.LayoutParams(0, -2, 1));
        }
        return both;
    }

    private View kind(String name, boolean exact) {
        TextView words = label(name, 14, text);
        words.setGravity(Gravity.CENTER);
        ImageView map = new ImageView(activity);
        map.setImageDrawable(new Map(exact));
        LinearLayout it = new LinearLayout(activity) {
            @Override public void setSelected(boolean now) {
                super.setSelected(now);
                map.setSelected(now);
                words.setTextColor(now ? accent : text);
                words.setTypeface(Typeface.create(now ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
            }
        };
        it.setOrientation(LinearLayout.VERTICAL);
        it.setGravity(Gravity.CENTER_HORIZONTAL);
        it.addView(map, new LinearLayout.LayoutParams(dp(108), dp(108)));
        it.addView(words, row(8, 0));
        it.setContentDescription(name);
        it.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.RadioButton");
                info.setCheckable(true);
                info.setChecked(host.isSelected());
            }
        });
        return it;
    }

    /** A few streets with a pin on one of them, or with the area around it. */
    private final class Map extends Drawable {
        private final boolean exact;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Map(boolean exact) { this.exact = exact; }

        @Override public void draw(Canvas c) {
            Rect in = getBounds();
            float r = in.width() / 2f - dp(2), x = in.exactCenterX(), y = in.exactCenterY();
            boolean on = false;
            for (int each : getState()) on |= each == R.attr.state_selected;
            Path round = new Path();
            round.addCircle(x, y, r, Path.Direction.CW);
            c.save();
            c.clipPath(round);
            c.drawColor(dark ? 0xFF2B3036 : 0xFFE4E8EC);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(dark ? 0xFF454C55 : 0xFFFFFFFF);
            c.translate(x, y);
            c.rotate(-24);
            for (int i = -2; i <= 2; i++) {
                paint.setStrokeWidth(dp(i == 0 ? 7 : 3));
                float at = i * r * .55f + r * .12f;
                c.drawLine(-2 * r, at, 2 * r, at, paint);
                c.drawLine(at, -2 * r, at, 2 * r, paint);
            }
            c.restore();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(accent);
            paint.setAlpha(exact ? 255 : 70);
            c.drawCircle(x, y, exact ? dp(7) : r * .62f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setAlpha(255);
            paint.setStrokeWidth(dp(2));
            paint.setColor(exact ? Color.WHITE : accent);
            c.drawCircle(x, y, exact ? dp(7) : r * .62f, paint);
            if (!on) return;
            paint.setColor(accent);
            paint.setStrokeWidth(dp(3));
            c.drawCircle(x, y, r, paint);
        }
        @Override public boolean isStateful() { return true; }
        @Override protected boolean onStateChange(int[] state) { invalidateSelf(); return true; }
        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // Some of the photos

    private static final ExecutorService reading = Executors.newFixedThreadPool(3, work -> {
        Thread thread = new Thread(work, "apkbox-thumbnails");
        thread.setDaemon(true);
        return thread;
    });
    private final LruCache<Long, Bitmap> small = new LruCache<>(150);

    private View photos(Question it) {
        LinearLayout panel = column();
        panel.setBackground(shape(card, 28, 0));
        panel.setClickable(true);
        LinearLayout bar = new LinearLayout(activity);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(8), dp(12), dp(8));
        TextView cancel = plain("Cancel", () -> {
            picked = null;
            if (it.wanted.equals(Collections.singletonList(Permits.LIMITED))) next();
            else draw();
        });
        TextView allow = plain("", () -> {
            Photos.select(picked);
            answer(it, "selected");
        });
        TextView title = label("Select photos and videos", 16, text);
        title.setGravity(Gravity.CENTER);
        bar.addView(cancel);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(allow);
        panel.addView(bar);
        activity.setTitle("Select photos and videos");
        Runnable count = () -> {
            boolean some = !picked.isEmpty();
            allow.setText(some ? "Allow (" + picked.size() + ")" : "Allow");
            allow.setContentDescription("Allow selected");
            allow.setEnabled(some);
            allow.setAlpha(some ? 1 : .4f);
        };
        count.run();

        List<Object[]> all = new ArrayList<>(); // number, path, whether it is a video, length
        try (Cursor rows = Photos.all()) {
            while (rows.moveToNext()) all.add(new Object[] {rows.getLong(0), rows.getString(1), rows.getInt(2) == 3, rows.getLong(3)});
        }
        List<Long> there = new ArrayList<>();
        for (Object[] each : all) there.add((Long) each[0]);
        picked.retainAll(there);    // some may have been deleted since
        count.run();
        if (all.isEmpty()) {
            TextView none = centered("No photos or videos");
            none.setGravity(Gravity.CENTER);
            panel.addView(none, new LinearLayout.LayoutParams(-1, 0, 1));
            return panel;
        }
        GridView grid = new GridView(activity);
        grid.setNumColumns(Math.min(activity.getResources().getDisplayMetrics().widthPixels, dp(640)) >= dp(560) ? 5 : 3);
        grid.setHorizontalSpacing(dp(3));
        grid.setVerticalSpacing(dp(3));
        grid.setSelector(R.color.transparent);
        BaseAdapter cells = new BaseAdapter() {
            @Override public int getCount() { return all.size(); }
            @Override public Object getItem(int at) { return all.get(at); }
            @Override public long getItemId(int at) { return (Long) all.get(at)[0]; }
            @Override public View getView(int at, View old, ViewGroup in) {
                Cell cell = old != null ? (Cell) old : new Cell(count);
                Object[] row = all.get(at);
                cell.show((Long) row[0], (String) row[1], (Boolean) row[2], (Long) row[3], at);
                return cell;
            }
        };
        grid.setAdapter(cells);
        panel.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
        return panel;
    }

    private final class Cell extends FrameLayout {
        private final ImageView picture = new ImageView(activity);
        private final TextView length = label("", 12, Color.WHITE), tick = label("\u2713", 14, dark ? Color.BLACK : Color.WHITE);
        private long id;

        Cell(Runnable count) {
            super(activity);
            setOnClickListener(view -> {
                if (!picked.remove((Long) id)) picked.add(id);
                count.run();
                mark();
            });
            picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
            picture.setBackgroundColor(color(R.color.system_surface_container_highest_light, R.color.system_surface_container_highest_dark));
            addView(picture, new LayoutParams(-1, -1));
            LayoutParams end = new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END), corner = new LayoutParams(dp(24), dp(24), Gravity.TOP | Gravity.START);
            end.setMargins(0, 0, dp(6), dp(4));
            corner.setMargins(dp(8), dp(8), 0, 0);
            length.setShadowLayer(dp(2), 0, 0, Color.BLACK);
            addView(length, end);
            tick.setGravity(Gravity.CENTER);
            addView(tick, corner);
        }

        @Override protected void onMeasure(int width, int height) { super.onMeasure(width, View.MeasureSpec.makeMeasureSpec(View.MeasureSpec.getSize(width), View.MeasureSpec.EXACTLY)); }

        void show(long which, String path, boolean video, long ms, int at) {
            id = which;
            length.setText(video ? String.format("\u25B6 %d:%02d", ms / 60000, ms / 1000 % 60) : "");
            setContentDescription((video ? "Video " : "Photo ") + (at + 1));
            mark();
            Bitmap known = small.get(which);
            picture.setImageBitmap(known);
            if (known == null) reading.execute(() -> {
                if (id != which) return;    // scrolled away
                try {
                    File file = Photos.file(path);
                    Size size = new Size(dp(200), dp(200));
                    Bitmap made = video ? ThumbnailUtils.createVideoThumbnail(file, size, null) : ThumbnailUtils.createImageThumbnail(file, size, null);
                    small.put(which, made);
                    activity.runOnUiThread(() -> { if (id == which) picture.setImageBitmap(made); });
                } catch (IOException | RuntimeException e) {
                    // no picture, only a gray square
                }
            });
        }

        void mark() {
            boolean on = picked != null && picked.contains(id);
            setActivated(on);
            setSelected(on);
            picture.setPadding(on ? dp(10) : 0, on ? dp(10) : 0, on ? dp(10) : 0, on ? dp(10) : 0);
            GradientDrawable circle = shape(on ? accent : 0x33000000, 12, 12);
            circle.setStroke(dp(2), on ? accent : Color.WHITE);
            tick.setBackground(circle);
            tick.setText(on ? "\u2713" : "");
        }
    }

    // Pieces, as in Sheet

    private int dp(float n) { return Math.round(n * activity.getResources().getDisplayMetrics().density); }
    private int color(int light, int night) { return Resources.getSystem().getColor(dark ? night : light, null); }

    private LinearLayout column() {
        LinearLayout it = new LinearLayout(activity);
        it.setOrientation(LinearLayout.VERTICAL);
        return it;
    }

    private LinearLayout.LayoutParams row(int top, int bottom) {
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-1, -2);
        at.setMargins(0, dp(top), 0, dp(bottom));
        return at;
    }

    private GradientDrawable shape(int color, float top, float bottom) {
        GradientDrawable it = new GradientDrawable();
        it.setColor(color);
        it.setCornerRadii(new float[] {dp(top), dp(top), dp(top), dp(top), dp(bottom), dp(bottom), dp(bottom), dp(bottom)});
        return it;
    }

    private TextView label(CharSequence words, int size, int color) {
        TextView it = new TextView(activity);
        it.setText(words);
        it.setTextSize(size);
        it.setTextColor(color);
        it.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        return it;
    }

    private TextView centered(String words) {
        TextView it = label(words, 14, quiet);
        it.setGravity(Gravity.CENTER);
        return it;
    }

    private TextView button(String words, Runnable what) {
        TextView it = label(words, 15, onChoice);
        it.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        it.setGravity(Gravity.CENTER);
        it.setOnClickListener(view -> what.run());
        it.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
        return it;
    }

    private TextView plain(String words, Runnable what) {
        TextView it = button(words, what);
        it.setTextColor(accent);
        it.setPadding(dp(12), dp(10), dp(12), dp(10));
        it.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22888888), null, shape(Color.WHITE, 20, 20)));
        return it;
    }
}
