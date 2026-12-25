package dev.capdroid.stamps;

import android.app.Service;
import android.content.Intent;
import android.graphics.*;
import android.os.*;

/** Other apps bind to this and ask for a stamp. The answer goes back through Binder: a number, this process, and a picture. */
public class Office extends Service {
    @Override public IBinder onBind(Intent intent) {
        return new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                if (code != FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags);
                var kept = getSharedPreferences("office", 0);
                int number = kept.getInt("sold", 40) + 1;
                kept.edit().putInt("sold", number).apply();
                reply.writeNoException();
                reply.writeInt(number);
                reply.writeInt(android.os.Process.myPid());
                stamp(number).writeToParcel(reply, 0);
                return true;
            }
        };
    }

    static Bitmap stamp(int number) {
        int w = 180, h = 225;
        Bitmap made = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(made);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        c.drawRect(0, 0, w, h, p);
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        for (int x = 0; x <= w; x += 18) { c.drawCircle(x, 0, 6, p); c.drawCircle(x, h, 6, p); }
        for (int y = 0; y <= h; y += 18) { c.drawCircle(0, y, 6, p); c.drawCircle(w, y, 6, p); }
        p.setXfermode(null);
        p.setColor(Color.HSVToColor(new float[] {(number * 47) % 360, .45f, .92f}));
        c.drawRect(18, 18, w - 18, h - 18, p);
        p.setColor(0xFFFFF3C9);
        c.drawCircle(122, 66, 20, p);
        p.setColor(0xFF2F4B7C);
        Path hill = new Path();
        hill.moveTo(18, 165); hill.lineTo(70, 90); hill.lineTo(105, 135); hill.lineTo(125, 112); hill.lineTo(162, 165); hill.close();
        c.drawPath(hill, p);
        p.setColor(Color.WHITE); p.setTextSize(30); p.setTypeface(Typeface.DEFAULT_BOLD);
        c.drawText("No. " + number, 28, 198, p);
        return made;
    }
}
