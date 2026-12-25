package dev.apkbox.bridge;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * What belongs to an object of Android's. The object has a number where its native half would keep a pointer. Ours are below
 * zero, so that they are not taken for apksim's. This does not depend on whether the object is still reachable, as it is not in finalize().
 */
final class Held<T> {
    private final Field field;
    private final Map<Long, T> all = new ConcurrentHashMap<>();
    private final AtomicLong last = new AtomicLong();

    Held(Class<?> of, String field) { this.field = Hidden.field(of, field); }

    private long number(Object of) {
        try {
            return field.getLong(of);
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
    }

    boolean ours(Object of) { return number(of) < 0; }

    void put(Object of, T it) {
        long id = -last.incrementAndGet();
        all.put(id, it);
        try {
            field.setLong(of, id);
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
    }

    /** Null once it was taken away. */
    T get(Object of) { return all.get(number(of)); }

    /** The number stays: the object is not apksim's from then on, either. */
    T remove(Object of) { return all.remove(number(of)); }
}
