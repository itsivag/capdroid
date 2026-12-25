package dev.apkbox.asker;

import android.app.Activity;
import android.app.AppOpsManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.location.LocationManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.ContactsContract;
import android.provider.MediaStore;
import android.util.Log;
import android.widget.TextView;

/** Does what the test says in an extra called "do", and logs what comes of it with the number that the test gave. */
public class Main extends Activity {
    private String number;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView words = new TextView(this);
        words.setText("Asker");
        setContentView(words);
        say("created " + Process.myPid());
        run(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) { run(intent); }

    private void say(String what) { Log.i("ASKER", number + " " + what); }

    private void run(Intent intent) {
        String what = intent.getStringExtra("do");
        number = intent.getStringExtra("number");
        if (what == null) return;
        String[] words = intent.getStringExtra("names") == null ? new String[0] : intent.getStringExtra("names").split(",");
        for (int i = 0; i < words.length; i++) if (!words[i].contains(".")) words[i] = "android.permission." + words[i];
        try {
            switch (what) {
                case "request": requestPermissions(words, 7); return;
                case "state": {
                    StringBuilder all = new StringBuilder();
                    for (String each : words) all.append(short_(each)).append('=').append(granted(checkSelfPermission(each))).append(shouldShowRequestPermissionRationale(each) ? "+why" : "").append(' ');
                    say(all.toString().trim());
                    return;
                }
                case "agree": say(agree(words[0])); return;
                case "use": say(use()); return;
                case "photos": {
                    try (Cursor c = getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, null, null, null, null)) { say("photos " + c.getCount()); }
                    return;
                }
                case "capture": startActivity(new Intent(MediaStore.ACTION_IMAGE_CAPTURE)); say("captured"); return;
                case "result": startActivityForResult(new Intent(intent.getStringExtra("action"), intent.getStringExtra("data") == null ? null : android.net.Uri.parse(intent.getStringExtra("data"))), 9); return;
                default: say("what is " + what);
            }
        } catch (Exception e) {
            say(e.getClass().getSimpleName() + " " + e.getMessage());
        }
    }

    private static String short_(String name) { return name.substring(name.lastIndexOf('.') + 1); }
    private static String granted(int result) { return result == PackageManager.PERMISSION_GRANTED ? "yes" : "no"; }

    /** Everything that can say whether the app has a permission. */
    private String agree(String name) throws Exception {
        PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), PackageManager.GET_PERMISSIONS);
        int flags = 0;
        for (int i = 0; i < info.requestedPermissions.length; i++) if (info.requestedPermissions[i].equals(name)) flags = info.requestedPermissionsFlags[i];
        String op = AppOpsManager.permissionToOp(name);
        return "agree " + granted(checkSelfPermission(name)) + " " + granted(getPackageManager().checkPermission(name, getPackageName())) + " "
                + granted(checkPermission(name, Process.myPid(), Process.myUid())) + " " + ((flags & PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0 ? "yes" : "no")
                + " " + (op == null ? "-" : getSystemService(AppOpsManager.class).unsafeCheckOpNoThrow(op, Process.myUid(), getPackageName()) == AppOpsManager.MODE_IGNORED ? "no" : "yes");
    }

    private interface Try { Object now() throws Exception; }
    private static String tried(Try what) {
        try {
            return "" + what.now();
        } catch (SecurityException e) {
            return "refused";
        } catch (Exception e) {
            return e.toString();
        }
    }

    private String use() {
        String out = "location " + tried(() -> { getSystemService(LocationManager.class).getLastKnownLocation(LocationManager.GPS_PROVIDER); return "ok"; });
        out += " contacts " + tried(() -> { try (Cursor c = getContentResolver().query(ContactsContract.Contacts.CONTENT_URI, null, null, null, null)) { return c == null ? "null" : "ok"; } });
        out += " camera " + tried(() -> {
            getSystemService(CameraManager.class).openCamera("0", new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice it) { it.close(); }
                @Override public void onDisconnected(CameraDevice it) {}
                @Override public void onError(CameraDevice it, int error) {}
            }, new Handler(Looper.getMainLooper()));
            return "ok";
        });
        out += " microphone " + tried(() -> {
            AudioRecord it = new AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 32000);
            boolean ok = it.getState() == AudioRecord.STATE_INITIALIZED;
            it.release();
            return ok ? "ok" : "refused";
        });
        NotificationManager notes = getSystemService(NotificationManager.class);
        notes.createNotificationChannel(new NotificationChannel("a", "A", NotificationManager.IMPORTANCE_DEFAULT));
        notes.notify(1, new Notification.Builder(this, "a").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Note").build());
        out += " notifications " + (notes.areNotificationsEnabled() && notes.getActiveNotifications().length == 1 ? "ok" : !notes.areNotificationsEnabled() && notes.getActiveNotifications().length == 0 ? "refused" : "torn");
        return out;
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        StringBuilder all = new StringBuilder("result " + code);
        for (int i = 0; i < names.length; i++) all.append(' ').append(short_(names[i])).append('=').append(granted(results[i]));
        say(all.toString());
    }

    @Override protected void onActivityResult(int code, int result, Intent data) { if (code == 9) say("result " + result); else super.onActivityResult(code, result, data); }
}
