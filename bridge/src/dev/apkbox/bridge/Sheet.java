package dev.apkbox.bridge;

import android.R;
import android.app.Activity;
import android.app.Application;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentCallbacks;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Draws the share sheet and "Open with": a panel at the bottom of the screen, in Android's own colors, light or dark. */
final class Sheet {
    private final Activity activity;
    private final Chooser chooser;
    final boolean dark;     // as the phone is, whatever the app does
    final int text, quiet, card, accent, onAccent;
    private FrameLayout back;
    private LinearLayout panel;

    Sheet(Activity activity, Chooser chooser) {
        this.activity = activity;
        this.chooser = chooser;
        dark = night();
        text = color(R.color.system_on_surface_light, R.color.system_on_surface_dark);
        quiet = color(R.color.system_on_surface_variant_light, R.color.system_on_surface_variant_dark);
        card = color(R.color.system_surface_container_highest_light, R.color.system_surface_container_highest_dark);
        accent = color(R.color.system_primary_light, R.color.system_primary_dark);
        onAccent = color(R.color.system_on_primary_light, R.color.system_on_primary_dark);
    }

    private static boolean night() { return (Hidden.app().getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES; }

    void show() {
        draw();
        panel.setTranslationY(dp(400));
        panel.animate().translationY(0).setDuration(220);
        Application app = activity.getApplication();
        app.registerComponentCallbacks(new ComponentCallbacks() {
            @Override public void onConfigurationChanged(Configuration now) {
                if (activity.isDestroyed()) app.unregisterComponentCallbacks(this);
                else activity.getMainExecutor().execute(() -> new Sheet(activity, chooser).draw()); // once the activity has the new sizes, too
            }
            @Override public void onLowMemory() {}
        });
    }

    private void draw() {
        activity.getWindow().setDecorFitsSystemWindows(false);
        activity.getWindow().setLayout(-1, -1);
        back = new FrameLayout(activity);
        back.setBackgroundColor(0x52000000);
        back.setOnClickListener(view -> close());
        back.setContentDescription("Close");
        panel = column();
        panel.setBackground(shape(color(R.color.system_surface_container_low_light, R.color.system_surface_container_low_dark), 28, 28, 0, 0));
        panel.setClickable(true);   // a tap on it does not close it
        View handle = new View(activity);
        handle.setBackground(shape(quiet, 2, 2, 2, 2));
        handle.setAlpha(.4f);
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(dp(32), dp(4));
        at.gravity = Gravity.CENTER_HORIZONTAL;
        at.setMargins(0, dp(16), 0, dp(12));
        panel.addView(handle, at);
        if (chooser.share) share();
        else openWith();
        FrameLayout.LayoutParams place = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        back.addView(panel, place);
        back.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
            back.setPadding(0, bars.top, 0, 0);
            panel.setPadding(0, 0, 0, bars.bottom + dp(12));
            place.width = Math.min(back.getResources().getDisplayMetrics().widthPixels, dp(640)); // not across a whole tablet
            panel.setLayoutParams(place);
            return insets;
        });
        drag();
        activity.setContentView(back);
        activity.setTitle(chooser.share ? "Share" : "Open with");
    }

    private void close() { panel.animate().translationY(panel.getHeight()).setDuration(150).withEndAction(activity::finish); }

    /** The panel follows a finger that pulls it down, and closes if it goes far enough. */
    private void drag() {
        panel.setOnTouchListener(new View.OnTouchListener() {
            private float from;
            @Override public boolean onTouch(View view, MotionEvent event) {
                float by = Math.max(0, event.getRawY() - from);
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN: from = event.getRawY(); return true;
                    case MotionEvent.ACTION_MOVE: panel.setTranslationY(by); return true;
                    default:
                        if (by > dp(96)) close();
                        else panel.animate().translationY(0);
                        return true;
                }
            }
        });
    }

    // The share sheet

    private void share() {
        Intent it = chooser.intent;
        List<Uri> files = files(it);
        boolean images = chooser.type != null && chooser.type.startsWith("image/");
        CharSequence words = it.getCharSequenceExtra(Intent.EXTRA_TEXT);
        String title = !TextUtils.isEmpty(chooser.title) ? chooser.title.toString()
                : files.isEmpty() ? words == null ? "Choose an app" : android.webkit.URLUtil.isNetworkUrl(words.toString()) ? "Sharing link" : "Sharing text"
                : "Sharing " + (files.size() == 1 ? images ? "image" : "file" : files.size() + (images ? " images" : " files"));
        panel.addView(label(title, 20, text), row(24, 0, 24, 12));

        if (images) pictures(files);
        LinearLayout actions = new LinearLayout(activity);
        if (words != null) {
            TextView preview = label(words, 14, text);
            preview.setMaxLines(4);
            preview.setEllipsize(TextUtils.TruncateAt.END);
            preview.setPadding(dp(16), dp(14), dp(16), dp(14));
            preview.setBackground(shape(card, 16, 16, 16, 16));
            panel.addView(preview, row(24, 0, 24, 12));
            actions.addView(button("Copy", false, () -> {
                activity.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(null, words));
                chooser.tell(android.service.chooser.ChooserResult.CHOOSER_RESULT_COPY, null);
                close();
            }));
        }
        if (images && !files.isEmpty()) actions.addView(button("Save to Downloads", false, () -> save(files)));
        if (actions.getChildCount() > 0) panel.addView(actions, row(24, 0, 24, 12));

        if (chooser.choices.isEmpty()) {
            panel.addView(label("No apps can perform this action", 14, quiet), row(24, 12, 24, 24));
            return;
        }
        GridLayout grid = new GridLayout(activity);
        grid.setColumnCount(4);
        for (Chooser.Choice each : chooser.choices) {
            LinearLayout cell = column();
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setPadding(dp(4), dp(8), dp(4), dp(8));
            cell.addView(icon(each), new LinearLayout.LayoutParams(dp(52), dp(52)));
            TextView name = label(name(each), 12, text);
            name.setGravity(Gravity.CENTER);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            cell.addView(name, row(0, 6, 0, 0));
            tap(cell, name(each), () -> chooser.choose(activity, each, false));
            GridLayout.LayoutParams at = new GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f));
            at.width = 0;
            grid.addView(cell, at);
        }
        for (int i = chooser.choices.size(); i < 4; i++) {  // keeps the columns' width when there are few
            GridLayout.LayoutParams at = new GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f));
            at.width = 0;
            grid.addView(new View(activity), at);
        }
        scroll(grid, row(12, 4, 12, 8));
    }

    @SuppressWarnings("deprecation")
    private static List<Uri> files(Intent intent) {
        List<Uri> all = new ArrayList<>();
        if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            List<Uri> many = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (many != null) all.addAll(many);
        } else if (intent.getParcelableExtra(Intent.EXTRA_STREAM) instanceof Uri) {
            all.add(intent.getParcelableExtra(Intent.EXTRA_STREAM));
        }
        return all;
    }

    private void pictures(List<Uri> files) {
        LinearLayout line = new LinearLayout(activity);
        for (Uri file : files.subList(0, Math.min(3, files.size()))) {
            ImageView view = new ImageView(activity);
            view.setBackground(shape(card, 16, 16, 16, 16));
            view.setClipToOutline(true);
            view.setScaleType(ImageView.ScaleType.CENTER_CROP);
            LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(dp(112), dp(112));
            at.setMarginEnd(dp(8));
            line.addView(view, at);
            background(() -> {
                Bitmap picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(activity.getContentResolver(), file), (decoder, info, source) -> {
                    int small = Math.max(1, Math.min(info.getSize().getWidth(), info.getSize().getHeight()) / dp(112));
                    decoder.setTargetSampleSize(small);
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);  // the window may be drawn without the GPU
                });
                activity.runOnUiThread(() -> view.setImageBitmap(picture));
            });
        }
        panel.addView(line, row(24, 0, 24, 12));
    }

    /** Copies the images to the Mac's Downloads folder. Only this button does that. */
    private void save(List<Uri> files) {
        String set = System.getenv("APKBOX_DOWNLOADS");
        File folder = set != null ? new File(set) : new File(System.getenv("HOME"), "Downloads");
        background(() -> {
            String said = "Saved to Downloads";
            try {
                for (Uri file : files) {
                    try (InputStream in = activity.getContentResolver().openInputStream(file)) {
                        Files.copy(in, free(folder, title(file)).toPath());
                    }
                }
            } catch (IOException | RuntimeException e) {
                Bridge.log("could not save to " + folder, e);
                said = "Could not save";
            }
            String last = said;
            activity.runOnUiThread(() -> {
                Toast.makeText(activity.getApplicationContext(), last, Toast.LENGTH_SHORT).show();
                close();
            });
        });
    }

    /** The file's name as its app gives it, without anything that could lead out of the folder. */
    private String title(Uri file) {
        String name = null;
        try (Cursor row = activity.getContentResolver().query(file, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (row != null && row.moveToFirst()) name = row.getString(0);
        } catch (RuntimeException e) {
            // not every provider knows names
        }
        if (TextUtils.isEmpty(name)) name = "image." + chooser.type.substring(6).replace("*", "png").replace("jpeg", "jpg");
        name = name.replaceAll("[/\\\\:\\p{Cntrl}]", "_").replaceAll("^\\.+", "_");
        return name.length() > 120 ? name.substring(name.length() - 120) : name;
    }

    private static File free(File folder, String name) {
        File file = new File(folder, name);
        int dot = name.lastIndexOf('.') > 0 ? name.lastIndexOf('.') : name.length();
        for (int i = 2; file.exists(); i++) file = new File(folder, name.substring(0, dot) + " " + i + name.substring(dot));
        return file;
    }

    // "Open with"

    private void openWith() {
        panel.addView(label("Open with", 20, text), row(24, 0, 24, 8));
        LinearLayout list = column(), buttons = new LinearLayout(activity);
        TextView once = button("Just once", false, () -> chooser.choose(activity, chooser.marked, false)), always = button("Always", true, () -> chooser.choose(activity, chooser.marked, true));
        for (Chooser.Choice each : chooser.choices) {
            LinearLayout line = new LinearLayout(activity);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(dp(24), dp(10), dp(24), dp(10));
            line.addView(icon(each), new LinearLayout.LayoutParams(dp(40), dp(40)));
            line.addView(label(name(each), 16, text), row(16, 0, 0, 0));
            list.addView(line);
            tap(line, name(each), () -> {
                chooser.marked = each;
                mark(list, once, always);
            });
        }
        mark(list, once, always);
        scroll(list, row(0, 0, 0, 12));
        buttons.setGravity(Gravity.END);
        buttons.addView(once);
        buttons.addView(always);
        panel.addView(buttons, row(24, 0, 16, 0));
    }

    private void mark(LinearLayout list, View... buttons) {
        int at = chooser.choices.indexOf(chooser.marked);
        for (int i = 0; i < list.getChildCount(); i++) list.getChildAt(i).setBackgroundColor(i == at ? card : Color.TRANSPARENT);
        for (View each : buttons) {
            each.setEnabled(at >= 0);
            each.setAlpha(at >= 0 ? 1 : .4f);
        }
    }

    // Pieces

    int dp(float n) { return Math.round(n * activity.getResources().getDisplayMetrics().density); }
    int color(int light, int night) { return Resources.getSystem().getColor(dark ? night : light, null); }

    LinearLayout column() {
        LinearLayout it = new LinearLayout(activity);
        it.setOrientation(LinearLayout.VERTICAL);
        return it;
    }

    LinearLayout.LayoutParams row(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-1, -2);
        at.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return at;
    }

    /** Takes the height that is left, and scrolls if that is not enough. */
    private void scroll(View what, LinearLayout.LayoutParams at) {
        ScrollView view = new ScrollView(activity);
        view.setVerticalScrollBarEnabled(false);
        view.addView(what);
        at.weight = 1;
        panel.addView(view, at);
    }

    GradientDrawable shape(int color, float a, float b, float c, float d) {
        GradientDrawable it = new GradientDrawable();
        it.setColor(color);
        it.setCornerRadii(new float[] {dp(a), dp(a), dp(b), dp(b), dp(c), dp(c), dp(d), dp(d)});
        return it;
    }

    TextView label(CharSequence words, int size, int color) {
        TextView it = new TextView(activity);
        it.setText(words.toString());
        it.setTextSize(size);
        it.setTextColor(color);
        it.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        return it;
    }

    TextView button(String words, boolean filled, Runnable what) {
        TextView it = label(words, 14, filled ? onAccent : accent);
        it.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        it.setPadding(dp(18), dp(10), dp(18), dp(10));
        GradientDrawable shape = shape(filled ? accent : Color.TRANSPARENT, 20, 20, 20, 20);
        if (!filled) shape.setStroke(dp(1), color(R.color.system_outline_variant_light, R.color.system_outline_variant_dark));
        it.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22888888), shape, null));
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-2, -2);
        at.setMarginEnd(dp(8));
        it.setLayoutParams(at);
        tap(it, words, what);
        return it;
    }

    static void tap(View view, CharSequence name, Runnable what) {
        view.setOnClickListener(it -> what.run());
        view.setContentDescription(name);
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
    }

    private ImageView icon(Chooser.Choice of) {
        ImageView it = new ImageView(activity);
        PackageManager packages = activity.getPackageManager();
        background(() -> {
            Drawable icon = of.info.loadIcon(packages);
            activity.runOnUiThread(() -> it.setImageDrawable(icon));
        });
        return it;
    }

    private CharSequence name(Chooser.Choice of) { return of.info.loadLabel(activity.getPackageManager()); }

    private interface Work { void run() throws IOException; }

    private static void background(Work work) {
        Thread thread = new Thread(() -> {
            try {
                work.run();
            } catch (IOException | RuntimeException e) {
                Bridge.log("the sheet could not show something", e);
            }
        }, "apkbox-sheet");
        thread.setDaemon(true);
        thread.start();
    }
}
