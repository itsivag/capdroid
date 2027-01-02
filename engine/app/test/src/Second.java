package org.capdroid.test.first;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;

public class Second extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Button done = new Button(this);
        done.setId(5);
        done.setText("Heard " + getIntent().getStringExtra("said"));
        done.setOnClickListener(v -> {
            setResult(RESULT_OK, new Intent().putExtra("answer", "yes"));
            finish();
        });
        done.setFitsSystemWindows(true);
        setContentView(done);
    }
}
