package dev.apkbox.bridge;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Array;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * For Android Studio's Layout Inspector, in apps that are debuggable: see studio.py, which talks to this. NAME.studio in the bus
 * folder is a socket. Studio puts its inspectors on the phone, and with them a library that runs them in an app (perfa.jar). That
 * one is loaded here. Its native half belongs to Studio's agent, which cannot run here: the methods below are in its place.
 */
final class Studio {
    private static final String PARTS = "com.android.tools.agent.app.inspection.";
    private static final AtomicInteger payloads = new AtomicInteger();
    private static volatile int studio = -1;    // the connection
    private static Object service;              // Studio's AppInspectionService

    static void listen(String folder, String instance) {
        // Studio shows where a view's attributes come from, if Android keeps that from the start.
        Hidden.set(android.view.View.class, "sDebugViewAttributes", null, true);
        int door = Sockets.listen(new File(folder, instance + ".studio").getPath());
        if (door < 0) {
            Bridge.log("Android Studio cannot inspect this app", new IOException("cannot listen: error " + -door));
            return;
        }
        Notes.thread("apkbox-studio", () -> {
            for (int fd; (fd = Sockets.accept(door)) >= 0; ) {
                if (fd > 0) serve(fd);
            }
        });
    }

    private static void serve(int fd) {
        studio = fd;
        byte[] size = new byte[4];
        while (Sockets.read(fd, size, 4)) {
            byte[] bytes = new byte[ByteBuffer.wrap(size).getInt()];
            if (!Sockets.read(fd, bytes, bytes.length)) break;
            try {
                take(ByteBuffer.wrap(bytes));
            } catch (Throwable e) {
                Bridge.log("Android Studio's request failed", e);
            }
        }
        studio = -1;
        if (service != null) {
            try {
                Hidden.run(service, "deamonTerminated");    // closes the inspectors
            } catch (Throwable e) {
                Bridge.log("Android Studio's inspectors did not close", e);
            }
        }
        Sockets.shut(fd);
        Sockets.close(fd);
    }

    private static void take(ByteBuffer in) throws Exception {
        int kind = in.get();
        if (kind == 1) {
            String problem = "";
            try {
                load(text(in));
            } catch (Throwable e) {
                Bridge.log("Android Studio's parts did not load", e);
                problem = String.valueOf(e);
            }
            tell(1, problem);
            return;
        }
        if (kind == 5) {
            String inspector = text(in);
            Object bridge = ((java.util.Map<?, ?>) Hidden.get(service.getClass(), "mInspectorBridges", service)).get(inspector);
            if (bridge != null) Hidden.run(bridge, "cancelCommand", in.getInt());
            return;
        }
        int id = in.getInt();
        if (service == null) {
            tell(kind == 2 ? 2 : kind == 3 ? 3 : 5, kind == 2 ? new Object[] {id, 1, "Studio's parts are not loaded"} : new Object[] {id, "Studio's parts are not loaded"});
        } else if (kind == 2) {
            String inspector = text(in), dex = text(in), project = text(in);
            boolean force = in.getInt() != 0;
            Object least = in.getInt() == 0 ? null : library(in);
            Hidden.call(service.getClass(), "createInspector", service, new Class<?>[] {String.class, String.class, part("version.LibraryCompatibility"), String.class, boolean.class, int.class},
                    inspector, dex, least, project, force, id);
        } else if (kind == 3) {
            Hidden.run(service, "disposeInspector", text(in), id);
        } else if (kind == 4) {
            Hidden.run(service, "sendCommand", text(in), id, bytes(in));
        } else if (kind == 6) {
            Object all = Array.newInstance(part("version.LibraryCompatibility"), in.getInt());
            for (int i = 0; i < Array.getLength(all); i++) Array.set(all, i, library(in));
            Hidden.run(service, "getLibraryCompatibilityInfoCommand", id, all);
        }
    }

    private static Class<?> part(String name) throws ClassNotFoundException {
        return Class.forName(PARTS + name, true, Hidden.app().getClassLoader());
    }

    private static Object library(ByteBuffer in) throws Exception {
        in.getInt();    // four parts
        String group = text(in), artifact = text(in), version = text(in);
        String[] names = new String[in.getInt()];
        for (int i = 0; i < names.length; i++) names[i] = text(in);
        return Hidden.make(part("version.LibraryCompatibility"), Hidden.make(part("version.ArtifactCoordinate"), group, artifact, version), names);
    }

    /** The app's own class loader takes the library, as the inspectors look for its classes and the app's from there. */
    private static void load(String path) throws Exception {
        if (service != null) return;
        for (int i = 0; Hidden.app() == null && i < 100; i++) Thread.sleep(100);
        Class<?> loader = Class.forName("dalvik.system.BaseDexClassLoader");
        Hidden.call(loader, "addDexPath", Hidden.app().getClassLoader(), new Class<?>[] {String.class}, path);
        Class<?> type = part("AppInspectionService");
        Natives.install(part("ArtToolingImpl"), Tooling.class);
        Natives.install(part("NativeTransport"), Transport.class);
        Natives.install(type, Service.class);
        service = Hidden.run(type, "instance");
    }

    private static byte[] bytes(ByteBuffer in) {
        byte[] bytes = new byte[in.getInt()];
        in.get(bytes);
        return bytes;
    }

    private static String text(ByteBuffer in) { return new String(bytes(in), StandardCharsets.UTF_8); }

