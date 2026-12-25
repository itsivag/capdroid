package dev.apkbox.home;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The permissions of an app that the user allows together, as Permits.java in the bridge asks for them. */
final class Group {
  private static final String A = "android.permission.";
  static final String FINE = A + "ACCESS_FINE_LOCATION", COARSE = A + "ACCESS_COARSE_LOCATION", ALWAYS = A + "ACCESS_BACKGROUND_LOCATION", NOTES = A + "POST_NOTIFICATIONS",
      SOME = A + "READ_MEDIA_VISUAL_USER_SELECTED";
  private static final String[][] ALL = { // name, picture, permissions
      {"Calendar", "calendar", "READ_CALENDAR", "WRITE_CALENDAR"},
      {"Call logs", "call_log", "READ_CALL_LOG", "WRITE_CALL_LOG", "PROCESS_OUTGOING_CALLS"},
      {"Camera", "camera", "CAMERA"},
      {"Contacts", "contacts", "READ_CONTACTS", "WRITE_CONTACTS", "GET_ACCOUNTS"},
      {"Files", "storage", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE"},
      {"Location", "location", "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION"},
      {"Microphone", "microphone", "RECORD_AUDIO"},
      {"Music and audio", "read_media_aural", "READ_MEDIA_AUDIO"},
      {"Nearby devices", "nearby_devices", "BLUETOOTH_SCAN", "BLUETOOTH_CONNECT", "BLUETOOTH_ADVERTISE", "UWB_RANGING", "NEARBY_WIFI_DEVICES", "RANGING"},
      {"Notifications", null, "POST_NOTIFICATIONS"},
      {"Phone", "phone_calls", "READ_PHONE_STATE", "READ_PHONE_NUMBERS", "CALL_PHONE", "USE_SIP", "ANSWER_PHONE_CALLS", "ACCEPT_HANDOVER"},
      {"Photos and videos", "read_media_visual", "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "ACCESS_MEDIA_LOCATION", "READ_MEDIA_VISUAL_USER_SELECTED"},
      {"Physical activity", "activity_recognition", "ACTIVITY_RECOGNITION"},
      {"Body sensors", "sensors", "BODY_SENSORS", "BODY_SENSORS_BACKGROUND"},
      {"SMS", "sms", "SEND_SMS", "RECEIVE_SMS", "READ_SMS", "RECEIVE_MMS", "RECEIVE_WAP_PUSH", "READ_CELL_BROADCASTS"}};

  String name, picture;
  final List<String> permissions = new ArrayList<>();
  private Map<String, String> choices;
  private boolean old;

  /** Those that an app declares, but notifications, which have a page of their own. */
  static List<Group> of(PackageManager packages, PackageInfo app, Map<String, String> choices) {
    List<Group> all = new ArrayList<>();
    int target = app.applicationInfo.targetSdkVersion;
    for (String each : app.requestedPermissions == null ? new String[0] : app.requestedPermissions) {
      if (each.equals(NOTES) || target >= 33 && each.endsWith("_EXTERNAL_STORAGE")) continue;
      String name = null, picture = null;
      for (String[] group : ALL) for (int i = 2; i < group.length; i++) if (each.equals(A + group[i])) { name = group[0]; picture = group[1]; }
      if (target < 33 && each.endsWith("ACCESS_MEDIA_LOCATION")) name = "Files";
      if (name == null) try {   // one that another app defines, perhaps
        PermissionInfo info = packages.getPermissionInfo(each, 0);
        if (info.getProtection() != PermissionInfo.PROTECTION_DANGEROUS) continue;
        name = String.valueOf(info.loadLabel(packages));
      } catch (PackageManager.NameNotFoundException e) {
        continue;
      }
      Group in = null;
      for (Group known : all) if (known.name.equals(name)) in = known;
      if (in == null) {
        all.add(in = new Group());
        in.name = name;
        in.picture = picture;
        in.choices = choices;
        in.old = target < 23;
      }
      in.permissions.add(each);
    }
    all.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
    return all;
  }

  static String choice(Map<String, String> choices, String permission, boolean old) {
    String how = choices.get(permission);
    return how != null ? how : choices.containsKey("*") || old ? "granted" : "ask";
  }

  String choice(String permission) { return choice(choices, permission, old); }
  boolean has(String permission) { return permissions.contains(permission) && !choice(permission).matches("ask|denied|fixed"); }
  boolean allowed() {
    for (String each : permissions) if (has(each)) return true;
    return some();
  }
  boolean some() { return isPhotos() && "selected".equals(choices.get(SOME)); }
  boolean refused() {
    for (String each : permissions) if (choice(each).matches("denied|fixed")) return !allowed();
    return false;
  }
  boolean once() {
    for (String each : permissions) if (choice(each).equals("once")) return true;
    return false;
  }
  boolean isLocation() { return "location".equals(picture); }
  boolean isPhotos() { return "read_media_visual".equals(picture); }
  boolean whileUsed() { return isLocation() || "camera".equals(picture) || "microphone".equals(picture); }

  String says() {
    if (!allowed()) return refused() ? "Not allowed" : "Ask every time";
    return some() ? "Limited access" : once() ? "Only this time" : isLocation() && has(ALWAYS) ? "Allowed all the time" : whileUsed() ? "Allowed only while in use" : "Allowed";
  }
}
