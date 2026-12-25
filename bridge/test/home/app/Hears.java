package guest;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class Hears extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) { Main.say("heard " + intent.getAction() + " " + intent.getIntExtra("appWidgetId", -1)); }
}
