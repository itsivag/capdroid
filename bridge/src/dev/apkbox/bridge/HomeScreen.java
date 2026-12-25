package dev.apkbox.bridge;

import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.os.Parcel;
import android.os.RemoteException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * What apps and the home screen, which is an app of its own, have to do with each other: shortcuts, pinned shortcuts and
 * widgets. On Android system services are between them; here each side asks the other one directly.
 */
final class HomeScreen {
    static final String APP = "dev.apkbox.home";
    /** What each side asks of the other's Desk. */
    static final int CHANGED = 50, PIN_SHORTCUT = 51, PIN_WIDGET = 52, WIDGETS = 53, NEWS = 54, AGAIN = 55;

    private static final ExecutorService telling = Executors.newSingleThreadExecutor(work -> {
        Thread thread = new Thread(work, "apkbox-home");
        thread.setDaemon(true);
        return thread;
    });

    /** Whether this is the home screen's own process. */
    static boolean here() { return APP.equals(Hidden.self()); }

    static void install() {
        for (Runnable each : new Runnable[] {Shortcuts::install, Launchers::install, Widgets::install}) {
            try {
                each.run();
            } catch (LinkageError | RuntimeException e) {   // a new version of apksim, perhaps: go on with its own
                Bridge.log("the home screen does not work with this app", e);
            }
        }
    }

    /** The app knows its name and is on the bus. */
    static void ready() {
        try {
            Widgets.ready();
        } catch (LinkageError | RuntimeException e) {
            Bridge.log("there are no widgets", e);
        }
    }

    /** The home screen, if there is one. */
    static Link link() { return here() ? null : Bridge.bus.to(APP); }

    /** The shortcuts of an app are others now. */
    static void changed(String app) {
        if (here()) { Launchers.changed(app); return; }
        telling.execute(() -> {
            Link home = link();
            if (home == null) return;
            try {
                Hooks.ask(home, CHANGED, data -> {}, reply -> null);
            } catch (RemoteException | RuntimeException e) {
                Bridge.log("could not tell the home screen about shortcuts", e);
            }
        });
    }

    /** The other side of all this: see Desk. */
    static boolean desk(int code, Link caller, Parcel data, Parcel reply) {
        switch (code) {
            case CHANGED:
                Launchers.changed(caller.peer);
                reply.writeNoException();
                return true;
            case PIN_SHORTCUT: {    // the app asked the user already
                boolean placed = (Boolean) placed("shortcut", caller.peer, data.readString());
                reply.writeNoException();
                reply.writeInt(placed ? 1 : 0);
                return true;
            }
            case PIN_WIDGET: {
                ComponentName provider = data.readTypedObject(ComponentName.CREATOR);
                if (!provider.getPackageName().equals(caller.peer)) throw new SecurityException(provider + " is not of " + caller.peer);
                AppWidgetProviderInfo info = Widgets.info(provider);
                int id = info == null ? 0 : (Integer) placed("widget", provider, data.readTypedObject(Bundle.CREATOR));
                reply.writeNoException();
                reply.writeInt(id);
                return true;
            }
            case WIDGETS: {
                Object answer = Widgets.answer(caller.peer, data);
                reply.writeNoException();
                reply.writeValue(answer);
                return true;
            }
            case NEWS:
                if (!APP.equals(caller.peer)) throw new SecurityException(caller.peer + " is not the home screen");
                Desk.app();
                Broadcasts.system(Intent.CREATOR.createFromParcel(data));
                reply.writeNoException();
                return true;
            case AGAIN:
                if (!APP.equals(caller.peer)) throw new SecurityException(caller.peer + " is not the home screen");
                Desk.app();
                reply.writeNoException();
                reply.writeInt(Widgets.again(data));
                return true;
            default: return false;
        }
    }

    /** Asks the home screen's own code, which is in this process, to find a place for something. */
    private static Object placed(String what, Object... args) {
        try {
            return Hidden.run(Hidden.app().getClassLoader().loadClass(APP + ".Guests"), what, args);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }
}
