package dev.apkbox.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The menu that a long press opens, pointing at what was pressed. Touching anything else closes it. */
final class Popup extends FrameLayout {
  private final Look look;
  private final LinearLayout menu;
  private boolean closing;

  Popup(Context context, Look look) {
    super(context);
    this.look = look;
    setVisibility(GONE);
    setOnClickListener(v -> close());
    menu = new LinearLayout(context);
    menu.setOrientation(LinearLayout.VERTICAL);
        menu.setElevation(look.dp(3));
    addView(menu, new LayoutParams(-2, -2));
  }

  boolean isOpen() { return getVisibility() == VISIBLE && !closing; }

  void begin() { menu.animate().cancel(); menu.removeAllViews(); closing = false; }

  void add(String glyph, String label, Runnable action) { add(new Glyph(glyph, look.onVariant, look.dp(22)), label, action); }

  /** The next rows are of another kind. */
  void gap() { if (menu.getChildCount() > 0) gap = true; }
  private boolean gap;

  TextView add(android.graphics.drawable.Drawable icon, String label, Runnable action) {
    TextView row = look.text(getContext(), 15, look.onSurface, Look.MEDIUM);
    row.setText(label);
    row.setGravity(android.view.Gravity.CENTER_VERTICAL);
    int size = look.dp(icon instanceof Glyph ? 22 : 30);
    icon.setBounds(0, 0, size, size);
    row.setCompoundDrawablesRelative(icon, null, null, null);
    row.setCompoundDrawablePadding(look.dp(icon instanceof Glyph ? 14 : 10));
    row.setPadding(look.dp(icon instanceof Glyph ? 16 : 12), 0, look.dp(22), 0);
    row.setSingleLine();
    row.setFocusable(true);
    row.setOnClickListener(v -> { if (!closing) { close(); action.run(); } });
    LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-1, look.dp(50));
    if (menu.getChildCount() > 0) at.topMargin = look.dp(gap ? 8 : 2);
    row.setTag(gap);
    gap = false;
    menu.addView(row, at);
    return row;
  }

  private boolean starts(int i) { return menu.getChildAt(i).getTag() == Boolean.TRUE; }
  boolean calm; // no movement: on the desktop, the window does that
  Runnable leave = () -> {}; // instead of closing by itself, then
  android.graphics.Rect place = new android.graphics.Rect();

  /** Open next to this area, on the side with more room. */
  void show(RectF anchor, Insets bars, int width, int height) {
    int rows = menu.getChildCount();
    for (int i = 0; i < rows; i++) {
      float top = look.dp(i == 0 || starts(i) ? 22 : 5), bottom = look.dp(i == rows - 1 || starts(i + 1) ? 22 : 5);
      GradientDrawable paper = look.round(look.container, 0);
      paper.setCornerRadii(new float[] {top, top, top, top, bottom, bottom, bottom, bottom});
      menu.getChildAt(i).setBackground(new android.graphics.drawable.RippleDrawable(
          android.content.res.ColorStateList.valueOf(Look.alpha(look.onSurface, 0.12f)), paper, null));
    }
    menu.measure(0, 0);
    int w = Math.max(menu.getMeasuredWidth(), look.dp(208)), h = menu.getMeasuredHeight(), gap = look.dp(12), edge = look.dp(12);
    boolean above = anchor.top - gap - h > bars.top + edge;
    if (!above && anchor.bottom + gap + h > height - bars.bottom - edge) above = anchor.top > height - anchor.bottom;
    float x = Math.max(bars.left + edge, Math.min(width - bars.right - edge - w, anchor.centerX() < width / 2f ? anchor.left - look.dp(4) : anchor.right + look.dp(4) - w));
    float y = above ? Math.max(bars.top, anchor.top - gap - h) : Math.min(height - bars.bottom - h, anchor.bottom + gap);
    Arrow arrow = new Arrow(getContext(), above);
    if (getChildCount() > 1) removeViews(1, getChildCount() - 1);
    if (anchor.width() > 1 && !calm) { // it points at an icon, not at a spot on the wallpaper
      LayoutParams a = new LayoutParams(look.dp(18), look.dp(9));
      a.leftMargin = Math.round(Math.max(x + look.dp(20), Math.min(x + w - look.dp(38), anchor.centerX() - look.dp(9))));
      a.topMargin = Math.round(above ? y + h - look.dp(1) : y - look.dp(8));
      addView(arrow, a);
    }
    LayoutParams at = (LayoutParams) menu.getLayoutParams();
    at.width = w;
    at.leftMargin = Math.round(x);
    at.topMargin = Math.round(y);
    menu.setLayoutParams(at);
    place.set(at.leftMargin, at.topMargin, at.leftMargin + w, at.topMargin + h);
    setVisibility(VISIBLE);
    if (calm) { setAlpha(1); menu.setScaleX(1); menu.setScaleY(1); return; }
    setAlpha(0);
    animate().cancel();
    animate().alpha(1).setDuration(120).start();
    menu.setPivotX(anchor.centerX() - x);
    menu.setPivotY(above ? h : 0);
    menu.setScaleX(0.6f);
    menu.setScaleY(0.6f);
    menu.animate().scaleX(1).scaleY(1).setDuration(240).setInterpolator(new PathInterpolator(0.05f, 0.7f, 0.1f, 1)).start();
  }

  void close() {
    if (!isOpen()) return;
    closing = true;
    if (calm) { leave.run(); return; }
    animate().alpha(0).setDuration(130).withEndAction(this::closeNow).start();
    menu.animate().scaleX(0.8f).scaleY(0.8f).setDuration(130).start();
  }

  void closeNow() { animate().cancel(); setVisibility(GONE); closing = false; }

  private final class Arrow extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final boolean down;
    Arrow(Context context, boolean down) {
      super(context);
      this.down = down;
      paint.setColor(look.container);
      setElevation(look.dp(3));
    }
    @Override protected void onDraw(Canvas c) {
      float w = getWidth(), h = getHeight();
      Path p = new Path();
      if (down) { p.moveTo(0, 0); p.lineTo(w, 0); p.lineTo(w * 0.58f, h * 0.88f); p.quadTo(w / 2, h, w * 0.42f, h * 0.88f); }
      else { p.moveTo(0, h); p.lineTo(w, h); p.lineTo(w * 0.58f, h * 0.12f); p.quadTo(w / 2, 0, w * 0.42f, h * 0.12f); }
      p.close();
      c.drawPath(p, paint);
    }
  }
}
