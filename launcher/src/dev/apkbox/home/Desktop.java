package dev.apkbox.home;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.View;

/**
 * On the desktop, apps are in windows over this screen, but the panels that open from the taskbar belong over those windows. The window's
 * program shows that part of this screen on top. So it has to know where it is: a moment before a panel shows here, and before it goes.
 */
final class Desktop {
  /** A desktop is at least this wide, in dp. No tablet is. */
  static final int LEAST = 1270;
  private static final int AHEAD = 60, PAUSE = 300; // ms

  private final Launcher launcher;
  private final Memory memory;
  private int turn;
  private long ready;        // until then, the window lets a panel go that the views before these had
  private Runnable waiting;

  Desktop(Launcher launcher, Memory memory) {
    this.launcher = launcher;
    this.memory = memory;
    // The colours changed. The panel goes and comes again, so that the window sees the wallpaper behind it in the new ones too.
    if (memory.panel != null) { tellNone(); ready = SystemClock.uptimeMillis() + PAUSE; }
  }

  static boolean fits(int width, int height, float density) { return width > height && width / density >= LEAST; }

  /** The views before these had a panel open. */
  boolean isPaused() { return pause() > 0; }
  private long pause() { return Math.max(0, ready - SystemClock.uptimeMillis()); }

  /** This part will show something as soon as `then` has run. */
  void show(Rect at, int corner, boolean dim, Runnable then) {
    tell(at, corner, dim);
    int now = ++turn;
    launcher.postDelayed(() -> { if (now == turn && launcher.isAttachedToWindow()) then.run(); }, pause() + AHEAD);
  }

  /** The panel is there, and may have another size now. */
  void tell(Rect at, int corner, boolean dim) {
    launcher.removeCallbacks(waiting);
    if (isPaused()) {
      launcher.postDelayed(waiting = () -> { if (launcher.isAttachedToWindow()) tell(at, corner, dim); }, pause() + 1);
      return;
    }
    String text = at.left + "," + at.top + "," + at.width() + "," + at.height() + "," + corner + " " + (dim ? "dim" : "-");
    if (text.equals(memory.panel)) return;
    memory.panel = text;
    launcher.request("PANEL", text.substring(0, text.indexOf(' ')), text.substring(text.indexOf(' ') + 1));
  }

  /** The window has a picture of the panel, which fades away while `then` takes it from here. */
  void hide(Runnable then) {
    turn++;
    tellNone();
    launcher.postDelayed(then, AHEAD);
  }

  void tellNone() {
    launcher.removeCallbacks(waiting);
    if (memory.panel == null) return;
    memory.panel = null;
    launcher.request("PANEL", "none", "-");
  }

  static Rect of(View v) { return new Rect(v.getLeft(), v.getTop(), v.getRight(), v.getBottom()); }
}
