package dev.capdroid.waypoint;

import android.app.Activity;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.util.Log;
import android.view.*;
import android.widget.*;
import com.google.android.gms.ads.identifier.AdvertisingIdClient;
import com.google.android.gms.common.*;
import com.google.android.gms.location.*;
import java.util.Locale;
import java.util.concurrent.*;

/** Calls Google Play services through Google's own client library, and shows what comes back. */
public class Main extends Activity {
    private static final int INK = 0xFF1F3A6E, GREY = 0xFF5B6475, GREEN = 0xFF1B7F3B, RED = 0xFFB3261E;
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private TextView services, provider, place, count, id, limited, referrer;
    private Globe globe;
    private FusedLocationProviderClient fused;
    private int updates;
    private final LocationCallback moved = new LocationCallback() {
        @Override public void onLocationResult(LocationResult result) {
            var at = result.getLastLocation();
            if (at == null) return;
            place.setText(String.format(Locale.US, "%.4f, %.4f", at.getLatitude(), at.getLongitude()));
            count.setText("onLocationResult, " + ++updates + (updates == 1 ? " update" : " updates"));
            globe.go(at.getLatitude(), at.getLongitude());
        }
    };

    private int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout all = new LinearLayout(this);
        all.setOrientation(LinearLayout.VERTICAL);
        all.setPadding(dp(18), dp(12), dp(18), dp(12));

        LinearLayout one = card(all, "GoogleApiAvailability");
        services = line(one, "Asking…", 24, GREY, true);
        provider = line(one, " ", 14, GREY, false);

