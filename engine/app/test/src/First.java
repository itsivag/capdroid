package org.capdroid.test.first;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** A text, a button that counts, a field to type in, and a button for the second screen. */
public class First extends Activity {
    private int count;
    private SharedPreferences.OnSharedPreferenceChangeListener heard;     // kept: they are held weakly

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout all = new LinearLayout(this);
        all.setOrientation(LinearLayout.VERTICAL);
        all.setBackgroundColor(Color.rgb(0, 96, 192));
        TextView text = new TextView(this);
        text.setId(1);
        text.setText("Hello from CapDroid");
        text.setTextSize(28);
        text.setTextColor(Color.WHITE);
        all.addView(text);
        Button more = new Button(this);
        more.setId(2);
        more.setText("Count");
        more.setOnClickListener(v -> text.setText("Counted " + ++count));
        all.addView(more);
        EditText field = new EditText(this);
        field.setId(3);
        all.addView(field);
        Button next = new Button(this);
        next.setId(4);
        next.setText("Next");
        next.setOnClickListener(v -> startActivityForResult(new Intent(this, Second.class).putExtra("said", field.getText().toString()), 7));
        all.addView(next);
        all.setFitsSystemWindows(true); // Android draws apps for SDK 35 and newer behind the bars
        TextView background = new TextView(this);
        background.setId(6);
        all.addView(background);
        setContentView(all);
        askFromBehind(background);
    }

    /** As libraries do it, away from the main thread: save a setting that is listened to, and ask for the sensors. */
    private void askFromBehind(TextView to) {
        SharedPreferences kept = getSharedPreferences("behind", MODE_PRIVATE);
        kept.edit().remove("n").commit();
        String[] sensors = new String[1];
        heard = (preferences, key) -> to.setText("heard " + key + ", " + sensors[0]);
        kept.registerOnSharedPreferenceChangeListener(heard);
        new Thread(() -> {
            SensorManager manager = (SensorManager) getSystemService(SENSOR_SERVICE);
            sensors[0] = manager.getSensorList(Sensor.TYPE_ALL).size() + " sensors, " + manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            kept.edit().putInt("n", 1).apply();
        }).start();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        ((TextView) findViewById(1)).setText("Back with " + request + " " + result + " " + data.getStringExtra("answer"));
    }
}
