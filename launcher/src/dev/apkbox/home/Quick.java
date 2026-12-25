package dev.apkbox.home;

import android.os.SystemClock;
import java.util.ArrayList;
import java.util.List;

/** The quick settings: what the catalog says, and what the user just chose. */
final class Quick {
  /** A number the user can change. Their choice counts at once, for as long as capdroid may need to confirm it. */
  static final class Setting {
    static final long WAIT = 2000;
    private int told = -1, wanted = -1; // -1: none
    private long at;

    void tell(int value) {
      told = value;
      if (told == wanted) wanted = -1;
    }
    void want(int value) { wanted = value; at = SystemClock.uptimeMillis(); }
    boolean exists() { return told >= 0; }
    int value() { return told >= 0 && wanted >= 0 && SystemClock.uptimeMillis() - at < WAIT ? wanted : told; }
  }

  final Setting dark = new Setting(), volume = new Setting(), size = new Setting();
  List<String> sizes = new ArrayList<>();
  boolean rotate;
  int loud = 50; // the volume that unmuting goes back to

  boolean hasSizes() { return sizes.size() > 1 && size.exists(); }
  boolean isEmpty() { return !dark.exists() && !volume.exists() && !rotate && !hasSizes(); }
}