        LinearLayout two = card(all, "FusedLocationProviderClient");
        place = line(two, "Waiting…", 24, INK, true);
        count = line(two, " ", 14, GREY, false);
        globe = new Globe(this);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, dp(230));
        size.topMargin = dp(8); two.addView(globe, size);

        LinearLayout three = card(all, "AdvertisingIdClient");
        id = line(three, "Not asked yet", 15, GREY, true); limited = line(three, " ", 14, GREY, false);
        LinearLayout four = card(all, "Install Referrer");
        referrer = line(four, "Not asked yet", 15, GREY, true); line(four, "Answered by com.android.vending", 14, GREY, false);

        LinearLayout row = new LinearLayout(this);
        row.addView(button("Get ad ID", v -> advertising()), new LinearLayout.LayoutParams(0, dp(52), 1));
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, dp(52), 1); right.leftMargin = dp(10);
        row.addView(button("Get referrer", v -> referrer()), right);
        LinearLayout.LayoutParams low = new LinearLayout.LayoutParams(-1, -2); low.topMargin = dp(6);
        all.addView(row, low);

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true); scroll.setBackgroundColor(0xFFF3F6FB); scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(all); setContentView(scroll);
        if (checkSelfPermission("android.permission.ACCESS_FINE_LOCATION") != 0)
            requestPermissions(new String[] {"android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION"}, 1);
    }

    @Override protected void onResume() {
        super.onResume();
        work.execute(() -> {
            var api = GoogleApiAvailability.getInstance();
            int code = api.isGooglePlayServicesAvailable(getApplicationContext());
            String who;
            try { who = "com.google.android.gms " + getPackageManager().getPackageInfo("com.google.android.gms", 0).versionName; }
            catch (Exception e) { who = "com.google.android.gms is not installed"; }
            String about = who;
            runOnUiThread(() -> {
                services.setText(api.getErrorString(code)); services.setTextColor(code == ConnectionResult.SUCCESS ? GREEN : RED);
                provider.setText(about);
                if (code == ConnectionResult.SUCCESS) follow(); else place.setText("No Play services");
            });
        });
    }

    @Override protected void onPause() { super.onPause(); if (fused != null) fused.removeLocationUpdates(moved); }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] said) {
        if (said.length > 0 && said[0] == 0) follow(); else place.setText("Not allowed");
    }

    private void follow() {
        if (checkSelfPermission("android.permission.ACCESS_FINE_LOCATION") != 0) return;     // the answer to the question calls this again
        fused = LocationServices.getFusedLocationProviderClient(getApplicationContext());
        fused.requestLocationUpdates(new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000).setMinUpdateIntervalMillis(500).build(), moved, Looper.getMainLooper())
            .addOnFailureListener(e -> { Log.w("Waypoint", "location", e); place.setText("Failed: " + e.getMessage()); });
    }

    private void advertising() {
        answer(id, () -> {
            var info = AdvertisingIdClient.getAdvertisingIdInfo(getApplicationContext());
            runOnUiThread(() -> limited.setText("isLimitAdTrackingEnabled = " + info.isLimitAdTrackingEnabled()));
            return info.getId();
        });
    }

    /** The protocol behind Google's Install Referrer library: the Play Store answers it, and here microG Companion. */
    private void referrer() {
        answer(referrer, () -> {
            var office = new LinkedBlockingQueue<IBinder>();
            ServiceConnection line = new ServiceConnection() {
                @Override public void onServiceConnected(ComponentName name, IBinder service) { office.add(service); }
                @Override public void onServiceDisconnected(ComponentName name) { }
            };
            if (!bindService(new Intent("com.google.android.finsky.BIND_GET_INSTALL_REFERRER_SERVICE").setPackage("com.android.vending"), line, BIND_AUTO_CREATE)) return "No Play Store";
            Parcel ask = Parcel.obtain(), said = Parcel.obtain();
            try {
                Bundle me = new Bundle(); me.putString("package_name", getPackageName());
                ask.writeInterfaceToken("com.google.android.finsky.externalreferrer.IGetInstallReferrerService"); ask.writeTypedObject(me, 0);
                IBinder service = office.poll(8, TimeUnit.SECONDS);
                if (service == null) return "No answer";
                service.transact(IBinder.FIRST_CALL_TRANSACTION, ask, said, 0); said.readException();
                return said.readTypedObject(Bundle.CREATOR).getString("install_referrer");
            } finally { ask.recycle(); said.recycle(); unbindService(line); }
        });
    }

    private void answer(TextView where, Callable<String> ask) {
        where.setText("Asking…"); where.setTextColor(GREY);
        work.execute(() -> {
            String said; boolean good = true;
            try { said = ask.call(); } catch (Throwable e) { Log.w("Waypoint", "no answer", e); said = e.getClass().getSimpleName(); good = false; }
            String text = said; int color = good ? INK : RED;
            runOnUiThread(() -> { where.setText(text); where.setTextColor(color); });
        });
    }

    private LinearLayout card(LinearLayout in, String api) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL); card.setPadding(dp(16), dp(11), dp(16), dp(11));
        GradientDrawable white = new GradientDrawable(); white.setColor(Color.WHITE); white.setCornerRadius(dp(14));
        card.setBackground(white); card.setElevation(dp(2));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, -2); gap.bottomMargin = dp(10);
        in.addView(card, gap);
        TextView name = line(card, api, 15, 0xFF1F5FD0, true); name.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        return card;
    }

    private TextView line(LinearLayout in, String text, float size, int color, boolean bold) {
        TextView t = new TextView(this); t.setText(text); t.setTextSize(size); t.setTextColor(color); t.setSingleLine(true);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        in.addView(t); return t;
    }

    private Button button(String name, View.OnClickListener then) {
        Button b = new Button(this);
        b.setText(name); b.setAllCaps(false); b.setTextSize(17); b.setTextColor(Color.WHITE); b.setStateListAnimator(null);
        GradientDrawable blue = new GradientDrawable(); blue.setColor(0xFF1F5FD0); blue.setCornerRadius(dp(26));
        b.setBackground(blue); b.setOnClickListener(then); return b;
    }

    /** Lines of latitude and longitude, and a dot that glides to where the phone is. */
    static class Globe extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float x = -1, y, fromX, fromY, toX, toY; private long since;
        Globe(Context c) { super(c); }
        void go(double latitude, double longitude) {
            float nx = (float) ((longitude + 180) / 360), ny = (float) ((90 - latitude) / 180);
            if (x < 0) { x = fromX = toX = nx; y = fromY = toY = ny; invalidate(); }
            else if (nx != toX || ny != toY) { fromX = x; fromY = y; toX = nx; toY = ny; since = SystemClock.uptimeMillis(); invalidate(); }
        }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), one = getResources().getDisplayMetrics().density;
            p.setStyle(Paint.Style.FILL); p.setColor(0xFFE6EEFB); c.drawRoundRect(0, 0, w, h, 10 * one, 10 * one, p);
            p.setColor(0xFFB9CCEE); p.setStrokeWidth(one);
            for (int i = 1; i < 12; i++) c.drawLine(w * i / 12, 0, w * i / 12, h, p);
            for (int i = 1; i < 6; i++) c.drawLine(0, h * i / 6, w, h * i / 6, p);
            p.setColor(0xFF7C9BD6); p.setStrokeWidth(2 * one); c.drawLine(0, h / 2, w, h / 2, p); c.drawLine(w / 2, 0, w / 2, h, p);
            if (x < 0) return;
            float t = Math.min(1, (SystemClock.uptimeMillis() - since) / 900f), ease = t * t * (3 - 2 * t);
            x = fromX + (toX - fromX) * ease; y = fromY + (toY - fromY) * ease;
            p.setColor(0x44D93025); c.drawCircle(x * w, y * h, 15 * one, p);
            p.setColor(Color.WHITE); c.drawCircle(x * w, y * h, 8 * one, p);
            p.setColor(0xFFD93025); c.drawCircle(x * w, y * h, 6 * one, p);
            if (t < 1) postInvalidateOnAnimation();
        }
    }
}
