package dev.apkbox.home;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import org.json.JSONObject;

/** The phone's settings. Every page is an activity of its own, so that an app that opens one gets its result when the user goes back. */
public class SettingsActivity extends Activity {
  private static final String PAGE = "page", APP = "app", WHAT = "what";
  private static final String PIN = "m 12 21 c 6 14.5 5.5 12 5.5 9.5 c 5.5 5.8 8.4 3 12 3 c 15.6 3 18.5 5.8 18.5 9.5 c 18.5 12 18 14.5 12 21 o 12 9.5 2.2",
      GLOBE = "o 12 12 8.5 m 3.5 12 l 20.5 12 m 12 3.5 c 8 8 8 16 12 20.5 m 12 3.5 c 16 8 16 16 12 20.5",
      SUN = "o 12 12 4 m 12 3 l 12 4.5 m 12 19.5 l 12 21 m 3 12 l 4.5 12 m 19.5 12 l 21 12 m 5.6 5.6 l 6.7 6.7 m 17.3 17.3 l 18.4 18.4 m 18.4 5.6 l 17.3 6.7 m 6.7 17.3 l 5.6 18.4",
      BATTERY = "m 9 5 l 9 3 l 15 3 l 15 5 m 7 5 l 17 5 l 17 21 l 7 21 l 7 5 m 12.8 9 l 10 13.5 l 14 13.5 l 11.2 17.5",
      KEY = "o 8 12 3.5 m 11.5 12 l 20 12 l 20 15.5 m 16 12 l 16 14.5",
      INFO = "o 12 12 8.5 m 12 11 l 12 16.5 m 12 7.6 l 12 7.7",
      FINGER = "m 6 17 c 7 14 7 12 7 11 c 7 8 9 6 12 6 c 15 6 17 8 17 11 c 17 14 16.7 16 16 18.5 m 9.5 19.5 c 10.5 16.5 10.5 14 10.5 11.5 c 10.5 9 13.5 9 13.5 11.5 c 13.5 15 13 17.5 12.3 20 m 6 6.5 c 9 2.7 15 2.7 18 6.5",
      LETTERS = "m 3 18 l 8 5 l 13 18 m 4.6 14 l 11.4 14 m 14 18 l 17.5 9.5 l 21 18 m 15.2 15.2 l 19.8 15.2";
  /** What an app may do beyond its permissions: Android's name for it, the title, and the page's explanation. */
  private static final String[][] SPECIAL = {
      {"SYSTEM_ALERT_WINDOW", "Display over other apps", "Allow display over other apps", "This app can show something on top of other apps you\u2019re using."},
      {"MANAGE_EXTERNAL_STORAGE", "All files access", "Allow access to manage all files", "This app can read, change and delete all files on this device, without asking you."},
      {"WRITE_SETTINGS", "Modify system settings", "Allow modifying system settings", "This app can change the phone\u2019s settings."},
      {"REQUEST_INSTALL_PACKAGES", "Install unknown apps", "Allow from this source", "This app can offer you other apps to install. The phone asks you each time."},
      {"SCHEDULE_EXACT_ALARM", "Alarms and reminders", "Allow setting alarms and reminders", "This app can set alarms for an exact time, and runs then."},
      {"MANAGE_MEDIA", "Media management", "Allow app to manage media", "This app can change or delete photos and videos of other apps without asking you."}};
  private static final String[] LANGUAGES = {"en-US", "en-GB", "en-IN", "ar-EG", "bn-BD", "cs-CZ", "da-DK", "de-DE", "el-GR", "es-ES", "es-MX", "fa-IR", "fi-FI", "fr-FR", "he-IL", "hi-IN", "hu-HU",
      "id-ID", "it-IT", "ja-JP", "ko-KR", "nb-NO", "nl-NL", "pl-PL", "pt-BR", "pt-PT", "ro-RO", "ru-RU", "sv-SE", "ta-IN", "te-IN", "th-TH", "tr-TR", "uk-UA", "vi-VN", "zh-CN", "zh-TW"};
  private static final float[] SIZES = {0.85f, 1, 1.15f, 1.3f, 1.5f, 1.8f, 2};

  private String page, name, id, what, note; // name: the package that the page is about; id: apkbox's name for it
  private Look look;
  private LinearLayout list, card;
  private JSONObject phone = new JSONObject();  // how everything is, as apkbox says
  private JSONObject sizes;
  private int scrolled;
  private ScrollView scroll;
  private boolean first = true;

  @Override @SuppressWarnings("deprecation") protected void onCreate(Bundle state) {
    super.onCreate(state);
    requestWindowFeature(Window.FEATURE_NO_TITLE);
    Intent it = getIntent();
    page = it.getStringExtra(PAGE);
    name = it.getStringExtra(APP);
    what = it.getStringExtra(WHAT);
    if (page == null) from(it);
    id = name == null ? null : Board.apps().get(name);
    if (name != null && id == null) {   // not an app that has settings here
      if (page.equals("battery-ask")) { finish(); return; }
      name = null;
      page = "apps";
    }
    if (page.equals("battery-ask")) { askBattery(); return; }
    getWindow().setDecorFitsSystemWindows(false);
    getWindow().setStatusBarColor(Color.TRANSPARENT);
    getWindow().setNavigationBarColor(Color.TRANSPARENT);
    draw();
  }

