package dev.apkbox.bridge;

import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** Puts static methods of ours in front of native methods of Android's classes. See natives.c. */
final class Natives {
    /** Called in one of our methods: apksim's own function answers instead, or 0 or null if it has none. What ours returns does not matter. */
    static native void pass();
    private static native boolean install(Class<?> of, String name, String signature, boolean isStatic, long at, Method by);

    /** Every static method of `by` with the name and arguments of a native one. For one that is not static, the object comes first. Object stands for any class. */
    static void install(Class<?> of, Class<?> by) {
        for (Method method : of.getDeclaredMethods()) {
            if (!Modifier.isNative(method.getModifiers())) continue;
            boolean isStatic = Modifier.isStatic(method.getModifiers());
            Method answer = null;
            for (Method each : by.getDeclaredMethods()) if (each.getName().equals(method.getName()) && fits(method, isStatic, each.getParameterTypes())) answer = each;
            if (answer == null) continue;
            StringBuilder signature = new StringBuilder("(");
            for (Class<?> type : method.getParameterTypes()) signature.append(sign(type));
            signature.append(')').append(sign(method.getReturnType()));
            if (!install(of, method.getName(), signature.toString(), isStatic, (Long) Hidden.get(Executable.class, "artMethod", method), answer)) {
                throw new IllegalStateException(of.getName() + "." + method.getName() + " is different in this version");
            }
        }
    }

    private static boolean fits(Method method, boolean isStatic, Class<?>[] ours) {
        Class<?>[] takes = method.getParameterTypes();
        int more = isStatic ? 0 : 1;
        if (ours.length != takes.length + more) return false;
        for (int i = 0; i < takes.length; i++) if (ours[i + more] != takes[i] && (takes[i].isPrimitive() || ours[i + more] != Object.class)) return false;
        return true;
    }

    private static String sign(Class<?> type) {
        return type == void.class ? "V" : java.lang.reflect.Array.newInstance(type, 0).getClass().getName().substring(1).replace('.', '/');
    }
}
