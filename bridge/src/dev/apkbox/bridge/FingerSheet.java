package dev.apkbox.bridge;

import android.R;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

/**
 * Draws Android's prompt for a fingerprint or the screen lock. It is a window over the app and not an activity: as on Android
 * the app's own activity does not pause, and may ask in onResume. FingerprintManager's apps draw their own, and get only the sensor.
 */
final class FingerSheet {
    private final Finger.Ask ask;
    private final Context context = new ContextThemeWrapper(Hidden.app(), R.style.Theme_DeviceDefault_DayNight);
    private final WindowManager windows = Hidden.app().getSystemService(WindowManager.class);
    private final boolean dark = (Hidden.app().getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    private final int text = color(R.color.system_on_surface_light, R.color.system_on_surface_dark), quiet = color(R.color.system_on_surface_variant_light, R.color.system_on_surface_variant_dark);
    private final int accent = color(R.color.system_primary_light, R.color.system_primary_dark), onAccent = color(R.color.system_on_primary_light, R.color.system_on_primary_dark);
    private View root;
    private boolean lock;       // the page for the screen lock

    FingerSheet(Finger.Ask ask) {
        this.ask = ask;
        lock = !ask.finger();
    }

    void show() {
        WindowManager.LayoutParams at = new WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
        if (ask.old != null) {
            root = sensor(64);
            at.width = at.height = -2;
            at.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            at.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            at.y = dp(72);
            at.setTitle("Fingerprint sensor");
        } else {
            root = new Page();
            at.setFitInsetsTypes(0);
            at.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            at.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
            at.setTitle("BiometricPrompt");
        }
        try {
            windows.addView(root, at);
        } catch (RuntimeException e) {
            root = null;
            throw e;
        }
        if (ask.old != null) return;
        ((Page) root).draw();
        root.setAlpha(0);
        root.animate().alpha(1).setDuration(120);
        OnBackInvokedDispatcher back = root.findOnBackInvokedDispatcher();
        if (back != null) back.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, ask::leave);
    }

    void close() { if (root != null) windows.removeViewImmediate(root); }  // also when it is not drawn yet

    /** The whole screen, dimmed, with the panel at the bottom. */
    private final class Page extends FrameLayout {
        Page() {
            super(context);
            setBackgroundColor(0x52000000);
            setContentDescription("Close");
            setOnClickListener(view -> ask.leave());
        }

        @Override public boolean dispatchKeyEvent(KeyEvent event) {
            if (event.getKeyCode() != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event);
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) ask.leave();
            return true;
        }

        @Override protected void onConfigurationChanged(Configuration now) { post(this::draw); }

