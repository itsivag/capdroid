package life;

import android.content.Intent;
import java.io.File;

/** The system ends the process in the background, and later the user returns. */
final class Death {
    private static File mark() { return new File(Trace.app.getFilesDir(), "died"); }
    static boolean happened() { return mark().exists(); }

    static void before() throws Exception {
        Cases.settle();
        ((Acts.Logged) Trace.find("A")).kept = 5;
        Trace.onMain(() -> Trace.find("A").startActivityForResult(new Intent(Trace.app, Acts.R.class).putExtra("e", "extra"), 3));
        Cases.settle();
        Cases.act("R").kept = 7;
        Trace.app.getSystemService(android.app.LocaleManager.class).setApplicationLocales(android.os.LocaleList.forLanguageTags("fr"));
        Cases.settle();
        Cases.home().run();
        mark().createNewFile();
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    static void after() {
        try {
            mark().delete();
            Trace.same("the top activity starts again", "App.attach First.create Prov.create App.create R.create R.start R.restore R.postCreate R.resume R.postResume R.top+", Cases.settle());
            Trace.same("  with its state", "create7 7 extra", Cases.act("R").saved + " " + Cases.act("R").kept + " " + Cases.act("R").getIntent().getStringExtra("e"));
            Trace.same("  in the app's language", "fr fr", Cases.act("R").getResources().getConfiguration().getLocales().get(0) + " " + Trace.app.getSystemService(android.app.LocaleManager.class).getApplicationLocales().toLanguageTags());
            Trace.expect("  its result goes to the one below", "R.top- R.pause A.create A.start A.restore A.postCreate A.result3,-1,hello A.resume A.postResume A.top+ R.stop R.destroy", Cases.finish("R"));
            Trace.same("  which has its state too", "create5 5", Cases.act("A").saved + " " + Cases.act("A").kept);
            Trace.check("  and focus", () -> Cases.act("A").focus);
        } catch (Throwable e) {
            android.util.Log.e("LIFETEST", "FAIL stopped", e);
        }
        android.util.Log.i("LIFETEST", "done");
    }
}
