package dev.apkbox.home;

import android.animation.AnimatorSet;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.res.AssetManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.content.res.XmlResourceParser;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.AnimatedVectorDrawable;
import android.graphics.drawable.AnimationDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.util.DisplayMetrics;
import android.util.Log;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

/**
 * What Android shows while an app starts, from the theme of its first screen. It follows
 * SplashscreenContentDrawer of Android's window manager; capdroid's window puts it on the screen.
 */
final class Splashes {
  /** Changes when the pictures would come out differently, so that old ones are made again. */
  static final int VERSION = 2;

  interface Save { void picture(Bitmap b, String name); }

  // In dp. An icon without a background of its own may be larger. The layers of an icon go half as far again.
  private static final float ICON = 160, BARE = 1.2f, LAYER = 1.5f, BRANDING_WIDTH = 200, BRANDING_HEIGHT = 80;
  private static final float SHARP = 3, MOVING = 2; // pixels for each dp
  private static final int COLUMNS = 8, FRAME = 33, LONGEST = 1000;

  private final Resources from;
  private final ApplicationInfo app;
  private final int theme;
  private final Drawable own;
  private final String label;
  /** Its first screen only stands upright: on the desktop it gets a window like a phone. */
  private final boolean upright;

  Splashes(Resources resources, PackageInfo p, Drawable icon, String label) {
    from = resources;
    app = p.applicationInfo;
    own = icon;
    this.label = label;
    String first = firstScreen(resources.getAssets());
    theme = theme(p, first);
    boolean upright = false;
    if (p.activities != null) for (android.content.pm.ActivityInfo a : p.activities) if (a.name.equals(first)) switch (a.screenOrientation) {
      case android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT: case android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT:
      case android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT: case android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT: upright = true;
    }
    this.upright = upright;
  }

  JSONObject make(String name, Save save) throws JSONException {
    return new JSONObject().put("upright", upright).put("light", make(false, name + ".splash-light", save)).put("dark", make(true, name + ".splash-dark", save));
  }

