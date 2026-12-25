package dev.capdroid.postcard;

import android.app.*;
import android.content.*;

/** The answer typed into the notification. */
public class Reply extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        var said = RemoteInput.getResultsFromIntent(intent);
        if (said == null) return;
        Main.keep(context).edit().putString("status", "You replied to Maya: “" + said.getCharSequence("answer") + "”").apply();
        context.getSystemService(NotificationManager.class).cancel(1);
        if (Main.shown != null) Main.shown.draw();
    }
}
