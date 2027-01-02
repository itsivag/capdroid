package capdroid.engine;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.IConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.NetworkRequest;
import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.os.Messenger;
import android.os.Parcelable;
import android.os.RemoteException;
import android.util.Log;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** The Mac's network, which the phone sees as a WLAN. */
class Connectivity {
    private record Ask(Messenger to, NetworkRequest request, boolean fits) {}

    private static final Network NETWORK = new Network(100);
    private static final int LOOK = 3000;
    private static final Connectivity one = new Connectivity();
    private final Map<Integer, Ask> asks = new LinkedHashMap<>();
    private final Handler handler = DisplayController.get().mHandler;
    private int next = 1;
    private Boolean was;
    final Service service = new Service(IConnectivityManager.class)
            .on("getActiveNetwork", a -> active())
            .on("getActiveNetworkForUid", a -> active())
            .on("getActiveNetworkInfo", a -> info(ConnectivityManager.TYPE_WIFI))
            .on("getActiveNetworkInfoForUid", a -> info(ConnectivityManager.TYPE_WIFI))
            .on("getNetworkInfo", a -> info((Integer) a[0]))
            .on("getNetworkInfoForUid", a -> NETWORK.equals(a[0]) ? info(ConnectivityManager.TYPE_WIFI) : null)
            .on("getAllNetworkInfo", a -> online() ? new NetworkInfo[] {info(ConnectivityManager.TYPE_WIFI)} : new NetworkInfo[0])
            .on("getAllNetworks", a -> online() ? new Network[] {NETWORK} : new Network[0])
            .on("getNetworkForType", a -> (Integer) a[0] == ConnectivityManager.TYPE_WIFI ? active() : null)
            .on("getActiveLinkProperties", a -> links())
            .on("getLinkProperties", a -> NETWORK.equals(a[0]) ? links() : null)
            .on("getLinkPropertiesForType", a -> (Integer) a[0] == ConnectivityManager.TYPE_WIFI ? links() : null)
            .on("getNetworkCapabilities", a -> NETWORK.equals(a[0]) && online() ? capabilities() : null)
            .on("isActiveNetworkMetered", a -> false)
            .on("isNetworkSupported", a -> (Integer) a[0] == ConnectivityManager.TYPE_WIFI)
            .on("isDefaultNetworkActive", a -> true)
            .on("getRestrictBackgroundStatusByCaller", a -> ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED)
            .on("getMultipathPreference", a -> ConnectivityManager.MULTIPATH_PREFERENCE_HANDOVER | ConnectivityManager.MULTIPATH_PREFERENCE_RELIABILITY)
            .on("requestNetwork", a -> ask((NetworkCapabilities) a[1], (Integer) a[2], (Messenger) a[3], (Integer) a[4], (Integer) a[6]))
            .on("listenForNetwork", a -> ask((NetworkCapabilities) a[0], NetworkRequest.Type.LISTEN.ordinal(), (Messenger) a[1], 0, ConnectivityManager.TYPE_NONE))
            .on("releaseNetworkRequest", a -> {
                synchronized (this) {
                    asks.remove(((NetworkRequest) a[0]).requestId);
                }
                return null;
            })
            .on("reportInetCondition", a -> null)
            .on("reportNetworkConnectivity", a -> null)
            .on("registerNetworkActivityListener", a -> null)
            .on("unregisterNetworkActivityListener", a -> null);

    static Connectivity get() {
        return one;
    }

    /** Whether the Mac has an address that is good for more than itself. */
    static boolean online() {
        return address() != null;
    }

    static Network active() {
        return online() ? NETWORK : null;
    }

