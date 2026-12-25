package life;

import android.app.Activity;
import android.app.Fragment;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.View;

public final class Acts {
    /** Logs every callback of an activity. */
    public abstract static class Logged extends Activity {
        boolean focus, resumedTop;
        int kept;               // comes back only through the saved state
        Object object;
        String saved = "none", pausing = "", ending = "", config = "";

        void add(String what) { Trace.add(Trace.name(this) + "." + what); }

        @Override protected void onCreate(Bundle state) {
            super.onCreate(state);
            synchronized (Trace.alive) { Trace.alive.add(this); }
            if (state != null) saved = "create" + state.getInt("kept");
            object = getLastNonConfigurationInstance();
            add("create");
            View view = new View(this);
            view.setBackgroundColor(0xFF2060A0);
            setContentView(view);
        }
        @Override protected void onStart() { super.onStart(); add("start"); }
        @Override protected void onRestart() { super.onRestart(); add("restart"); }
        @Override protected void onRestoreInstanceState(Bundle state) { super.onRestoreInstanceState(state); kept = state.getInt("kept"); add("restore"); }
        @Override protected void onPostCreate(Bundle state) { super.onPostCreate(state); add("postCreate"); }
        @Override protected void onResume() { super.onResume(); add("resume"); }
        @Override protected void onPostResume() { super.onPostResume(); add("postResume"); }
        @Override public void onTopResumedActivityChanged(boolean top) { super.onTopResumedActivityChanged(top); resumedTop = top; add(top ? "top+" : "top-"); }
        @Override public void onWindowFocusChanged(boolean has) { super.onWindowFocusChanged(has); focus = has; }
        @Override protected void onUserLeaveHint() { super.onUserLeaveHint(); add("leave"); }
        @Override protected void onPause() { super.onPause(); pausing = "" + isFinishing() + isChangingConfigurations(); add("pause"); }
        @Override protected void onSaveInstanceState(Bundle state) { super.onSaveInstanceState(state); state.putInt("kept", kept); add("save"); }
        @Override protected void onStop() { super.onStop(); add("stop"); }
        @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); add("new"); }
        @Override protected void onActivityResult(int request, int result, Intent data) { super.onActivityResult(request, result, data); add("result" + request + "," + result + "," + (data == null ? null : data.getStringExtra("r"))); }
        @Override public void onConfigurationChanged(Configuration c) { super.onConfigurationChanged(c); config = c.orientation + "," + (c.uiMode & 0x30); add("config"); }
        @Override public Object onRetainNonConfigurationInstance() { return "kept object"; }
        @Override protected void onDestroy() {
            super.onDestroy();
            synchronized (Trace.alive) { Trace.alive.remove(this); }
            ending = "" + isFinishing() + isChangingConfigurations();
            add("destroy");
        }
    }

    public static final class A extends Logged {
        private static boolean started;
        @Override protected void onCreate(Bundle state) {
            super.onCreate(state);
            if (started || Death.happened() || state != null) return;
            started = true;
            new Thread(() -> Cases.run(getIntent()), "cases").start();
        }
    }
    public static final class B extends Logged { }
    public static final class C extends Logged { }
    public static final class T extends Logged { }
    public static final class Top extends Logged { }
    public static final class Task extends Logged { }
    public static final class One extends Logged { }
    public static final class K extends Logged { }
    /** Finishes before it is shown. */
    public static final class F extends Logged { @Override protected void onCreate(Bundle state) { super.onCreate(state); finish(); } }
    /** Gives a result. */
    public static final class R extends Logged {
        @Override protected void onCreate(Bundle state) { super.onCreate(state); setResult(RESULT_OK, new Intent().putExtra("r", "hello")); }
    }

    /** Has a fragment, a video-like surface, and things that move. */
    public static final class V extends Logged implements android.view.SurfaceHolder.Callback {
        android.view.SurfaceView video;
        volatile boolean surface;
        volatile int frames, draws, steps;
        android.animation.ObjectAnimator forever;
        @Override protected void onCreate(Bundle state) {
            super.onCreate(state);
            android.widget.FrameLayout all = new android.widget.FrameLayout(this);
            all.setId(7);
            video = new android.view.SurfaceView(this);
            video.getHolder().addCallback(this);
            all.addView(video, 200, 200);
            View moving = new View(this) { @Override protected void onDraw(android.graphics.Canvas c) { draws++; c.drawColor(0xFFC03030); postInvalidateOnAnimation(); } };
            all.addView(moving, 100, 100);
            forever = android.animation.ObjectAnimator.ofFloat(moving, "alpha", .5f, 1f).setDuration(300);
            forever.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            forever.addUpdateListener(it -> steps++);
            forever.start();
            setContentView(all);
            if (state == null) getFragmentManager().beginTransaction().add(7, new Part()).commit();
        }
        @Override public void surfaceCreated(android.view.SurfaceHolder h) { surface = true; }
        @Override public void surfaceChanged(android.view.SurfaceHolder h, int f, int w, int height) { }
        @Override public void surfaceDestroyed(android.view.SurfaceHolder h) { surface = false; }
    }

    public static final class Part extends Fragment {
        private static void add(String what) { Trace.add("part." + what); }
        @Override public void onAttach(android.content.Context c) { super.onAttach(c); add("attach"); }
        @Override public void onCreate(Bundle b) { super.onCreate(b); add("create"); }
        @Override public View onCreateView(android.view.LayoutInflater i, android.view.ViewGroup g, Bundle b) { add("view"); return new View(getActivity()); }
        @Override public void onStart() { super.onStart(); add("start"); }
        @Override public void onResume() { super.onResume(); add("resume"); }
        @Override public void onPause() { super.onPause(); add("pause"); }
        @Override public void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); add("save"); }
        @Override public void onStop() { super.onStop(); add("stop"); }
        @Override public void onDestroyView() { super.onDestroyView(); add("destroyView"); }
        @Override public void onDestroy() { super.onDestroy(); add("destroy"); }
        @Override public void onDetach() { super.onDetach(); add("detach"); }
    }
}
