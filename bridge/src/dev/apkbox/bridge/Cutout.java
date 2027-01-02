package dev.apkbox.bridge;

import android.graphics.Insets;
import android.graphics.Rect;
import android.os.Handler;
import android.view.DisplayCutout;
import android.view.Surface;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * The hole for the camera in the phone's screen. capdroid finds it in the skin's picture (screen/edges.swift) and writes
 * "holes" in the bus folder: a line for each screen size, "WIDTH HEIGHT LEFT TOP RIGHT BOTTOM", in display pixels of the
 * phone as it is normally held. The first line with the display's size counts. Without one, there is no hole.
 */
final class Cutout {
    private static File file;
    private static volatile List<int[]> holes = new ArrayList<>();
    private static final Class<?> device = Hidden.type("com.droidsim.am.DeviceConfiguration");
    private static final DisplayCutout none = (DisplayCutout) Hidden.get(DisplayCutout.class, "NO_CUTOUT", null);

    static void install(String folder) {
        file = new File(folder, "holes");
        read();
        Object front = Hooks.service("display", "android.hardware.display.IDisplayManager", (method, args) -> {
            if (method.getName().equals("getWifiDisplayStatus")) return Hidden.make(Hidden.type("android.hardware.display.WifiDisplayStatus"));   // none; MediaRouter does not expect null
            if (!method.getName().equals("getDisplayInfo") || !args[0].equals(0)) return null;
            return dress(Hidden.invoke(method, Bars.own("display"), args));
        });
        Object known = Hidden.get(Hidden.type("android.hardware.display.DisplayManagerGlobal"), "sInstance", null);
        if (known != null) Hidden.set(known.getClass(), "mDm", known, front);
    }

    static Object dress(Object info) {
        DisplayCutout now = now();
        if (now != none) Hidden.set(info.getClass(), "displayCutout", info, now);
        return info;
    }

    private static boolean read() {
        List<int[]> found = new ArrayList<>();
        try {
            for (String line : file.exists() ? Files.readAllLines(file.toPath()) : new ArrayList<String>()) {
                int[] numbers = java.util.Arrays.stream(line.trim().split(" ")).mapToInt(Integer::parseInt).toArray();
                if (numbers.length == 6) found.add(numbers);
            }
        } catch (IOException | NumberFormatException e) {
            Bridge.log("the camera's hole is not known", e);
        }
        boolean same = found.size() == holes.size();
        for (int i = 0; same && i < found.size(); i++) same = java.util.Arrays.equals(found.get(i), holes.get(i));
        holes = found;
        return !same;
    }

    /** The user chose another size, or hid the skin. */
    static void changed() {
        if (file == null || !read()) return;
        Class<?> controller = Hidden.type("com.droidsim.wm.DisplayController"), windows = Hidden.type("com.droidsim.wm.WindowManagerState");
        ((Handler) Hidden.get(controller, "mHandler", Hidden.run(controller, "get"))).post(() -> {
            Hidden.run(Hidden.type("com.droidsim.services.DisplayService"), "onDisplayChanged");
            Hidden.run(Hidden.run(windows, "get"), "onDisplayChanged", new ArrayList<>());
        });
    }

    /**
     * As the display is held now. The window on the Mac shows a phone that lies always on the same side, and one that is
     * upside down as if it were not. So the hole is where one sees it, and not where rotations by 180 and 270 degrees would have it.
     */
    static DisplayCutout now() {
        if (holes.isEmpty()) return none;
        int[] size = (int[]) Hidden.run(device, "displaySizePx");
        boolean turned = (Integer) Hidden.run(device, "rotation") % 2 != 0;
        int width = size[turned ? 1 : 0], height = size[turned ? 0 : 1];
        for (int[] it : holes) {
            if (it[0] != width || it[1] != height) continue;
            DisplayCutout upright = upright(width, height, new Rect(it[2], it[3], it[4], it[5]));
            return turned ? (DisplayCutout) Hidden.run(upright, "getRotated", width, height, Surface.ROTATION_0, Surface.ROTATION_90) : upright;
        }
        return none;
    }

    /** Like Android's own phones, the bounding rectangle reaches from the edge to the far side of the hole; the path is the hole. */
    private static DisplayCutout upright(int width, int height, Rect hole) {
        int[] far = {hole.right, hole.bottom, width - hole.left, height - hole.top}; // measured from the left, top, right and bottom
        int edge = 0;
        for (int i = 1; i < 4; i++) if (far[i] < far[edge]) edge = i;
        Rect bound = new Rect(hole);
        if (edge == 0) bound.left = 0;
        else if (edge == 1) bound.top = 0;
        else if (edge == 2) bound.right = width;
        else bound.bottom = height;
        Rect[] bounds = new Rect[4];
        for (int i = 0; i < 4; i++) bounds[i] = i == edge ? bound : new Rect();
        Insets safe = Insets.of(edge == 0 ? far[0] : 0, edge == 1 ? far[1] : 0, edge == 2 ? far[2] : 0, edge == 3 ? far[3] : 0);
        float x = hole.width() / 2f, y = hole.height() / 2f;
        String path = bound.equals(hole) ? "M " + hole.left + "," + hole.top + " h " + hole.width() + " v " + hole.height() + " h -" + hole.width() + " z @left"
                : "M " + hole.left + "," + hole.centerY() + " a " + x + "," + y + " 0 1,0 " + 2 * x + ",0 a " + x + "," + y + " 0 1,0 -" + 2 * x + ",0 z @left";
        Object info = Hidden.make(Hidden.type("android.view.DisplayCutout$CutoutPathParserInfo"), width, height, width, height, 1f, path, 0, 1f, 1f);
        return (DisplayCutout) Hidden.make(DisplayCutout.class, safe, bounds[0], bounds[1], bounds[2], bounds[3], Insets.NONE, info);
    }
}
