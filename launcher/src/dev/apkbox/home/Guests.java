package dev.apkbox.home;

import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** What the bridge calls when the user has let an app put something on the home screen: see HomeScreen.java there. */
final class Guests {
  static volatile HomeActivity home;

  private static <T> T onScreen(Callable<T> work) throws Exception {
    FutureTask<T> task = new FutureTask<>(work);
    if (home == null) throw new IllegalStateException("the home screen is not there");
    home.runOnUiThread(task);
    return task.get(10, TimeUnit.SECONDS);
  }

  /** Returns whether there was room. */
  static boolean shortcut(String app, String id) throws Exception { return onScreen(() -> home.launcher().pin(app, id)); }

  /** Returns the ID of the widget, or 0 if there was no room. */
  static int widget(android.content.ComponentName provider, android.os.Bundle extras) throws Exception {
    return onScreen(() -> {
      Widgets widgets = home.launcher().widgets;
      for (android.appwidget.AppWidgetProviderInfo each : widgets.manager.getInstalledProvidersForPackage(provider.getPackageName(), null)) if (each.provider.equals(provider)) return widgets.add(each, null, extras, false);
      return 0;
    });
  }
}
