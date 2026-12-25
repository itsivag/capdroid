package guest;

import android.app.Activity;
import android.os.Bundle;

public class Page extends Activity {
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Main.say(getClass().getSimpleName() + " " + getIntent().getAction() + " to " + getIntent().getStringExtra("to") + " " + getIntent().getLongExtra("n", 0));
    }
    @Override protected void onResume() { super.onResume(); Main.say("resumed " + getClass().getSimpleName()); }
}
