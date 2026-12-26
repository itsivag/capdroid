package counter;

import android.os.Handler;
import android.os.Looper;
import androidx.inspection.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** An inspector that watches methods, as Compose's does to count recompositions. It answers any command with what it saw. */
public final class Counter extends Inspector {
    public static final class Factory extends InspectorFactory<Counter> {
        public Factory() { super("counter"); }
        @Override public Counter createInspector(Connection connection, InspectorEnvironment environment) { return new Counter(connection, environment.artTooling()); }
    }

    interface Group { Group start(int key); void skip(); }

    static class Groups implements Group {
        int sum;
        @Override public Group start(int key) { sum += key; return this; }
        @Override public void skip() { sum = 0; }
        Object all(boolean a, byte b, char c, short d, int e, long f, float g, double h, Object i) { return a + " " + b + " " + c + " " + d + " " + e + " " + f + " " + g + " " + h + " " + i; }
        Object fails() { throw new IllegalStateException("as it should"); }
        Object work(int n) {
            Object[] kept = null;
            for (int i = 0; i < n; i++) kept = new Object[20000];
            return Groups.class.getName().length() + kept.length > 0 ? this : null;
        }
    }

    private final ArtTooling tooling;
    private final Groups groups = new Groups();

    Counter(Connection connection, ArtTooling tooling) {
        super(connection);
        this.tooling = tooling;
    }

    private static int calls(Group group, int n) {
        int right = 0;
        for (int i = 0; i < n; i++) if (group.start(1) == group) right++;
        return right;
    }

    private AtomicInteger count(String method) {
        AtomicInteger count = new AtomicInteger();
        tooling.registerExitHook(Groups.class, method, it -> { count.incrementAndGet(); return it; });
        return count;
    }

    @Override public void onReceiveCommand(byte[] data, CommandCallback callback) {
        for (int i = 0; i < 300; i++) calls(groups, 1000);      // so often that it is compiled before anybody watches
        try { Thread.sleep(1000); } catch (InterruptedException e) { throw new AssertionError(e); }
        calls(groups, 1000);
        AtomicInteger starts = count("start(I)Lcounter/Counter$Group;"), again = count("start(I)Lcounter/Counter$Group;"), works = count("work(I)Ljava/lang/Object;"), fails = count("fails()Ljava/lang/Object;");
        List<String> said = new ArrayList<>();
        tooling.registerEntryHook(Groups.class, "skip()V", (on, args) -> said.add("skip " + ((Groups) on).sum + " " + args.size()));
        tooling.registerEntryHook(Groups.class, "all(ZBCSIJFDLjava/lang/Object;)Ljava/lang/Object;", (on, args) -> said.add("given " + args));
        tooling.registerExitHook(Groups.class, "all(ZBCSIJFDLjava/lang/Object;)Ljava/lang/Object;", it -> it + "!");
        new Handler(Looper.getMainLooper()).post(() -> {
            groups.sum = 0;
            said.add("right " + calls(groups, 1000) + " counted " + starts + " " + again);
            ((Group) groups).skip();
            said.add("after " + groups.sum);
            said.add("returned " + groups.all(true, (byte) -2, 'c', (short) -4, 5, 1L << 40, 7.5f, 8.25, "nine"));
            try {
                groups.fails();
            } catch (IllegalStateException e) {
                said.add("threw " + e.getMessage() + " " + fails);
            }
            new Thread(() -> {
                Thread[] all = new Thread[4];
                AtomicInteger right = new AtomicInteger();
                starts.set(0);
                for (int i = 0; i < all.length; i++) {
                    all[i] = new Thread(() -> {
                        for (int j = 0; j < 50; j++) {
                            if (groups.work(40) == groups) right.incrementAndGet();
                            right.addAndGet(calls(groups, 200));
                        }
                    });
                    all[i].start();
                }
                for (int i = 0; i < 20; i++) System.gc();   // it moves classes
                try { for (Thread each : all) each.join(); } catch (InterruptedException e) { throw new AssertionError(e); }
                said.add("threads " + right + " " + (starts.get() + works.get()));
                callback.reply(String.join("\n", said).getBytes());
            }).start();
        });
    }
}