    private static NetworkInterface address() {
        try {
            for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (i.isUp() && !i.isLoopback() && i.getInterfaceAddresses().stream().anyMatch(x -> x.getAddress() instanceof java.net.Inet4Address && !x.getAddress().isLinkLocalAddress())) {
                    return i;
                }
            }
        } catch (SocketException e) {
            Log.w("ConnectivityService", "cannot see the Mac's networks", e);
        }
        return null;
    }

    private static NetworkInfo info(int type) {
        if (type != ConnectivityManager.TYPE_WIFI) {
            return type == ConnectivityManager.TYPE_MOBILE ? null : null;
        }
        boolean online = online();
        NetworkInfo info = new NetworkInfo(type, 0, "WIFI", "");
        info.setDetailedState(online ? NetworkInfo.DetailedState.CONNECTED : NetworkInfo.DetailedState.DISCONNECTED, null, null);
        info.setIsAvailable(online);
        return online ? info : null;
    }

    private static NetworkCapabilities capabilities() {
        NetworkCapabilities c = new NetworkCapabilities();
        c.addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        for (int each : new int[] {NetworkCapabilities.NET_CAPABILITY_INTERNET, NetworkCapabilities.NET_CAPABILITY_VALIDATED, NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
                NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING, NetworkCapabilities.NET_CAPABILITY_NOT_CONGESTED, NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED,
                NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED, NetworkCapabilities.NET_CAPABILITY_TRUSTED, NetworkCapabilities.NET_CAPABILITY_NOT_VPN,
                NetworkCapabilities.NET_CAPABILITY_FOREGROUND, NetworkCapabilities.NET_CAPABILITY_NOT_VCN_MANAGED}) {
            c.addCapability(each);
        }
        c.setLinkDownstreamBandwidthKbps(100_000);
        c.setLinkUpstreamBandwidthKbps(50_000);
        c.setSignalStrength(-50);
        return c;
    }

    private static LinkProperties links() {
        NetworkInterface mac = address();
        if (mac == null) {
            return null;
        }
        LinkProperties l = new LinkProperties();
        l.setInterfaceName("wlan0");
        for (InterfaceAddress a : mac.getInterfaceAddresses()) {
            l.addLinkAddress(new LinkAddress(a.getAddress(), a.getNetworkPrefixLength()));
        }
        return l;
    }

    // ---- who wants to know -------------------------------------------------------------------------------------------------------

    private synchronized NetworkRequest ask(NetworkCapabilities wanted, int kind, Messenger to, int timeout, int legacy) {
        NetworkRequest.Type type = NetworkRequest.Type.values()[kind];
        boolean any = wanted == null || type == NetworkRequest.Type.TRACK_DEFAULT;
        NetworkRequest request = new NetworkRequest(any ? capabilities() : new NetworkCapabilities(wanted), legacy, next++, type);
        Ask a = new Ask(to, request, any || request.canBeSatisfiedBy(capabilities()));
        asks.put(request.requestId, a);
        // Later, as the app knows its request only once it has this answer
        handler.post(() -> {
            if (online() && a.fits) {
                tell(a, ConnectivityManager.CALLBACK_AVAILABLE);
            } else if (timeout > 0) {
                handler.postDelayed(() -> {
                    synchronized (this) {
                        if (asks.remove(request.requestId) == null) {
                            return;
                        }
                    }
                    tell(a, ConnectivityManager.CALLBACK_UNAVAIL);
                }, timeout);
            }
        });
        if (was == null) {
            was = online();
            handler.postDelayed(this::look, LOOK);
        }
        return request;
    }

    private void tell(Ask a, int what) {
        Bundle all = new Bundle();
        for (Parcelable p : new Parcelable[] {a.request, NETWORK, capabilities(), links()}) {
            if (p != null) {
                all.putParcelable(p.getClass().getSimpleName(), p);
            }
        }
        Message m = Message.obtain(null, what, 0, 0);
        m.setData(all);
        try {
            a.to.send(m);
        } catch (RemoteException e) {
            asks.remove(a.request.requestId);
        }
    }

    private void look() {
        boolean now = online();
        synchronized (this) {
            if (now != was) {
                was = now;
                for (Ask a : new java.util.ArrayList<>(asks.values())) {
                    if (a.fits) {
                        tell(a, now ? ConnectivityManager.CALLBACK_AVAILABLE : ConnectivityManager.CALLBACK_LOST);
                    }
                }
                BroadcastQueue.get().broadcastFromSystem(new android.content.Intent(ConnectivityManager.CONNECTIVITY_ACTION)
                        .putExtra(ConnectivityManager.EXTRA_NO_CONNECTIVITY, !now).addFlags(android.content.Intent.FLAG_RECEIVER_REGISTERED_ONLY), true);
            }
        }
        handler.postDelayed(this::look, LOOK);
    }
}
