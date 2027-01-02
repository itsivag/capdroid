package dev.apkbox.bridge;

import android.app.Application;
import android.content.ContentResolver;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** The parts of Android that are not in its public API. apksim lets apps use them. */
final class Hidden {
    private static final Method hasBinders;
    static {
        try {
            hasBinders = Parcel.class.getMethod("hasBinders", int.class, int.class);
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    static boolean hasBinders(Parcel parcel, int from, int n) { return (Boolean) invoke(hasBinders, parcel, from, n); }

    static Object invoke(Method method, Object on, Object... args) {
        try {
            return method.invoke(on, args);
        } catch (InvocationTargetException e) {
            Link.<RuntimeException>sneak(e.getCause());
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
        return null;
    }

    static Class<?> type(String name) {
        try {
            if (name.startsWith("com.droidsim.")) return Class.forName(Sim.own ? OWN + name.substring(name.lastIndexOf('.') + 1) : name, true, Sim.loader);
            return Class.forName(name, true, Hidden.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new AssertionError(e);
        }
    }

    /** The package of CapDroid's own engine. Its classes have the names that apksim's have, all in one package. */
    private static final String OWN = "capdroid.engine.";

    /** The engine's own classes: they are next to Android's, which cannot see them. */
    private static final class Sim {
        static final Class<?> activity = call(type("android.os.ServiceManager"), "getService", null, new Class<?>[] {String.class}, "activity").getClass();
        static final ClassLoader loader = activity.getClassLoader();
        static final boolean own = activity.getName().startsWith(OWN);
    }

    /** Whether something is an object of this class of the engine, or of one inside it. */
    static boolean of(Object it, String name) {
        return it.getClass().getName().startsWith(Sim.own ? OWN + name.substring(name.lastIndexOf('.') + 1) : name);
    }

    static Field field(Class<?> of, String name) {
        try {
            Field field = of.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException e) {
            throw new AssertionError(e);
        }
    }

    static Object get(Class<?> of, String name, Object on) {
        try {
            return field(of, name).get(on);
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
    }

    static void set(Class<?> of, String name, Object on, Object value) {
        try {
            field(of, name).set(on, value);
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
    }

    static Method method(Class<?> of, String name, Class<?>... types) {
        try {
            return of.getDeclaredMethod(name, types);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    static Object call(Class<?> of, String name, Object on, Class<?>[] types, Object... args) {
        try {
            Method method = of.getDeclaredMethod(name, types);
            method.setAccessible(true);
            return invoke(method, on, args);
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    private static final Map<String, List<Method>> named = new ConcurrentHashMap<>();

    /** Calls the method with this name that takes these arguments. `on` is an object, or a class for a static method. */
    static Object run(Object on, String name, Object... args) {
        Class<?> type = on instanceof Class ? (Class<?>) on : on.getClass();
        List<Method> all = named.computeIfAbsent(type.getName() + "." + name + "/" + args.length, key -> {
            List<Method> found = new ArrayList<>();
            for (Class<?> c = type; c != null; c = c.getSuperclass()) {
                for (Method method : c.getDeclaredMethods()) {
                    if (!method.getName().equals(name) || method.getParameterCount() != args.length) continue;
                    method.setAccessible(true);
                    found.add(method);
                }
            }
            return found;
        });
        for (Method method : all) {
            if (fits(method.getParameterTypes(), args)) return invoke(method, on instanceof Class ? null : on, args);
        }
        throw new AssertionError("no " + type.getName() + "." + name);
    }

    private static boolean fits(Class<?>[] types, Object[] args) {
        for (int i = 0; i < types.length; i++) if (types[i].isPrimitive() ? args[i] == null : args[i] != null && !types[i].isInstance(args[i])) return false;
        return true;
    }

    static Object make(Class<?> type, Object... args) {
        for (Constructor<?> each : type.getDeclaredConstructors()) {
            if (each.getParameterCount() != args.length || !fits(each.getParameterTypes(), args)) continue;
            each.setAccessible(true);
            try {
                return each.newInstance(args);
            } catch (InvocationTargetException e) {
                Link.<RuntimeException>sneak(e.getCause());
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }
        throw new AssertionError("no such constructor of " + type);
    }

    static final Class<?> thread = type("android.app.ActivityThread");
    static Object process() { return get(thread, "sCurrentActivityThread", null); }
    static Application app() { return (Application) get(thread, "mInitialApplication", process()); }

    /** This app's package, or null before the system has told the process what it is for. */
    static String self() {
        android.content.pm.ApplicationInfo info = info();
        return info == null ? null : info.packageName;
    }

    static android.content.pm.ApplicationInfo info() {
        Object bound = get(thread, "mBoundApplication", process());
        return bound == null ? null : (android.content.pm.ApplicationInfo) get(bound.getClass(), "appInfo", bound);
    }

    /** One of this app's own providers. */
    static IBinder provider(ContentResolver resolver, String authority) {
        Object it = call(ContentResolver.class, "acquireProvider", resolver, new Class<?>[] {String.class}, authority);
        return it == null ? null : ((IInterface) it).asBinder();
    }

    static Object holder(android.content.pm.ProviderInfo info, IBinder provider) {
        try {
            Class<?> type = type("android.app.ContentProviderHolder");
            Constructor<?> make = type.getConstructor(android.content.pm.ProviderInfo.class);
            Object holder = make.newInstance(info);
            set(type, "provider", holder, call(type("android.content.ContentProviderNative"), "asInterface", null, new Class<?>[] {IBinder.class}, provider));
            set(type, "noReleaseNeeded", holder, true);
            return holder;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
