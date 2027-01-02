package dev.apkbox.home;

import android.app.Activity;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The apksim home screen. apksim runs one app per process, so this app cannot start others
 * itself: it shows the catalog that `capdroid home` writes, and asks capdroid to do things (open or
 * close an app, act on a notification) by logging a request, which capdroid reads.
 *
 * This class reads the catalog; Launcher is what is on screen.
 */
public class HomeActivity extends Activity {
  static final String TAG = "ApkboxHome";

  private final Handler ui = new Handler(Looper.getMainLooper());
  private final ScheduledExecutorService watcher = Executors.newSingleThreadScheduledExecutor(); // looks for changes
  private final ExecutorService worker = Executors.newSingleThreadExecutor(); // reads APKs, which can be slow
  private Places places;
  private Launcher launcher;
  private boolean night;
  private float textSize;
  volatile Insets bars = Insets.NONE;
  Bitmap backdrop; // the open app behind the tray

  private final Quick quick = new Quick();
  private final Memory memory = new Memory();
  private File icons; // the folder for apkbox's copies of the icons and the wallpaper, or null

  // What the catalog said last, kept for when the views are made anew.
  private List<App> apps = new ArrayList<>();
  private List<App.Note> notes = new ArrayList<>();
  private boolean loaded;
  private String message = "";     // on screen now
  private String lastMessage = ""; // in the catalog
  private Install.State sheet;     // an app that is being installed or removed, or null
  private boolean asked;           // the user asked for something since; the same message is news again

