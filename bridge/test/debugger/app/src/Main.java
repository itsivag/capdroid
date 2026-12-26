package debugme;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;
import android.widget.TextView;

/** Calls step() and total() twice a second, on the main thread. A debugger stops in them and reads what they were given. */
public class Main extends Activity {
    private int count, sum;
    private final int[] data = new int[1000];
    private final Handler handler = new Handler();

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        TextView text = new TextView(this);
        text.setText("Debug me");
        setContentView(text);
        Log.i("debugme", "created");
        tick();
    }

    private void tick() {
        step(++count, "number " + count);
        // Often enough to be compiled: a debugger that steps out of add() comes back to compiled code.
        for (int i = 0; i < 200; i++) sum = total(1000);
        handler.postDelayed(this::tick, 500);
    }

    private int total(int limit) {
        int result = 0;
        for (int i = 0; i < limit; i++) result += add(data[i]);
        return result;
    }

    private int add(int value) {
        return value + 1;
    }

    private void step(int number, String words) {
        Log.i("debugme", "step " + number + " " + words);
    }
}
