package dev.apkbox.latertest;

public class Opened extends android.app.Activity {
    @Override protected void onCreate(android.os.Bundle state) {
        super.onCreate(state);
        App.say("opened " + getIntent().getIntExtra("n", 0) + " in run " + App.run);
    }
}
