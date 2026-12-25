package dev.apkbox.pip;

import android.app.Activity;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.PictureInPictureUiState;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.util.Log;
import android.util.Rational;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import java.util.List;

/** Says what happens to it. The test on the Mac says by a key what comes next. */
public class Main extends Activity {
    private View view;
    private boolean byHint;
    private BroadcastReceiver receiver;

    void say(String what) { Log.i("PIP", getClass().getSimpleName() + " " + what); }
    private String size() {
        Configuration now = getResources().getConfiguration();
        return now.screenWidthDp + "x" + now.screenHeightDp;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        say("create " + isInPictureInPictureMode());
        view = new View(this) {
            @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) { say("view " + w + "x" + h); }
        };
        view.setBackgroundColor(Color.rgb(0, 200, 0));
        view.setFocusableInTouchMode(true);
        setContentView(view);
        view.requestFocus();
    }
    @Override protected void onStart() { super.onStart(); say("start"); }
    @Override protected void onRestart() { super.onRestart(); say("restart"); }
    @Override protected void onResume() { super.onResume(); say("resume " + size()); }
    @Override protected void onPause() { super.onPause(); say("pause"); }
    @Override protected void onStop() { super.onStop(); say("stop"); }
    @Override protected void onDestroy() { super.onDestroy(); say("destroy"); if (receiver != null) unregisterReceiver(receiver); }
    @Override protected void onUserLeaveHint() {
        say("leave");
        if (byHint) say("entered " + enterPictureInPictureMode(new PictureInPictureParams.Builder().build()));
    }
    @Override public void onPictureInPictureModeChanged(boolean is, Configuration now) {
        super.onPictureInPictureModeChanged(is, now);
        WindowInsets insets = getWindowManager().getCurrentWindowMetrics().getWindowInsets();
        say("mode " + is + " " + isInPictureInPictureMode() + " " + now.screenWidthDp + "x" + now.screenHeightDp + " bars " + insets.getInsets(WindowInsets.Type.systemBars()).top);
    }
    @Override public void onPictureInPictureUiStateChanged(PictureInPictureUiState state) { say("moving " + state.isTransitioningToPip()); }

    @Override public boolean onKeyDown(int code, KeyEvent event) {
        PictureInPictureParams.Builder params = new PictureInPictureParams.Builder();
        switch (code) {
            case KeyEvent.KEYCODE_A:
                List<?> all = List.of(getPackageManager().getSystemAvailableFeatures());
                say("feature " + getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) + " " + all.stream().anyMatch(it -> PackageManager.FEATURE_PICTURE_IN_PICTURE.equals(((android.content.pm.FeatureInfo) it).name)));
                break;
            case KeyEvent.KEYCODE_B: say("entered " + enterPictureInPictureMode(params.setAspectRatio(new Rational(1, 1)).build())); break;
            case KeyEvent.KEYCODE_C:
                receiver = new BroadcastReceiver() {
                    @Override public void onReceive(Context context, Intent intent) {
                        say("pressed");
                        setPictureInPictureParams(new PictureInPictureParams.Builder().setAspectRatio(new Rational(1, 2)).setActions(List.of()).build());
                    }
                };
                registerReceiver(receiver, new IntentFilter("dev.apkbox.pip.PRESS"), Context.RECEIVER_NOT_EXPORTED);
                PendingIntent press = PendingIntent.getBroadcast(this, 0, new Intent("dev.apkbox.pip.PRESS").setPackage(getPackageName()), PendingIntent.FLAG_IMMUTABLE);
                setPictureInPictureParams(params.setAutoEnterEnabled(true).setAspectRatio(new Rational(16, 9)).setActions(List.of(new RemoteAction(Icon.createWithResource(this, android.R.drawable.ic_media_play), "Play", "Play", press))).build());
                say("params");
                break;
            case KeyEvent.KEYCODE_D: setPictureInPictureParams(params.setAutoEnterEnabled(false).build()); byHint = true; say("hint"); break;
            case KeyEvent.KEYCODE_E: byHint = false; say("no hint"); break;
            case KeyEvent.KEYCODE_F:
                try { setPictureInPictureParams(params.setAspectRatio(new Rational(3, 1)).build()); say("extreme"); } catch (IllegalArgumentException e) { say("refused"); }
                break;
            case KeyEvent.KEYCODE_G: startActivity(new Intent(this, Again.class)); break;
            case KeyEvent.KEYCODE_H: startActivity(new Intent(this, Never.class)); break;
            case KeyEvent.KEYCODE_I: say("entered " + enterPictureInPictureMode(params.build())); view.postDelayed(() -> startActivity(new Intent(this, Never.class)), 2500); break;
            case KeyEvent.KEYCODE_J: say("entered " + enterPictureInPictureMode(params.build())); view.postDelayed(this::finish, 2500); break;
            case KeyEvent.KEYCODE_K: try { say("entered " + enterPictureInPictureMode(params.build())); } catch (IllegalStateException e) { say("unsupported"); } break;
        }
        return super.onKeyDown(code, event);
    }
}
