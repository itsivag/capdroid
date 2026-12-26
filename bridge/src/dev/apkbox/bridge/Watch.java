package dev.apkbox.bridge;

import android.os.Handler;
import android.os.Looper;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/** Tells when a method of the app begins and ends, for Studio's inspectors. See natives.c. */
final class Watch {
    interface Listener {
        /** `all` is the object, and then what the method was given. */
        void begins(Object[] all);
        /** What it says is what the method returns. */
        Object ends(Object returned);
    }

    private static final List<Watch> all = new ArrayList<>();
    private final String kinds;
    private final Listener listener;

    private Watch(String kinds, Listener listener) {
        this.kinds = kinds;
        this.listener = listener;
    }

    private static final Method plain;
    static {
        Method found = null;
        for (Method method : Watch.class.getDeclaredMethods()) if (method.getName().equals("nobodyCallsThis")) found = method;
        plain = found;
    }

    private static native boolean watch(Class<?> of, String kinds, int id, long at, long code, long nativeCode);
    /**
     * Nobody calls these two: they are there for ART's ways into a native method and into one with code. For the usual signatures ART
     * has native ways in of their own, which do not fit others. So this one has an unusual signature, and gets the one that fits all.
     */
    private native Object nobodyCallsThis(double a, byte b, float c, char d, long e, short f, boolean g, Object h, float i, byte j, double k, char l);
    private void norThis() {}

    /** `signature` is the name and then the types, as in Studio's requests. Only methods of objects that return an object or nothing. */
    static void method(Class<?> of, String signature, Listener listener) {
        for (Method method : of.getDeclaredMethods()) {
            StringBuilder types = new StringBuilder(method.getName()).append('('), kinds = new StringBuilder();
            for (Class<?> type : method.getParameterTypes()) {
                types.append(Natives.sign(type));
                kinds.append(type.isPrimitive() ? Natives.sign(type) : "L");
            }
            if (!types.append(')').append(Natives.sign(method.getReturnType())).toString().equals(signature)) continue;
            Class<?> returns = method.getReturnType();
            if ((method.getModifiers() & (Modifier.STATIC | Modifier.NATIVE | Modifier.ABSTRACT)) != 0 || returns.isPrimitive() && returns != void.class) break;
            kinds.append(returns == void.class ? 'V' : 'L');
            new Handler(Looper.getMainLooper()).post(() -> {
                int id;
                synchronized (all) {
                    id = all.size();
                    all.add(new Watch(kinds.toString(), listener));
                }
                if (!watch(of, kinds.toString(), id, at(method), at(Hidden.method(Watch.class, "norThis")), at(plain))) {
                    Bridge.log("cannot watch " + of.getName() + "." + signature, new IllegalStateException("this version of the runtime is different"));
                }
            });
            return;
        }
        Bridge.log("cannot watch " + of.getName() + "." + signature, new IllegalArgumentException("no such method, or not of a kind that can be watched"));
    }

    private static long at(Method method) { return (Long) Hidden.get(Executable.class, "artMethod", method); }

    private static Watch get(int id) { synchronized (all) { return all.get(id); } }

    static void before(int id, Object on, long[] numbers, Object[] objects) {
        try {
            Watch watch = get(id);
            Object[] all = new Object[objects.length + 1];
            all[0] = on;
            for (int i = 0; i < objects.length; i++) all[i + 1] = value(watch.kinds.charAt(i), numbers[i], objects[i]);
            watch.listener.begins(all);
        } catch (Throwable e) {
            Bridge.log("Android Studio's inspector failed", e);
        }
    }

    static Object after(int id, Object returned) {
        try {
            return get(id).listener.ends(returned);
        } catch (Throwable e) {
            Bridge.log("Android Studio's inspector failed", e);
            return returned;
        }
    }

    private static Object value(char kind, long number, Object object) {
        switch (kind) {
            case 'Z': return number != 0;
            case 'B': return (byte) number;
            case 'C': return (char) number;
            case 'S': return (short) number;
            case 'I': return (int) number;
            case 'J': return number;
            case 'F': return Float.intBitsToFloat((int) number);
            case 'D': return Double.longBitsToDouble(number);
            default: return object;
        }
    }
}
