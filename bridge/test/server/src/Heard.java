package dev.apkbox.ipcserver;
import android.content.*;
public class Heard extends BroadcastReceiver {
    static volatile String last = "";
    @Override public void onReceive(Context c, Intent i) { last = i.getStringExtra("word"); }
}
