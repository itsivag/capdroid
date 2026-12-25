package dev.apkbox.bridge;

import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.ShortcutInfo;
import android.graphics.BitmapFactory;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.Parcel;
import android.os.RemoteException;
import android.widget.FrameLayout;
import android.widget.ImageView;

/** Apps that ask for a place on the home screen. On Android the launcher asks the user; here a sheet over the app does. */
final class Pins {
    static boolean supported() { return HomeScreen.link() != null; }

    /** Only the app that the user looks at may ask. */
    static void inFront() {
        if (Hidden.run(Activities.tasks, "resumed") == null) throw new IllegalStateException("Calling application must have a foreground activity or a foreground service");
    }

    static boolean shortcut(ShortcutInfo wanted, IntentSender result) {
        ShortcutInfo it = Shortcuts.wanted(wanted);
        if (!supported()) return false;
        inFront();
        if (it.isPinned()) {    // the user has said yes before
            send(result, null);
            return true;
        }
        CharSequence name = it.getShortLabel();
        PinSheet.show(name, "", activity -> {
            ImageView view = new ImageView(activity);
            view.setImageDrawable(round(activity, icon(activity, it)));
            int size = Math.round(64 * activity.getResources().getDisplayMetrics().density);
            view.setLayoutParams(new FrameLayout.LayoutParams(size, size));
            return view;
        }, () -> {
            Shortcuts.pinned(wanted);
            if (!place(it.getId())) {
                Shortcuts.unpinned(it.getId());
                return false;
            }
            send(result, null);
            return true;
        });
        return true;
    }

    private static Drawable icon(Context context, ShortcutInfo it) {
        Icon icon = (Icon) Hidden.run(it, "getIcon");
        Drawable found = icon != null ? icon.loadDrawable(context) : (Integer) Hidden.run(it, "getIconResourceId") != 0 ? context.getDrawable((Integer) Hidden.run(it, "getIconResourceId")) : null;
        java.io.File file = found == null ? Shortcuts.icon(Hidden.self(), it.getId()) : null;
        if (file != null) found = new android.graphics.drawable.BitmapDrawable(context.getResources(), BitmapFactory.decodeFile(file.getPath()));
        if (file != null && (Boolean) Hidden.run(it, "hasAdaptiveBitmap")) found = new AdaptiveIconDrawable(null, found);
        return found != null ? found : context.getApplicationInfo().loadIcon(context.getPackageManager());
    }

    /** As the home screen shows it. Android's own shape here is almost square. */
    private static Drawable round(Context context, Drawable icon) {
        if (!(icon instanceof AdaptiveIconDrawable)) return icon;
        int size = 256, more = size / 4;    // the layers are larger than what is seen of them
        android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(out);
        android.graphics.Path circle = new android.graphics.Path();
        circle.addCircle(size / 2f, size / 2f, size / 2f, android.graphics.Path.Direction.CW);
        canvas.clipPath(circle);
        for (Drawable layer : new Drawable[] {((AdaptiveIconDrawable) icon).getBackground(), ((AdaptiveIconDrawable) icon).getForeground()}) {
            if (layer == null) continue;
            layer.setBounds(-more, -more, size + more, size + more);
            layer.draw(canvas);
        }
        return new android.graphics.drawable.BitmapDrawable(context.getResources(), out);
    }

    private static boolean place(String id) {
        Link home = HomeScreen.link();
        try {
            return home != null && Hooks.ask(home, HomeScreen.PIN_SHORTCUT, data -> data.writeString(id), Parcel::readInt) == 1;
        } catch (RemoteException | RuntimeException e) {
            Bridge.log("the home screen did not take a shortcut", e);
            return false;
        }
    }

    static void send(IntentSender result, Bundle extras) {
        if (result == null) return;
        try {
            result.sendIntent(Hidden.app(), 0, extras == null ? null : new Intent().putExtras(extras), null, null);
        } catch (IntentSender.SendIntentException e) {
            Bridge.log("nobody hears that it was pinned", e);
        }
    }
}
