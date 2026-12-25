package dev.apkbox.ipcserver;
import android.app.Service; import android.content.Intent; import android.os.*; import java.util.ArrayList;
/** Speaks Binder by hand, as older and obfuscated client libraries do. */
public class Echo extends Service {
    static final IBinder.DeathRecipient[] watch = new IBinder.DeathRecipient[1];
    static volatile int unbound;
    final ArrayList<Integer> order = new ArrayList<>();
    IBinder kept;
    @Override public boolean onUnbind(Intent i) { unbound++; return false; }
    @Override public IBinder onBind(Intent intent) {
        if ("messenger".equals(intent.getStringExtra("kind"))) return new Messenger(new Handler(Looper.getMainLooper()) {
            @Override public void handleMessage(Message m) {
                Message back = Message.obtain(null, m.what + 1);
                back.setData(new Bundle(m.getData()));
                try { m.replyTo.send(back); } catch (RemoteException e) {}
            }
        }).getBinder();
        return new Binder() {
            @Override protected boolean onTransact(int code, Parcel d, Parcel r, int flags) throws RemoteException {
                if (code >= 1 && code <= 20) d.enforceInterface("dev.apkbox.IEcho");
                switch (code) {
                    case 1: r.writeNoException(); r.writeString(d.readString() + " from " + android.os.Process.myPid()); return true;
                    case 2: { // call back while the caller waits
                        IBinder cb = d.readStrongBinder(); Parcel a = Parcel.obtain(), b = Parcel.obtain();
                        a.writeString("ping"); cb.transact(5, a, b, 0); r.writeNoException(); r.writeString("callback said " + b.readString()); return true; }
                    case 3: { int uid = Binder.getCallingUid(); String[] who = getPackageManager().getPackagesForUid(uid);
                        r.writeNoException(); r.writeString((uid == android.os.Process.myUid() ? "me" : "other") + " " + (who == null ? null : who[0])); return true; }
                    case 4: throw new IllegalStateException("on purpose");
                    case 5: synchronized (order) { order.add(d.readInt()); } return true;
                    case 6: synchronized (order) { boolean ok = true; for (int i = 0; i < order.size(); i++) ok &= order.get(i) == i; r.writeNoException(); r.writeString(order.size() + " " + ok); } return true;
                    case 7: r.writeNoException(); r.writeByteArray(d.createByteArray()); return true;
                    case 8: r.writeNoException(); r.writeStrongBinder(d.readStrongBinder()); return true;     // the caller's own object back
                    case 9: { Bundle x = d.readBundle(); IBinder[] list = d.createBinderArray(); r.writeNoException(); r.writeString(x.getString("s") + " " + (x.getBinder("b") != null) + " " + list.length + " " + d.readInt()); return true; }
                    case 10: r.writeNoException(); r.writeString(Heard.last + " unbound " + unbound); return true;
                    case 11: { kept = d.readStrongBinder(); r.writeNoException(); return true; }
                    case 12: r.writeNoException(); r.writeStrongBinder(new Binder()); return true;
                    case 13: System.gc(); System.runFinalization(); r.writeNoException(); return true;
                    case 14: { String who = "dev.apkbox.ipcclient", all = ""; int uid = Binder.getCallingUid(), pid = Binder.getCallingPid();
                        for (String p : new String[] {"android.permission.INTERNET", "android.permission.CAMERA", "dev.apkbox.ipcserver.NORMAL", "dev.apkbox.ipcserver.SAME", "dev.apkbox.ipcserver.ASK", "dev.apkbox.ipcserver.SECRET"}) all += getPackageManager().checkPermission(p, who) + "/" + checkPermission(p, pid, uid) + " ";
                        r.writeNoException(); r.writeString(all.trim()); return true; }
                    case 99: new Handler(Looper.getMainLooper()).post(() -> Runtime.getRuntime().halt(9)); return true;
                }
                return super.onTransact(code, d, r, flags);
            }
        };
    }
}
