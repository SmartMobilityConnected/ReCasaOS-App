package local.recasaos.mobile;

import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebView;

import java.util.function.Consumer;

/**
 * Move the session via two local, network-free pages in the SAME WebView.
 * This preserves the difference between sessionStorage and localStorage and
 * lets a user sign out on either route. Only the two packaged TLS aliases
 * with the same pinned certificate qualify. Never transfer to an edited host.
 */
final class SessionMove {
    private final String from, to;
    private final WebView view;
    private final Consumer<String> open;
    private final Runnable finished;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable deadline = this::finish;
    private WebMessagePort port;
    private String payload;
    private boolean ended;

    SessionMove(WebView view, String from, String to, Consumer<String> open, Runnable finished) {
        if (!Endpoint.pair(from, to, BuildConfig.WIFI, BuildConfig.MOBILE)) throw new IllegalArgumentException();
        this.view = view;
        this.from = from;
        this.to = to;
        this.open = open;
        this.finished = finished;
    }

    void start() {
        ui.postDelayed(deadline, 20000);
        open.accept(from);
    }

    void ready(String url) {
        String origin = payload == null ? from : to;
        if (ended || port != null || !(origin + Packaged.HANDOFF).equals(url) || !url.equals(view.getUrl())) return;
        WebMessagePort[] pair = view.createWebMessageChannel();
        port = pair[0];
        port.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
            @Override public void onMessage(WebMessagePort sender, WebMessage message) {
                if (ended || sender != port || !url.equals(view.getUrl())) return;
                String data = message.getData();
                sender.close();
                port = null;
                if (payload != null || data == null || !data.startsWith("{") || data.length() > 2_000_000) {
                    finish();
                    return;
                }
                payload = data;
                open.accept(to);
            }
        });
        view.postWebMessage(new WebMessage("recasa-handoff", new WebMessagePort[]{pair[1]}), Uri.parse(origin));
        port.postMessage(new WebMessage(payload == null ? "take" : payload));
    }

    private void finish() {
        if (ended) return;
        close();
        finished.run();
    }

    void close() {
        ended = true;
        payload = null;
        ui.removeCallbacks(deadline);
        if (port != null) { port.close(); port = null; }
    }
}
