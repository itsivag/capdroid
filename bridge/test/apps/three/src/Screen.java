package dev.apkbox.apps.three;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.ResultReceiver;
import android.util.Log;
import android.widget.TextView;

/** Says on the screen, in the log and to the caller what it was started with. */
abstract class Screen extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView view = new TextView(this);
        view.setText(getClass().getSimpleName() + "\n" + getIntent());
        setContentView(view);
        tell(getIntent(), "created");
    }
    @Override protected void onNewIntent(Intent intent) { tell(intent, "new intent"); }
    @Override protected void onResume() {
        super.onResume();
        if (getIntent().getBooleanExtra("die", false)) getWindow().getDecorView().postDelayed(() -> Runtime.getRuntime().halt(0), 300);
        else if (getIntent().getBooleanExtra("back", false)) finish(); // without a result
    }
    protected void tell(Intent intent, String how) {
        Bundle all = new Bundle();
        all.putString("how", how + " " + getClass().getSimpleName() + " as " + getComponentName().getShortClassName());
        all.putString("referrer", "" + getReferrer());
        all.putString("caller", getCallingPackage() + " " + (getCallingActivity() == null ? null : getCallingActivity().getShortClassName()));
        all.putString("intent", intent.getAction() + " " + intent.getDataString() + " " + intent.getStringExtra("word") + " " + intent.getStringExtra(Intent.EXTRA_TEXT));
        Uri file = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        if (file != null) all.putString("file", read(file));
        android.graphics.Bitmap picture = intent.getParcelableExtra("picture");
        if (picture != null) all.putString("file", picture.getWidth() + " " + Integer.toHexString(picture.getPixel(300, 200)));
        Log.i("APPSTEST2", "" + all);
        ResultReceiver to = intent.getParcelableExtra("to");
        if (to != null) to.send(1, all);
        if (intent.hasExtra("answer")) {
            setResult(intent.getIntExtra("answer", 0), new Intent("answered", Uri.parse("apkbox:answer")).putExtras(all));
            finish();
        }
    }
    private String read(Uri file) {
        try (ParcelFileDescriptor opened = getContentResolver().openFileDescriptor(file, "r"); java.io.InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(opened)) {
            String said = opened.getStatSize() + " bytes: " + new String(in.readAllBytes()).substring(0, 9) + " " + getContentResolver().getType(file);
            try {
                getContentResolver().openInputStream(Uri.withAppendedPath(file, "other")).close();
                return said + ", and another one";
            } catch (SecurityException e) {
                return said + ", not others";
            }
        } catch (Exception e) {
            return "" + e;
        }
    }
}
