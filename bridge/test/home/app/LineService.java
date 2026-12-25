package guest;

import android.content.Intent;
import android.widget.RemoteViews;
import android.widget.RemoteViewsService;

public class LineService extends RemoteViewsService {
    @Override public RemoteViewsFactory onGetViewFactory(Intent intent) {
        String name = intent.getStringExtra("name");
        return new RemoteViewsFactory() {
            @Override public void onCreate() {}
            @Override public void onDestroy() {}
            @Override public void onDataSetChanged() {}
            @Override public int getCount() { return 30; }
            @Override public RemoteViews getViewAt(int i) {
                RemoteViews line = new RemoteViews(getPackageName(), Counter.id(LineService.this, "layout", "line"));
                line.setTextViewText(Counter.id(LineService.this, "id", "line"), name + " " + i);
                line.setOnClickFillInIntent(Counter.id(LineService.this, "id", "line"), new Intent().putExtra("to", name + i));
                return line;
            }
            @Override public RemoteViews getLoadingView() { return null; }
            @Override public int getViewTypeCount() { return 1; }
            @Override public long getItemId(int i) { return i; }
            @Override public boolean hasStableIds() { return true; }
        };
    }
}