  @Override protected void onResume() {
    super.onResume();
    if (list == null) return;
    if (name != null && !Board.apps().containsKey(name)) { finish(); return; } // it was uninstalled
    if (!first) draw();
    first = false;
    refresh();
  }

  @Override public void onConfigurationChanged(Configuration now) {
    super.onConfigurationChanged(now);
    if (list != null) draw();
  }

  // Which page

  private static final Map<String, String> PAGES = new HashMap<>();
  static {
    for (String[] each : new String[][] {
        {"app", "APPLICATION_DETAILS_SETTINGS APP_LOCALE_SETTINGS APP_OPEN_BY_DEFAULT_SETTINGS USAGE_ACCESS_SETTINGS IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS"},
        {"apps", "APPLICATION_SETTINGS MANAGE_APPLICATIONS_SETTINGS MANAGE_ALL_APPLICATIONS_SETTINGS INTERNAL_STORAGE_SETTINGS MEMORY_CARD_SETTINGS STORAGE_VOLUME_ACCESS_SETTINGS"},
        {"app-notes", "APP_NOTIFICATION_SETTINGS CHANNEL_NOTIFICATION_SETTINGS APP_NOTIFICATION_BUBBLE_SETTINGS APP_NOTIFICATION_PROMOTION_SETTINGS MANAGE_APP_USE_FULL_SCREEN_INTENT"},
        {"notes", "NOTIFICATION_SETTINGS ALL_APPS_NOTIFICATION_SETTINGS NOTIFICATION_HISTORY"},
        {"location", "LOCATION_SOURCE_SETTINGS LOCATION_SCANNING_SETTINGS"},
        {"language", "LOCALE_SETTINGS REGIONAL_PREFERENCES_SETTINGS REGION_SETTINGS"},
        {"display", "DISPLAY_SETTINGS DARK_THEME_SETTINGS NIGHT_DISPLAY_SETTINGS TEXT_READING_SETTINGS AUTO_ROTATE_SETTINGS"},
        {"battery", "IGNORE_BATTERY_OPTIMIZATION_SETTINGS BATTERY_SAVER_SETTINGS"},
        {"battery-ask", "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"},
        {"fingerprint", "BIOMETRIC_ENROLL FINGERPRINT_ENROLL"},
        {"about", "DEVICE_INFO_SETTINGS SYSTEM_UPDATE_SETTINGS APPLICATION_DEVELOPMENT_SETTINGS"},
        {"special MANAGE_EXTERNAL_STORAGE", "MANAGE_ALL_FILES_ACCESS_PERMISSION MANAGE_APP_ALL_FILES_ACCESS_PERMISSION"},
        {"special SYSTEM_ALERT_WINDOW", "action.MANAGE_OVERLAY_PERMISSION"},
        {"special WRITE_SETTINGS", "action.MANAGE_WRITE_SETTINGS"},
        {"special REQUEST_INSTALL_PACKAGES", "MANAGE_UNKNOWN_APP_SOURCES"},
        {"special SCHEDULE_EXACT_ALARM", "REQUEST_SCHEDULE_EXACT_ALARM"},
        {"special MANAGE_MEDIA", "REQUEST_MANAGE_MEDIA"}}) for (String action : each[1].split(" ")) PAGES.put("android.settings." + action, each[0]);
  }

  /** Another app, or the launcher, opened this. */
  @SuppressWarnings("deprecation")
  private void from(Intent it) {
    String action = it.getAction() == null ? "" : it.getAction();
    String[] to = PAGES.getOrDefault(action, "main").split(" ");
    page = to[0];
    what = to.length > 1 ? to[1] : null;
    Uri data = it.getData();
    name = data != null && "package".equals(data.getScheme()) ? data.getSchemeSpecificPart() : page.equals("app-notes") ? it.getStringExtra(Settings.EXTRA_APP_PACKAGE) : null;
    if (name == null && page.startsWith("app") && !page.equals("apps")) page = page.equals("app") ? "apps" : "notes";
    if (page.equals("fingerprint") && action.endsWith("ENROLL")) page = "main";
    if (action.contains("INPUT_METHOD") || action.contains("KEYBOARD")) page = "keyboard";
    if (!page.equals("main")) return;
    // For what this phone does not have, or takes from the Mac, the first page says so.
    note = action.matches(".*(WIFI|WIRELESS|DATA_|NETWORK|INTERNET|AIRPLANE|APN).*") ? "The phone uses this Mac\u2019s internet connection."
        : action.contains("BLUETOOTH") ? "This phone has no Bluetooth." : action.contains("NFC") ? "This phone has no NFC."
        : action.contains("DATE") ? "The phone has this Mac\u2019s date, time and time zone." : action.matches(".*(SOUND|VOLUME).*") ? "The volume is in the quick settings: pull down from the top of the screen."
        : action.contains("INPUT_METHOD") || action.contains("KEYBOARD") ? null
        : action.isEmpty() || action.equals(Intent.ACTION_MAIN) || action.equals(Settings.ACTION_SETTINGS) ? null : "This phone does not have the setting that was asked for.";
  }

  private void go(String to, String app, String what) {
    startActivity(new Intent(this, SettingsActivity.class).putExtra(PAGE, to).putExtra(APP, app).putExtra(WHAT, what));
  }

