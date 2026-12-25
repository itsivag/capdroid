package dev.apkbox.latertest;

import android.app.RemoteInput;
import android.content.*;

public class Receiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        var reply = RemoteInput.getResultsFromIntent(intent);
        Intent nested = intent.getParcelableExtra("nested", Intent.class);
        App.say("received " + intent.getStringExtra("text") + " " + nested.getAction() + (reply == null ? "" : " answer " + reply.getCharSequence("answer")) + " in run " + App.run);
    }
}
