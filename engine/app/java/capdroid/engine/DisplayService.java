package capdroid.engine;

import android.graphics.Point;
import android.hardware.display.DisplayManagerGlobal;
import android.hardware.display.IDisplayManager;
import android.hardware.display.IDisplayManagerCallback;
import android.os.RemoteException;
import android.view.Display;
import android.view.DisplayInfo;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** What the phone's screen is like. */
class DisplayService {
    private static final List<IDisplayManagerCallback> callbacks = new CopyOnWriteArrayList<>();
    static final Service service = new Service(IDisplayManager.class)
            .on("getDisplayInfo", a -> (Integer) a[0] == 0 ? info() : null)
            .on("getDisplayIds", a -> new int[] {0})
            .on("registerCallback", a -> callbacks.add((IDisplayManagerCallback) a[0]))
            .on("registerCallbackWithEventMask", a -> callbacks.add((IDisplayManagerCallback) a[0]))
            .on("getOverlaySupport", a -> android.hardware.OverlayProperties.getDefault())
            .on("getPreferredWideGamutColorSpaceId", a -> 0)
            .on("getBrightness", a -> 0.5f)
            .on("isMinimalPostProcessingRequested", a -> false)
            .on("getStableDisplaySize", a -> {
                int[] size = DeviceConfiguration.displaySizePx();
                return DeviceConfiguration.rotation % 2 == 0 ? new Point(size[0], size[1]) : new Point(size[1], size[0]);
            });

    static void onDisplayChanged() {
        for (IDisplayManagerCallback c : callbacks) {
            try {
                c.onDisplayEvent(0, DisplayManagerGlobal.EVENT_DISPLAY_BASIC_CHANGED);
            } catch (RemoteException e) {
                throw e.rethrowFromSystemServer();
            }
        }
    }

    private static DisplayInfo info() {
        DisplayInfo d = new DisplayInfo();
        int[] size = DeviceConfiguration.displaySizePx();
        boolean lies = DeviceConfiguration.rotation % 2 != 0;
        float rate = DeviceConfiguration.rate;
        d.displayId = 0;
        d.type = Display.TYPE_INTERNAL;
        d.name = "Built-in Screen";
        d.uniqueId = "local:0";
        d.flags = Display.FLAG_SUPPORTS_PROTECTED_BUFFERS | Display.FLAG_SECURE | Display.FLAG_TRUSTED;
        d.appWidth = d.logicalWidth = size[0];
        d.appHeight = d.logicalHeight = size[1];
        d.rotation = DeviceConfiguration.rotation;
        d.smallestNominalAppWidth = d.smallestNominalAppHeight = Math.min(size[0], size[1]);
        d.largestNominalAppWidth = d.largestNominalAppHeight = Math.max(size[0], size[1]);
        d.logicalDensityDpi = DeviceConfiguration.density;
        d.physicalXDpi = d.physicalYDpi = DeviceConfiguration.density;
        d.modeId = d.defaultModeId = d.userPreferredModeId = 1;
        d.renderFrameRate = rate;
        d.frameRateVelocityMapping = new java.util.ArrayList<>(java.util.List.of(new android.view.FrameRateVelocityPoint(rate, 0)));     // it never slows down
        d.supportedModes = new Display.Mode[] {new Display.Mode(1, size[lies ? 1 : 0], size[lies ? 0 : 1], rate)};
        d.supportedRefreshRates = new float[] {rate};
        d.presentationDeadlineNanos = (long) (1e9 / rate / 2);
        d.state = d.committedState = Display.STATE_ON;
        return d;
    }
}
