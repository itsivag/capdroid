package guest;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.RemoteViews;
import java.util.Arrays;

/** Counts taps on its button, also while the app is closed. */
public class Counter extends AppWidgetProvider {
    static int id(Context c, String type, String name) { return c.getResources().getIdentifier(name, type, c.getPackageName()); }

    @Override public void onReceive(Context c, Intent intent) {
        if ("MORE".equals(intent.getAction())) {
            SharedPreferences kept = c.getSharedPreferences("count", 0);
            int now = kept.getInt("count", 0) + 1;
            kept.edit().putInt("count", now).commit();
            Main.say("counted " + now);
            RemoteViews part = new RemoteViews(c.getPackageName(), id(c, "layout", "counter"));
            part.setTextViewText(id(c, "id", "count"), "Count " + now);
            AppWidgetManager all = AppWidgetManager.getInstance(c);
            all.partiallyUpdateAppWidget(all.getAppWidgetIds(new android.content.ComponentName(c, Counter.class)), part);
        } else super.onReceive(c, intent);
    }

    @Override public void onEnabled(Context c) { Main.say("enabled"); }
    @Override public void onDisabled(Context c) { Main.say("disabled"); }
    @Override public void onDeleted(Context c, int[] ids) { Main.say("deleted " + Arrays.toString(ids)); }
    @Override public void onAppWidgetOptionsChanged(Context c, AppWidgetManager all, int id, Bundle options) {
        Main.say("options " + id + " " + options.getInt("appWidgetMinWidth") + "x" + options.getInt("appWidgetMinHeight"));
    }
    @Override public void onUpdate(Context c, AppWidgetManager all, int[] ids) {
        Main.say("update " + Arrays.toString(ids));
        RemoteViews views = new RemoteViews(c.getPackageName(), id(c, "layout", "counter"));
        views.setTextViewText(id(c, "id", "count"), "Count " + c.getSharedPreferences("count", 0).getInt("count", 0));
        views.setOnClickPendingIntent(id(c, "id", "more"), PendingIntent.getBroadcast(c, 0, new Intent("MORE", null, c, Counter.class), PendingIntent.FLAG_IMMUTABLE));
        views.setOnClickPendingIntent(id(c, "id", "count"), PendingIntent.getActivity(c, 0, new Intent("widget", null, c, Page.class).putExtra("to", "counter"), PendingIntent.FLAG_IMMUTABLE));
        for (int id : ids) all.updateAppWidget(id, views);
    }
}
