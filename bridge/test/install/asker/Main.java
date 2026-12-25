package installs;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.*;
import android.content.pm.PackageInstaller;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.util.Log;
import java.io.*;
import java.nio.file.Files;
import java.util.*;

/** Does what the test says in the intent: --es do WHAT --es with FILES or a package. */
public class Main extends Activity {
    static Activity shown;
    static void say(String what) { Log.i("INSTALLTEST", what); }
    private int resumed;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        IntentFilter filter = new IntentFilter();
        for (String each : new String[] {"ADDED", "REMOVED", "REPLACED", "FULLY_REMOVED"}) filter.addAction("android.intent.action.PACKAGE_" + each);
        filter.addDataScheme("package");
        getApplicationContext().registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                say("heard " + i.getAction().substring(30) + " " + i.getData().getSchemeSpecificPart() + " " + i.getBooleanExtra(Intent.EXTRA_REPLACING, false) + " " + (i.getIntExtra(Intent.EXTRA_UID, -1) >= 10000));
            }
        }, filter);
        getPackageManager().getPackageInstaller().registerSessionCallback(new PackageInstaller.SessionCallback() {
            @Override public void onCreated(int id) { say("session created"); }
            @Override public void onBadgingChanged(int id) {}
            @Override public void onActiveChanged(int id, boolean active) {}
            @Override public void onProgressChanged(int id, float progress) {}
            @Override public void onFinished(int id, boolean good) { say("session finished " + good); }
        });
        version("ready " + getPackageName());
        if (state == null) act(getIntent());
    }

    private void version(String what) {
        try { say(what + " " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName); } catch (Exception e) { say("FAIL " + e); }
    }

    @Override protected void onResume() { super.onResume(); shown = this; say("resumed " + ++resumed); }
    @Override protected void onNewIntent(Intent intent) { act(intent); }
    @Override protected void onActivityResult(int code, int result, Intent data) {
        say("result " + code + " " + result + " " + (data == null ? "none" : data.getIntExtra("android.intent.extra.INSTALL_RESULT", 0)));
    }

    private void act(Intent intent) {
        String what = intent.getStringExtra("do"), with = intent.getStringExtra("with");
        if (what == null) return;
        try {
            Uri file = with == null ? null : Uri.parse("content://" + getPackageName() + ".files/" + with);
            PackageInstaller installer = getPackageManager().getPackageInstaller();
            switch (what) {
                case "may": say("may " + getPackageManager().canRequestPackageInstalls()); break;
                case "session": case "part": case "later": case "small": session(installer, with.split(","), what); break;
                case "abandon": {
                    int id = installer.createSession(new PackageInstaller.SessionParams(1));
                    int before = installer.getMySessions().size();
                    installer.abandonSession(id);
                    say("abandoned " + before + " " + installer.getMySessions().size() + " " + installer.getSessionInfo(id));
                    break;
                }
                case "view": startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(file, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); break;
                case "ask": startActivityForResult(new Intent(Intent.ACTION_INSTALL_PACKAGE, file).putExtra(Intent.EXTRA_RETURN_RESULT, true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), 7); break;
                case "delete": startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + with))); break;
                case "remove": startActivityForResult(new Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.parse("package:" + with)).putExtra(Intent.EXTRA_RETURN_RESULT, true), 8); break;
                case "uninstall": installer.uninstall(with, status("start")); break;
                case "home": startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); break;
                case "resolve": say("resolves " + (new Intent(Intent.ACTION_VIEW).setDataAndType(file, "application/vnd.android.package-archive").resolveActivity(getPackageManager()) != null)); break;
                case "sees": try { getPackageManager().getPackageInfo(with, 0); say("sees true"); } catch (android.content.pm.PackageManager.NameNotFoundException e) { say("sees false"); } break;
            }
        } catch (Exception e) { say("threw " + e); }
    }

    private IntentSender status(String then) {
        return PendingIntent.getBroadcast(this, 1, new Intent(this, Status.class).putExtra("then", then), PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT).getIntentSender();
    }

    private void session(PackageInstaller installer, String[] names, String what) throws IOException {
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(what.equals("part") ? 2 : 1);
        params.setAppPackageName(getPackageName().replaceAll("[a-z]+$", names[0].startsWith("asker") ? "asker" : "target"));
        params.setAppLabel("Target");
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            for (String name : names) {
                byte[] all = Files.readAllBytes(new File(getFilesDir(), name).toPath());
                int step = what.equals("small") ? 1000 : all.length;
                for (int at = 0; at < all.length; at += step)   // "small" writes each piece through a stream of its own
                    try (OutputStream out = session.openWrite(name, at, step == all.length ? all.length : -1)) {
                        out.write(all, at, Math.min(step, all.length - at));
                        session.fsync(out);
                    }
                try (InputStream in = session.openRead(name)) { say("reads " + Arrays.equals(all, in.readAllBytes())); }
            }
            PackageInstaller.SessionInfo info = installer.getSessionInfo(id);
            say("session " + info.getAppPackageName() + " " + info.getAppLabel() + " " + String.join(",", session.getNames()));
            session.commit(status(what.equals("later") ? "wait" : "start"));
        }
    }
}

