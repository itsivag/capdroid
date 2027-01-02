package dev.apkbox.home;

import android.graphics.Bitmap;

/** One entry of the catalog. */
final class App {
  final String id;
  final Info info;
  boolean running, used; // used: its window on the desktop is the one in front
  String shortcut;  // its ID, if this is one of the shortcuts of the owner
  String managedActivity; // exported settings activity of a system-managed app
  App owner;
  String off;       // why the shortcut does not work any more, or null
  int notes; // notifications that deserve a dot on the icon

  App(String id, Info info, boolean running) {
    this.id = id;
    this.info = info;
    this.running = running;
  }

  String label() { return info.label; }

  /** What an APK file says about itself; a null label means "not something to show". */
  static final class Info {
    String label;
    Bitmap icon;     // round, ready to draw
    boolean ownIcon; // false: the app has none, so a letter stands in for it
    int accent;      // a strong colour of the icon
  }

  /** A notification of an app. */
  static final class Note {
    String id, title, text;
    App app;
    long when;
    Bitmap icon; // may be null
    boolean ongoing, silent, busy; // busy: working, for an unknown time
    float progress = -1;           // 0 to 1, or -1 without a progress bar
    Bitmap picture;                // may be null
    boolean wide;                  // the picture is worth showing large
    Action[] actions = {};

    /** The part that makes it news; progress alone does not. */
    String words() { return title + "\n" + text + "\n" + when; }
  }

  /** A button of a notification. */
  static final class Action {
    String title;
    boolean reply, screen;
  }
}
