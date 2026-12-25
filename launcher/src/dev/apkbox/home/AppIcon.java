package dev.apkbox.home;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.FloatProperty;
import android.view.View;

/** An app's icon with its name, a dot for notifications and a short line while it runs. */
final class AppIcon extends View {
  private static final FloatProperty<AppIcon> PRESS = new FloatProperty<AppIcon>("press") {
    @Override public Float get(AppIcon v) { return v.press; }
    @Override public void setValue(AppIcon v, float value) { v.press = value; v.invalidate(); }
  };

  static final android.graphics.ColorMatrixColorFilter GREY;
  static {
    android.graphics.ColorMatrix grey = new android.graphics.ColorMatrix();
    grey.setSaturation(0);
    GREY = new android.graphics.ColorMatrixColorFilter(grey);
  }

  App app;
  private final Look look;
  private final boolean named;
  private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
  private final RectF box = new RectF();
  private int icon;
  private float press;
  private boolean top; // the search result that Enter opens
  private String shown;
  boolean task; // on the taskbar: the line says which one is in use

  AppIcon(Context context, Look look, boolean named, int icon, boolean onWallpaper) {
    super(context);
    this.look = look;
    this.named = named;
    this.icon = icon;
    text.setTextSize(13 * context.getResources().getDisplayMetrics().scaledDensity);
    text.setTypeface(Look.MEDIUM);
    text.setTextAlign(Paint.Align.CENTER);
    text.setColor(onWallpaper ? look.label : look.onSurface);
    if (onWallpaper && look.labelShadow != 0) text.setShadowLayer(look.dp(2), 0, look.dp(0.5f), look.labelShadow);
    setClickable(true);
    setContextClickable(true);
    setFocusable(true);
    setDefaultFocusHighlightEnabled(false);
  }

  void bind(App app, boolean top) {
    this.app = app;
    this.top = top;
    setContentDescription(app.label());
    String state = app.running ? "Running" : app.off != null ? "Not available" : "";
    if (app.notes > 0) state += (state.isEmpty() ? "" : ", ") + app.notes + (app.notes == 1 ? " notification" : " notifications");
    setStateDescription(state.isEmpty() ? null : state);
    shown = null;
    invalidate();
  }

  void setIconSize(int size) { if (icon != size) { icon = size; invalidate(); } }

  /** The height a cell needs. */
  static int height(Look look, int icon, boolean named) { return icon + look.dp(named ? 34 : 16); }

  private int iconTop() { return Math.max(0, (getHeight() - height(look, icon, named)) / 2) + look.dp(named ? 4 : 8); }

  /** Where the icon is drawn, in this view. */
  RectF iconBounds() {
    float left = (getWidth() - icon) / 2f, y = iconTop();
    return new RectF(left, y, left + icon, y + icon);
  }

  @Override protected void drawableStateChanged() {
    super.drawableStateChanged();
    float to = isPressed() ? 1 : 0;
    if (press != to) ObjectAnimator.ofFloat(this, PRESS, to).setDuration(to == 1 ? 90 : 220).start();
  }

  @Override protected void onFocusChanged(boolean gained, int direction, android.graphics.Rect from) {
    super.onFocusChanged(gained, direction, from);
    invalidate();
  }

  @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) { shown = null; }

  @Override protected void onDraw(Canvas c) {
    if (app == null) return;
    RectF at = iconBounds();
    float cx = at.centerX(), cy = at.centerY();
    if (top || isFocused()) {
      paint.setColor(isFocused() ? Look.alpha(look.primary, 0.30f) : look.secondary);
      float half = Math.min(getWidth() / 2f - look.dp(2), icon * 0.5f + look.dp(16));
      box.set(cx - half, at.top - look.dp(8), cx + half, named ? at.bottom + look.dp(33) : at.bottom + look.dp(8));
      c.drawRoundRect(box, look.dp(20), look.dp(20), paint);
    }
    paint.setColor(0xFFFFFFFF);
    float scale = 1 - 0.1f * press;
    c.save();
    c.scale(scale, scale, cx, cy);
    if (app.off != null) { paint.setAlpha(110); paint.setColorFilter(GREY); }
    c.drawBitmap(app.info.icon, null, at, paint);
    paint.setColorFilter(null);
    paint.setAlpha(255);
    if (press > 0) {
      paint.setColor(Look.alpha(0, 0.16f * press));
      c.drawCircle(cx, cy, icon * 0.47f, paint);
    }
    if (app.notes > 0) {
      float d = icon * 0.47f * 0.72f, r = look.dp(5.5f);
      paint.setColor(0xFFFFFFFF);
      c.drawCircle(cx + d, cy - d, r + look.dp(1.25f), paint);
      paint.setColor(app.info.accent);
      c.drawCircle(cx + d, cy - d, r, paint);
    }
    c.restore();
    if (app.running) {
      paint.setColor(!task || app.used ? look.primary : look.onVariant);
      float half = look.dp(!task ? 7 : app.used ? 9 : 3);
      box.set(cx - half, at.bottom + look.dp(2.5f), cx + half, at.bottom + look.dp(5.5f));
      c.drawRoundRect(box, look.dp(2), look.dp(2), paint);
    }
    if (named) {
      if (shown == null) shown = TextUtils.ellipsize(app.label(), text, getWidth() - look.dp(6), TextUtils.TruncateAt.END).toString();
      c.drawText(shown, cx, at.bottom + look.dp(22), text);
    }
  }
}
