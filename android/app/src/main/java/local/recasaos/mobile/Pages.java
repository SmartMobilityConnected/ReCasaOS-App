package local.recasaos.mobile;

import static local.recasaos.mobile.NativeUi.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Message;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.function.Consumer;

/** In-app windows for the bundled dashboard, its individual tools and NAS apps. */
final class Pages {
    interface Events {
        void receive(WebView view, WebMessagePort port, String data);
        void connected();
        void renderFailed();
        void status(String state);
        boolean blocked();
    }

    private final Activity host;
    private final FrameLayout root;
    private final Documents documents;
    private final MediaPermissions media;
    private final StorageDesk storage;
    private final Events events;
    private final ArrayList<Page> stack = new ArrayList<>();
    private volatile String origin;
    private volatile SessionMove move;
    private View video;
    private WebChromeClient.CustomViewCallback hideVideo;
    private boolean closing, navigating, stopped;

    Pages(Activity host, FrameLayout root, Documents documents, MediaPermissions media, StorageDesk storage, Events events) {
        this.host = host;
        this.root = root;
        this.documents = documents;
        this.media = media;
        this.storage = storage;
        this.events = events;
        WebView.setWebContentsDebuggingEnabled(BuildConfig.PREVIEW);
    }

    private Page top() { return stack.isEmpty() ? null : stack.get(stack.size() - 1); }
    boolean changing() { return navigating || move != null; }

    void open(String previous, String target, boolean paired) {
        stopFullscreen();
        while (stack.size() > 1) close(top());
        Page page = top() == null ? new Page(true) : top();
        navigating = true;
        page.detach();
        page.showOpening();
        Runnable load = () -> {
            move = null;
            origin = target;
            page.view.loadUrl(target);
        };
        if (paired && Endpoint.pair(previous, target, BuildConfig.WIFI, BuildConfig.MOBILE)) {
            move = new SessionMove(page.view, previous, target, source -> {
                origin = source;
                page.view.loadUrl(source + Packaged.HANDOFF);
            }, load);
            move.start();
        } else load.run();
    }

    void publish(JSONObject state) {
        for (Page page : stack) page.send(state);
    }

    void needsConfirmation(boolean explicit, Consumer<Boolean> result) {
        Page page = top();
        if (page == null) { result.accept(false); return; }
        if (stack.size() > 1 || documents.busy() || video != null) { result.accept(true); return; }
        page.view.evaluateJavascript("window.phoneSettings?.busy(" + explicit + ") === true", value -> {
            if (!closing) result.accept("true".equals(value));
        });
    }

