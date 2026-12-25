package life;

import android.app.ActivityManager.RunningAppProcessInfo;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.view.Choreographer;
import java.io.File;
import java.nio.file.Files;

/** The app goes to the background and comes back. */
final class Away {
    private static final String LEFT = "A.top- A.leave A.pause A.stop A.save App.trim20", BACK = "A.restart A.start A.resume A.postResume A.top+";
    private static volatile int beats;
    private static volatile boolean beating;

    private static String told() throws Exception {
        String[] all = new String(Files.readAllBytes(new File(System.getenv("APKBOX_BUS"), System.getenv("APKBOX_INSTANCE") + ".life").toPath())).split("\t");
        return all[0] + " " + all[1];
    }

    private static void beat(long time) { beats++; if (beating) Choreographer.getInstance().postFrameCallback(Away::beat); }

    static void all() throws Exception {
        // The stack is A.
        Trace.same("importance in front", RunningAppProcessInfo.IMPORTANCE_FOREGROUND, Cases.importance());
        Trace.expect("home", LEFT, Cases.home());
        Trace.check("  no focus", () -> !Cases.act("A").focus);
        Trace.same("  importance", RunningAppProcessInfo.IMPORTANCE_CACHED, Cases.importance());
        Trace.same("  told apkbox", "background asked", told());
        Trace.expect("  again changes nothing", "", Cases.home());
        Trace.expect("  no activity from the background", "", () -> Trace.app.startActivity(new Intent(Trace.app, Acts.B.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
        Trace.expect("in front again", BACK, Cases.show());
        Trace.check("  focus", () -> Cases.act("A").focus);
        Trace.same("  importance", RunningAppProcessInfo.IMPORTANCE_FOREGROUND, Cases.importance());
        Trace.same("  told apkbox", "foreground asked", told());
        Trace.expect("  again changes nothing", "", Cases.show());
        Trace.expect("behind another app, not left", LEFT.replace("A.leave ", ""), () -> Cases.ask("background\t0"));
        Trace.expect("rotated meanwhile", "", Cases.rotate("90"));
        Trace.expect("  and in front", Cases.remade("A"), Cases.show());
        Trace.expect("  and rotated back", Cases.again("A"), Cases.rotate("0"));

        // Several activities
        Cases.start("A", "B").run();
        Cases.settle();
        Trace.expect("home from B over A", LEFT.replace("A.", "B."), Cases.home());
        Trace.expect("  back", BACK.replace("A.", "B."), Cases.show());
        Cases.start("B", "T").run();
        Cases.settle();
        Trace.expect("home from T, which shows B", "T.top- T.leave T.pause T.stop T.save B.stop B.save App.trim20 | T.top- T.leave T.pause B.stop B.save T.stop T.save App.trim20 | T.top- T.leave B.stop B.save T.pause T.stop T.save App.trim20 | B.stop B.save T.top- T.leave T.pause T.stop T.save App.trim20", Cases.home());
        Trace.expect("  back", "T.restart T.start T.resume T.postResume T.top+ B.restart B.start | T.restart T.start T.resume T.postResume B.restart B.start T.top+", Cases.show());
        Cases.finish("T").run();
        Cases.settle();
        Trace.onMain(() -> Cases.act("B").finish());
        Trace.expect("home while B finishes", "", () -> { Cases.home().run(); Cases.settle(); });
        Trace.expect("  A comes back", BACK, Cases.show());
        Trace.onMain(() -> Cases.act("A").startActivity(new Intent(Cases.act("A"), Acts.B.class)));
        Trace.expect("home while B starts", "", () -> { Cases.home().run(); Cases.settle(); });
        Trace.expect("  B is there afterwards", "", () -> { Cases.show().run(); Cases.settle(); });
        Trace.check("  and in front", () -> Cases.act("B").resumedTop && Cases.act("B").focus);
        Cases.finish("B").run();
        Cases.settle();

        // Windows and what moves in them
        Dialog[] dialog = new Dialog[1];
        Trace.onMain(() -> { dialog[0] = new AlertDialog.Builder(Cases.act("A")).setMessage("dialog").create(); dialog[0].show(); });
        Trace.check("dialog has focus", () -> dialog[0].getWindow().getDecorView().hasWindowFocus());
        Cases.settle();
        Trace.expect("home with a dialog", LEFT, Cases.home());
        Trace.check("  it has no focus", () -> !dialog[0].getWindow().getDecorView().hasWindowFocus());
        Trace.check("  and is not visible", () -> dialog[0].getWindow().getDecorView().getWindowVisibility() != 0);
        Trace.expect("  back", BACK, Cases.show());
        Trace.check("  it has focus again", () -> dialog[0].getWindow().getDecorView().hasWindowFocus() && dialog[0].getWindow().getDecorView().getWindowVisibility() == 0);
        Trace.onMain(dialog[0]::dismiss);
        Cases.start("A", "V").run();
        Cases.settle();
        Acts.V v = (Acts.V) Cases.act("V");
        Trace.check("the video has its surface", () -> v.surface && v.steps > 3);
        beating = true;
        Trace.onMain(() -> beat(0));
        Trace.expect("home from V", "V.top- V.leave part.pause V.pause part.stop V.stop part.save V.save App.trim20 | V.top- V.leave part.pause V.pause part.stop V.stop V.save part.save App.trim20", Cases.home());
        Trace.same("  the video's surface is gone", false, v.surface);
        Thread.sleep(1200); // Android lets endless animations go on for a second
        int steps = v.steps, draws = v.draws, beat = beats;
        Thread.sleep(200);
        Trace.same("  nothing draws or moves", "0 0", (v.steps - steps) + " " + (v.draws - draws));
        android.util.Log.i("LIFETEST", "(frame callbacks in 200 ms: " + (beats - beat) + ")");
        beating = false;
        Trace.expect("  back", "V.restart V.start part.start V.resume part.resume V.postResume V.top+", Cases.show());
        int before = v.steps, drawn = v.draws;
        Trace.check("  it moves again", () -> v.surface && v.steps > before + 2 && v.draws > drawn + 2);
        Cases.finish("V").run();
        Cases.settle();

        // Services go on
        Intent srv = new Intent(Trace.app, Srv.class);
        Trace.app.startService(srv);
        Cases.settle();
        Trace.expect("home with a service", LEFT, Cases.home());
        Trace.same("  importance", RunningAppProcessInfo.IMPORTANCE_SERVICE, Cases.importance());
        int ticks = Srv.ticks;
        Trace.check("  it goes on", () -> Srv.ticks > ticks + 5);
        Cases.show().run();
        Cases.settle();
        Trace.app.startForegroundService(srv.putExtra("front", true));
        Cases.settle();
        Cases.home().run();
        Trace.same("  importance in the foreground", RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE, Cases.importance());
        Trace.app.stopService(srv);
        Cases.show().run();
        Cases.settle();

        // Many times, also from several sides at once
        for (int i = 0; i < 10; i++) { Cases.home().run(); Cases.show().run(); }
        Trace.same("ten times", String.join(" ", java.util.Collections.nCopies(10, LEFT + " " + BACK)), Cases.settle());
        Thread[] all = new Thread[4];
        for (int i = 0; i < 4; i++) {
            Trace.Work what = i % 2 == 0 ? Cases.home() : Cases.show();
            (all[i] = new Thread(() -> { try { for (int n = 0; n < 5; n++) what.run(); } catch (Exception e) { Trace.report("at once", false, " " + e); } })).start();
        }
        for (Thread each : all) each.join();
        Cases.show().run();
        Cases.settle();
        Trace.check("at once, and then in front", () -> Cases.act("A").resumedTop && Cases.act("A").focus);

        // Back, and the end of the last activity
        Trace.expect("Back on the first activity", LEFT.replace("A.leave ", ""), Cases.key("BACK"));
        Trace.check("  told apkbox", () -> { try { return told().equals("background back"); } catch (Exception e) { return false; } });
        Trace.expect("  and in front again", BACK, Cases.show());
        Trace.expect("moveTaskToBack()", LEFT.replace("A.leave ", ""), () -> Trace.onMain(() -> Cases.act("A").moveTaskToBack(true)));
        Trace.expect("  and in front again", BACK, Cases.show());
        Cases.home().run();
        Cases.settle();
        Trace.expect("a notification's intent opens B", Cases.up("B"), () -> android.app.PendingIntent.getActivity(Trace.app, 1, new Intent(Trace.app, Acts.B.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), android.app.PendingIntent.FLAG_IMMUTABLE).send());
        Trace.check("  told apkbox", () -> { try { return told().equals("foreground itself"); } catch (Exception e) { return false; } });
        Trace.expect("  and A is below it", "B.top- B.pause " + BACK + " B.stop B.destroy", Cases.finish("B"));
        Trace.expect("the last activity finishes", "A.top- A.pause A.stop A.destroy App.trim20", Cases.finish("A"));
        Trace.check("  told apkbox", () -> { try { return told().equals("background finished"); } catch (Exception e) { return false; } });
        Trace.same("  importance", RunningAppProcessInfo.IMPORTANCE_CACHED, Cases.importance());
        Trace.expect("  and in front again", Cases.up("A"), Cases.show());
    }
}
