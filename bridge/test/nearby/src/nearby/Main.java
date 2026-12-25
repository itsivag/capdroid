package nearby;

import android.app.Activity;
import android.net.nsd.*;
import android.os.Bundle;
import android.util.Log;
import java.net.*;
import java.util.concurrent.*;

/** One app offers a chat service until the script ends it, and the other finds it, resolves it, connects to it, and sees it go. */
public class Main extends Activity {
    private NsdManager nsd;
    private final BlockingQueue<String> heard = new LinkedBlockingQueue<>();
    private final BlockingQueue<NsdServiceInfo> infos = new LinkedBlockingQueue<>();

    private static void say(String what) { Log.i("NEARBY", ": " + what); }
    private static void check(String what, String expected, String got) { say(expected.equals(got) ? "pass " + what : "FAIL " + what + " | expected " + expected + " | got " + got); }
    private void hear(String what, String expected) throws InterruptedException { check(what, expected, heard.poll(5, TimeUnit.SECONDS)); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        nsd = getSystemService(NsdManager.class);
        new Thread(() -> {
            try {
                if (getPackageName().endsWith("offers")) offer();
                else find();
            } catch (Throwable e) {
                say("FAIL threw " + Log.getStackTraceString(e));
            }
            say("done");
        }).start();
    }

    private static String text(NsdServiceInfo it) { return it.getServiceName() + "/" + it.getServiceType(); }

    private final class Registered implements NsdManager.RegistrationListener {
        @Override public void onServiceRegistered(NsdServiceInfo it) { heard.add("registered " + it.getServiceName()); }
        @Override public void onRegistrationFailed(NsdServiceInfo it, int error) { heard.add("not registered " + error); }
        @Override public void onServiceUnregistered(NsdServiceInfo it) { heard.add("unregistered " + it.getServiceName()); }
        @Override public void onUnregistrationFailed(NsdServiceInfo it, int error) { heard.add("not unregistered " + error); }
    }

    private static NsdServiceInfo info(String name, String type, int port) {
        NsdServiceInfo it = new NsdServiceInfo();
        it.setServiceName(name);
        it.setServiceType(type);
        it.setPort(port);
        it.setAttribute("color", "blue");
        return it;
    }

    private void offer() throws Exception {
        ServerSocket server = new ServerSocket(0);
        Registered first = new Registered();
        nsd.registerService(info("Chat", "_apkboxchat._tcp", server.getLocalPort()), NsdManager.PROTOCOL_DNS_SD, first);
        hear("registered", "registered Chat");
        nsd.registerService(info("Other", "_apkboxother._tcp,_small", 9), NsdManager.PROTOCOL_DNS_SD, new Registered());
        hear("another", "registered Other");
        try (Socket guest = server.accept()) { guest.getOutputStream().write(42); }
        try (Socket guest = server.accept()) { guest.getOutputStream().write(43); } // it has its own by now
        nsd.unregisterService(first);
        hear("unregistered", "unregistered Chat");
    }

    private final class Found implements NsdManager.DiscoveryListener {
        @Override public void onDiscoveryStarted(String type) { heard.add("started " + type); }
        @Override public void onDiscoveryStopped(String type) { heard.add("stopped " + type); }
        @Override public void onStartDiscoveryFailed(String type, int error) { heard.add("not started " + error); }
        @Override public void onStopDiscoveryFailed(String type, int error) { heard.add("not stopped " + error); }
        @Override public void onServiceFound(NsdServiceInfo it) { heard.add("found " + text(it)); infos.add(it); }
        @Override public void onServiceLost(NsdServiceInfo it) { heard.add("lost " + text(it)); }
    }

    private void find() throws Exception {
        Found search = new Found();
        nsd.discoverServices("_apkboxchat._tcp", NsdManager.PROTOCOL_DNS_SD, search);
        hear("search", "started _apkboxchat._tcp");
        check("found", "found Chat/_apkboxchat._tcp.", heard.poll(20, TimeUnit.SECONDS));
        NsdServiceInfo chat = infos.take();
        BlockingQueue<NsdServiceInfo> whole = new LinkedBlockingQueue<>();
        nsd.resolveService(chat, new NsdManager.ResolveListener() {
            @Override public void onServiceResolved(NsdServiceInfo it) { whole.add(it); }
            @Override public void onResolveFailed(NsdServiceInfo it, int error) { say("FAIL not resolved " + error); }
        });
        NsdServiceInfo it = whole.poll(5, TimeUnit.SECONDS);
        check("resolved", "Chat/._apkboxchat._tcp /127.0.0.1 blue", text(it) + " " + it.getHost() + " " + new String(it.getAttributes().get("color")));
        try (Socket to = new Socket(it.getHost(), it.getPort())) { check("connected", "42", "" + to.getInputStream().read()); }

        Registered mine = new Registered();
        nsd.registerService(info("Chat", "_apkboxchat._tcp", 7), NsdManager.PROTOCOL_DNS_SD, mine);
        String one = heard.poll(5, TimeUnit.SECONDS), two = heard.poll(5, TimeUnit.SECONDS);
        check("the same name gets a number", "true", "" + (one + two).contains("registered Chat (2)"));
        check("and is found too", "true", "" + (one + two).contains("found Chat (2)/_apkboxchat._tcp."));
        nsd.unregisterService(mine);
        one = heard.poll(5, TimeUnit.SECONDS);
        two = heard.poll(5, TimeUnit.SECONDS);
        check("and goes", "true", "" + (one + two).contains("lost Chat (2)/_apkboxchat._tcp."));

        nsd.registerServiceInfoCallback(chat, Runnable::run, new NsdManager.ServiceInfoCallback() {
            @Override public void onServiceInfoCallbackRegistrationFailed(int error) { heard.add("not followed " + error); }
            @Override public void onServiceUpdated(NsdServiceInfo it) { heard.add("now " + it.getServiceName() + " " + it.getHostAddresses()); }
            @Override public void onServiceLost() { heard.add("gone"); }
            @Override public void onServiceInfoCallbackUnregistered() { heard.add("not followed anymore"); }
        });
        hear("followed", "now Chat [/127.0.0.1]");
        try (Socket to = new Socket(it.getHost(), it.getPort())) { to.getInputStream().read(); }  // the other one ends its service now
        one = heard.poll(5, TimeUnit.SECONDS);
        two = heard.poll(5, TimeUnit.SECONDS);
        check("ended", "true", "" + ("gone".equals(one) || "gone".equals(two)));
        check("lost", "true", "" + ("lost Chat/_apkboxchat._tcp.".equals(one) || "lost Chat/_apkboxchat._tcp.".equals(two)));
        nsd.stopServiceDiscovery(search);
        hear("stopped", "stopped _apkboxchat._tcp");

        nsd.discoverServices("chat", NsdManager.PROTOCOL_DNS_SD, new Found());
        hear("not a type", "not started " + NsdManager.FAILURE_INTERNAL_ERROR);
        nsd.registerService(info("Chat", "chat", 7), NsdManager.PROTOCOL_DNS_SD, new Registered());
        hear("not a type to register", "not registered " + NsdManager.FAILURE_INTERNAL_ERROR);

        nsd.discoverServices("_small._sub._apkboxother._tcp", NsdManager.PROTOCOL_DNS_SD, new Found());
        hear("a kind of a type", "started _small._sub._apkboxother._tcp");
        hear("found by its kind", "found Other/_apkboxother._tcp.");
        say("kill");    // the script ends the other app without a word
        check("an app that ended has no services", "lost Other/_apkboxother._tcp.", heard.poll(20, TimeUnit.SECONDS));
    }
}
