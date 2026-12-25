package dev.apkbox.home;

import android.view.Choreographer;

/** A number that moves to its target like a damped spring, keeping the speed of the finger. */
final class Spring implements Choreographer.FrameCallback {
  interface Step { void to(float value); }

  private static final float STIFFNESS = 380, DAMPING = 2 * 0.95f * (float) Math.sqrt(STIFFNESS);
  private final Step step;
  private float value, speed, target;
  private long last;
  private boolean running;
  private Runnable end;

  Spring(Step step) { this.step = step; }

  boolean isRunning() { return running; }

  void start(float from, float to, float velocity, Runnable whenDone) {
    stop();
    value = from;
    target = to;
    speed = velocity;
    end = whenDone;
    running = true;
    last = 0;
    Choreographer.getInstance().postFrameCallback(this);
  }

  void stop() {
    running = false;
    Choreographer.getInstance().removeFrameCallback(this);
  }

  @Override public void doFrame(long now) {
    if (!running) return;
    float time = last == 0 ? 0.016f : Math.min(0.05f, (now - last) / 1e9f);
    last = now;
    for (int i = 0; i < 8; i++) {
      speed += (-STIFFNESS * (value - target) - DAMPING * speed) * time / 8;
      value += speed * time / 8;
    }
    // The ends are walls: nothing is drawn beyond them.
    boolean done = Math.abs(value - target) < 0.002f && Math.abs(speed) < 0.05f
        || (target <= 0 && value <= 0) || (target >= 1 && value >= 1);
    if (done) {
      running = false;
      step.to(target);
      if (end != null) end.run();
    } else {
      step.to(value);
      Choreographer.getInstance().postFrameCallback(this);
    }
  }
}
