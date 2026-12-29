package local.recasaos.mobile;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.SSLException;

/** React to a changed physical transport, including Wi-Fi underneath a VPN.
 * Only the anonymous status endpoint may be tried on an alternate address. */
final class Connections {
    interface Listener {
        void route(String origin, boolean mobile, boolean reload, boolean explicit);
        void status(String state);
    }

    private final Profile profile;
    private final ConnectivityManager networks;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newFixedThreadPool(2);
    private final Runnable refresh = () -> refresh(false, false);
    private final Observer primary = new Observer(), physical = new Observer();
    private Network lastNetwork;
    private boolean lastMobile, started, useFallback, disposed;
    private int generation;

    Connections(Context context, Profile profile, Listener listener) {
        this.profile = profile;
        this.listener = listener;
        networks = context.getSystemService(ConnectivityManager.class);
    }

    private final class Observer extends ConnectivityManager.NetworkCallback {
        private void changed() {
            if (disposed) return;
            ui.removeCallbacks(refresh);
            ui.postDelayed(refresh, 850);
        }
        @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities c) { changed(); }
        @Override public void onAvailable(Network n) { changed(); }
        @Override public void onLost(Network n) { changed(); }
    }

    void start() {
        networks.registerDefaultNetworkCallback(primary, ui);
        networks.registerNetworkCallback(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET).build(), physical, ui);
        refresh(false, false);
    }

    @SuppressWarnings("deprecation")
    private boolean onMobile(Network network) {
        NetworkCapabilities active = networks.getNetworkCapabilities(network);
        boolean wifi = isLocal(active);
        boolean cell = active != null && active.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
        if (active != null && active.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                && !wifi && !cell) {
            // Older VPNs do not always report the underlying transport.
            for (Network underlying : networks.getAllNetworks()) {
                NetworkCapabilities c = networks.getNetworkCapabilities(underlying);
                if (c == null || c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                        || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue;
                wifi |= isLocal(c);
                cell |= c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
            }
        }
        return Endpoint.useMobile(profile.mode(), wifi, cell);
    }

    private boolean isLocal(NetworkCapabilities network) {
        return network != null && (network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || network.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
    }

    void retry() { refresh(true, true); }
    void saved() { refresh(true, false); }
    void resumed() { refresh(false, false); }

    private void refresh(boolean explicit, boolean reload) {
        if (disposed) return;
        Network network = networks.getActiveNetwork();
        // Keep the existing page and editor during a brief handover without a network.
        boolean mobile = network == null && started && "auto".equals(profile.mode())
                ? lastMobile : onMobile(network);
        if (!explicit && started && java.util.Objects.equals(network, lastNetwork) && mobile == lastMobile) return;
        boolean initial = !started;
        lastMobile = mobile;
        lastNetwork = network;
        started = true;
        int ticket = ++generation;
        if (BuildConfig.PREVIEW) {
            listener.route("http://127.0.0.1:39147/", mobile, reload, explicit);
            listener.status("online");
            return;
        }
        if (network == null && !initial && !explicit) {
            listener.status("offline");
            return;
        }
        String preferred = profile.address(mobile);
        String other = profile.address(true);
        boolean canTryOther = !mobile && profile.fallback() && !preferred.equals(other);
        // When returning to Wi-Fi while already on the alternate path, test
        // Wi-Fi first. Do not reload the UI twice in a guest network.
        boolean hold = canTryOther && !initial && !explicit && (useFallback || other.equals(profile.lastServer()));
        if (!hold) listener.route(preferred, mobile, reload, explicit);
        listener.status("checking");
        worker.execute(() -> {
            String state = probe(preferred);
            boolean alternative = canTryOther && !"online".equals(state) && "online".equals(probe(other));
            ui.post(() -> {
                if (disposed || generation != ticket) return;
                useFallback = alternative;
                if (alternative) listener.route(other, true, false, false);
                else if (hold) listener.route(preferred, false, false, false);
                listener.status(alternative ? "alternate" : state);
            });
        });
    }

    /** No authorization, cookies, redirect, or TLS exceptions for this check. */
    private static String probe(String origin) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(origin + "v1/users/status").openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setConnectTimeout(3200);
            conn.setReadTimeout(4200);
            conn.setRequestProperty("Accept", "application/json");
            if (conn.getResponseCode() != 200) return "offline";
            try (InputStream input = conn.getInputStream()) {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] part = new byte[2048];
                for (int n; (n = input.read(part)) != -1;) {
                    if (buffer.size() + n > 131072) return "offline";
                    buffer.write(part, 0, n);
                }
                JSONObject result = new JSONObject(new String(buffer.toByteArray(), StandardCharsets.UTF_8));
                if (result.optInt("success") == 200 && result.optJSONObject("data") != null) return "online";
            }
        } catch (SSLException e) {
            return "certificate";
        } catch (IOException | JSONException | RuntimeException ignored) {
            // Offline and captive portals are presented as connection problems.
        } finally {
            if (conn != null) conn.disconnect();
        }
        return "offline";
    }

    void close() {
        disposed = true;
        ui.removeCallbacks(refresh);
        networks.unregisterNetworkCallback(primary);
        networks.unregisterNetworkCallback(physical);
        worker.shutdownNow();
    }
}
