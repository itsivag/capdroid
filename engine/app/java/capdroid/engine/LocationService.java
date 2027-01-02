package capdroid.engine;

import android.app.PendingIntent;
import android.content.Intent;
import android.location.ILocationCallback;
import android.location.ILocationListener;
import android.location.ILocationManager;
import android.location.Location;
import android.location.LocationManager;
import android.location.LocationRequest;
import android.location.provider.ProviderProperties;
import android.os.Handler;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Where the phone is: a place that CapDroid or the user names. */
class LocationService {
    record Sample(double latitude, double longitude, float accuracy, double altitude) {}

    static class Model {
        private Sample now = new Sample(37.422, -122.084, 5, 10);

        synchronized Sample sample() {
            return now;
        }
    }

    private class Ask implements Runnable {
        final String provider;
        final LocationRequest request;
        final ILocationListener listener;
        final PendingIntent intent;
        int left;

        Ask(String provider, LocationRequest request, ILocationListener listener, PendingIntent intent) {
            this.provider = provider;
            this.request = request;
            this.listener = listener;
            this.intent = intent;
            left = request.getMaxUpdates();
        }

        @Override
        public void run() {
            synchronized (LocationService.this) {
                if (asks.get(key(listener, intent)) != this || !on) {
                    return;
                }
            }
            try {
                if (listener != null) {
                    listener.onLocationChanged(new ArrayList<>(List.of(place(provider))), null);
                } else {
                    intent.send(AppProcess.context(), 0, new Intent().putExtra(LocationManager.KEY_LOCATION_CHANGED, place(provider)));
                }
            } catch (RemoteException | PendingIntent.CanceledException e) {
                Log.i("LocationManager", "somebody does not want places any more: " + e);
                left = 1;
            }
            if (--left <= 0) {
                synchronized (LocationService.this) {
                    asks.remove(key(listener, intent), this);
                }
            } else if (request.getIntervalMillis() != LocationRequest.PASSIVE_INTERVAL) {
                handler.postDelayed(this, Math.max(1000, request.getIntervalMillis()));
            }
        }
    }

    private static final LocationService one = new LocationService();
    private static final List<String> PROVIDERS = List.of(LocationManager.PASSIVE_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER);
    private final Model model = new Model();
    private final Map<Object, Ask> asks = new HashMap<>();
    private final Handler handler = DisplayController.get().mHandler;
    private boolean on = true;
    final Service service = new Service(ILocationManager.class)
            .on("getAllProviders", a -> new ArrayList<>(PROVIDERS))
            .on("getProviders", a -> new ArrayList<>((Boolean) a[1] && !on ? List.of(LocationManager.PASSIVE_PROVIDER) : PROVIDERS))
            .on("getBestProvider", a -> on || !(Boolean) a[1] ? LocationManager.GPS_PROVIDER : LocationManager.PASSIVE_PROVIDER)
            .on("hasProvider", a -> PROVIDERS.contains(a[0]))
            .on("getProviderProperties", a -> new ProviderProperties.Builder().setHasAltitudeSupport(true).setHasSpeedSupport(true).setHasBearingSupport(true)
                    .setPowerUsage(ProviderProperties.POWER_USAGE_LOW).setAccuracy(ProviderProperties.ACCURACY_FINE).build())
            .on("isLocationEnabledForUser", a -> on)
            .on("isProviderEnabledForUser", a -> a[0].equals(LocationManager.PASSIVE_PROVIDER) || on && PROVIDERS.contains(a[0]))
            .on("getLastLocation", a -> {
                need();
                return on ? place((String) a[0]) : null;
            })
            .on("getCurrentLocation", a -> {
                need();
                ((ILocationCallback) a[2]).onLocation(on ? place((String) a[0]) : null);
                return null;
            })
            .on("registerLocationListener", a -> ask(new Ask((String) a[0], (LocationRequest) a[1], (ILocationListener) a[2], null)))
            .on("unregisterLocationListener", a -> forget(key((ILocationListener) a[0], null)))
            .on("registerLocationPendingIntent", a -> ask(new Ask((String) a[0], (LocationRequest) a[1], null, (PendingIntent) a[2])))
            .on("unregisterLocationPendingIntent", a -> forget(key(null, (PendingIntent) a[0])))
            .on("requestListenerFlush", a -> {
                ((ILocationListener) a[1]).onFlushComplete((Integer) a[2]);
                return null;
            })
            .on("registerGnssStatusCallback", a -> null)
            .on("unregisterGnssStatusCallback", a -> null)
            .on("registerGnssNmeaCallback", a -> null)
            .on("unregisterGnssNmeaCallback", a -> null);

