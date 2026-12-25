package dev.capdroid.postcard;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.os.*;
import android.util.Log;
import android.view.*;
import android.widget.*;
import java.io.*;

/** One postcard: a picture, a message and a stamp. Each button or intent shows one thing that Android apps do with each other. */
public class Main extends Activity {
    static Main shown;
    private static final String[] TITLES = {"Greetings", "Lisbon", "Kyoto", "Oslo", "Jaipur", "Lima", "Cairo", "Reykjavik"};
    private ImageView picture, stamp;
    private TextView title, text, status;
    private Button lock;
    private Bitmap photo, bought;

    static SharedPreferences keep(Context c) { return c.getSharedPreferences("card", 0); }
    private int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout all = new LinearLayout(this);
        all.setOrientation(LinearLayout.VERTICAL);
        all.setPadding(dp(20), dp(20), dp(20), dp(20));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable white = new GradientDrawable();
        white.setColor(Color.WHITE); white.setCornerRadius(dp(14));
        card.setBackground(white); card.setClipToOutline(true); card.setElevation(dp(5));
        FrameLayout top = new FrameLayout(this);
        picture = new ImageView(this);
        picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        top.addView(picture, -1, -1);
        stamp = new ImageView(this);
        stamp.setRotation(5);
        FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(dp(76), dp(95), Gravity.TOP | Gravity.END);
        corner.setMargins(0, dp(14), dp(14), 0);
        top.addView(stamp, corner);
        card.addView(top, -1, dp(250));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(18), dp(14), dp(18), dp(18));
        title = label(24, 0xFF1F3A6E); title.setTypeface(Typeface.create("serif", Typeface.BOLD));
        text = label(17, 0xFF333333); text.setPadding(0, dp(6), 0, 0); text.setMinLines(2);
        words.addView(title); words.addView(text);
        card.addView(words, -1, -2);
        all.addView(card, -1, -2);

        status = label(16, 0xFF1F3A6E);
        status.setPadding(dp(4), dp(18), dp(4), dp(10)); status.setMinLines(3);
        all.addView(status, -1, -2);
        all.addView(button("Ask Stamps for a stamp", v -> stamp()));
        all.addView(button("Send to Maya", v -> send()));
        lock = button("Lock", v -> lock());
        all.addView(lock);
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true); scroll.setBackgroundColor(0xFFFBF6EC); scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(all); setContentView(scroll);

        NotificationManager notes = getSystemService(NotificationManager.class);
        notes.createNotificationChannel(new NotificationChannel("mail", "Mail", NotificationManager.IMPORTANCE_HIGH));
        if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != 0) requestPermissions(new String[] {"android.permission.POST_NOTIFICATIONS"}, 1);
        take(getIntent());
    }

    @Override protected void onResume() { super.onResume(); shown = this; draw(); }
    @Override protected void onDestroy() { if (shown == this) shown = null; super.onDestroy(); }
    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); take(intent); draw(); }

    private TextView label(float size, int color) { TextView t = new TextView(this); t.setTextSize(size); t.setTextColor(color); return t; }

    private Button button(String name, View.OnClickListener then) {
        Button b = new Button(this);
        b.setText(name); b.setAllCaps(false); b.setTextSize(17); b.setTextColor(Color.WHITE); b.setStateListAnimator(null);
        GradientDrawable blue = new GradientDrawable();
        blue.setColor(0xFF1F5FD0); blue.setCornerRadius(dp(26));
        b.setBackground(blue);
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, dp(52));
        place.topMargin = dp(10); b.setLayoutParams(place);
        b.setOnClickListener(then);
        return b;
    }

    /** A picture another app shares, or a link such as postcard://card/7. */
    private void take(Intent intent) {
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            Uri from = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
            try {
                photo = ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(), from), (d, info, s) -> d.setTargetSampleSize(Math.max(1, info.getSize().getWidth() / 1200)));
                try (OutputStream out = openFileOutput("photo.jpg", 0)) { photo.compress(Bitmap.CompressFormat.JPEG, 90, out); }
                keep(this).edit().putInt("card", 0).putString("status", "Picture shared by another app").apply();
            } catch (Exception e) {
                Log.e("Postcard", "no picture", e);
                keep(this).edit().putString("status", "Could not read that picture: " + e.getMessage()).apply();
            }
        } else if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            int card = 0;
            try { card = Integer.parseInt(intent.getData().getLastPathSegment()); } catch (RuntimeException ignored) { }
            keep(this).edit().putInt("card", card).putString("text", "Wish you were here.").putString("status", "Opened by " + intent.getData()).apply();
        }
    }

    void draw() {
        SharedPreferences k = keep(this);
        int card = k.getInt("card", 0);
        boolean locked = k.getBoolean("locked", false);
        title.setText(locked ? "Locked" : card == 0 ? TITLES[0] : "No. " + card + ": " + TITLES[Math.floorMod(card, TITLES.length)]);
        text.setText(locked ? "Only you can read this card." : k.getString("text", "Wish you were here."));
        status.setText(k.getString("status", ""));
        lock.setText(locked ? "Unlock with fingerprint" : "Lock");
        if (photo == null && card == 0) try (InputStream in = openFileInput("photo.jpg")) { photo = BitmapFactory.decodeStream(in); } catch (IOException ignored) { }
        picture.setImageBitmap(locked ? null : card == 0 && photo != null ? photo : scene(card));
        picture.setBackgroundColor(0xFF1F3A6E);
        stamp.setImageBitmap(locked ? null : bought);
    }

    /** A drawn landscape, different for each card. */
    private static Bitmap scene(int n) {
        Bitmap made = Bitmap.createBitmap(1000, 700, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(made); Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float hue = (200 + n * 35) % 360;
        p.setShader(new LinearGradient(0, 0, 0, 500, Color.HSVToColor(new float[] {hue, .45f, .95f}), 0xFFFFE3B8, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, 1000, 700, p); p.setShader(null);
        p.setColor(0xFFFFF6DC); c.drawCircle(300, 250, 70, p);
        for (int layer = 0; layer < 3; layer++) {
            Path hills = new Path(); hills.moveTo(0, 700);
            for (int x = 0; x <= 1000; x += 10) hills.lineTo(x, 400 + layer * 90 + (float) (Math.sin(x / (170.0 - layer * 30) + n + layer * 2) * (60 - layer * 12)));
            hills.lineTo(1000, 700); hills.close();
            p.setColor(Color.HSVToColor(new float[] {hue, .4f + layer * .12f, .62f - layer * .15f})); c.drawPath(hills, p);
        }
        return made;
    }

    /** A call into another app, which Android starts for it if it is closed. */
    private void stamp() {
        say("Calling Stamps…");
        boolean found = bindService(new Intent().setClassName("dev.capdroid.stamps", "dev.capdroid.stamps.Office"), new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder office) {
                Parcel ask = Parcel.obtain(), answer = Parcel.obtain();
                try {
                    office.transact(IBinder.FIRST_CALL_TRANSACTION, ask, answer, 0);
                    answer.readException();
                    int number = answer.readInt(), process = answer.readInt();
                    bought = Bitmap.CREATOR.createFromParcel(answer);
                    say("Stamp No. " + number + " from the Stamps app\nIts process: " + process + "  ·  mine: " + android.os.Process.myPid());
                } catch (Exception e) {
                    say("Stamps did not answer: " + e);
                } finally {
                    ask.recycle(); answer.recycle(); unbindService(this);
                }
            }
            @Override public void onServiceDisconnected(ComponentName name) { }
        }, BIND_AUTO_CREATE);
        if (!found) say("The Stamps app is not installed");
    }

    private void send() {
        say("Sent to Maya");
        PendingIntent answer = PendingIntent.getBroadcast(this, 1, new Intent(this, Reply.class), PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification note = new Notification.Builder(this, "mail").setSmallIcon(R.drawable.front).setColor(0xFF1F5FD0)
            .setContentTitle("Maya").setContentText("Got your card! When are you back?")
            .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, Main.class), PendingIntent.FLAG_IMMUTABLE))
            .addAction(new Notification.Action.Builder(null, "Reply", answer).addRemoteInput(new RemoteInput.Builder("answer").setLabel("Reply to Maya").build()).build()).build();
        picture.postDelayed(() -> getSystemService(NotificationManager.class).notify(1, note), 1500);
    }

    private void lock() {
        if (!keep(this).getBoolean("locked", false)) { keep(this).edit().putBoolean("locked", true).putString("status", "Locked").apply(); draw(); return; }
        new BiometricPrompt.Builder(this).setTitle("Unlock postcard").setSubtitle("Only you can read this card")
            .setNegativeButton("Cancel", getMainExecutor(), (d, w) -> { }).build()
            .authenticate(new CancellationSignal(), getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) {
                    keep(Main.this).edit().putBoolean("locked", false).putString("status", "Unlocked with a fingerprint").apply(); draw();
                }
            });
    }

    private void say(String what) { keep(this).edit().putString("status", what).apply(); draw(); }
}