    /** Numbers, texts and bytes. */
    static void tell(int kind, Object... parts) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(0);
            out.writeByte(kind);
            for (Object part : parts) {
                if (part instanceof Integer) {
                    out.writeInt((Integer) part);
                    continue;
                }
                byte[] content = part instanceof byte[] ? (byte[]) part : part == null ? new byte[0] : part.toString().getBytes(StandardCharsets.UTF_8);
                out.writeInt(content.length);
                out.write(content);
            }
            byte[] all = bytes.toByteArray();
            ByteBuffer.wrap(all).putInt(all.length - 4);
            synchronized (Studio.class) {
                if (studio >= 0) Sockets.write(studio, all, all.length);
            }
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static byte[] first(byte[] bytes, int n) { return n == bytes.length ? bytes : java.util.Arrays.copyOf(bytes, n); }

    private static final java.util.Set<String> watched = new java.util.HashSet<>();

    /** An inspector wants to know when a method is called, for example to count recompositions. Studio's service passes it on to all that asked. */
    private static void watch(Class<?> of, String method) {
        String label = of.getName() + "->" + method;    // as in its createLabel
        synchronized (watched) {
            if (!watched.add(label)) return;
        }
        Watch.method(of, method, new Watch.Listener() {
            @Override public void begins(Object[] all) {
                Object[] more = new Object[all.length + 1];
                more[0] = label;
                System.arraycopy(all, 0, more, 1, all.length);
                Hidden.call(service.getClass(), "onEntry", null, new Class<?>[] {Object[].class}, (Object) more);
            }

            @Override public Object ends(Object returned) {
                return Hidden.call(service.getClass(), "onExitInternal", null, new Class<?>[] {String.class, Object.class}, label, returned);
            }
        });
    }

    /** The native methods of Studio's AppInspectionService. */
    static final class Service {
        static Object createAppInspectionService() throws Exception { return Hidden.make(part("AppInspectionService"), 1L); }
        static void nativeRegisterEntryHook(long at, Class<?> of, String method) { watch(of, method); }
        static void nativeRegisterExitHook(long at, Class<?> of, String method) { watch(of, method); }
    }

    static final class Tooling {
        /** Android's own search through all objects is not in apksim. Inspectors look for the app, and for each other. */
        static Object nativeFindInstances(long at, Class<?> of) {
            java.util.List<Object> found = new java.util.ArrayList<>();
            if (of.isInstance(Hidden.app())) found.add(Hidden.app());
            if (service != null) {
                for (Object bridge : ((java.util.Map<?, ?>) Hidden.get(service.getClass(), "mInspectorBridges", service)).values()) {
                    Object context = Hidden.get(bridge.getClass(), "mInspectorContext", bridge), inspector = Hidden.get(context.getClass(), "mInspector", context);
                    if (of.isInstance(inspector)) found.add(inspector);
                }
            }
            return found.toArray((Object[]) Array.newInstance(of, 0));
        }
    }

    static final class Transport {
        static void sendCreateInspectorResponseSuccess(int id) { tell(2, id, 0, ""); }
        static void sendCreateInspectorResponseError(int id, String error) { tell(2, id, 1, error); }
        static void sendCreateInspectorResponseVersionIncompatible(int id, String error) { tell(2, id, 2, error); }
        static void sendCreateInspectorResponseVersionMissing(int id, String error) { tell(2, id, 3, error); }
        static void sendCreateInspectorResponseLibraryMissing(int id, String error) { tell(2, id, 4, error); }
        static void sendCreateInspectorResponseAppProguarded(int id, String error) { tell(2, id, 5, error); }
        static void sendDisposeInspectorResponseSuccess(int id) { tell(3, id, ""); }
        static void sendDisposeInspectorResponseError(int id, String error) { tell(3, id, error == null || error.isEmpty() ? "error" : error); }
        static void sendRawResponseData(int id, byte[] data, int size) { tell(4, id, first(data, size)); }
        static void sendRawResponseError(int id, String error) { tell(5, id, error); }
        static long sendRawResponsePayload(int id, long payload) { tell(6, id, (int) payload); return payload; }
        static void sendRawEventData(String inspector, byte[] data, int size) { tell(7, inspector, first(data, size)); }
        static void sendRawEventPayload(String inspector, long payload) { tell(8, inspector, (int) payload); }
        static void sendDisposedEvent(String inspector, String error) { tell(9, inspector, error); }

        static long sendPayload(byte[] data, int size, int most) {
            int id = payloads.incrementAndGet();
            tell(10, id, most, first(data, size));
            return id;
        }

        static void sendGetLibraryCompatibilityInfoResponse(int id, Object[] found, int size) {
            Object[] parts = new Object[2 + 6 * size];
            parts[0] = id;
            parts[1] = size;
            for (int i = 0; i < size; i++) {
                Class<?> type = found[i].getClass();
                Object library = Hidden.get(type, "artifactCoordinate", found[i]);
                parts[2 + 6 * i] = status(((Enum<?>) Hidden.get(type, "status", found[i])).name());
                parts[3 + 6 * i] = Hidden.get(library.getClass(), "groupId", library);
                parts[4 + 6 * i] = Hidden.get(library.getClass(), "artifactId", library);
                parts[5 + 6 * i] = Hidden.get(library.getClass(), "version", library);
                parts[6 + 6 * i] = Hidden.get(type, "version", found[i]);
                parts[7 + 6 * i] = Hidden.get(type, "message", found[i]);
            }
            tell(11, parts);
        }

        /** The number of LibraryCompatibilityInfo.Status. */
        private static int status(String name) {
            return name.equals("COMPATIBLE") ? 0 : name.equals("INCOMPATIBLE") ? 1 : name.equals("NOT_FOUND") ? 2 : name.equals("LIBRARY_NOT_FOUND") ? 3 : name.contains("PROGUARD") ? 4 : 5;
        }
    }
}