  private void refresh() {
    Board.ask(Board.wish("settings", true), now -> {
      if (now == null || now.toString().equals(phone.toString()) || isDestroyed()) return;
      phone = now;
      draw();
    });
    if (page.equals("storage") || page.equals("app")) Board.ask(Board.wish("sizes", id), now -> {
      if (now == null || isDestroyed()) return;
      sizes = now;
      draw();
    });
  }

  /** Has capdroid do something, and shows how it is then. */
  private void tell(Object... wish) { Board.ask(Board.wish(wish), done -> { if (!isDestroyed()) { draw(); refresh(); } }); }

  // Drawing

  private void draw() {
    boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    look = new Look(this, 0, night);
    if (scroll != null) scrolled = scroll.getScrollY();
    LinearLayout all = column();
    all.setBackgroundColor(look.surface);
    LinearLayout bar = new LinearLayout(this);
    bar.setGravity(Gravity.CENTER_VERTICAL);
    boolean root = page.equals("main") && isTaskRoot();
    if (!root) {
      ImageView back = glyph(Glyph.BACK, look.onSurface, 24);
      back.setPadding(look.dp(12), look.dp(12), look.dp(12), look.dp(12));
      back.setContentDescription("Back");
      back.setBackground(new RippleDrawable(ColorStateList.valueOf(Look.alpha(look.onSurface, .12f)), null, look.round(Color.WHITE, 24)));
      back.setOnClickListener(v -> finish());
      bar.addView(back, new LinearLayout.LayoutParams(look.dp(48), look.dp(48)));
    }
    TextView title = look.text(this, root ? 32 : 22, look.onSurface, Look.REGULAR);
    title.setText(title());
    title.setAccessibilityHeading(true);
    title.setPadding(look.dp(root ? 24 : 8), look.dp(root ? 24 : 0), look.dp(16), look.dp(root ? 12 : 0));
    bar.addView(title);
    bar.setPadding(look.dp(4), look.dp(8), 0, look.dp(8));
    all.addView(bar, new LinearLayout.LayoutParams(-1, -2));
    setTitle(title());
    list = column();
    list.setPadding(look.dp(16), 0, look.dp(16), look.dp(24));
    card = null;
    fill();
    scroll = new ScrollView(this);
    scroll.setVerticalScrollBarEnabled(false);
    scroll.setClipToPadding(false);
    scroll.addView(list);
    all.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    all.setOnApplyWindowInsetsListener((v, in) -> {
      Insets bars = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()), keys = in.getInsets(WindowInsets.Type.ime());
      int width = getResources().getDisplayMetrics().widthPixels, side = Math.max(0, (width - bars.left - bars.right - look.dp(680)) / 2);
      all.setPadding(bars.left + side, bars.top, bars.right + side, 0);
      scroll.setPadding(0, 0, 0, Math.max(bars.bottom, keys.bottom));
      return in;
    });
    setContentView(all);
    int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
    getWindow().getInsetsController().setSystemBarsAppearance(night ? 0 : light, light);
    int to = scrolled;
    scroll.post(() -> scroll.scrollTo(0, to));
  }

  private String title() {
    switch (page) {
      case "main": return "Settings";
      case "apps": return "Apps";
      case "app": return "App info";
      case "permissions": return "App permissions";
      case "permission": return what + " permission";
      case "app-notes":
      case "notes": return "Notifications";
      case "storage": return "Storage";
      case "special": return special()[1];
      case "specials": return "Special app access";
      case "battery": return "Battery use in the background";
      case "display": return "Display";
      case "location": return "Location";
      case "language": return "Language";
      case "fingerprint": return "Fingerprint";
      case "keyboard": return "Keyboard";
      case "about": return "About phone";
      default: return "";
    }
  }

  private void fill() {
    switch (page) {
      case "main": main(); break;
      case "apps": apps(app -> "", app -> go("app", app.packageName, null), app -> true); break;
      case "app": app(); break;
      case "permissions": permissions(); break;
      case "permission": permission(); break;
      case "notes": notes(); break;
      case "app-notes": appNotes(); break;
      case "storage": storage(); break;
      case "special": special(special()); break;
      case "specials": for (String[] each : SPECIAL) row(null, each[1], null, () -> go("special", null, each[0])); break;
      case "battery": battery(); break;
      case "display": display(); break;
      case "location": location(); break;
      case "language": language(); break;
      case "fingerprint":
        toggle(FINGER, "Fingerprint sensor", "Apps notice the next time they open", phone.optBoolean("fingerprint"), phone.has("fingerprint"), on -> tell("fingerprint", on));
        break;
      case "keyboard":
        toggle(KEY, "Gboard", "The on-screen keyboard. Apps notice the next time they open. This Mac's keyboard still types.", phone.optBoolean("gboard"), phone.has("gboard"), on -> tell("gboard", on));
        break;
      default: about();
    }
  }

  // The pages

  private void main() {
    if (note != null) {
      card(null);
      row(INFO, note, null, null);
    }
    card(null);
    row(Glyph.APPS, "Apps", "Permissions, storage, uninstall", () -> go("apps", null, null));
    row(Glyph.BELL, "Notifications", "Which apps may send them", () -> go("notes", null, null));
    row(KEY, "Special app access", "Other apps, files, alarms", () -> go("specials", null, null));
    row(BATTERY, "Battery", "Which apps may always run in the background", () -> go("battery", null, null));
    card(null);
    row(SUN, "Display", "Dark theme, text size" + (phone.has("sizes") ? ", screen size" : ""), () -> go("display", null, null));
    row(PIN, "Location", place(), () -> go("location", null, null));
    row(GLOBE, "Language", languageName(phone.optString("language", "en-US")), () -> go("language", null, null));
    if (phone.has("fingerprint")) row(FINGER, "Fingerprint", phone.optBoolean("fingerprint") ? "On" : "Off", () -> go("fingerprint", null, null));
    if (phone.has("gboard")) row(KEY, "Keyboard", phone.optBoolean("gboard") ? "Gboard" : "Off", () -> go("keyboard", null, null));
    card(null);
    row(INFO, "About phone", "Android " + Build.VERSION.RELEASE, () -> go("about", null, null));
  }

  private interface Says { String of(PackageInfo app); }
  private interface Is { boolean it(PackageInfo app); }

  /** All apps, or some, by name. */
  private void apps(Says says, Consumer<PackageInfo> open, Is wanted) {
    PackageManager packages = getPackageManager();
    List<PackageInfo> all = new ArrayList<>();
    Map<PackageInfo, String> names = new HashMap<>();
    for (String each : Board.apps().keySet()) {
      try {
        PackageInfo info = packages.getPackageInfo(each, PackageManager.GET_PERMISSIONS);
        if (!wanted.it(info)) continue;
        all.add(info);
        names.put(info, info.applicationInfo.loadLabel(packages).toString());
      } catch (PackageManager.NameNotFoundException e) {
        // being installed or removed just now
      }
    }
    all.sort((a, b) -> names.get(a).compareToIgnoreCase(names.get(b)));
    card(null);
    for (PackageInfo each : all) {
      LinearLayout row = row(null, names.get(each), says.of(each), () -> open.accept(each));
      ImageView icon = new ImageView(this);
      icon(each, icon);
      LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(look.dp(40), look.dp(40));
      at.setMarginEnd(look.dp(16));
      row.addView(icon, 0, at);
    }
    if (all.isEmpty()) row(null, "No apps", null, null);
  }

  private static final Map<String, android.graphics.Bitmap> icons = new HashMap<>();

  private void icon(PackageInfo app, ImageView in) {
    String key = app.packageName + app.lastUpdateTime;
    android.graphics.Bitmap known = icons.get(key);
    if (known != null) { in.setImageBitmap(known); return; }
    new Thread(() -> {
      App.Info info = new App.Info();
      info.label = app.applicationInfo.loadLabel(getPackageManager()).toString();
      Drawable own = app.applicationInfo.icon == 0 ? null : app.applicationInfo.loadIcon(getPackageManager());
      Icons.bake(info, own);
      runOnUiThread(() -> { icons.put(key, info.icon); in.setImageBitmap(info.icon); });
    }).start();
  }

  private PackageInfo info() {
    try {
      return getPackageManager().getPackageInfo(name, PackageManager.GET_PERMISSIONS);
    } catch (PackageManager.NameNotFoundException e) {
      return null;
    }
  }

  private String label(PackageInfo app) { return app.applicationInfo.loadLabel(getPackageManager()).toString(); }
  private boolean old(PackageInfo app) { return app.applicationInfo.targetSdkVersion < 23; }

  /** The app's icon and name, above a page about it. */
  private void head(PackageInfo app) {
    LinearLayout head = column();
    head.setGravity(Gravity.CENTER_HORIZONTAL);
    head.setPadding(0, 0, 0, look.dp(8));
    ImageView icon = new ImageView(this);
    icon(app, icon);
    head.addView(icon, new LinearLayout.LayoutParams(look.dp(72), look.dp(72)));
    TextView words = look.text(this, 22, look.onSurface, Look.REGULAR);
    words.setText(label(app));
    words.setGravity(Gravity.CENTER);
    words.setPadding(0, look.dp(10), 0, look.dp(6));
    head.addView(words);
    list.addView(head);
  }

  private void app() {
    PackageInfo app = info();
    if (app == null) { finish(); return; }
    Map<String, String> choices = Board.choices(id);
    head(app);
    LinearLayout buttons = new LinearLayout(this);
    Intent opens = getPackageManager().getLaunchIntentForPackage(name);
    boolean runs = Board.strings(phone.optJSONArray("running")).contains(id);
    button(buttons, Glyph.OPEN, "Open", opens != null, () -> startActivity(opens));
    button(buttons, Glyph.BIN, "Uninstall", true, () -> startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + name)))); // the installer asks
    button(buttons, Glyph.REMOVE, "Force stop", runs, () -> confirm("Force stop?", "If you force stop an app, it may misbehave.", "OK", () -> tell("stop", id)));
    list.addView(buttons, new LinearLayout.LayoutParams(-1, -2));
    card(null);
    row(null, "Notifications", notes(app, choices) ? "On" : "Off", () -> go("app-notes", name, null));
    List<String> has = new ArrayList<>();
    for (Group each : Group.of(getPackageManager(), app, choices)) if (each.allowed()) has.add(each.name);
    row(null, "Permissions", has.isEmpty() ? "No permissions allowed" : String.join(", ", has), () -> go("permissions", name, null));
    row(null, "Storage", sizes == null ? " " : size("app", "data", "cache") + " used", () -> go("storage", name, null));
    row(null, "Battery", always(choices) ? "Always runs in the background" : "Optimized", () -> go("battery", name, null));
    boolean started = false;
    for (String[] each : SPECIAL) {
      if (!declares(app, each[0])) continue;
      if (!started) card("Special access");
      started = true;
      row(null, each[1], special(choices, each[0]) ? "Allowed" : "Not allowed", () -> go("special", name, each[0]));
    }
    card(null);
    row(null, "Version", app.versionName == null ? "" + app.getLongVersionCode() : app.versionName, null);
    row(null, "Package", name, null);
  }

  private String size(String... parts) {
    long all = 0;
    for (String each : parts) all += sizes.optLong(each);
    return Formatter.formatFileSize(this, all);
  }

  private void storage() {
    head(info());
    card("Space used");
    for (String[] each : new String[][] {{"App size", "app"}, {"User data", "data"}, {"Cache", "cache"}}) row(null, each[0], sizes == null ? " " : size(each[1]), null);
    if (sizes != null) row(null, "Total", size("app", "data", "cache"), null);
    LinearLayout buttons = new LinearLayout(this);
    button(buttons, Glyph.BIN, "Clear storage", sizes != null, () -> confirm("Delete app data?",
        "This app\u2019s data, including files and settings, will be permanently deleted from this device.", "Delete", () -> clear("data")));
    button(buttons, Glyph.CLOSE, "Clear cache", sizes != null && sizes.optLong("cache") > 0, () -> clear("cache"));
    LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-1, -2);
    at.topMargin = look.dp(12);
    list.addView(buttons, at);
  }

  private void clear(String which) { tell("clear", id, "what", which); }

  // Permissions

  private void permissions() {
    PackageInfo app = info();
    if (app == null) { finish(); return; }
    head(app);
    List<Group> all = Group.of(getPackageManager(), app, Board.choices(id));
    for (boolean allowed : new boolean[] {true, false}) {
      card(allowed ? "Allowed" : "Not allowed");
      boolean none = true;
      for (Group each : all) {
        if (each.allowed() != allowed) continue;
        none = false;
        LinearLayout row = row(null, each.name, each.says().equals(allowed ? "Allowed" : "Not allowed") ? null : each.says(), () -> go("permission", name, each.name));
        ImageView icon = new ImageView(this);
        int found = each.picture == null ? 0 : Resources.getSystem().getIdentifier("perm_group_" + each.picture, "drawable", "android");
        icon.setImageDrawable(found == 0 ? new Glyph(KEY, look.onVariant, look.dp(24)) : getDrawable(found));
        icon.setImageTintList(ColorStateList.valueOf(look.onVariant));
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(look.dp(24), look.dp(24));
        at.setMarginEnd(look.dp(16));
        row.addView(icon, 0, at);
      }
      if (none) row(null, allowed ? "No permissions allowed" : "No permissions denied", null, null);
    }
  }

  private void permission() {
    PackageInfo app = info();
    Group it = null;
    if (app != null) for (Group each : Group.of(getPackageManager(), app, Board.choices(id))) if (each.name.equals(what)) it = each;
    if (it == null) { finish(); return; }
    Group group = it;
    head(app);
    card(what + " access for this app");
    boolean on = group.allowed(), always = group.isLocation() && group.has(Group.ALWAYS), asks = !on && !group.refused() || group.once();
    if (group.isLocation() && group.permissions.contains(Group.ALWAYS)) choice("Allow all the time", always, () -> set(group, "granted", true));
    if (group.whileUsed()) {
      choice("Allow only while using the app", on && !always && !group.once(), () -> set(group, "granted", false));
      choice("Ask every time", asks, () -> set(group, "ask", false));
    } else {
      if (group.some()) choice("Allow limited access", true, () -> {});
      choice(group.isPhotos() ? "Always allow all" : "Allow", on && !group.some(), () -> set(group, "granted", false));
    }
    choice("Don\u2019t allow", group.whileUsed() ? !on && !asks : !on, () -> set(group, "denied", false));
    if (!group.isLocation() || !on || !group.permissions.contains(Group.FINE) || !group.permissions.contains(Group.COARSE)) return;
    card(null);
    toggle(null, "Use precise location", "When precise location is off, apps can access your approximate location", group.has(Group.FINE), true,
        now -> tell("permit", id, "permission", Group.FINE, "state", now ? "granted" : "denied"));
  }

  private void set(Group group, String how, boolean always) {
    boolean exact = !group.allowed() || group.has(Group.FINE);  // stays as it was
    List<Object[]> wishes = new ArrayList<>();
    for (String each : group.permissions) {
      String to = each.equals(Group.ALWAYS) && how.equals("granted") && !always ? "ask" : each.equals(Group.FINE) && !exact && how.equals("granted") ? "denied" : how;
      wishes.add(new Object[] {"permit", id, "permission", each, "state", to});
    }
    if (group.some() && !group.permissions.contains(Group.SOME)) wishes.add(new Object[] {"permit", id, "permission", Group.SOME, "state", how});
    Runnable all = () -> {
      for (int i = 0; i < wishes.size() - 1; i++) Board.ask(Board.wish(wishes.get(i)), done -> {});
      tell(wishes.get(wishes.size() - 1));
    };
    PackageInfo app = info();
    if (how.equals("granted") || app == null || !old(app)) all.run();
    else confirm("This app was designed for an older version of Android.", "Denying permission may cause it to no longer function as intended.", "Don\u2019t allow anyway", all);
  }

  // Notifications

  private boolean notes(PackageInfo app, Map<String, String> choices) {
    return (declares(app, "POST_NOTIFICATIONS") || app.applicationInfo.targetSdkVersion < 33) && !Group.choice(choices, Group.NOTES, false).matches("ask|denied|fixed");
  }

  private void notes() {
    apps(app -> notes(app, Board.choices(Board.apps().get(app.packageName))) ? "On" : "Off", app -> go("app-notes", app.packageName, null), app -> true);
  }

  private void appNotes() {
    PackageInfo app = info();
    if (app == null) { finish(); return; }
    head(app);
    card(null);
    boolean can = declares(app, "POST_NOTIFICATIONS") || app.applicationInfo.targetSdkVersion < 33;
    toggle(null, "All " + label(app) + " notifications", can ? null : "This app does not send notifications", notes(app, Board.choices(id)), can,
        on -> tell("permit", id, "permission", Group.NOTES, "state", on ? "granted" : "denied"));
  }

  // Special access, and the battery

  private static boolean declares(PackageInfo app, String permission) {
    return app.requestedPermissions != null && Arrays.asList(app.requestedPermissions).contains("android.permission." + permission);
  }
  private static boolean special(Map<String, String> choices, String permission) { return !"denied".equals(choices.get("android.permission." + permission)); }
  private String[] special() {
    for (String[] each : SPECIAL) if (each[0].equals(what)) return each;
    return SPECIAL[0];
  }

  private void special(String[] it) {
    if (name == null) {
      apps(app -> special(Board.choices(Board.apps().get(app.packageName)), it[0]) ? "Allowed" : "Not allowed", app -> go("special", app.packageName, it[0]), app -> declares(app, it[0]));
      return;
    }
    PackageInfo app = info();
    if (app == null) { finish(); return; }
    head(app);
    card(null);
    boolean asks = declares(app, it[0]), on = asks && special(Board.choices(id), it[0]);
    if (it[0].equals("REQUEST_INSTALL_PACKAGES")) setResult(on ? RESULT_OK : RESULT_CANCELED);
    toggle(null, it[2], asks ? null : "This app does not ask for it", on, asks, now -> tell("permit", id, "permission", "android.permission." + it[0], "state", now ? "granted" : "denied"));
    words(it[3]);
  }

  private static boolean always(Map<String, String> choices) { return "granted".equals(choices.get(Board.BATTERY)); }

  private void battery() {
    if (name == null) {
      apps(app -> always(Board.choices(Board.apps().get(app.packageName))) ? "Always runs in the background" : "Optimized", app -> go("battery", app.packageName, null), app -> true);
      return;
    }
    PackageInfo app = info();
    if (app == null) { finish(); return; }
    head(app);
    card(null);
    toggle(null, "Always run in the background", null, always(Board.choices(id)), true, on -> tell("permit", id, "permission", Board.BATTERY, "state", on ? "granted" : "ask"));
    words("The phone tells this to the app. It ends apps that do nothing either way.");
  }

  /** The question that an app may have the phone ask. */
  private void askBattery() {
    PackageInfo app = info();
    if (app == null || !declares(app, "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS") || always(Board.choices(id))) { finish(); return; }
    getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
    look = new Look(this, 0, (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES);
    getWindow().getDecorView().setBackgroundColor(look.surface);
    ask("Let app always run in background?", "Allowing " + label(app) + " to always run in the background may reduce battery life.\n\nYou can change this later from Settings > Apps.",
        "Allow", "Don\u2019t allow", () -> Board.ask(Board.wish("permit", id, "permission", Board.BATTERY, "state", "granted"), done -> {
          setResult(done == null ? RESULT_CANCELED : RESULT_OK);
          finish();
        }), this::finish);
  }

  // The phone itself

  private void display() {
    boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    card(null);
    toggle(Glyph.MOON, "Dark theme", null, night, phone.has("dark"), on -> tell("set", "SET_DARK", "id", on ? "on" : "off"));
    card("Text size");
    double now = phone.optDouble("fontScale", 1);
    String[] names = {"Small", "Default", "Large", "Larger", "Very large", "Huge", "Largest"};
    boolean listed = false;
    for (int i = 0; i < SIZES.length; i++) {
      String scale = String.format(Locale.ROOT, "%.2f", SIZES[i]);
      listed |= Math.abs(now - SIZES[i]) < .01;
      choice(names[i], Math.abs(now - SIZES[i]) < .01, () -> tell("set", "SET_TEXT_SIZE", "id", scale));
    }
    if (!listed) choice(Math.round(now * 100) + "%", true, () -> {});
    List<String> devices = Board.strings(phone.optJSONArray("sizes"));
    if (devices.isEmpty()) return;
    card("Screen size");
    for (int i = 0; i < devices.size(); i++) {
      String which = "" + i;
      choice(devices.get(i), phone.optInt("size") == i, () -> tell("set", "SET_SIZE", "id", which));
    }
  }

  private static String languageName(String tag) {
    Locale it = Locale.forLanguageTag(tag);
    String own = it.getDisplayName(it);
    return own.isEmpty() ? tag : own.substring(0, 1).toUpperCase(it) + own.substring(1);
  }

  private void language() {
    String now = phone.optString("language", "en-US");
    List<String> all = new ArrayList<>(Arrays.asList(LANGUAGES));
    if (!all.contains(now)) all.add(0, now);
    card("Language of the phone and its apps");
    for (String each : all) choice(languageName(each), each.equals(now), () -> { if (!each.equals(now)) tell("set", "SET_LANGUAGE", "id", each); });
  }

  private String place() {
    JSONObject it = phone.optJSONObject("location");
    return it == null ? "" : !it.optBoolean("on", true) ? "Off" : String.format(Locale.ROOT, "On, at %.4f, %.4f", it.optDouble("latitude"), it.optDouble("longitude"));
  }

  private void location() {
    JSONObject it = phone.optJSONObject("location");
    boolean on = it != null && it.optBoolean("on", true);
    card(null);
    toggle(PIN, "Use location", null, on, it != null, now -> tell("set", "SET_LOCATION", "id", now ? "on" : "off"));
    if (it == null) return;
    String at = String.format(Locale.ROOT, "%.4f, %.4f", it.optDouble("latitude"), it.optDouble("longitude"));
    row(null, "Where the phone is", at, () -> edit("Where the phone is", "Latitude, longitude", at, text -> {
      String[] parts = text.trim().split("[,\\s]+");
      try {
        double north = Double.parseDouble(parts[0]), east = Double.parseDouble(parts[1]);
        if (parts.length != 2 || Math.abs(north) > 90 || Math.abs(east) > 180) return false;
        tell("set", "SET_LOCATION", "id", north + "," + east);
        return true;
      } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
        return false;
      }
    }));
    words("Apps get this place, not where the Mac is.");
    card("Location access of apps");
    LinearLayout before = card;
    apps(app -> location(app).says(), app -> go("permission", app.packageName, "Location"), app -> location(app) != null);
    if (before.getChildCount() == 0) list.removeView(before);
  }

  private Group location(PackageInfo app) {
    for (Group each : Group.of(getPackageManager(), app, Board.choices(Board.apps().get(app.packageName)))) if (each.isLocation()) return each;
    return null;
  }

  private void about() {
    card(null);
    row(null, "Device name", "CapDroid", null);
    row(null, "Android version", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")", null);
    row(null, "Build", Build.DISPLAY, null);
    android.util.DisplayMetrics screen = getResources().getDisplayMetrics();
    row(null, "Screen", screen.widthPixels + " \u00d7 " + screen.heightPixels + ", " + screen.densityDpi + " dpi", null);
    row(null, "Google Play services", phone.optBoolean("microg") ? "microG" : "None", null);
    if (!phone.optString("adb").isEmpty()) row(null, "adb device", phone.optString("adb"), null);
  }

  // Pieces

  private LinearLayout column() {
    LinearLayout it = new LinearLayout(this);
    it.setOrientation(LinearLayout.VERTICAL);
    return it;
  }

  private ImageView glyph(String shape, int colour, int size) {
    ImageView it = new ImageView(this);
    it.setImageDrawable(new Glyph(shape, colour, look.dp(size)));
    return it;
  }

  /** The next rows go together, under a title or without one. */
  private void card(String title) {
    if (title != null) {
      TextView words = look.text(this, 14, look.primary, Look.MEDIUM);
      words.setText(title);
      words.setAccessibilityHeading(true);
      words.setPadding(look.dp(16), look.dp(20), look.dp(16), look.dp(4));
      list.addView(words);
    }
    card = column();
    card.setBackground(look.round(look.container, 22));
    card.setClipToOutline(true);
    LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-1, -2);
    at.topMargin = look.dp(title == null ? 14 : 6);
    list.addView(card, at);
  }

  private LinearLayout row(String glyph, String title, String says, Runnable open) {
    if (card == null) card(null);
    LinearLayout row = new LinearLayout(this), words = column();
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(look.dp(20), look.dp(12), look.dp(20), look.dp(12));
    row.setMinimumHeight(look.dp(56));
    if (glyph != null) {
      LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(look.dp(24), look.dp(24));
      at.setMarginEnd(look.dp(20));
      row.addView(glyph(glyph, look.onVariant, 24), at);
    }
    TextView top = look.text(this, 16, look.onSurface, Look.REGULAR);
    top.setText(title);
    words.addView(top);
    if (says != null && !says.isEmpty()) {
      TextView below = look.text(this, 14, look.onVariant, Look.REGULAR);
      below.setText(says);
      words.addView(below);
    }
    row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
    if (open != null) {
      row.setOnClickListener(v -> open.run());
      row.setBackground(new RippleDrawable(ColorStateList.valueOf(Look.alpha(look.onSurface, .10f)), null, new ColorDrawable(Color.WHITE)));
      row.setContentDescription(title);
      as(row, "android.widget.Button", null);
    }
    card.addView(row, new LinearLayout.LayoutParams(-1, -2));
    return row;
  }

  private static void as(View view, String type, Boolean checked) {
    view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
      @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(host, info);
        info.setClassName(type);
        if (checked == null) return;
        info.setCheckable(true);
        info.setChecked(checked);
      }
    });
  }

  private void toggle(String glyph, String title, String says, boolean on, boolean can, Consumer<Boolean> change) {
    LinearLayout row = row(glyph, title, says, can ? () -> change.accept(!on) : null);
    Switch it = new Switch(this);
    it.setChecked(on);
    it.setEnabled(can);
    it.setClickable(false);
    it.setFocusable(false);
    it.setThumbTintList(ColorStateList.valueOf(on ? look.primary : look.outline));
    it.setTrackTintList(ColorStateList.valueOf(on ? look.primary : look.outline));
    row.addView(it);
    if (!can) row.setAlpha(.5f);
    as(row, "android.widget.Switch", on);
  }

  private void choice(String title, boolean on, Runnable take) {
    LinearLayout row = row(null, title, null, take);
    View dot = new View(this);
    GradientDrawable ring = look.round(on ? look.primary : Color.TRANSPARENT, 10);
    ring.setStroke(look.dp(2), on ? look.primary : look.outline);
    dot.setBackground(ring);
    if (on) {
      GradientDrawable hole = look.round(look.primary, 10);
      GradientDrawable gap = look.round(Color.TRANSPARENT, 10);
      gap.setStroke(look.dp(3), look.container);
      android.graphics.drawable.LayerDrawable all = new android.graphics.drawable.LayerDrawable(new Drawable[] {hole, gap});
      all.setLayerInset(1, look.dp(2), look.dp(2), look.dp(2), look.dp(2));
      dot.setBackground(all);
    }
    LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(look.dp(20), look.dp(20));
    at.setMarginEnd(look.dp(16));
    row.addView(dot, 0, at);
    as(row, "android.widget.RadioButton", on);
  }

  private void words(String text) {
    TextView it = look.text(this, 14, look.onVariant, Look.REGULAR);
    it.setText(text);
    it.setPadding(look.dp(20), look.dp(12), look.dp(20), 0);
    list.addView(it);
  }

  private void button(LinearLayout in, String glyph, String words, boolean can, Runnable press) {
    LinearLayout it = column();
    it.setGravity(Gravity.CENTER);
    it.setPadding(look.dp(8), look.dp(12), look.dp(8), look.dp(12));
    it.setBackground(new RippleDrawable(ColorStateList.valueOf(Look.alpha(look.onSurface, .12f)), look.round(look.secondary, 20), null));
    it.addView(glyph(glyph, look.onSecondary, 24), new LinearLayout.LayoutParams(look.dp(24), look.dp(24)));
    TextView text = look.text(this, 14, look.onSecondary, Look.MEDIUM);
    text.setText(words);
    text.setGravity(Gravity.CENTER);
    text.setPadding(0, look.dp(6), 0, 0);
    it.addView(text);
    it.setContentDescription(words);
    it.setEnabled(can);
    it.setAlpha(can ? 1 : .4f);
    if (can) it.setOnClickListener(v -> press.run());
    as(it, "android.widget.Button", null);
    LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(0, -2, 1);
    if (in.getChildCount() > 0) at.setMarginStart(look.dp(8));
    in.addView(it, at);
  }

  // Questions

  private void confirm(String title, String text, String yes, Runnable then) { ask(title, text, yes, "Cancel", then, () -> {}); }

  private void ask(String title, String text, String yes, String no, Runnable then, Runnable otherwise) {
    TextView words = look.text(this, 14, look.onVariant, Look.REGULAR);
    words.setText(text);
    words.setLineSpacing(0, 1.15f);
    dialog(title, words, yes, no, () -> { then.run(); return true; }, otherwise);
  }

  private interface Takes { boolean it(String text); }

  private void edit(String title, String hint, String now, Takes take) {
    EditText field = new EditText(this);
    field.setText(now);
    field.setHint(hint);
    field.setSingleLine();
    field.setTextSize(16);
    field.setTextColor(look.onSurface);
    field.setHintTextColor(look.onVariant);
    field.setBackground(look.round(look.high, 12));
    field.setPadding(look.dp(16), look.dp(14), look.dp(16), look.dp(14));
    dialog(title, field, "OK", "Cancel", () -> {
      if (take.it(field.getText().toString())) return true;
      field.setError(hint + ", such as 52.52, 13.405");
      return false;
    }, () -> {});
  }

  private interface Work { boolean done(); }

  private void dialog(String title, View middle, String yes, String no, Work then, Runnable otherwise) {
    Dialog it = new Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
    LinearLayout panel = column(), buttons = new LinearLayout(this);
    panel.setBackground(look.round(look.night ? look.high : look.container, 28));
    panel.setPadding(look.dp(24), look.dp(24), look.dp(16), look.dp(16));
    TextView top = look.text(this, 22, look.onSurface, Look.REGULAR);
    top.setText(title);
    panel.addView(top);
    LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-1, -2);
    at.setMargins(0, look.dp(14), look.dp(8), look.dp(18));
    panel.addView(middle, at);
    buttons.setGravity(Gravity.END);
    boolean[] taken = {false};
    for (String each : new String[] {no, yes}) {
      TextView button = look.text(this, 14, look.primary, Look.MEDIUM);
      button.setText(each);
      button.setPadding(look.dp(16), look.dp(12), look.dp(16), look.dp(12));
      button.setBackground(new RippleDrawable(ColorStateList.valueOf(Look.alpha(look.primary, .15f)), null, look.round(Color.WHITE, 22)));
      button.setOnClickListener(v -> {
        if (each.equals(yes)) {
          if (!then.done()) return;
          taken[0] = true;
        }
        it.dismiss();
      });
      as(button, "android.widget.Button", null);
      buttons.addView(button);
    }
    panel.addView(buttons);
    it.setContentView(panel);
    it.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
    it.getWindow().setLayout(Math.min(getResources().getDisplayMetrics().widthPixels - look.dp(48), look.dp(400)), -2);
    it.setOnDismissListener(d -> { if (!taken[0]) otherwise.run(); });
    it.show();
  }
}
