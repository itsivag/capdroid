package dev.apkbox.home;

import java.util.HashMap;
import java.util.Map;

/** What the tray must not forget when its views are made again for other colours. */
final class Memory {
  final Map<String, Long> dismissed = new HashMap<>();   // notification id -> when
  final Map<String, Boolean> open = new HashMap<>();     // cards that were opened or closed
  final Map<String, String[]> sent = new HashMap<>();    // notification id -> reply, and the words it answered
  String replyTo, draft = "";                            // the notification being answered
  int replyWith;                                         // and the button for it
  float quickAt;                                         // 0: a row of tiles, 1: the full panel
  boolean sizes;                                         // the list of screen sizes is open
  int scrolled;
  String panel;                                          // what the window shows over the apps on the desktop, or null
}
