package installs;

import android.content.*;
import android.content.pm.PackageInstaller;

public class Status extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -99);
        Main.say("status " + status + " " + i.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME) + " " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
        if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) return;
        Intent ask = i.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
        Runnable start = () -> c.getApplicationContext().startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        if ("wait".equals(i.getStringExtra("then"))) new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(start, 9000);
        else start.run();
    }
}
