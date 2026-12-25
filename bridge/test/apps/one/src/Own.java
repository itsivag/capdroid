package dev.apkbox.apps.one;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class Own extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) { Main.chosen.offer("own " + intent.<android.content.ComponentName>getParcelableExtra(Intent.EXTRA_CHOSEN_COMPONENT)); }
}
