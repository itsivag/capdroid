package dev.apkbox.zonetest;

import android.util.Log;

import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.TimeZone;

/** Says the zone, and the local time in January and July, in every way there is. The Mac's own answers come from run.sh. */
public class App extends android.app.Application {
    static final String EARLY = TimeZone.getDefault().getID();  // before anything else of the app
    static final long[] TIMES = {1767225600, 1782864000};       // 1 January and 1 July 2026, 0:00 UTC

    static native String local(long at);

    static void say(String what, String is) { Log.i("ZONETEST", what + "=" + is); }

    @Override public void onCreate() {
        super.onCreate();
        System.loadLibrary("zone");
        say("zone at first", EARLY);
        say("zone in Java", TimeZone.getDefault().getID());
        say("zone in java.time", ZoneId.systemDefault().getId());
        say("zone in ICU", android.icu.util.TimeZone.getDefault().getID());
        for (long at : TIMES) {
            say(at + " in Java", new SimpleDateFormat("yyyy-MM-dd HH:mm Z", java.util.Locale.ROOT).format(new Date(at * 1000)));
            say(at + " in java.time", DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm xx").withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(at)));
            say(at + " in ICU", new android.icu.text.SimpleDateFormat("yyyy-MM-dd HH:mm Z", java.util.Locale.ROOT).format(new Date(at * 1000)));
            say(at + " in the app's own code", local(at));
        }
        say("done", "");
    }
}
