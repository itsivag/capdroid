package guest;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.widget.RemoteViews;

/** Sends what cannot be shown. */
public class Bad extends AppWidgetProvider {
    @Override public void onUpdate(Context c, AppWidgetManager all, int[] ids) {
        Main.say("bad update");
        RemoteViews views = new RemoteViews(c.getPackageName(), Counter.id(c, "layout", "counter"));
        views.setInt(Counter.id(c, "id", "count"), "setNothing", 1);
        all.updateAppWidget(ids, views);
    }
}
