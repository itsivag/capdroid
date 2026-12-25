package dev.apkbox.bridge;

import android.R;
import android.app.Activity;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** Asks whether something may go on the home screen, over the app that wants it there. */
final class PinSheet {
    private static int asked;

    /** `add` does it, on a thread of its own, and says whether it worked. */
    static void show(CharSequence name, String about, Function<Activity, View> preview, BooleanSupplier add) {
        String key;
        synchronized (PinSheet.class) {
            key = "pin-" + ++asked;
        }
        Chooser.sheets.put(key, activity -> new PinSheet(activity).draw(name, about, preview, add));
        Chooser.watch();
        Activities.sheet(Hidden.self(), null, null, -1, key);
    }

    private final Activity activity;
    private final boolean dark = (Hidden.app().getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    private LinearLayout panel;

    private PinSheet(Activity activity) { this.activity = activity; }

    private void draw(CharSequence name, String about, Function<Activity, View> preview, BooleanSupplier add) {
        int text = color(R.color.system_on_surface_light, R.color.system_on_surface_dark), quiet = color(R.color.system_on_surface_variant_light, R.color.system_on_surface_variant_dark);
        activity.getWindow().setDecorFitsSystemWindows(false);
        activity.getWindow().setLayout(-1, -1);
        FrameLayout back = new FrameLayout(activity);
        back.setBackgroundColor(0x52000000);
        back.setOnClickListener(view -> close());
        panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setClickable(true);
        GradientDrawable paper = round(color(R.color.system_surface_container_low_light, R.color.system_surface_container_low_dark), 0);
        float r = dp(28);
        paper.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
        panel.setBackground(paper);
        panel.addView(label("Add to home screen", 22, text, false), row(24, 24));
        panel.addView(label("Touch & hold it there to move it around.", 14, quiet, false), row(24, 6));
        FrameLayout box = new FrameLayout(activity);
        box.setBackground(round(color(R.color.system_surface_container_highest_light, R.color.system_surface_container_highest_dark), 24));
        box.setPadding(dp(16), dp(20), dp(16), dp(20));
        View shown;
        try {
            shown = preview.apply(activity);
        } catch (RuntimeException e) {  // the question can be answered without it
            Bridge.log("no preview of " + name, e);
            shown = new View(activity);
        }
        FrameLayout.LayoutParams middle = shown.getLayoutParams() == null ? new FrameLayout.LayoutParams(-2, -2) : new FrameLayout.LayoutParams(shown.getLayoutParams());
        middle.gravity = Gravity.CENTER;
        box.addView(shown, middle);
        panel.addView(box, row(24, 20));
        panel.addView(label(name, 16, text, true), row(24, 14));
        if (!about.isEmpty()) panel.addView(label(about, 14, quiet, false), row(24, 2));
        LinearLayout buttons = new LinearLayout(activity);
        buttons.setGravity(Gravity.END);
        buttons.addView(button("Cancel", false, this::close));
        TextView yes = button("Add to home screen", true, null);
        yes.setOnClickListener(view -> {
            yes.setEnabled(false);
            Thread work = new Thread(() -> {
                boolean done;
                try {
                    done = add.getAsBoolean();
                } catch (RuntimeException e) {
                    Bridge.log("could not add " + name, e);
                    done = false;
                }
                String said = done ? "Added to home screen" : "There is no room on the home screen";
                activity.runOnUiThread(() -> {
                    android.widget.Toast.makeText(activity.getApplicationContext(), said, android.widget.Toast.LENGTH_SHORT).show();
                    close();
                });
            }, "apkbox-pin");
            work.setDaemon(true);
            work.start();
        });
        buttons.addView(yes);
        panel.addView(buttons, row(24, 20));
        FrameLayout.LayoutParams place = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        back.addView(panel, place);
        back.setOnApplyWindowInsetsListener((view, insets) -> {
            panel.setPadding(0, 0, 0, insets.getInsets(WindowInsets.Type.systemBars()).bottom + dp(16));
            place.width = Math.min(back.getResources().getDisplayMetrics().widthPixels, dp(560));
            panel.setLayoutParams(place);
            return insets;
        });
        activity.setContentView(back);
        activity.setTitle("Add to home screen");
        panel.setTranslationY(dp(400));
        panel.animate().translationY(0).setDuration(220);
    }

    private void close() { panel.animate().translationY(panel.getHeight()).setDuration(150).withEndAction(activity::finish); }

    private int dp(float n) { return Math.round(n * activity.getResources().getDisplayMetrics().density); }
    private int color(int light, int night) { return Resources.getSystem().getColor(dark ? night : light, null); }

    private GradientDrawable round(int color, float radius) {
        GradientDrawable it = new GradientDrawable();
        it.setColor(color);
        it.setCornerRadius(dp(radius));
        return it;
    }

    private LinearLayout.LayoutParams row(int side, int top) {
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-1, -2);
        at.setMargins(dp(side), dp(top), dp(side), 0);
        return at;
    }

    private TextView label(CharSequence words, int size, int color, boolean strong) {
        TextView it = new TextView(activity);
        it.setText(words.toString());
        it.setTextSize(size);
        it.setTextColor(color);
        it.setGravity(Gravity.CENTER_HORIZONTAL);
        it.setTypeface(Typeface.create(strong ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        return it;
    }

    private TextView button(String words, boolean filled, Runnable what) {
        int accent = color(R.color.system_primary_light, R.color.system_primary_dark);
        TextView it = label(words, 14, filled ? color(R.color.system_on_primary_light, R.color.system_on_primary_dark) : accent, true);
        it.setPadding(dp(18), dp(10), dp(18), dp(10));
        it.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22888888), round(filled ? accent : Color.TRANSPARENT, 20), round(-1, 20)));
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-2, -2);
        at.setMarginStart(dp(8));
        it.setLayoutParams(at);
        if (what != null) it.setOnClickListener(view -> what.run());
        return it;
    }
}
