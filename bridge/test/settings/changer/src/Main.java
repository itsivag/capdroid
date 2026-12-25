package dev.apkbox.changer;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Log;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Opens settings, and says what they did to it. Every line it logs starts with the number of the request. */
public class Main extends Activity {
  private static String number = "?";

  @Override protected void onCreate(Bundle state) { super.onCreate(state); if (state == null) take(getIntent()); }
  @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); take(intent); }

  private void say(String text) { Log.i("CHANGER", number + " " + text); }

  private void take(Intent it) {
    number = it.getStringExtra("number");
    try {
      String what = it.getStringExtra("do") == null ? "" : it.getStringExtra("do");
      if (what.equals("open")) {
        Intent to = new Intent(it.getStringExtra("action"));
        if (it.hasExtra("data")) to.setData(Uri.parse(it.getStringExtra("data")));
        if (it.hasExtra("notes")) to.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
        // A phone without a window takes an app for the one in front until it has finished opening it.
        getWindow().getDecorView().postDelayed(() -> startActivityForResult(to, 7), 1200);
      } else if (what.equals("write")) {
        Files.write(new File(getFilesDir(), "kept").toPath(), new byte[5000]);
        Files.write(new File(getCacheDir(), "cached").toPath(), new byte[3000]);
        say("wrote");
      } else if (what.equals("find")) find();
      else if (what.equals("state")) state();
    } catch (Exception e) {
      say("failed " + e);
    }
  }

  @Override protected void onActivityResult(int request, int result, Intent data) { say("result " + result); }

  /** Which of Android's own names for a settings page nobody answers to. */
  private void find() throws Exception {
    List<String> none = new ArrayList<>();
    int all = 0;
    for (Field each : Settings.class.getFields()) {
      if (!each.getName().startsWith("ACTION_") || each.getType() != String.class) continue;
      String action = (String) each.get(null);
      all++;
      if (new Intent(action).resolveActivity(getPackageManager()) == null && new Intent(action, Uri.parse("package:" + getPackageName())).resolveActivity(getPackageManager()) == null) none.add(action);
    }
    say("found " + (all - none.size() > 50) + " without " + none);
  }

  private void state() {
    AlarmManager alarms = getSystemService(AlarmManager.class);
    say("overlay=" + Settings.canDrawOverlays(this) + " write=" + Settings.System.canWrite(this) + " files=" + Environment.isExternalStorageManager()
        + " media=" + MediaStore.canManageMedia(this) + " install=" + getPackageManager().canRequestPackageInstalls() + " alarms=" + alarms.canScheduleExactAlarms()
        + " battery=" + getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName())
        + " camera=" + (checkSelfPermission(android.Manifest.permission.CAMERA) == 0) + " notes=" + getSystemService(NotificationManager.class).areNotificationsEnabled()
        + " kept=" + new File(getFilesDir(), "kept").exists() + " cached=" + new File(getCacheDir(), "cached").exists() + ".");
  }
}
