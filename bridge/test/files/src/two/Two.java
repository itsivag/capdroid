package dev.apkbox.files.two;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

/** Shows a document that another app passes on, and says whether it could change it. */
public class Two extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Uri uri = getIntent().getData();
        if (uri == null) return;
        String said;
        try (var in = getContentResolver().openInputStream(uri)) { said = new String(in.readAllBytes()).trim(); } catch (Exception e) { said = "" + e; }
        try (var out = getContentResolver().openOutputStream(uri, "wa")) { said += ", may write"; } catch (SecurityException e) { said += ", may not write"; } catch (Exception e) { said += ", " + e; }
        Log.i("FILESTEST2", "saw " + said);
        setResult(RESULT_OK);
        finish();
    }
}
