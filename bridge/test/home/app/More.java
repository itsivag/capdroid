package guest;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ShortcutManager;

/** Pinning and widgets. */
final class More {
    static void work(Main main, String what, Intent intent) {
        ShortcutManager all = main.getSystemService(ShortcutManager.class);
        PendingIntent heard = PendingIntent.getBroadcast(main, 1, new Intent("PINNED", null, main, Hears.class), PendingIntent.FLAG_MUTABLE);
        switch (what) {
            case "pin":
                Main.say("supported " + all.isRequestPinShortcutSupported());
                Main.say("pin " + all.requestPinShortcut(main.one(intent.getStringExtra("id"), 0).setIcon(Main.picture(0xff9334e6, true)).build(), heard.getIntentSender()));
                break;
            case "pinwidget":
                Main.say("supported " + AppWidgetManager.getInstance(main).isRequestPinAppWidgetSupported());
                Main.say("pin " + AppWidgetManager.getInstance(main).requestPinAppWidget(new ComponentName(main, Counter.class), null, heard));
                break;
            case "offers":
                for (AppWidgetProviderInfo each : AppWidgetManager.getInstance(main).getInstalledProvidersForPackage(main.getPackageName(), null))
                    Main.say("offer " + each.provider.getShortClassName() + " " + each.minWidth + " " + each.loadLabel(main.getPackageManager()));
                break;
            default: throw new IllegalArgumentException(what);
        }
    }
}
