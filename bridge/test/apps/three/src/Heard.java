package dev.apkbox.apps.three;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.ResultReceiver;

/** Answers later, from another thread. */
public class Heard extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        boolean ordered = isOrderedBroadcast();
        PendingResult result = goAsync();
        new Thread(() -> {
            String name = getClass().getPackageName().replaceAll(".*\\.", "");
            if (ordered) result.setResultData(result.getResultData() + " " + name);
            if (ordered && name.equals(intent.getStringExtra("stop"))) result.abortBroadcast();
            ResultReceiver to = intent.getParcelableExtra("to");
            Bundle said = new Bundle();
            said.putString("who", getClass().getName() + " sent by " + getSentFromPackage());
            if (to != null) to.send(1, said);
            result.finish();
        }).start();
    }
}