  private JSONObject make(boolean night, String name, Save save) throws JSONException {
    Configuration c = new Configuration(from.getConfiguration());
    c.uiMode = c.uiMode & ~Configuration.UI_MODE_NIGHT_MASK | (night ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
    c.densityDpi = 480;
    DisplayMetrics m = new DisplayMetrics();
    m.setTo(from.getDisplayMetrics());
    m.densityDpi = 480;
    m.density = m.scaledDensity = 3;
    @SuppressWarnings("deprecation") Resources r = new Resources(from.getAssets(), m, c);
    Resources.Theme t = r.newTheme();
    t.applyStyle(android.R.style.Theme_DeviceDefault_DayNight, true); // what an app without a theme gets
    if (theme != 0) t.applyStyle(theme, true);

    int back = colour(t, android.R.attr.windowSplashScreenBackground);
    if (back == 0) back = windowColour(t, night);
    back |= 0xFF000000;
    JSONObject o = new JSONObject().put("background", String.format("#%06X", back & 0xFFFFFF));
    icon(o, r, t, back, name, save);
    Drawable branding = drawable(t, android.R.attr.windowSplashScreenBrandingImage);
    if (branding != null) {
      Bitmap b = Bitmap.createBitmap(Math.round(BRANDING_WIDTH * SHARP), Math.round(BRANDING_HEIGHT * SHARP), Bitmap.Config.ARGB_8888);
      branding.setBounds(0, 0, b.getWidth(), b.getHeight());
      branding.draw(new Canvas(b));
      save.picture(b, name + "-branding.png");
      o.put("branding", name + "-branding.png");
    }
    return o;
  }

  // --- the icon

  private void icon(JSONObject o, Resources r, Resources.Theme t, int back, String name, Save save) throws JSONException {
    Drawable given = drawable(t, android.R.attr.windowSplashScreenAnimatedIcon), icon = given;
    int disc = colour(t, android.R.attr.windowSplashScreenIconBackgroundColor);
    if (disc == back) disc = 0;
    float size = ICON;
    if (given != null) {
      if (disc == 0) size *= BARE;
    } else {
      icon = own == null ? null : drawable(r, t, app.icon);
      if (icon == null) icon = own;
      if (icon instanceof AdaptiveIconDrawable && Color.alpha(disc) == 0) {
        AdaptiveIconDrawable layers = (AdaptiveIconDrawable) icon;
        Colours behind = new Colours(layers.getBackground(), 0), front = new Colours(layers.getForeground(), 0);
        // Android also drops the background of a white picture on white, which leaves nothing to see.
        if (layers.getForeground() != null && !behind.complex && !similar(back, front.main) && (similar(back, behind.main) || behind.isGrey())) {
          if (front.covered < 0.44f) size *= BARE;
          icon = layers.getForeground(); // the disc would look like a mistake on nearly the same colour
          given = icon;
        }
      }
    }
    int duration = given == null ? 0 : duration(icon);
    int frames = duration == 0 ? 1 : Math.min(duration, LONGEST) / FRAME + 1, columns = Math.min(frames, COLUMNS);
    int side = Math.round(size * (frames == 1 ? SHARP : MOVING));
    Bitmap b = Bitmap.createBitmap(side * columns, side * ((frames + columns - 1) / columns), Bitmap.Config.ARGB_8888);
    Canvas c = new Canvas(b);
    for (int i = 0; i < frames; i++) {
      if (frames > 1) seek(icon, i == frames - 1 ? duration : i * FRAME);
      c.save();
      c.translate(side * (i % columns), side * (i / columns));
      draw(c, icon, given != null, disc, side);
      c.restore();
    }
    save.picture(b, name + ".png");
    o.put("icon", name + ".png").put("size", size).put("frames", frames).put("columns", columns).put("ms", frames == 1 ? 0 : Math.min(duration, LONGEST));
  }

  /** `layer`: like one layer of an adaptive icon, of which the middle shows through the round mask. */
  private void draw(Canvas c, Drawable icon, boolean layer, int disc, int side) {
    float mid = side / 2f;
    Path mask = new Path();
    mask.addCircle(mid, mid, mid, Path.Direction.CW);
    Paint smooth = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    Bitmap square = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
    Canvas on = new Canvas(square);
    if (layer && !(icon instanceof AdaptiveIconDrawable)) {
      if (Color.alpha(disc) != 0) on.drawColor(disc);
      int extra = Math.round(side * (LAYER - 1) / 2);
      icon.setBounds(-extra, -extra, side + extra, side + extra);
      icon.draw(on);
    } else {
      Icons.square(on, icon, label, side);
    }
    smooth.setShader(new android.graphics.BitmapShader(square, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP));
    c.drawPath(mask, smooth);
  }

  // Moving icons. The window plays them, so each picture is drawn ahead.

  private final Map<Drawable, AnimatorSet> sets = new HashMap<>();

  private int duration(Drawable icon) {
    try {
      if (icon instanceof AnimatedVectorDrawable) {
        Class<?> k = AnimatedVectorDrawable.class;
        java.lang.reflect.Method ui = k.getDeclaredMethod("forceAnimationOnUI"), ensure = k.getDeclaredMethod("ensureAnimatorSet");
        ui.setAccessible(true);
        ensure.setAccessible(true);
        ui.invoke(icon);
        ensure.invoke(icon);
        java.lang.reflect.Field f = k.getDeclaredField("mAnimatorSetFromXml");
        f.setAccessible(true);
        AnimatorSet set = (AnimatorSet) f.get(icon);
        sets.put(icon, set);
        long total = set.getTotalDuration();
        return total < 0 ? LONGEST : (int) Math.min(total, 60000); // it may go on forever
      }
      if (icon instanceof AnimationDrawable) {
        int total = 0;
        for (int i = 0; i < ((AnimationDrawable) icon).getNumberOfFrames(); i++) total += ((AnimationDrawable) icon).getDuration(i);
        return total;
      }
    } catch (ReflectiveOperationException | RuntimeException e) { Log.w(HomeActivity.TAG, "a splash icon stays still: " + e); }
    return 0;
  }

  private void seek(Drawable icon, int time) {
    AnimatorSet set = sets.get(icon);
    if (set != null) { set.setCurrentPlayTime(time); return; }
    AnimationDrawable pictures = (AnimationDrawable) icon;
    int i = 0;
    for (int left = time; i < pictures.getNumberOfFrames() - 1 && left >= pictures.getDuration(i); i++) left -= pictures.getDuration(i);
    pictures.selectDrawable(i);
  }

  // --- colours

  /** The colour that the app's window will have. */
  private int windowColour(Resources.Theme t, boolean night) {
    int standard = night ? 0xFF000000 : 0xFFFFFFFF;
    Drawable d = drawable(t, android.R.attr.windowBackground);
    while (d instanceof LayerDrawable && ((LayerDrawable) d).getNumberOfLayers() > 0) d = ((LayerDrawable) d).getDrawable(0);
    if (d == null) return standard;
    if (d instanceof ColorDrawable) return Color.alpha(((ColorDrawable) d).getColor()) < 128 ? standard : ((ColorDrawable) d).getColor();
    Colours c = new Colours(d, standard);
    return c.covered < 0.5f ? standard : c.main;
  }

  /** As Android compares them: hardly any contrast, or close in hue, saturation and value. */
  private static boolean similar(int a, int b) {
    float x = Color.luminance(a), y = Color.luminance(b);
    if ((Math.max(x, y) + 0.05f) / (Math.min(x, y) + 0.05f) < 2) return true;
    float[] p = new float[3], q = new float[3];
    Color.colorToHSV(a, p);
    Color.colorToHSV(b, q);
    float turn = Math.abs(p[0] - q[0]), h = Math.min(turn, 360 - turn) / 180, s = p[1] - q[1], v = p[2] - q[2];
    return Math.sqrt((h * h + s * s + v * v) / 3) < 0.1;
  }

  /** The colours of a picture, looked at from afar. */
  private static final class Colours {
    int main;
    boolean complex;       // not just one colour
    float covered;         // the part that is not see-through

    Colours(Drawable d, int none) {
      main = none;
      if (d == null) return;
      int n = 40;
      Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
      d.setBounds(0, 0, n, n);
      d.draw(new Canvas(b));
      Map<Integer, long[]> kinds = new HashMap<>();
      int solid = 0;
      for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
        int c = b.getPixel(x, y);
        if (Color.alpha(c) < 128) continue;
        solid++;
        long[] sum = kinds.computeIfAbsent(c & 0xE0E0E0, k -> new long[4]);
        sum[0]++;
        sum[1] += Color.red(c);
        sum[2] += Color.green(c);
        sum[3] += Color.blue(c);
      }
      covered = solid / (float) (n * n);
      long[] most = null;
      for (long[] sum : kinds.values()) if (most == null || sum[0] > most[0]) most = sum;
      if (most == null) return;
      main = mean(most);
      for (long[] sum : kinds.values()) {
        int c = mean(sum);
        int far = Math.max(Math.abs(Color.red(c) - Color.red(main)), Math.max(Math.abs(Color.green(c) - Color.green(main)), Math.abs(Color.blue(c) - Color.blue(main))));
        if (sum[0] > solid * 0.03f && far > 24) complex = true;
      }
      if (covered < 0.95f) complex = true;
    }

    private static int mean(long[] sum) { return Color.rgb((int) (sum[1] / sum[0]), (int) (sum[2] / sum[0]), (int) (sum[3] / sum[0])); }
    boolean isGrey() { return Color.red(main) == Color.green(main) && Color.green(main) == Color.blue(main); }
  }

