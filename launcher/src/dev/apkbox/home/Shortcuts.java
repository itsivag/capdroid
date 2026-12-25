package dev.apkbox.home;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.LauncherApps;
import android.content.pm.LauncherApps.ShortcutQuery;
import android.content.pm.ShortcutInfo;
import android.graphics.drawable.Drawable;
import android.os.Process;
import android.util.Log;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** What apps offer to do right from their icon. The apps' side of this is in the bridge, behind Android's LauncherApps. */
final class Shortcuts {
  static final int MOST = 4, DYNAMIC = 2; // in a menu, and how many places are kept for those an app made while it ran

  private static LauncherApps apps(Context context) { return context.getSystemService(LauncherApps.class); }

  static String packageOf(String id) { return id.substring(id.indexOf('/') + 1); }

  /** Android knows one app by a package's name; if it is installed twice, only one copy has shortcuts here. */
  static boolean has(Context context, String id) {
    try {
      ApplicationInfo info = apps(context).getApplicationInfo(packageOf(id), 0, Process.myUserHandle());
      return info != null && info.sourceDir.contains("/run/" + id.substring(0, id.indexOf('/')) + "/");
    } catch (Exception e) { return false; }
  }

  /** Those for an app's menu: the ones from its manifest first, then by rank. */
  static List<App> of(Context context, App app, int most) {
    List<App> out = new ArrayList<>();
    if (most <= 0 || !has(context, app.id)) return out;
    try {
      List<ShortcutInfo> found = new ArrayList<>(apps(context).getShortcuts(new ShortcutQuery().setPackage(packageOf(app.id))
          .setQueryFlags(ShortcutQuery.FLAG_MATCH_DYNAMIC | ShortcutQuery.FLAG_MATCH_MANIFEST), Process.myUserHandle()));
      found.removeIf(each -> !each.isEnabled());
      found.sort(Comparator.comparing((ShortcutInfo each) -> !each.isDeclaredInManifest()).thenComparingInt(ShortcutInfo::getRank));
      most = Math.min(most, MOST);
      long made = found.stream().filter(each -> !each.isDeclaredInManifest()).count();
      int fixed = most - (int) Math.min(made, Math.min(DYNAMIC, most / 2));
      List<ShortcutInfo> shown = new ArrayList<>();
      for (ShortcutInfo each : found) if (shown.size() < (each.isDeclaredInManifest() ? fixed : most)) shown.add(each);
      for (ShortcutInfo each : shown) out.add(app(context, app, each));
    } catch (RuntimeException e) { Log.w(HomeActivity.TAG, "no shortcuts of " + app.id + ": " + e); } // the menu works without them
    return out;
  }

  /** A shortcut as something that has an icon and a name, like an app. */
  static App app(Context context, App of, ShortcutInfo it) {
    App.Info info = new App.Info();
    CharSequence label = it.getLongLabel() != null && it.getLongLabel().length() <= 25 && it.getLongLabel().length() > 0 ? it.getLongLabel() : it.getShortLabel();
    info.label = String.valueOf(label).replace('\n', ' ');
    Drawable icon = null;
    try {
      icon = apps(context).getShortcutIconDrawable(it, 640);
    } catch (RuntimeException e) { Log.w(HomeActivity.TAG, "no icon of " + it.getId() + ": " + e); }
    Icons.bake(info, icon);
    if (icon == null) info.icon = of.info.icon;
    App app = new App(id(of.id, it.getId()), info, false);
    app.shortcut = it.getId();
    app.owner = of;
    return app;
  }

  /** What the user has put on the home screen, of the apps that are there. Those that are gone from an app's list leave their place. */
  static List<App> pinned(Context context, List<App> apps, java.util.Collection<String> ids, java.util.function.Consumer<String> gone) {
    List<App> out = new ArrayList<>();
    for (App app : apps) {
      List<String> wanted = new ArrayList<>();
      for (String id : ids) if (id.startsWith(id(app.id, ""))) wanted.add(id);
      if (wanted.isEmpty()) continue;
      try {
        for (ShortcutInfo each : apps(context).getShortcuts(new ShortcutQuery().setPackage(packageOf(app.id)).setQueryFlags(ShortcutQuery.FLAG_MATCH_PINNED), Process.myUserHandle())) {
          if (!wanted.remove(id(app.id, each.getId()))) continue;
          App shortcut = badged(app(context, app, each));
          if (!each.isEnabled()) shortcut.off = each.getDisabledMessage() == null || each.getDisabledMessage().length() == 0 ? "This shortcut is not available any more" : each.getDisabledMessage().toString();
          shortcut.info.label = String.valueOf(each.getShortLabel()).replace('\n', ' ');
          out.add(shortcut);
        }
        wanted.forEach(gone);
      } catch (RuntimeException e) { Log.w(HomeActivity.TAG, "no pinned shortcuts of " + app.id + ": " + e); } // they may come back
    }
    return out;
  }

  /** With a small picture of its app, as launchers mark a shortcut. */
  static App badged(App shortcut) {
    App.Info info = new App.Info();
    info.label = shortcut.info.label;
    info.icon = shortcut.info.icon.copy(android.graphics.Bitmap.Config.ARGB_8888, true);
    float all = Icons.SIZE, from = all * 0.58f;
    android.graphics.Paint smooth = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG | android.graphics.Paint.ANTI_ALIAS_FLAG);
    new android.graphics.Canvas(info.icon).drawBitmap(shortcut.owner.info.icon, null, new android.graphics.RectF(from, from, all, all), smooth);
    info.icon.setHasMipMap(true);
    App app = new App(shortcut.id, info, false);
    app.shortcut = shortcut.shortcut;
    app.owner = shortcut.owner;
    app.off = shortcut.off;
    return app;
  }

  /** Tells an app which of its shortcuts are on the home screen; it keeps those even when it has replaced them. */
  static void keep(Context context, String app, java.util.Collection<String> ids) {
    List<String> kept = new ArrayList<>();
    for (String id : ids) if (id.startsWith(id(app, ""))) kept.add(id.substring(id(app, "").length()));
    try {
      apps(context).pinShortcuts(packageOf(app), kept, Process.myUserHandle());
    } catch (RuntimeException e) { Log.w(HomeActivity.TAG, "cannot tell " + app + " about its shortcuts: " + e); }
  }

  static void watch(Context context, Runnable changed) {
    apps(context).registerCallback(new LauncherApps.Callback() {
      @Override public void onShortcutsChanged(String app, List<ShortcutInfo> all, android.os.UserHandle user) { changed.run(); }
      @Override public void onPackageRemoved(String app, android.os.UserHandle user) {}
      @Override public void onPackageAdded(String app, android.os.UserHandle user) {}
      @Override public void onPackageChanged(String app, android.os.UserHandle user) {}
      @Override public void onPackagesAvailable(String[] apps, android.os.UserHandle user, boolean replacing) {}
      @Override public void onPackagesUnavailable(String[] apps, android.os.UserHandle user, boolean replacing) {}
    });
  }

  static String id(String app, String shortcut) { return "shortcut:" + app + ":" + shortcut; }

  static void start(Context context, App app) {
    apps(context).startShortcut(packageOf(app.owner.id), app.shortcut, null, null, Process.myUserHandle());
  }
}
