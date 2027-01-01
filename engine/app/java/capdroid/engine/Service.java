package capdroid.engine;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.RemoteException;
import android.util.Log;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One of Android's system services, answered inside the app's own process. A service says with on() which calls it knows.
 * Every other call gets an empty answer and is written to the log once, so that what is missing can be seen.
 */
class Service {
    interface Answer {
        Object to(Object[] a) throws Throwable;
    }

    /** The answer null, for a call whose empty answer would be something else, such as an empty list. */
    static final Object NULL = new Object();

    final Object proxy;
    /** Its class tells CapDroid's bridge where the engine's classes are. */
    static class Local extends Binder {}

    final Binder binder = new Local();
    private final Map<String, Answer> answers = new HashMap<>();
    private final Set<String> missing = Collections.synchronizedSet(new HashSet<>());

    Service(Class<?> type) {
        proxy = Proxy.newProxyInstance(Service.class.getClassLoader(), new Class<?>[] {type}, (self, method, a) -> call(type, self, method, a));
        binder.attachInterface((IInterface) proxy, type.getName());
    }

    Service on(String name, Answer answer) {
        answers.put(name, answer);
        return this;
    }

    @SuppressWarnings("unchecked")
    <T> T as() {
        return (T) proxy;
    }

    private Object call(Class<?> type, Object self, Method method, Object[] a) throws Throwable {
        String name = method.getName();
        if (method.getDeclaringClass() == Object.class) {
            return switch (name) {
                case "hashCode" -> System.identityHashCode(self);
                case "equals" -> self == a[0];
                default -> type.getSimpleName() + " in the app";
            };
        }
        if (name.equals("asBinder")) {
            return binder;
        }
        Answer answer = answers.get(name);
        Object result = null;
        if (answer != null) {
            result = answer.to(a);
        } else if (missing.add(name)) {
            Log.i("capdroid", "nobody answers " + type.getSimpleName() + "." + name);
        }
        return result == NULL ? null : result != null ? result : nothing(method.getReturnType());
    }

    private static Object nothing(Class<?> type) throws ReflectiveOperationException {
        if (type == boolean.class) {
            return false;
        } else if (type == int.class) {
            return 0;
        } else if (type == long.class) {
            return 0L;
        } else if (type == float.class) {
            return 0f;
        } else if (type == double.class) {
            return 0d;
        } else if (type == byte.class) {
            return (byte) 0;
        } else if (type.isArray()) {
            return java.lang.reflect.Array.newInstance(type.getComponentType(), 0);
        } else if (type == Map.class) {
            return new HashMap<>();
        } else if (type == List.class) {
            return new java.util.ArrayList<>();
        } else if (type.getName().equals("android.content.pm.ParceledListSlice")) {
            return android.content.pm.ParceledListSlice.emptyList();
        }
        return null;
    }
}
