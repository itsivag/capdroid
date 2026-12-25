package dev.apkbox.bridge;

import android.os.Parcel;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Camera settings. Android keeps them in native code (CameraMetadataNative), which apksim leaves out. loader.c sends its
 * calls here. A set of settings is a number for its Java object, and holds each value as Android's own bytes.
 */
final class Meta {
    private static final Map<Long, TreeMap<Integer, byte[]>> all = new ConcurrentHashMap<>();
    private static final AtomicLong next = new AtomicLong(1);
    private static final Map<String, Integer> numbers = new HashMap<>();
    private static final Map<Integer, Character> types = new HashMap<>();
    static {
        for (String section : Tags.ALL) {
            String[] parts = section.split("=");
            for (String tag : parts[1].split(" ")) {
                int colon = tag.indexOf(':'), number = Integer.parseUnsignedInt(tag.substring(colon + 1, tag.length() - 1), 16);
                numbers.put("android." + parts[0] + "." + tag.substring(0, colon), number);
                types.put(number, tag.charAt(tag.length() - 1));
            }
        }
    }

    // What Android calls

    static long allocate() {
        long it = next.getAndIncrement();
        all.put(it, new TreeMap<>());
        return it;
    }
    static long copy(long from) {
        long it = allocate();
        update(it, from);
        return it;
    }
    static void close(long it) { all.remove(it); }
    static boolean isEmpty(long it) { return count(it) == 0; }
    static int count(long it) { synchronized (of(it)) { return of(it).size(); } }
    static long size(long it) {
        long size = 0;
        synchronized (of(it)) { for (byte[] each : of(it).values()) size += 16 + each.length; }
        return size;
    }
    static void swap(long a, long b) {
        TreeMap<Integer, byte[]> first = of(a);
        all.put(a, of(b));
        all.put(b, first);
    }
    static void update(long to, long from) {
        TreeMap<Integer, byte[]> values;
        synchronized (of(from)) { values = new TreeMap<>(of(from)); }
        synchronized (of(to)) { of(to).putAll(values); }
    }
    static byte[] read(int tag, long it) {
        synchronized (of(it)) {
            byte[] value = of(it).get(tag);
            return value == null ? null : value.clone();
        }
    }
    static void write(int tag, byte[] value, long it) {
        synchronized (of(it)) {
            if (value == null) of(it).remove(tag); else of(it).put(tag, value.clone());
        }
    }
    static int tag(String name, long vendor) {
        Integer number = numbers.get(name);
        if (number == null) throw new IllegalArgumentException("Could not find tag for key '" + name + "'");
        return number;
    }
    static int type(int tag, long vendor) {
        Character type = types.get(tag);
        if (type == null) throw new IllegalArgumentException("Tag (" + tag + ") did not have a type");
        return "bifldr".indexOf(type);
    }
    static void toParcel(Parcel parcel, long it) {
        synchronized (of(it)) {
            parcel.writeInt(of(it).size());
            of(it).forEach((tag, value) -> { parcel.writeInt(tag); parcel.writeByteArray(value); });
        }
    }
    static void fromParcel(Parcel parcel, long it) {
        synchronized (of(it)) {
            of(it).clear();
            for (int n = parcel.readInt(); n > 0; n--) of(it).put(parcel.readInt(), parcel.createByteArray());
        }
    }
    static ArrayList<?> vendorKeys(long vendor, Class<?> type) { return null; }

    private static TreeMap<Integer, byte[]> of(long it) {
        TreeMap<Integer, byte[]> values = all.get(it);
        if (values == null) throw new IllegalStateException("these camera settings are closed");
        return values;
    }

    // What Camera uses

    private static final Class<?> object = Hidden.type("android.hardware.camera2.impl.CameraMetadataNative");
    static Object make() { return Hidden.make(object); }
    private static long id(Object settings) { return (Long) Hidden.get(object, "mMetadataPtr", settings); }

    /** Sets a value from numbers. A rational is two of them. */
    static void set(Object settings, String name, Number... values) {
        int tag = tag("android." + name, 0);
        char type = types.get(tag);
        ByteBuffer bytes = ByteBuffer.allocate(values.length * (type == 'b' ? 1 : type == 'l' || type == 'd' ? 8 : 4)).order(ByteOrder.nativeOrder());
        for (Number each : values) {
            switch (type) {
                case 'b': bytes.put(each.byteValue()); break;
                case 'f': bytes.putFloat(each.floatValue()); break;
                case 'l': bytes.putLong(each.longValue()); break;
                case 'd': bytes.putDouble(each.doubleValue()); break;
                default: bytes.putInt(each.intValue());
            }
        }
        write(tag, bytes.array(), id(settings));
    }

    static int get(Object settings, String name, int otherwise) {
        int tag = tag("android." + name, 0);
        byte[] value = read(tag, id(settings));
        return value == null || value.length == 0 ? otherwise : types.get(tag) == 'b' ? value[0] : ByteBuffer.wrap(value).order(ByteOrder.nativeOrder()).getInt();
    }

    static float number(Object settings, String name, float otherwise) {
        byte[] value = read(tag("android." + name, 0), id(settings));
        return value == null || value.length < 4 ? otherwise : ByteBuffer.wrap(value).order(ByteOrder.nativeOrder()).getFloat();
    }
    static int[] ints(Object settings, String name) {
        byte[] value = read(tag("android." + name, 0), id(settings));
        if (value == null) return null;
        int[] all = new int[value.length / 4];
        ByteBuffer.wrap(value).order(ByteOrder.nativeOrder()).asIntBuffer().get(all);
        return all;
    }

    static void addAll(Object to, Object from) { update(id(to), id(from)); }

    static int[] tags(Object settings) { return of(id(settings)).keySet().stream().mapToInt(Integer::intValue).toArray(); }

    static int[] names(String... names) {
        int[] tags = new int[names.length];
        for (int i = 0; i < tags.length; i++) tags[i] = tag("android." + names[i], 0);
        return tags;
    }
}
