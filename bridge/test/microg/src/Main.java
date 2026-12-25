package dev.apkbox.gmsclient;
import android.app.Activity; import android.content.pm.*; import android.os.*; import android.util.Log;
import com.google.android.gms.common.*; import com.google.android.gms.location.*; import com.google.android.gms.tasks.*;
import com.google.android.gms.ads.identifier.AdvertisingIdClient; import java.util.concurrent.TimeUnit;
public class Main extends Activity {
    interface Work { Object go() throws Throwable; }
    static void step(String what, Work w) {
        long t = System.nanoTime(); String r;
        try { r = "" + w.go(); } catch (Throwable e) { Throwable c = e; while (c.getCause() != null) c = c.getCause(); r = "ERROR " + c; Log.w("GMSTEST", what, e); }
        Log.i("GMSTEST", "result " + what + ": " + r + " (" + (System.nanoTime() - t) / 1000000 + " ms)");
    }
    @Override public void onCreate(Bundle b) { super.onCreate(b); new Thread(this::run).start(); }
    void run() {
        android.content.Context c = getApplicationContext();
        for (String app : new String[] {"com.google.android.gms", "com.android.vending"}) step(app, () -> { PackageInfo i = getPackageManager().getPackageInfo(app, PackageManager.GET_SIGNATURES); byte[] h = java.security.MessageDigest.getInstance("SHA-1").digest(i.signatures[0].toByteArray()); StringBuilder s = new StringBuilder(); for (byte x : h) s.append(String.format("%02x", x)); return i.versionName + " signed " + s; });
        step("available", () -> { int r = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(c); return r + " " + GoogleApiAvailability.getInstance().getErrorString(r); });
        step("advertising id", () -> { AdvertisingIdClient.Info i = AdvertisingIdClient.getAdvertisingIdInfo(c); return "got one, length " + i.getId().length() + ", limited " + i.isLimitAdTrackingEnabled(); });
        FusedLocationProviderClient l = LocationServices.getFusedLocationProviderClient(c);
        step("current location", () -> Tasks.await(l.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null), 12, TimeUnit.SECONDS));
        step("last location", () -> Tasks.await(l.getLastLocation(), 5, TimeUnit.SECONDS));
        step("location updates", () -> { java.util.concurrent.CountDownLatch n = new java.util.concurrent.CountDownLatch(3); LocationCallback cb = new LocationCallback() { @Override public void onLocationResult(LocationResult r) { n.countDown(); } };
            Tasks.await(l.requestLocationUpdates(new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 500).setMinUpdateIntervalMillis(200).build(), cb, Looper.getMainLooper()), 5, TimeUnit.SECONDS); boolean ok = n.await(8, TimeUnit.SECONDS); Tasks.await(l.removeLocationUpdates(cb), 5, TimeUnit.SECONDS); return ok + " " + (3 - n.getCount()); });
        step("install referrer", () -> {
            java.util.concurrent.BlockingQueue<IBinder> q = new java.util.concurrent.LinkedBlockingQueue<>();
            android.content.ServiceConnection s = new android.content.ServiceConnection() { @Override public void onServiceConnected(android.content.ComponentName n, IBinder b) { q.add(b); } @Override public void onServiceDisconnected(android.content.ComponentName n) {} };
            if (!bindService(new android.content.Intent("com.google.android.finsky.BIND_GET_INSTALL_REFERRER_SERVICE").setPackage("com.android.vending"), s, BIND_AUTO_CREATE)) return "ERROR not bound";
            Parcel d = Parcel.obtain(), r = Parcel.obtain(); Bundle ask = new Bundle(); ask.putString("package_name", getPackageName());
            d.writeInterfaceToken("com.google.android.finsky.externalreferrer.IGetInstallReferrerService"); d.writeTypedObject(ask, 0);
            q.poll(5, TimeUnit.SECONDS).transact(1, d, r, 0); r.readException(); Bundle a = r.readTypedObject(Bundle.CREATOR); unbindService(s); return a.getString("install_referrer"); });
        Log.i("GMSTEST", "done");
    }
}
