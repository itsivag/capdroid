package dev.apkbox.zonetest;

public class Main extends android.app.Activity {
    @Override protected void onResume() {
        super.onResume();
        getWindow().getDecorView().postDelayed(() -> System.exit(0), 300);
    }
}
