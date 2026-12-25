package dev.apkbox.home;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;

/** Turns whatever icon an app has into a round picture, all the same size. */
final class Icons {
  static final int SIZE = 160;
  private static final float DISC = 0.94f; // the rest is room for a soft shadow

  static void bake(App.Info info, Drawable icon) {
    info.ownIcon = icon != null;
    Bitmap square = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
    square(new Canvas(square), icon, info.label, SIZE);
    float[] main = Look.mainColour(square);
    info.accent = main[1] < 4 ? 0xFF5F6368 : Look.tone(main[0], 50, 46);

    info.icon = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    p.setShadowLayer(SIZE * 0.02f, 0, SIZE * 0.01f, 0x40000000);
    Canvas c = new Canvas(info.icon);
    float mid = SIZE / 2f;
    c.scale(DISC, DISC, mid, mid);
    p.setColor(0xFFFFFFFF);
    c.drawCircle(mid, mid, mid - 0.5f, p);
    p.clearShadowLayer();
    p.setShader(new BitmapShader(square, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
    c.drawCircle(mid, mid, mid, p);
    info.icon.setHasMipMap(true);
    info.icon.prepareToDraw();
  }

  /** The icon up to the edges of a square, from which a round piece can be cut. */
  static void square(Canvas c, Drawable icon, String label, int size) {
    if (icon instanceof AdaptiveIconDrawable) {
      // Layers are 108 units wide, of which the middle 72 are meant to be seen.
      AdaptiveIconDrawable layers = (AdaptiveIconDrawable) icon;
      int extra = size / 4;
      for (Drawable layer : new Drawable[] {layers.getBackground(), layers.getForeground()}) {
        if (layer == null) continue;
        layer.setBounds(-extra, -extra, size + extra, size + extra);
        layer.draw(c);
      }
    } else if (icon != null) {
      c.drawColor(0xFFFFFFFF);
      float w = Math.max(1, icon.getIntrinsicWidth()), h = Math.max(1, icon.getIntrinsicHeight()), fit = size * 0.64f / Math.max(w, h);
      int x = Math.round(w * fit / 2), y = Math.round(h * fit / 2), mid = size / 2;
      icon.setBounds(mid - x, mid - y, mid + x, mid + y);
      icon.draw(c);
    } else {
      float hue = Math.floorMod(label.hashCode() * 47, 360);
      c.drawColor(Look.tone(hue, 32, 84));
      Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
      p.setColor(Look.tone(hue, 40, 28));
      p.setTypeface(Look.MEDIUM);
      p.setTextSize(size * 0.46f);
      p.setTextAlign(Paint.Align.CENTER);
      String letter = label.trim().isEmpty() ? "?" : new String(Character.toChars(label.trim().codePointAt(0))).toUpperCase();
      c.drawText(letter, size / 2f, size / 2f - (p.ascent() + p.descent()) / 2, p);
    }
  }
}
