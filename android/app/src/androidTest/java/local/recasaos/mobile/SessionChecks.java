package local.recasaos.mobile;

import android.app.Activity;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** In the preview application only, serve exclusively the two local handoff
 * resources. Even the test's synthetic user markers must never reach the network. */
final class SessionChecks {
    private final CountDownLatch finished = new CountDownLatch(1);
    private final AtomicBoolean success = new AtomicBoolean(false);
    private WebView test;
    private SessionMove transfer;
    private volatile String origin;
    private boolean returning;

    boolean await() throws InterruptedException {
        return finished.await(65, TimeUnit.SECONDS) && success.get();
    }

    void open(Activity activity) {
        if (!BuildConfig.PREVIEW) throw new IllegalStateException();
        test = new WebView(activity);
        test.getSettings().setJavaScriptEnabled(true);
        test.getSettings().setDomStorageEnabled(true);
        test.getSettings().setAllowFileAccess(false);
        test.getSettings().setAllowContentAccess(false);
        test.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.equals(origin + Packaged.HANDOFF) || url.equals(origin + "phone/handoff.js"))
                    return Packaged.intercept(activity.getAssets(), origin, request, true, true);
                return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
            }
            @Override public void onPageFinished(WebView view, String url) {
                if (transfer != null) { transfer.ready(url); return; }
                if (!url.equals(origin + Packaged.HANDOFF)) return;
                test.evaluateJavascript("localStorage.setItem('lang','de_de');" +
                        "localStorage.setItem('recasa.order.1','sample');" +
                        "localStorage.setItem('foreignKey','local only');" +
                        "sessionStorage.setItem('user','test');" +
                        "sessionStorage.setItem('session_gen','preview');true",
                        v -> move(BuildConfig.WIFI, BuildConfig.MOBILE));
            }
        });
        load(BuildConfig.WIFI);
    }

    private void load(String server) {
        origin = server;
        test.loadUrl(origin + Packaged.HANDOFF);
    }

    private void move(String from, String to) {
        transfer = new SessionMove(test, from, to, this::load, () -> {
            String condition = returning
                    ? "sessionStorage.getItem('user')===null && localStorage.getItem('user')===null && localStorage.getItem('lang')==='en_us'"
                    : "sessionStorage.getItem('user')==='test' && !localStorage.getItem('user') && " +
                      "localStorage.getItem('lang')==='de_de' && localStorage.getItem('recasa.order.1')==='sample' && " +
                      "!localStorage.getItem('foreignKey')";
            test.evaluateJavascript("location.origin + '/'==='" + to + "' && " + condition, verified -> {
                if (!"true".equals(verified)) { finished.countDown(); return; }
                if (returning) { success.set(true); finished.countDown(); return; }
                returning = true;
                test.evaluateJavascript("sessionStorage.clear();localStorage.setItem('lang','en_us');true",
                        v -> move(to, from));
            });
        });
        transfer.start();
    }

    void close() {
        if (transfer != null) transfer.close();
        if (test != null) test.destroy();
    }
}