  @Override protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
    useTheMacsTimeZone();
    places = new Places(getSharedPreferences("home", MODE_PRIVATE));
    getWindow().setDecorFitsSystemWindows(false);
    getWindow().setStatusBarColor(Color.TRANSPARENT);
    getWindow().setNavigationBarColor(Color.TRANSPARENT);
    getWindow().setNavigationBarContrastEnforced(false);
    night = isNight(getResources().getConfiguration());
    textSize = getResources().getConfiguration().fontScale;
    String folder = getIntent().getStringExtra("icons");
    if (folder != null) icons = new File(folder);
    Guests.home = this;
    Shortcuts.watch(this, () -> launcher.loadPinned());
    rebuild();
    String catalog = getIntent().getStringExtra("catalog");
    if (catalog != null) {
      Path file = new File(catalog).toPath();
      File rings = new File(catalog.replaceAll("json$", "bell"));
      watcher.scheduleWithFixedDelay(() -> look(file), 0, rings.exists() ? 2000 : 100, TimeUnit.MILLISECONDS);
      Thread bell = new Thread(() -> listen(rings, file), "bell");
      bell.setDaemon(true);
      bell.start();
    }
    ui.postDelayed(new Runnable() {
      @Override public void run() { checkNight(); launcher.tick(); ui.postDelayed(this, 1000); }
    }, 1000);
  }

  @Override protected void onDestroy() {
    ui.removeCallbacksAndMessages(null);
    watcher.shutdownNow();
    worker.shutdownNow();
    super.onDestroy();
  }

  /** apksim runs apps in UTC, but the date and time here are next to the window's own clock. */
  private static void useTheMacsTimeZone() {
    if (!TimeZone.getDefault().getID().matches("UTC|GMT")) return; // the library in this app knows it, and follows its changes
    try {
      String zone = Files.readSymbolicLink(new File("/etc/localtime").toPath()).toString();
      int name = zone.indexOf("zoneinfo/");
      if (name >= 0) TimeZone.setDefault(TimeZone.getTimeZone(zone.substring(name + 9)));
    } catch (Exception e) { Log.w(TAG, "no time zone: " + e); }
  }

  @Override protected void onActivityResult(int request, int result, android.content.Intent data) { launcher.widgets.result(request, result); }

  Launcher launcher() { return launcher; }
  void work(Runnable what) { worker.execute(what); }

  private static boolean isNight(Configuration c) {
    return (c.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
  }

  @Override public void onConfigurationChanged(Configuration now) {
    super.onConfigurationChanged(now);
    checkNight();
  }

  /** apksim changes the resources without always telling the activity, so this is also asked now and then. */
  void checkNight() {
    boolean now = isNight(getResources().getConfiguration());
    float size = getResources().getConfiguration().fontScale;
    if (now != night || size != textSize) { night = now; textSize = size; rebuild(); }
  }

  /** Make all views again, in the colours of the wallpaper and of light or dark mode. */
  void rebuild() {
    Launcher old = launcher;
    if (old != null) old.rememberTray();
    launcher = new Launcher(this, new Look(this, places.wallpaper, night), places, quick, memory);
    setContentView(launcher);
    WindowInsetsController controller = getWindow().getInsetsController();
    int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
    if (controller != null) controller.setSystemBarsAppearance(night ? 0 : light, light);
    if (old != null) launcher.takePinned(old);
    launcher.bind(apps, notes, loaded);
    launcher.message(message);
    if (old == null) return;
    if (old.drawerOpen()) launcher.restoreDrawer(old.query());
    if (old.trayIsOpen()) launcher.takeTray(old, backdrop);
    if (sheet != null) launcher.installing(sheet, true);
  }

  /**
   * apksim covers its system bars with plain strips, which an app cannot hide. If capdroid starts
   * this app without them (a profile with "systemBars": false), it says with these extras, in
   * pixels, how much room to leave for the clock and the buttons that its window draws.
   */
  Insets barsFor(Insets reported) {
    if (reported.top > 0 || reported.bottom > 0) return reported;
    int top = getIntent().getIntExtra("status_bar", 0), bar = getIntent().getIntExtra("navigation_bar", 0);
    android.content.res.Configuration now = getResources().getConfiguration();
    // Three buttons (the handle is lower) are at the side of a phone that lies: see Edges in the window's program.
    if (now.screenWidthDp > now.screenHeightDp && now.smallestScreenWidthDp < 600 && bar > 30 * getResources().getDisplayMetrics().density)
      return Insets.of(reported.left, top, reported.right + bar, 0);
    return Insets.of(reported.left, top, reported.right, bar);
  }

  /** A home screen has nowhere further back to go, so this never ends the activity. */
  @Override public void onBackPressed() { launcher.back(); }

  @Override public boolean dispatchKeyEvent(KeyEvent e) {
    if (e.getKeyCode() != KeyEvent.KEYCODE_HOME) return super.dispatchKeyEvent(e);
    if (e.getAction() == KeyEvent.ACTION_UP) { launcher.dropShade(); launcher.backHome(); launcher.install.back(); }
    return true;
  }

  /** The user asked for something, which outdates the message. */
  void requested() { asked = true; dismissMessage(); }
  void dismissMessage() { message = ""; launcher.message(""); }

  // --- the catalog

  private String seen = "", trouble = "";
  private long shade = -1; // -1: nothing read yet

  /** capdroid writes a byte to this pipe when the catalog has changed, so that nobody waits for the next look at it. */
  private void listen(File bell, Path file) {
    if (!bell.exists()) return;
    try (FileInputStream in = new FileInputStream(bell)) {
      while (in.read() >= 0) watcher.execute(() -> look(file));
    } catch (Exception e) { Log.w(TAG, "no bell: " + e); } // or this activity has ended
  }

  /** Runs when the bell rings, and now and then or ten times a second without one, so it reads the file only if it is another one than last time. */
  private void look(Path file) {
    try {
      BasicFileAttributes a = Files.readAttributes(file, BasicFileAttributes.class);
      String stamp = a.fileKey() + " " + a.lastModifiedTime() + " " + a.size();
      if (stamp.equals(seen)) return;
      JSONObject json = new JSONObject(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
      seen = stamp;
      trouble = "";
      pull(json.optJSONObject("shade"));
      JSONObject install = json.optJSONObject("install");
      worker.execute(() -> {
        try { installing(install); } catch (Exception e) { Log.w(TAG, "cannot show the sheet: " + e); }
      });
      worker.execute(() -> {
        try { read(json); } catch (Exception e) { Log.w(TAG, "cannot use the catalog: " + e); }
      });
    } catch (Exception e) {
      if (!trouble.equals(e.toString())) Log.w(TAG, "cannot read the catalog: " + e);
      trouble = e.toString();
    }
  }

  /** A new number means that the user pulled the tray down over an open app, and 0 that they went elsewhere. */
  private void pull(JSONObject o) {
    long now = o == null ? Math.max(0, shade) : o.optLong("open");
    long before = shade;
    shade = now;
    if (before == -1 || now == before) return;
    if (now == 0) { ui.post(() -> { launcher.dropShade(); launcher.backHome(); }); return; }
    Bitmap picture = picture(o.optString("backdrop"));
    ui.post(() -> launcher.shadeOver(now, picture));
    Bitmap blurred = Look.blur(picture);
    ui.post(() -> launcher.shadeBlur(now, blurred));
  }

  private Bitmap picture(String path) {
    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inMutable = true;
    options.inScaled = false;
    Bitmap b = path.isEmpty() ? null : BitmapFactory.decodeFile(path, options);
    if (b == null) {
      b = Bitmap.createBitmap(8, 16, Bitmap.Config.ARGB_8888);
      b.eraseColor(0xFF121316);
      return b;
    }
    // Continue the app's colours over apksim's plain strips, as the window does.
    Canvas c = new Canvas(b);
    int w = b.getWidth(), h = b.getHeight(), top = 0, bottom = 0, most = h / 6;
    while (top < most && isStrip(b, top, 0xFF263238)) top++;
    while (bottom < most && isStrip(b, h - 1 - bottom, 0xFF37474F)) bottom++;
    Paint p = new Paint();
    if (top > 0) { p.setColor(b.getPixel(Math.min(12, w - 1), Math.min(h - 1, top + 3))); c.drawRect(0, 0, w, top, p); }
    if (bottom > 0) { p.setColor(b.getPixel(Math.min(12, w - 1), Math.max(0, h - bottom - 4))); c.drawRect(0, h - bottom, w, h, p); }
    b.prepareToDraw();
    return b;
  }

  private static boolean isStrip(Bitmap b, int y, int colour) {
    for (int x : new int[] {8, b.getWidth() / 3, b.getWidth() - 9}) {
      int c = b.getPixel(Math.max(0, x), Math.max(0, y));
      if (Math.abs(Color.red(c) - Color.red(colour)) > 3 || Math.abs(Color.green(c) - Color.green(colour)) > 3
          || Math.abs(Color.blue(c) - Color.blue(colour)) > 3) return false;
    }
    return true;
  }

  // The rest runs on the worker.
  private final Map<String, App.Info> infos = new HashMap<>();
  private final Map<String, Bitmap> smallIcons = new HashMap<>();
  private final Set<String> named = new HashSet<>(); // told to apkbox already

  private String installs = "";
  private final Map<String, App.Info> offered = new HashMap<>(); // the APKs of the sheet, which are gone after it
  private Bitmap below;

  private void installing(JSONObject o) throws JSONException {
    if (String.valueOf(o).equals(installs)) return;
    installs = String.valueOf(o);
    if (o == null) {
      offered.clear();
      below = null;
      ui.post(() -> { sheet = null; launcher.installing(null, false); });
      return;
    }
    String asker = "", from = o.optString("asker") + "/", path = o.optString("backdrop");
    for (App app : known.values()) if (app.id.startsWith(from)) asker = app.label();
    Install.State now = Install.read(o, asker, apk -> offered.computeIfAbsent(apk, this::inspect), this);
    now.over = !path.isEmpty();
    if (now.over && below == null) below = picture(path);
    now.backdrop = below;
    ui.post(() -> { sheet = now; launcher.installing(now, false); });
  }

  private final Map<String, App> known = new HashMap<>();
  private final Map<String, Bitmap> pictures = new HashMap<>();
  private final Set<String> widePictures = new HashSet<>();

  private void read(JSONObject json) throws JSONException {
    List<App> found = new ArrayList<>();
    Map<String, App> byId = new HashMap<>();
    JSONArray list = json.getJSONArray("apps");
    for (int i = 0; i < list.length(); i++) {
      JSONObject o = list.getJSONObject(i);
      App.Info info = infos.computeIfAbsent(o.getString("apk"), this::inspect);
      if (info.label == null) continue;
      String id = o.getString("id");
      boolean running = "running".equals(o.optString("state"));
      App app = known.get(id);
      if (app == null || app.info != info) { saveIcon(id, info); String apk = o.getString("apk"); worker.execute(() -> saveSplash(id, apk)); }
      boolean used = "used".equals(o.optString("window"));
      String managed = o.optString("managedActivity", null);
      if (app == null || app.info != info || app.running != running || app.used != used || !java.util.Objects.equals(app.managedActivity, managed)) {
        known.put(id, app = new App(id, info, running));
        app.used = used;
        app.managedActivity = managed;
      }
      found.add(app);
      byId.put(app.id, app);
      if (named.add(app.id + " " + info.label)) Log.i(TAG, "NAME " + app.id + " " + info.label);
    }
    found.sort((a, b) -> a.label().compareToIgnoreCase(b.label()));

    List<App.Note> told = new ArrayList<>();
    Set<String> paths = new HashSet<>();
    JSONArray from = json.optJSONArray("notifications");
    for (int i = 0; from != null && i < from.length(); i++) {
      JSONObject o = from.getJSONObject(i);
      App.Note n = new App.Note();
      n.app = byId.get(o.optString("app"));
      if (n.app == null) continue;
      n.id = o.getString("id");
      n.title = o.optString("title").trim();
      n.text = o.optString("text").trim();
      n.when = o.optLong("when");
      n.ongoing = o.optBoolean("ongoing");
      n.silent = o.optBoolean("silent");
      n.icon = smallIcon(o.optString("icon"));
      JSONObject progress = o.optJSONObject("progress");
      if (progress != null) {
        double max = progress.optDouble("max", 0);
        n.busy = progress.optBoolean("busy");
        if (max > 0) n.progress = (float) Math.max(0, Math.min(1, progress.optDouble("now", 0) / max));
      }
      JSONArray actions = o.optJSONArray("actions");
      n.actions = new App.Action[actions == null ? 0 : Math.min(3, actions.length())];
      for (int j = 0; j < n.actions.length; j++) {
        JSONObject button = actions.getJSONObject(j);
        App.Action a = n.actions[j] = new App.Action();
        a.title = button.optString("title").trim();
        a.reply = button.optBoolean("reply");
        a.screen = button.optBoolean("screen");
      }
      String path = o.optString("picture");
      if (!path.isEmpty()) {
        paths.add(path);
        n.picture = pictures.computeIfAbsent(path, this::notePicture);
        n.wide = widePictures.contains(path);
      }
      told.add(n);
    }
    pictures.keySet().retainAll(paths);
    widePictures.retainAll(paths);
    JSONObject settings = json.optJSONObject("quick");
    JSONObject q = settings == null ? new JSONObject() : settings;
    List<String> sizes = new ArrayList<>();
    JSONArray names = q.optJSONArray("sizes");
    for (int i = 0; names != null && i < names.length(); i++) sizes.add(names.optString(i));
    String text = json.optString("message");
    ui.post(() -> {
      apps = found;
      notes = told;
      loaded = true;
      quick.dark.tell(q.has("dark") ? q.optBoolean("dark") ? 1 : 0 : -1);
      quick.volume.tell(q.has("volume") ? Math.max(0, Math.min(100, q.optInt("volume"))) : -1);
      if (quick.volume.exists()) { // the volume keys start from here on the home screen
        android.media.AudioManager audio = getSystemService(android.media.AudioManager.class);
        int music = android.media.AudioManager.STREAM_MUSIC, loud = Math.round(quick.volume.value() * audio.getStreamMaxVolume(music) / 100f);
        if (audio.getStreamVolume(music) != loud) audio.setStreamVolume(music, loud, 0);
      }
      quick.size.tell(q.has("size") ? q.optInt("size") : -1);
      quick.sizes = sizes;
      quick.rotate = q.optBoolean("rotate");
      launcher.bind(apps, notes, true);
      launcher.quickTold();
      if (!text.equals(lastMessage) || asked && !text.isEmpty()) {
        message = text;
        launcher.message(text);
      }
      if (!text.equals(lastMessage) || !text.isEmpty()) asked = false;
      lastMessage = text;
    });
  }

  /** A picture of a notification, no larger than it can be shown. */
  private Bitmap notePicture(String path) {
    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inScaled = false;
    options.inJustDecodeBounds = true;
    BitmapFactory.decodeFile(path, options);
    if (options.outWidth >= 240) widePictures.add(path);
    options.inSampleSize = 1;
    while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 1400) options.inSampleSize *= 2;
    options.inJustDecodeBounds = false;
    return BitmapFactory.decodeFile(path, options);
  }

  // --- copies for capdroid

  private void saveIcon(String id, App.Info info) {
    if (icons == null) return;
    save(Bitmap.createScaledBitmap(info.icon, 144, 144, true), id.replace('/', '_') + ".png", Bitmap.CompressFormat.PNG);
  }

  /** What to show while the app starts. It is made once for each version of the app. */
  private void saveSplash(String id, String apk) {
    if (icons == null) return;
    String name = id.replace('/', '_'), stamp = Splashes.VERSION + " " + apk + " " + new File(apk).lastModified();
    Path file = new File(icons, name + ".splash.json").toPath();
    try {
      if (Files.exists(file) && stamp.equals(new JSONObject(new String(Files.readAllBytes(file), StandardCharsets.UTF_8)).optString("of"))) return;
      PackageManager pm = getPackageManager();
      PackageInfo p = pm.getPackageArchiveInfo(apk, PackageManager.GET_ACTIVITIES);
      if (p == null || p.applicationInfo == null) return;
      p.applicationInfo.sourceDir = p.applicationInfo.publicSourceDir = apk;
      android.graphics.drawable.Drawable icon = p.applicationInfo.icon == 0 ? null : p.applicationInfo.loadIcon(pm);
      String label = String.valueOf(p.applicationInfo.loadLabel(pm));
      JSONObject splash = new Splashes(pm.getResourcesForApplication(p.applicationInfo), p, icon, label)
          .make(name, (b, to) -> save(b, to, Bitmap.CompressFormat.PNG)).put("of", stamp);
      Path part = new File(icons, "." + name + ".splash.part").toPath();
      Files.write(part, splash.toString().getBytes(StandardCharsets.UTF_8));
      Files.move(part, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    } catch (Exception | LinkageError e) { Log.w(TAG, "no splash for " + id + ": " + e, e); } // it gets a plain one
  }

  void saveWallpaper(Bitmap wallpaper) {
    if (icons != null) worker.execute(() -> save(wallpaper, "wallpaper.jpg", Bitmap.CompressFormat.JPEG));
  }

  /** Write it beside its place first, so that nobody ever reads half a file. */
  private void save(Bitmap b, String name, Bitmap.CompressFormat format) {
    File part = new File(icons, "." + name + ".part");
    try {
      try (java.io.OutputStream out = Files.newOutputStream(part.toPath())) { b.compress(format, 92, out); }
      Files.move(part.toPath(), new File(icons, name).toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    } catch (java.io.IOException e) { Log.w(TAG, "cannot write " + name + ": " + e); }
  }

  private Bitmap smallIcon(String path) {
    if (path.isEmpty()) return null;
    File file = new File(path);
    return smallIcons.computeIfAbsent(path + " " + file.lastModified(), k -> BitmapFactory.decodeFile(path));
  }

  private App.Info inspect(String apk) {
    App.Info info = new App.Info();
    PackageManager pm = getPackageManager();
    PackageInfo p = pm.getPackageArchiveInfo(apk, PackageManager.GET_INSTRUMENTATION);
    boolean isTest = p != null && p.instrumentation != null && p.instrumentation.length > 0;
    if (p == null || p.applicationInfo == null || isTest) return info;
    p.applicationInfo.sourceDir = apk;
    p.applicationInfo.publicSourceDir = apk;
    info.label = String.valueOf(p.applicationInfo.loadLabel(pm)).replace('\n', ' ');
    Icons.bake(info, p.applicationInfo.icon == 0 ? null : p.applicationInfo.loadIcon(pm));
    return info;
  }
}
