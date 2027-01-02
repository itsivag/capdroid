package capdroid.engine;

import android.content.Intent;
import android.os.BatteryManager;
import android.os.BatteryProperty;
import android.os.IBatteryPropertiesRegistrar;

/** A phone at the socket with a full battery, unless CapDroid says something else. */
class BatteryService {
    static final Service service = new Service(IBatteryPropertiesRegistrar.class).on("getProperty", a -> {
        BatteryProperty to = (BatteryProperty) a[1];
        switch ((Integer) a[0]) {
            case BatteryManager.BATTERY_PROPERTY_CAPACITY -> to.setLong(100);
            case BatteryManager.BATTERY_PROPERTY_STATUS -> to.setLong(BatteryManager.BATTERY_STATUS_FULL);
            case BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER -> to.setLong(4_000_000);
            case BatteryManager.BATTERY_PROPERTY_CURRENT_NOW, BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE -> to.setLong(0);
            default -> {
                return -1;
            }
        }
        return 0;
    }).on("scheduleUpdate", a -> null);

    static Intent stickyIntent() {
        return new Intent(Intent.ACTION_BATTERY_CHANGED).addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_FULL)
                .putExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_GOOD)
                .putExtra(BatteryManager.EXTRA_PRESENT, true)
                .putExtra(BatteryManager.EXTRA_LEVEL, 100)
                .putExtra(BatteryManager.EXTRA_SCALE, 100)
                .putExtra(BatteryManager.EXTRA_BATTERY_LOW, false)
                .putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_AC)
                .putExtra(BatteryManager.EXTRA_VOLTAGE, 4200)
                .putExtra(BatteryManager.EXTRA_TEMPERATURE, 250)
                .putExtra(BatteryManager.EXTRA_TECHNOLOGY, "Li-ion");
    }
}
