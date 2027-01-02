package capdroid.engine;

import android.content.ComponentName;
import android.content.Intent;
import java.util.List;

/** The activity that the app's icon opens. */
class EntryActivity {
    ComponentName component;
    String launchCategory;

    static EntryActivity resolve(String app, String wanted) {
        EntryActivity it = new EntryActivity();
        for (String category : new String[] {Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_HOME}) {
            Intent main = new Intent(Intent.ACTION_MAIN).addCategory(category).setPackage(app);
            List<InstalledPackages.Match> found = InstalledPackages.current().find("activity", main, null, 0);
            for (InstalledPackages.Match m : found) {
                if (wanted == null || wanted.equals(m.info().name)) {
                    it.component = m.info().getComponentName();
                    it.launchCategory = category;
                    return it;
                }
            }
        }
        return it;
    }
}
