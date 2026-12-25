package dev.apkbox.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.widget.TextView;

/** The wallpapers, and the colours of everything else, which are derived from the wallpaper in use. */
final class Look {
  static final Typeface REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);
  static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);

  /** Hues of the wallpapers: sky, sun, far hill, near hill. */
  private static final float[][] WALLPAPERS = {
      {268, 60, 285, 262}, // blue dusk
      {70, 85, 45, 35},    // clay
      {200, 95, 165, 150}, // meadow
      {330, 70, 345, 310}, // orchid
  };
  static final int COUNT = WALLPAPERS.length;

  final boolean night;
  final float density;
  final int surface, container, high, onSurface, onVariant, primary, onPrimary, secondary, onSecondary, outline, error, onError;
  final int label, labelShadow; // text on the wallpaper
  private final int wallpaper;

  Look(Context context, int wallpaper, boolean night) {
    this.wallpaper = Math.floorMod(wallpaper, COUNT);
    this.night = night;
    density = context.getResources().getDisplayMetrics().density;
    Bitmap small = Bitmap.createBitmap(36, 78, Bitmap.Config.ARGB_8888);
    paint(new Canvas(small), 36, 78);
    float hue = mainColour(small)[0];
    surface = tone(hue, 5, night ? 7 : 97.5f);
    container = tone(hue, night ? 6 : 4, night ? 15 : 100);
    high = tone(hue, 9, night ? 21 : 91);
    onSurface = tone(hue, 4, night ? 91 : 11);
    onVariant = tone(hue, 8, night ? 78 : 34);
    primary = tone(hue, 46, night ? 80 : 41);
    onPrimary = tone(hue, 20, night ? 18 : 100);
    secondary = tone(hue, 20, night ? 32 : 87);
    onSecondary = tone(hue, 20, night ? 91 : 14);
    outline = tone(hue, 8, night ? 45 : 65);
    error = tone(30, 30, night ? 24 : 91);
    onError = tone(30, 24, night ? 90 : 20);
    label = night ? 0xFFFFFFFF : tone(hue, 8, 10);
    labelShadow = night ? 0x80000000 : 0;
  }

  // --- wallpaper

  Bitmap wallpaper(int w, int h) {
    Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
    paint(new Canvas(b), w, h);
    b.prepareToDraw();
    return b;
  }

  /** Soft hills under a low sun. Rows at the very top and bottom have one colour, so the bars blend in. */
  private void paint(Canvas c, int w, int h) {
    float[] hue = WALLPAPERS[wallpaper];
    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    p.setShader(new LinearGradient(0, h * 0.05f, 0, h * 0.62f, new int[] {
        tone(hue[0], night ? 20 : 20, night ? 11 : 83), tone(hue[0], night ? 28 : 15, night ? 23 : 91),
        tone(hue[1], night ? 26 : 20, night ? 36 : 94)}, new float[] {0, 0.55f, 1}, Shader.TileMode.CLAMP));
    c.drawRect(0, 0, w, h, p);
    float size = Math.min(w, h), x = w * 0.70f, y = h * 0.44f, r = size * 0.21f;
    int glow = tone(hue[1], night ? 40 : 38, night ? 60 : 93);
    p.setShader(new RadialGradient(x, y, r * 2.4f, new int[] {glow & 0xFFFFFF | 0x70000000, glow & 0xFFFFFF},
        null, Shader.TileMode.CLAMP));
    c.drawCircle(x, y, r * 2.4f, p);
    p.setShader(new LinearGradient(0, y - r, 0, y + r, tone(hue[1], 46, night ? 72 : 90),
        tone(hue[1] - 25, 50, night ? 52 : 80), Shader.TileMode.CLAMP));
    c.drawCircle(x, y, r, p);
    // crest height, left bulge, right bulge, phase
    float[][] hills = {{0.50f, 0.055f, 2.1f, 0.4f}, {0.585f, 0.050f, 2.7f, 2.6f}, {0.69f, 0.050f, 2.0f, 4.4f}, {0.82f, 0.035f, 2.4f, 0.9f}};
    for (int i = 0; i < hills.length; i++) {
      float[] hill = hills[i];
      float mix = i / (hills.length - 1f), top = h * (hill[0] - hill[1]);
      float tint = hue[2] + (hue[3] - hue[2]) * mix;
      Path path = new Path();
      path.moveTo(0, h);
      for (int s = 0; s <= 60; s++) {
        float t = s / 60f;
        path.lineTo(w * t, h * hill[0] - h * hill[1] * (float) (Math.sin(t * hill[2] * 1.9f + hill[3]) * 0.75 + Math.sin(t * 5.3f + hill[3] * 2) * 0.12));
      }
      path.lineTo(w, h);
      path.close();
      p.setShader(new LinearGradient(0, top, 0, h * Math.min(0.94f, hill[0] + 0.24f),
          tone(tint, night ? 30 : 24 + 5 * mix, night ? 40 - 13 * mix : 88 - 9 * mix),
          tone(tint, night ? 26 : 26 + 6 * mix, night ? 24 - 12 * mix : 80 - 9 * mix), Shader.TileMode.CLAMP));
      c.drawPath(path, p);
    }
  }

  // --- colour

  /** An opaque colour of this hue (degrees) and lightness (0 to 100), as colourful as asked if the screen can show it. */
  static int tone(float hue, float chroma, float lightness) {
    double angle = Math.toRadians(hue);
    for (float c = chroma; ; c -= 1.5f) {
      double fy = (lightness + 16) / 116, fx = fy + Math.max(0, c) * Math.cos(angle) / 500, fz = fy - Math.max(0, c) * Math.sin(angle) / 200;
      double x = 0.9505 * cube(fx), y = cube(fy), z = 1.089 * cube(fz);
      double r = 3.2406 * x - 1.5372 * y - 0.4986 * z, g = -0.9689 * x + 1.8758 * y + 0.0415 * z, b = 0.0557 * x - 0.2040 * y + 1.0570 * z;
      if (c <= 0 || Math.min(r, Math.min(g, b)) > -0.002 && Math.max(r, Math.max(g, b)) < 1.002)
        return Color.rgb(gamma(r), gamma(g), gamma(b));
    }
  }

  private static double cube(double t) { return t > 6 / 29.0 ? t * t * t : (t - 4 / 29.0) * 3 * 36 / 841; }
  private static int gamma(double v) {
    v = v <= 0.0031308 ? 12.92 * v : 1.055 * Math.pow(v, 1 / 2.4) - 0.055;
    return (int) Math.round(255 * Math.max(0, Math.min(1, v)));
  }

  /** The hue a picture is mostly made of, and how colourful it is (0 to 100). */
  static float[] mainColour(Bitmap picture) {
    Bitmap b = Bitmap.createScaledBitmap(picture, 24, 24, true);
    double[] weight = new double[36], sumA = new double[36], sumB = new double[36];
    double all = 0;
    for (int i = 0; i < 24 * 24; i++) {
      int c = b.getPixel(i % 24, i / 24);
      if (Color.alpha(c) < 128) continue;
      double[] lab = lab(c);
      double chroma = Math.hypot(lab[1], lab[2]);
      all++;
      int bin = (int) Math.floorMod((long) Math.floor(Math.toDegrees(Math.atan2(lab[2], lab[1])) / 10), 36L);
      weight[bin] += chroma; sumA[bin] += lab[1]; sumB[bin] += lab[2];
    }
    int best = 0;
    double bestWeight = -1;
    for (int i = 0; i < 36; i++) {
      double near = weight[i] + 0.6 * (weight[(i + 1) % 36] + weight[(i + 35) % 36]);
      if (near > bestWeight) { bestWeight = near; best = i; }
    }
    double a = sumA[best] + 1e-6, bb = sumB[best];
    return new float[] {(float) Math.toDegrees(Math.atan2(bb, a)), (float) (all == 0 ? 0 : bestWeight / all)};
  }

  private static double[] lab(int c) {
    double r = linear(Color.red(c)), g = linear(Color.green(c)), b = linear(Color.blue(c));
    double x = root((0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.9505), y = root(0.2126 * r + 0.7152 * g + 0.0722 * b),
        z = root((0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.089);
    return new double[] {116 * y - 16, 500 * (x - y), 200 * (y - z)};
  }
  private static double linear(int v) { double s = v / 255.0; return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4); }
  private static double root(double t) { return t > 0.008856 ? Math.cbrt(t) : 7.787 * t + 16 / 116.0; }

  static int alpha(int colour, float alpha) { return colour & 0xFFFFFF | Math.round(255 * alpha) << 24; }

  // --- small helpers for building views

  int dp(float n) { return Math.round(n * density); }

  GradientDrawable round(int colour, float radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(colour);
    d.setCornerRadius(radius * density);
    return d;
  }

  TextView text(Context context, float sp, int colour, Typeface face) {
    TextView t = new TextView(context);
    t.setTextSize(sp);
    t.setTextColor(colour);
    t.setTypeface(face);
    return t;
  }

  /** A small, blurred copy of a picture; drawn large it looks like frosted glass, at no cost per frame. */
  static Bitmap blur(Bitmap picture) {
    int w = Math.max(8, picture.getWidth() / 16), h = Math.max(8, picture.getHeight() / 16);
    Bitmap half = Bitmap.createScaledBitmap(picture, w * 4, h * 4, true), small = Bitmap.createScaledBitmap(half, w, h, true);
    int[] from = new int[w * h], to = new int[w * h];
    small.getPixels(from, 0, w, 0, 0, w, h);
    for (int pass = 0; pass < 4; pass++) {
      int along = pass % 2 == 0 ? 1 : w, lines = pass % 2 == 0 ? h : w, across = pass % 2 == 0 ? w : 1, length = pass % 2 == 0 ? w : h;
      for (int line = 0; line < lines; line++) for (int i = 0; i < length; i++) {
        int r = 0, g = 0, b = 0;
        for (int k = -2; k <= 2; k++) {
          int c = from[line * across + Math.max(0, Math.min(length - 1, i + k)) * along];
          r += c >> 16 & 255; g += c >> 8 & 255; b += c & 255;
        }
        to[line * across + i * along] = 0xFF000000 | r / 5 << 16 | g / 5 << 8 | b / 5;
      }
      int[] swap = from; from = to; to = swap;
    }
    return Bitmap.createBitmap(from, w, h, Bitmap.Config.ARGB_8888);
  }
}
