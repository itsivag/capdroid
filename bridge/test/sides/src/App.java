package sides;

import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;

public final class App extends Application {
    static int created;
    @Override public void onCreate() { super.onCreate(); created++; }
}

final class Statics { static boolean provider; static int count; }