  // --- the theme

  private static int colour(Resources.Theme t, int attribute) {
    TypedArray a = t.obtainStyledAttributes(new int[] {attribute});
    try { return a.getColor(0, 0); } catch (RuntimeException e) { return 0; } finally { a.recycle(); }
  }

  private static Drawable drawable(Resources.Theme t, int attribute) {
    TypedArray a = t.obtainStyledAttributes(new int[] {attribute});
    try {
      Drawable d = a.getDrawable(0);
      return d == null ? null : d.mutate();
    } catch (RuntimeException e) { return null; } finally { a.recycle(); }
  }

  private static Drawable drawable(Resources r, Resources.Theme t, int id) {
    try { return id == 0 ? null : r.getDrawable(id, t).mutate(); } catch (RuntimeException e) { return null; }
  }

  private static int theme(PackageInfo p, String screen) {
    if (screen != null && p.activities != null) {
      for (ActivityInfo a : p.activities) if (screen.equals(a.name)) return a.theme != 0 ? a.theme : p.applicationInfo.theme;
    }
    return p.applicationInfo.theme;
  }

  /** The activity that the home screen opens, which only the manifest itself tells for a file. */
  private String firstScreen(AssetManager assets) {
    String android = "http://schemas.android.com/apk/res/android";
    try (XmlResourceParser x = assets.openXmlResourceParser("AndroidManifest.xml")) {
      String name = null;
      boolean main = false, launcher = false;
      for (int e = x.next(); e != XmlPullParser.END_DOCUMENT; e = x.next()) {
        String tag = x.getName();
        if (e == XmlPullParser.START_TAG) {
          if (tag.equals("activity") || tag.equals("activity-alias")) {
            name = x.getAttributeBooleanValue(android, "enabled", true) ? x.getAttributeValue(android, "name") : null;
            String target = x.getAttributeValue(android, "targetActivity");
            if (name != null && target != null) name = target;
          } else if (tag.equals("intent-filter")) main = launcher = false;
          else if (tag.equals("action")) main |= "android.intent.action.MAIN".equals(x.getAttributeValue(android, "name"));
          else if (tag.equals("category")) launcher |= "android.intent.category.LAUNCHER".equals(x.getAttributeValue(android, "name"));
        } else if (e == XmlPullParser.END_TAG && tag.equals("intent-filter") && main && launcher && name != null) {
          return name.startsWith(".") ? app.packageName + name : name.indexOf('.') < 0 ? app.packageName + "." + name : name;
        }
      }
    } catch (Exception e) { Log.w(HomeActivity.TAG, "cannot read a manifest: " + e); }
    return null;
  }
}
