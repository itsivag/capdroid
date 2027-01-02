package capdroid.engine;

import android.hardware.input.IInputManager;
import android.view.InputDevice;
import android.view.KeyCharacterMap;

/** Android's service for things that one types and points with. This phone has the screen and a keyboard that is not there. */
class Keyboard {
    static final int SCREEN = 1;

    private static native KeyCharacterMap map(int device, String file);

    static Service service() {
        String file = System.getenv("ANDROID_ROOT") + "/usr/keychars/Virtual.kcm";
        InputDevice keys = new InputDevice.Builder().setId(KeyCharacterMap.VIRTUAL_KEYBOARD).setName("Virtual").setDescriptor("virtual").setGeneration(1)
                .setSources(InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_DPAD).setKeyboardType(InputDevice.KEYBOARD_TYPE_ALPHABETIC)
                .setKeyCharacterMap(map(KeyCharacterMap.VIRTUAL_KEYBOARD, file)).setIsVirtualDevice(true).build();
        InputDevice screen = new InputDevice.Builder().setId(SCREEN).setName("touchscreen").setDescriptor("touchscreen").setGeneration(1)
                .setSources(InputDevice.SOURCE_TOUCHSCREEN).setKeyCharacterMap(map(SCREEN, file)).build();
        return new Service(IInputManager.class)
                .on("getInputDeviceIds", a -> new int[] {keys.getId(), SCREEN})
                .on("getInputDevice", a -> (Integer) a[0] == SCREEN ? screen : (Integer) a[0] == keys.getId() ? keys : null)
                .on("hasKeys", a -> {
                    java.util.Arrays.fill((boolean[]) a[3], true);
                    return true;
                })
                .on("getKeyCodeForKeyLocation", a -> a[1])
                .on("getMousePointerSpeed", a -> 0)
                .on("isInTabletMode", a -> 0)
                .on("isMicMuted", a -> 0);
    }
}
