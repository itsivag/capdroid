package guest;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/** A list, filled by a service. */
public class Lines extends AppWidgetProvider {
    @Override public void onUpdate(Context c, AppWidgetManager all, int[] ids) {
        for (int id : ids) {
            String name = c.getSharedPreferences("lines", 0).getString("" + id, null);
            Main.say("lines " + id + " " + name);
            if (name == null) continue;    // it is being set up
            RemoteViews views = new RemoteViews(c.getPackageName(), Counter.id(c, "layout", "lines"));
            views.setRemoteAdapter(Counter.id(c, "id", "list"), new Intent(c, LineService.class).putExtra("name", name));
            views.setPendingIntentTemplate(Counter.id(c, "id", "list"), PendingIntent.getActivity(c, 0, new Intent("line", null, c, Page.class), PendingIntent.FLAG_MUTABLE));
            all.updateAppWidget(id, views);
        }
    }
}
