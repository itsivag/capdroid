package dev.apkbox.sys;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.Application;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.IBinder;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import java.util.Locale;
import java.util.TimeZone;

/** Says what it hears from the system. What Main is started with ("do") says what to try. */
public class App extends Application {
    static void say(String what) { Log.i("SYSTEST", what); }

    static String about(Context context, Intent intent) {
        String action = intent.getAction(), name = action.substring(action.lastIndexOf('.') + 1);
        switch (name) {
            case "TIMEZONE_CHANGED": return name + " " + intent.getStringExtra("time-zone") + " java " + TimeZone.getDefault().getID() + " icu " + android.icu.util.TimeZone.getDefault().getID();
            case "BATTERY_CHANGED": return name + " " + intent.getIntExtra("level", -1) + " plugged " + intent.getIntExtra("plugged", -1) + " status " + intent.getIntExtra("status", -1);
            case "LOCALE_CHANGED": return name + " " + Locale.getDefault().toLanguageTag();
            case "PROVIDERS_CHANGED": return name + " " + intent.getStringExtra("android.location.extra.PROVIDER_NAME") + " " + intent.getBooleanExtra("android.location.extra.PROVIDER_ENABLED", false);
            default: return name;
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        say("process");
        IntentFilter all = new IntentFilter();
        for (String each : new String[] {Intent.ACTION_TIME_TICK, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_DATE_CHANGED, Intent.ACTION_LOCALE_CHANGED,
                Intent.ACTION_CONFIGURATION_CHANGED, Intent.ACTION_BATTERY_CHANGED, Intent.ACTION_BATTERY_LOW, Intent.ACTION_BATTERY_OKAY, Intent.ACTION_POWER_CONNECTED,
                Intent.ACTION_POWER_DISCONNECTED, LocationManager.PROVIDERS_CHANGED_ACTION}) all.addAction(each);
        registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) { say("heard " + about(context, intent)); }
        }, all);
    }

    @Override public void onConfigurationChanged(Configuration now) {
        super.onConfigurationChanged(now);
        say("app configured " + look(this));
    }

    static String look(Context context) {
        Configuration now = context.getResources().getConfiguration();
        return now.getLocales().get(0).toLanguageTag() + " " + now.fontScale + " " + context.getString(context.getResources().getIdentifier("hello", "string", context.getPackageName()));
    }
}

class Screen extends Activity {
    private static android.media.AudioTrack sound;
    private final LocationListener listener = new LocationListener() {
        @Override public void onLocationChanged(Location at) { App.say("location " + at.getProvider() + " " + at.getLatitude() + "," + at.getLongitude()); }
        @Override public void onProviderEnabled(String provider) { App.say("provider on " + provider); }
        @Override public void onProviderDisabled(String provider) { App.say("provider off " + provider); }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        android.widget.TextView text = new android.widget.TextView(this);
        text.setText(getClass().getSimpleName());
        setContentView(text);
        App.say(getClass().getSimpleName() + " created " + App.look(this) + (saved == null ? "" : " again") + " setting " + Settings.System.getFloat(getContentResolver(), "font_scale", 0));
        onNewIntent(getIntent());
    }

