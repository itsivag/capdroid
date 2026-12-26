package dev.apkbox.bridge;

import android.os.Debug;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;

/**
 * For apps that are debuggable, see debugger.py. NAME.debug in the bus folder is a socket that takes a length and then words with
 * tabs between them. "AGENT\tPORT" loads the debug agent, which listens on that port of this Mac only, and is answered with the port
 * that the agent listens on, or 0. The agent is loaded only then: from that moment on the app's Java code runs several times
 * slower. "go" lets an app go on that waits for a debugger.
 */
final class Debugger {
    private static int port;
    private static final CountDownLatch go = new CountDownLatch(1);

    static void listen(String folder, String instance) {
        int door = Sockets.listen(new File(folder, instance + ".debug").getPath());
        if (door < 0) {
            Bridge.log("no debugger can attach", new IOException("cannot listen: error " + -door));
            return;
        }
        Notes.thread("apkbox-debug", () -> {
            for (int fd; (fd = Sockets.accept(door)) >= 0; ) {
                if (fd > 0) serve(fd);
            }
        });
    }

    private static void serve(int fd) {
        byte[] size = new byte[4];
        if (Sockets.read(fd, size, 4)) {
            byte[] bytes = new byte[Math.max(0, Math.min(ByteBuffer.wrap(size).getInt(), 4096))];
            if (Sockets.read(fd, bytes, bytes.length)) {
                String[] words = new String(bytes, StandardCharsets.UTF_8).split("\t");
                try {
                    if (port == 0 && words.length == 2) {
                        Debug.attachJvmtiAgent(words[0], "transport=dt_socket,server=y,suspend=n,address=127.0.0.1:" + words[1], null);
                        port = Integer.parseInt(words[1]);
                    }
                } catch (Exception e) {
                    Bridge.log("the debug agent did not load", e);
                }
                // No answer to "go", only the end of the connection: writing to a socket that is closed by then ends the app with SIGPIPE.
                if (words[0].equals("go")) go.countDown();
                else Sockets.write(fd, ByteBuffer.allocate(4).putInt(port).array(), 4);
            }
        }
        Sockets.shut(fd);
        Sockets.close(fd);
    }

    /** As Android does for "am start -D": the main thread waits here, before the app's own code, until a debugger is there. */
    static void await() throws InterruptedException {
        if (System.getenv("APKBOX_DEBUG_WAIT") != null) go.await();
    }
}
