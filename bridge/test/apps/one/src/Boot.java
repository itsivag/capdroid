package dev.apkbox.apps.one;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public class Boot extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) { Log.i("APPSTEST", "pass own: hears that Android has started"); }
}
