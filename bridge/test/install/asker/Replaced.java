package installs;

import android.content.*;

public class Replaced extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        try { Main.say("replaced me " + c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName); } catch (Exception e) { Main.say("FAIL " + e); }
    }
}