    static LocationService get() {
        return one;
    }

    Model model() {
        return model;
    }

    private static Object key(ILocationListener listener, PendingIntent intent) {
        return listener != null ? (IBinder) listener.asBinder() : intent;
    }

    private static boolean may() {
        InstalledPackages all = InstalledPackages.current();
        return all.check(AppRunner.app, android.Manifest.permission.ACCESS_FINE_LOCATION) == 0 || all.check(AppRunner.app, android.Manifest.permission.ACCESS_COARSE_LOCATION) == 0;
    }

    private static void need() {
        if (!may()) {
            throw new SecurityException("uid " + android.os.Process.myUid() + " does not have android.permission.ACCESS_COARSE_LOCATION or android.permission.ACCESS_FINE_LOCATION.");
        }
    }

    private synchronized Object ask(Ask a) {
        need();
        asks.put(key(a.listener, a.intent), a);
        handler.post(a);
        return null;
    }

    private synchronized Object forget(Object key) {
        asks.remove(key);
        return null;
    }

    private Location place(String provider) {
        Sample s = model.sample();
        Location l = new Location(provider);
        l.setLatitude(s.latitude);
        l.setLongitude(s.longitude);
        l.setAccuracy(s.accuracy);
        l.setAltitude(s.altitude);
        l.setTime(System.currentTimeMillis());
        l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
        return l;
    }

    /** `set LATITUDE LONGITUDE [ALTITUDE [ACCURACY]]` */
    synchronized String command(String line) {
        String[] w = line.trim().split("\\s+");
        if (!w[0].equals("set") || w.length < 3) {
            throw new IllegalArgumentException("set LATITUDE LONGITUDE [ALTITUDE [ACCURACY]]");
        }
        synchronized (model) {
            model.now = new Sample(Double.parseDouble(w[1]), Double.parseDouble(w[2]), w.length > 4 ? Float.parseFloat(w[4]) : 5, w.length > 3 ? Double.parseDouble(w[3]) : 10);
        }
        again();
        return "";
    }

    private void again() {
        for (Ask a : asks.values()) {
            handler.removeCallbacks(a);
            handler.post(a);
        }
    }

    synchronized void setEnabled(boolean yes, String who) {
        if (on == yes) {
            return;
        }
        on = yes;
        for (Ask a : asks.values()) {
            try {
                if (a.listener != null) {
                    a.listener.onProviderEnabledChanged(a.provider, yes);
                }
            } catch (RemoteException e) {
                throw e.rethrowFromSystemServer();
            }
        }
        BroadcastQueue.get().broadcastFromSystem(new Intent(LocationManager.MODE_CHANGED_ACTION).putExtra(LocationManager.EXTRA_LOCATION_ENABLED, yes)
                .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY), false);
        for (String p : List.of(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            BroadcastQueue.get().broadcastFromSystem(new Intent(LocationManager.PROVIDERS_CHANGED_ACTION).putExtra(LocationManager.EXTRA_PROVIDER_NAME, p)
                    .putExtra(LocationManager.EXTRA_PROVIDER_ENABLED, yes).addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY), false);
        }
        if (yes) {
            again();
        }
    }
}