    @Override public void onConfigurationChanged(Configuration now) {
        super.onConfigurationChanged(now);
        App.say(getClass().getSimpleName() + " configured " + App.look(this));
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String what = intent.getStringExtra("do");
        if (what == null) return;
        App.say("doing " + what);
        LocationManager locations = getSystemService(LocationManager.class);
        AlarmManager alarms = getSystemService(AlarmManager.class);
        String two = "dev.apkbox.sys.two";
        long in = intent.getIntExtra("in", 2) * 1000L;
        int own = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE;
        switch (what) {
            case "location":
                if (checkSelfPermission("android.permission.ACCESS_FINE_LOCATION") != 0) requestPermissions(new String[] {"android.permission.ACCESS_FINE_LOCATION"}, 1);
                else locations.requestLocationUpdates("gps", 500, 0, listener);
                break;
            case "where":
                Location last = locations.getLastKnownLocation("gps");
                App.say("where " + locations.isLocationEnabled() + " " + locations.isProviderEnabled("gps") + " " + (last == null ? "nowhere" : last.getLatitude() + "," + last.getLongitude()));
                break;
            case "sound":   // a tone without end, so quiet that nobody hears it
                android.media.AudioTrack track = new android.media.AudioTrack.Builder().setTransferMode(android.media.AudioTrack.MODE_STATIC).setBufferSizeInBytes(96000).build();
                track.write(new byte[96000], 0, 96000);
                track.setLoopPoints(0, 48000, -1);
                track.play();
                sound = track;
                break;
            case "silence":
                sound.release();
                break;
            case "battery":
                BatteryManager battery = getSystemService(BatteryManager.class);
                App.say("battery " + battery.getIntProperty(4) + " status " + battery.getIntProperty(6) + " charging " + battery.isCharging());
                break;
            case "enable":
                getPackageManager().setComponentEnabledSetting(new ComponentName(this, Later.class), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
                break;
            case "forbidden":
                for (Intent each : new Intent[] {new Intent(Intent.ACTION_BOOT_COMPLETED), new Intent(Intent.ACTION_TIMEZONE_CHANGED).setPackage(getPackageName())}) try {
                    sendBroadcast(each);
                    App.say("FAIL sent " + each.getAction());
                } catch (SecurityException e) {
                    App.say("refused " + each.getAction());
                }
                sendBroadcast(new Intent("dev.apkbox.sys.HELLO").setPackage(two).putExtra("from", "stopped"));
                sendBroadcast(new Intent("dev.apkbox.sys.HELLO").setPackage("dev.apkbox.sys.never").putExtra("from", "never"));
                break;
            case "rtc": // moves with the clock, and the other one does not
                alarms.setExact(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 3600_000, PendingIntent.getBroadcast(this, 1, new Intent(this, Hello.class).setAction("a.b.HELLO").putExtra("from", "rtc"), own));
                alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 3600_000, PendingIntent.getBroadcast(this, 2, new Intent(this, Hello.class).setAction("a.b.HELLO").putExtra("from", "elapsed"), own));
                break;
            case "lend": // the other app sets the alarm
                sendBroadcast(new Intent("dev.apkbox.sys.HELLO").setPackage(two).putExtra("from", "a lender")
                        .putExtra("alarm", PendingIntent.getBroadcast(this, 4, new Intent(this, Hello.class).setAction("a.b.HELLO").putExtra("from", "lent"), own)));
                break;
            case "repeat":
                alarms.setRepeating(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 60_000, 60_000, PendingIntent.getBroadcast(this, 5, new Intent(this, Hello.class).setAction("a.b.HELLO").putExtra("from", "repeat"), own));
                break;
            case "alarms":
                for (String to : new String[] {getPackageName(), two}) {
                    String from = "alarm of " + getPackageName().replaceAll(".*\\.", "");
                    alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + in, PendingIntent.getBroadcast(this, 3, new Intent("dev.apkbox.sys.HELLO").setPackage(to).putExtra("from", from), own));
                    alarms.setExact(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + in, PendingIntent.getService(this, 3, new Intent().setClassName(to, Work.class.getName()).putExtra("from", from), own));
                    alarms.setExact(AlarmManager.RTC, System.currentTimeMillis() + in + 1500, PendingIntent.getActivity(this, 3, new Intent().setClassName(to, Keep.class.getName()).putExtra("from", from), own));
                }
                break;
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) { App.say("permission " + (results.length > 0 && results[0] == 0)); }

    @Override protected void onResume() {
        super.onResume();
        if (getIntent().getStringExtra("from") != null) App.say("activity for " + getIntent().getStringExtra("from"));
    }
}

class Receiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String from = intent.getStringExtra("from");
        PendingIntent lent = intent.getParcelableExtra("alarm");
        if (lent != null) context.getSystemService(AlarmManager.class).setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 2000, lent);
        if (from != null) App.say("receiver for " + from + (intent.hasExtra(Intent.EXTRA_ALARM_COUNT) ? " count " + intent.getIntExtra(Intent.EXTRA_ALARM_COUNT, -1) : ""));
        else App.say(getClass().getSimpleName() + " " + App.about(context, intent));
    }
}