        void draw() {
            removeAllViews();
            LinearLayout panel = column();
            panel.setBackground(shape(color(R.color.system_surface_container_low_light, R.color.system_surface_container_low_dark), 28));
            panel.setClickable(true);   // a tap on it does not close it
            LinearLayout words = column();
            words.setPadding(dp(24), dp(24), dp(24), 0);
            words.addView(label(name(), 14, quiet), row(0));
            if (ask.title != null) words.addView(label(ask.title, 24, text), row(8));
            if (ask.subtitle != null) words.addView(label(ask.subtitle, 16, text), row(6));
            if (ask.description != null) words.addView(label(ask.description, 14, quiet), row(8));
            for (CharSequence each : ask.lines) {
                TextView line = label(each, 14, quiet);
                line.setGravity(Gravity.START);
                words.addView(line, row(8));
            }
            ScrollView scroll = new ScrollView(context);    // a long text scrolls, and the buttons stay
            scroll.setVerticalScrollBarEnabled(false);
            scroll.addView(words);
            LinearLayout.LayoutParams rest = new LinearLayout.LayoutParams(-1, -2);
            rest.weight = 1;
            panel.addView(scroll, rest);
            if (lock) {
                panel.addView(label("Continue stands for the phone's PIN", 14, quiet), row(20));
                panel.addView(button("Continue", true, () -> ask.pass(Finger.BY_LOCK)), middle(-2, 16));
                panel.addView(button("Cancel", false, ask::leave), middle(-2, 8));
            } else {
                panel.addView(FingerSheet.this.sensor(72), middle(dp(72), 20));
                TextView touch = label("Touch the fingerprint sensor", 14, quiet);  // these words do the same, for `apkbox tap`
                tap(touch, touch.getText(), () -> ask.pass(Finger.BY_FINGER));
                panel.addView(touch, row(10));
                LinearLayout buttons = column();
                if (ask.more) buttons.addView(button("More options", false, ask::more), middle(-2, 4));
                for (CharSequence each : ask.others) buttons.addView(button(each, false, () -> ask.other(ask.others.indexOf(each))), middle(-2, 4));
                if (ask.lock()) buttons.addView(button("Use PIN", false, () -> { lock = true; draw(); }), middle(-2, 4));
                else if (ask.negative != null) buttons.addView(button(ask.negative, false, ask::refuse), middle(-2, 4));
                panel.addView(buttons, row(12));
            }
            FrameLayout.LayoutParams place = new FrameLayout.LayoutParams(Math.min(getResources().getDisplayMetrics().widthPixels, dp(640)), -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            addView(panel, place);
            setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                setPadding(0, bars.top, 0, 0);
                panel.setPadding(0, 0, 0, bars.bottom + dp(12));
                return insets;
            });
            requestApplyInsets();
        }
    }

    private static CharSequence name() { return Hidden.app().getApplicationInfo().loadLabel(Hidden.app().getPackageManager()); }

    // Pieces, in the colors of the phone and not of the app

    private int dp(float n) { return Math.round(n * context.getResources().getDisplayMetrics().density); }
    private int color(int light, int night) { return Resources.getSystem().getColor(dark ? night : light, null); }

    /** What stands for the sensor. */
    private View sensor(int size) {
        ImageView it = new ImageView(context);
        it.setImageDrawable(new Lines(onAccent, dp(size)));
        it.setBackground(new RippleDrawable(ColorStateList.valueOf(0x44888888), shape(accent, size / 2f), null));
        it.setMinimumWidth(dp(size));
        it.setMinimumHeight(dp(size));
        tap(it, "Fingerprint sensor", () -> ask.pass(Finger.BY_FINGER));
        return it;
    }

    /** A fingerprint: arcs around a middle. */
    private static final class Lines extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int size;
        Lines(int color, int size) {
            this.size = size;
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(size * .035f);
        }
        @Override public void draw(Canvas canvas) {
            float x = getBounds().exactCenterX(), y = getBounds().exactCenterY() + size * .04f;
            for (int i = 1; i <= 4; i++) {
                float r = size * .072f * i, low = size * (.2f - .025f * i);
                canvas.drawArc(new RectF(x - r, y - r, x + r, y + r), 180, 180, false, paint);
                canvas.drawLine(x - r, y, x - r, y + low * (i % 2 == 0 ? .55f : .9f), paint);
                canvas.drawLine(x + r, y, x + r, y + low, paint);
            }
            canvas.drawLine(x, y, x, y + size * .22f, paint);
        }
        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private LinearLayout column() {
        LinearLayout it = new LinearLayout(context);
        it.setOrientation(LinearLayout.VERTICAL);
        return it;
    }

    private LinearLayout.LayoutParams row(int top) {
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-1, -2);
        at.topMargin = dp(top);
        return at;
    }

    private LinearLayout.LayoutParams middle(int size, int top) {
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(size, size);
        at.gravity = Gravity.CENTER_HORIZONTAL;
        at.topMargin = dp(top);
        return at;
    }

    private GradientDrawable shape(int color, float corner) {
        GradientDrawable it = new GradientDrawable();
        it.setColor(color);
        it.setCornerRadius(dp(corner));
        if (corner == 28) it.setCornerRadii(new float[] {dp(28), dp(28), dp(28), dp(28), 0, 0, 0, 0});
        return it;
    }

    private TextView label(CharSequence words, int size, int color) {
        TextView it = new TextView(context);
        it.setText(words.toString());
        it.setTextSize(size);
        it.setTextColor(color);
        it.setGravity(Gravity.CENTER);
        it.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        return it;
    }

    private TextView button(CharSequence words, boolean filled, Runnable what) {
        TextView it = label(words, 14, filled ? onAccent : accent);
        it.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        it.setPadding(dp(24), dp(12), dp(24), dp(12));
        it.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22888888), shape(filled ? accent : Color.TRANSPARENT, 22), filled ? null : shape(Color.WHITE, 22)));
        tap(it, words, what);
        return it;
    }

    private static void tap(View view, CharSequence name, Runnable what) {
        view.setOnClickListener(it -> what.run());
        view.setContentDescription(name);
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
    }
}
