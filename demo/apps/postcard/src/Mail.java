package dev.capdroid.postcard;

import android.content.*;

/** `adb shell am broadcast -a dev.capdroid.postcard.MAIL -n dev.capdroid.postcard/.Mail --es text "..."` */
public class Mail extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String text = intent.getStringExtra("text");
        Main.keep(context).edit().putString("text", text).apply();
        if (Main.shown != null) Main.shown.draw();
        setResult(1, "Written on the postcard", null);
    }
}
