package installs;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;

/** Counts how often it was opened, so that the test sees whether its data survived. */
public class Main extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            int opened = getPreferences(0).getInt("opened", 0) + 1;
            getPreferences(0).edit().putInt("opened", opened).commit();
            String[] parts = getApplicationInfo().splitNames;
            Log.i("INSTALLTEST", "target " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName + " opened " + opened + " parts " + (parts == null ? "none" : String.join(",", parts)));
        } catch (Exception e) { Log.i("INSTALLTEST", "FAIL " + e); }
    }
}