    private ImageButton action(int image, String description, Runnable click) {
        ImageButton button = new ImageButton(host);
        button.setImageResource(image);
        button.setContentDescription(description);
        button.setBackground(background(host, CARD, 26));
        button.setOnClickListener(v -> click.run());
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(host, 48), dp(host, 48)));
        return button;
    }

    private final class Page {
        final boolean primary;
        final WebView view;
        final LinearLayout pane;
        final FrameLayout content;
        final TextView label;
        WebMessagePort port;
        View failed, opening;
        boolean dead;

        @SuppressWarnings("SetJavaScriptEnabled")
        Page(boolean primary) {
            this.primary = primary;
            Page old = top();
            if (old != null) old.pane.setVisibility(View.INVISIBLE);
            pane = new LinearLayout(host);
            pane.setOrientation(LinearLayout.VERTICAL);
            pane.setBackgroundColor(BACK);
            view = new WebView(host);
            label = label(host, "ReCasaOS", 15, TEXT, true);
            if (!primary) {
                LinearLayout header = new LinearLayout(host);
                header.setBackgroundColor(CARD);
                header.setGravity(Gravity.CENTER_VERTICAL);
                header.addView(action(R.drawable.nav_back, "Zurück", Pages.this::back));
                label.setSingleLine(true);
                label.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                header.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
                header.addView(action(R.drawable.nav_reload, "Neu laden", () -> view.reload()));
                header.addView(action(R.drawable.nav_close, "Fenster schließen", () -> requestClose(this)));
                pane.addView(header, new LinearLayout.LayoutParams(-1, dp(host, 50)));
            }
            content = new FrameLayout(host);
            pane.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
            content.addView(view, new FrameLayout.LayoutParams(-1, -1));
            view.setBackgroundColor(BACK);
            view.setOverScrollMode(View.OVER_SCROLL_NEVER);
            WebSettings settings = view.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setTextZoom(100);
            settings.setUseWideViewPort(true);
            settings.setSupportZoom(true);
            settings.setBuiltInZoomControls(true);
            settings.setDisplayZoomControls(false);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            settings.setSupportMultipleWindows(true);
            settings.setJavaScriptCanOpenWindowsAutomatically(primary);
            view.setWebViewClient(new Client(this));
            view.setWebChromeClient(new Chrome(this));
            view.setDownloadListener((url, agent, disposition, mime, bytes) -> {
                if (this == top() && !events.blocked() && !storage.visible() && !storage.transferring())
                    documents.download(view, url, agent, disposition, mime);
            });
            stack.add(this);
            root.addView(pane, new FrameLayout.LayoutParams(-1, -1));
        }

        void showOpening() {
            if (opening != null) return;
            LinearLayout panel = new LinearLayout(host);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setBackgroundColor(BACK);
            panel.setGravity(Gravity.CENTER);
            panel.setClickable(true);
            ImageView logo = new ImageView(host);
            logo.setImageResource(R.mipmap.ic_launcher);
            panel.addView(logo, new LinearLayout.LayoutParams(dp(host, 72), dp(host, 72)));
            TextView title = label(host, host.getString(R.string.connecting), 16, TEXT, false);
            title.setGravity(Gravity.CENTER);
            stack(panel, title, 18);
            ProgressBar progress = new ProgressBar(host);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(host, 26), dp(host, 26));
            size.topMargin = dp(host, 18);
            panel.addView(progress, size);
            opening = panel;
            content.addView(panel, new FrameLayout.LayoutParams(-1, -1));
            // A delayed third-party asset must not block the packaged interface.
            content.postDelayed(() -> hideOpening(panel), 12000);
        }

        void hideOpening(View panel) {
            if (dead || opening == null || panel != opening) return;
            content.removeView(opening);
            opening = null;
        }

        void detach() {
            storage.leaving(view);
            documents.leaving(view);
            media.leaving(view);
            if (port != null) { port.close(); port = null; }
        }

        void send(JSONObject state) {
            if (port != null) {
                try { port.postMessage(new WebMessage(state.toString())); }
                catch (IllegalStateException e) { detach(); }
            }
        }

        void connected(String url) {
            if (dead || port != null || !Endpoint.isPage(origin, url) || !Endpoint.isPage(origin, view.getUrl())) return;
            if (primary) {
                navigating = false;
                view.clearHistory();
                View panel = opening;
                if (panel != null) view.postVisualStateCallback(0, new WebView.VisualStateCallback() {
                    @Override public void onComplete(long id) { hideOpening(panel); }
                });
            }
            WebMessagePort[] pair = view.createWebMessageChannel();
            port = pair[0];
            port.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
                @Override public void onMessage(WebMessagePort sender, WebMessage message) {
                    if (dead || sender != port || !Endpoint.isPage(origin, view.getUrl())) return;
                    events.receive(view, sender, message.getData());
                }
            });
            view.postWebMessage(new WebMessage("recasa-android", new WebMessagePort[] { pair[1] }), Uri.parse(origin));
            events.connected();
        }

        void error(boolean certificate) {
            if (dead || failed != null) return;
            hideOpening(opening);
            LinearLayout panel = new LinearLayout(host);
            panel.setBackgroundColor(SURFACE);
            panel.setGravity(Gravity.CENTER);
            panel.setOrientation(LinearLayout.VERTICAL);
            int pad = dp(host, 22);
            panel.setPadding(pad, pad, pad, pad);
            stack(panel, label(host, certificate ? "Zertifikat nicht bestätigt" : "Verbindung fehlgeschlagen", 19, TEXT, true), 0);
            stack(panel, label(host, certificate ? "Prüfe die Adresse und das HTTPS-Zertifikat der Anwendung."
                    : "Prüfe, ob die Anwendung läuft und in diesem Netz erreichbar ist.", 15, MUTED, false), 12);
            stack(panel, button(host, "Erneut versuchen", BLUE, view::reload), 18);
            if (!primary) stack(panel, button(host, "Schließen", CARD, () -> close(this)), 10);
            content.addView(panel, new FrameLayout.LayoutParams(-1, -1));
            failed = panel;
        }
    }

    private final class Client extends WebViewClient {
        private final Page page;
        Client(Page page) { this.page = page; }

        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (!request.isForMainFrame()) return false;
            Uri uri = request.getUrl();
            String url = uri.toString();
            if (page.dead || closing) return true;
            if (Endpoint.isPage(origin, url)) return false;
            if (!page.primary && "about:blank".equals(url)) return false;
            if (!Endpoint.isHttp(url)) {
                if (request.hasGesture() && ("mailto".equals(uri.getScheme()) || "tel".equals(uri.getScheme()))) {
                    try {
                        host.startActivity(new Intent("tel".equals(uri.getScheme()) ? Intent.ACTION_DIAL : Intent.ACTION_SENDTO, uri));
                    } catch (RuntimeException ignored) { }
                }
                return true;
            }
            if (Endpoint.sameOrigin(origin, url) && ("/v3/file".equals(uri.getPath())
                    || "/v1/batch".equals(uri.getPath()) || "/v2/casaos/health/logs".equals(uri.getPath()))) {
                documents.download(view, url, view.getSettings().getUserAgentString(), null, null);
                return true;
            }
            if (!page.primary) return false;
            if (!events.blocked() && page == top()) new Page(false).view.loadUrl(url);
            return true;
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            return Packaged.intercept(host.getAssets(), origin, request, page.primary, move != null && page.primary);
        }

        @Override public void onPageStarted(WebView view, String url, Bitmap icon) {
            if (page.dead) return;
            page.detach();
            if (page.failed != null) {
                page.content.removeView(page.failed);
                page.failed = null;
            }
            if (!page.primary) {
                Uri uri = Uri.parse(url);
                page.label.setText(Endpoint.isPage(origin, url) || uri.getAuthority() == null
                        ? "ReCasaOS" : uri.getAuthority());
            }
        }

        @Override public void onPageFinished(WebView view, String url) {
            if (page.dead || page.failed != null) return;
            if (page.primary && move != null) { move.ready(url); return; }
            page.connected(url);
        }

        @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame()) page.error(error.getErrorCode() == ERROR_FAILED_SSL_HANDSHAKE);
        }

        @Override public void onReceivedSslError(WebView view, android.webkit.SslErrorHandler handler,
                                                android.net.http.SslError error) {
            // WebView checks Android roots first. Our independent trust store can
            // authenticate only a pre-enrolled, exact self-signed NAS leaf.
            if (!closing && !page.dead && page.view == view && ServerTrust.authenticates(origin, error)) {
                handler.proceed();
                return;
            }
            handler.cancel();
            if (page.primary && Endpoint.sameOrigin(origin, error.getUrl())) events.status("certificate");
            if (error.getUrl() != null && error.getUrl().equals(view.getUrl())) page.error(true);
        }

        @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (!page.dead) {
                if (page.primary) events.renderFailed();
                else close(page);
            }
            return true;
        }
    }

    private final class Chrome extends WebChromeClient {
        private final Page page;
        Chrome(Page page) { this.page = page; }

        @Override public boolean onConsoleMessage(ConsoleMessage message) {
            // Console, API and terminal content are never copied to Android logs.
            return true;
        }

        @Override public boolean onCreateWindow(WebView view, boolean dialog, boolean userGesture, Message message) {
            if (page != top() || events.blocked() || closing || move != null || message == null
                    || storage.visible() || storage.transferring()) return false;
            if (!userGesture && (!page.primary || !Endpoint.isPage(origin, view.getUrl()))) return false;
            WebView.WebViewTransport transport = (WebView.WebViewTransport) message.obj;
            Page next = new Page(false);
            transport.setWebView(next.view);
            message.sendToTarget();
            return true;
        }

        @Override public void onCloseWindow(WebView window) {
            if (!page.primary && !storage.visible() && !storage.transferring()) close(page);
        }

        @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                                    FileChooserParams params) {
            if (page != top() || events.blocked() || storage.visible() || storage.transferring()) return false;
            return documents.pick(view, page.port, callback, params);
        }

        @Override public void onPermissionRequest(PermissionRequest request) {
            if (page != top() || events.blocked()) { request.deny(); return; }
            media.request(page.view, request);
        }

        @Override public void onPermissionRequestCanceled(PermissionRequest request) { media.cancelled(request); }

        @Override public void onShowCustomView(View view, CustomViewCallback callback) {
            if (video != null || page != top() || events.blocked()) { callback.onCustomViewHidden(); return; }
            video = view;
            hideVideo = callback;
            root.addView(video, new FrameLayout.LayoutParams(-1, -1));
            host.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }

        @Override public void onHideCustomView() { stopFullscreen(); }
    }

    private void stopFullscreen() {
        if (video == null) return;
        root.removeView(video);
        video = null;
        host.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WebChromeClient.CustomViewCallback callback = hideVideo;
        hideVideo = null;
        callback.onCustomViewHidden();
    }

    void clearCertificateDecisions() {
        for (Page page : stack) page.view.clearSslPreferences();
    }

    boolean active(WebView page) {
        return top() != null && top().view == page && !events.blocked() && !closing;
    }

    void back() {
        if (events.blocked()) return;
        if (storage.transferring()) return;
        if (storage.visible()) { storage.back(); return; }
        if (video != null) { stopFullscreen(); return; }
        Page page = top();
        if (page == null || move != null) { host.moveTaskToBack(true); return; }
        if (!page.primary && page.port == null) {
            if (page.view.canGoBack()) page.view.goBack();
            else close(page);
            return;
        }
        page.view.evaluateJavascript("window.phoneSettings && window.phoneSettings.back(" + !page.primary + ")", value -> {
            if (page != top() || closing || "true".equals(value)) return;
            if (!page.primary) requestClose(page);
            else host.moveTaskToBack(true);
        });
    }

    private void requestClose(Page page) {
        if (page.dead || page.primary || events.blocked()) return;
        if (page.port == null) { close(page); return; }
        page.view.evaluateJavascript("window.phoneSettings?.closeWindow()", result -> {
            if (page.dead || closing || page != top() || events.blocked() || "\"handled\"".equals(result)) return;
            if ("\"upload\"".equals(result)) {
                new AlertDialog.Builder(host).setTitle("Upload abbrechen?")
                        .setMessage("Beim Schließen dieses Fensters wird der laufende Upload gestoppt.")
                        .setPositiveButton("Fenster schließen", (d, w) -> close(page))
                        .setNegativeButton("Weiter hochladen", null).show();
            } else close(page);
        });
    }

    private void close(Page page) {
        if (page.dead) return;
        if (top() == page) stopFullscreen();
        stack.remove(page);
        page.dead = true;
        page.detach();
        root.removeView(page.pane);
        page.content.removeView(page.view);
        page.view.stopLoading();
        page.view.destroy();
        if (top() != null) {
            top().pane.setVisibility(View.VISIBLE);
            top().view.requestFocus();
        }
    }

    void pause() {
        stopped = true;
        for (Page page : stack) page.view.onPause();
    }

    void resume() {
        if (!stopped) return;
        stopped = false;
        for (Page page : stack) page.view.onResume();
    }

    void close() {
        closing = true;
        if (move != null) { move.close(); move = null; }
        while (!stack.isEmpty()) close(top());
    }
}
