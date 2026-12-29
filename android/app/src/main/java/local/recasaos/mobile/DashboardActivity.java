package local.recasaos.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.window.OnBackInvokedDispatcher;

import org.json.JSONException;
import org.json.JSONObject;

/** Android lifecycle, app lock and navigation policy. Server operations stay
 * in the shipped upstream UI, under the rights of the signed-in NAS account. */
public final class DashboardActivity extends Activity implements Pages.Events, Connections.Listener {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout content;
    private AppLock lock;
    private Profile profile;
    private ServerSetup setup;
    private Connections connections;
    private AppUpdates updates;
    private CertificateReview certificates;
    private PhoneActions actions;
    private Pages pages;

    AlertDialog dialog(AlertDialog.Builder builder) { return actions.dialog(builder); }
    String origin(){return current;}
    boolean sharing(String token){return actions.sameSession(token);}
    boolean active(WebView view){return pages.active(view);}
    void authorize(String action,java.util.function.Consumer<Boolean> result){actions.authorize(action,result);}
    void selectServer(){connections.saved();publish(false);}
    void receiveShare(Intent share,String token,boolean owner){ storage.share(share,current,token,owner); }

    @Override protected void onNewIntent(Intent incoming) {
        super.onNewIntent(incoming);
        actions.intent(incoming);
        if(!blocked())actions.resume();
    }
    private Documents documents;
    private StorageDesk storage;
    private MediaPermissions media;
    private AlertDialog confirmation;
    private String current, status = "checking";
    private boolean mobile, running, closed, checking, deferred;
    private Route pending;
    private record Route(String origin, boolean mobile, boolean reload, boolean explicit) {}

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(NativeUi.BACK);
        NativeUi.systemInsets(getWindow(), root);
        content = new FrameLayout(this);
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        profile = new Profile(getSharedPreferences("phone", MODE_PRIVATE));
        ServerTrust.load(this);
        actions=new PhoneActions(this,()->publish(false));
        if(state==null)actions.intent(getIntent());
        lock = new AppLock(this, content, this::ready, this::onLockChanged);
        documents = new Documents(this, content);
        media = new MediaPermissions(this);
        storage = new StorageDesk(this, content, this::onLockChanged);
        pages = new Pages(this, content, documents, media, storage, this);
        connections = new Connections(this, profile, this);
        certificates = new CertificateReview(this, profile, () -> current, () -> {
            pages.clearCertificateDecisions();
            connections.retry();
        });
        updates = new AppUpdates(this, () -> publish(false));
        if (Build.VERSION.SDK_INT >= 33)
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, pages::back);
    }

    private void ready() {
        if (profile.address(false).isEmpty()) {
            if (setup == null) {
                setup = new ServerSetup(this, (wifi, mobile) -> {
                    if (blocked() || setup == null) return;
                    profile.connect(wifi, mobile);
                    content.removeView(setup);
                    setup = null;
                    ready();
                });
                content.addView(setup, new FrameLayout.LayoutParams(-1, -1));
            }
            return;
        }
        pages.resume();
        documents.folders.resume();
        storage.resume();
        actions.resume();
        if (!running) {
            running = true;
            connections.start();
        } else {
            connections.resumed();
            handlePending();
        }
    }

    private void onLockChanged() {
        publish(false);
        handlePending();
    }

    @Override public boolean blocked() { return closed || lock.blocked(); }

    @Override public void route(String origin, boolean mobile, boolean reload, boolean explicit) {
        if (closed) return;
        deferred = false;
        if (confirmation != null) {
            confirmation.dismiss();
            confirmation = null;
        }
        pending = new Route(origin, mobile, reload, explicit);
        handlePending();
    }

    private void handlePending() {
        if (pending == null || blocked() || pages.changing() || checking || confirmation != null
                || storage.visible()) return;
        Route route = pending;
        if (!route.reload() && route.origin().equals(current)) {
            pending = null;
            mobile = route.mobile();
            publish(false);
            return;
        }
        if (current == null) { switchTo(route); return; }
        checking = true;
        pages.needsConfirmation(route.explicit(), busy -> {
            checking = false;
            if (pending != route) { handlePending(); return; }
            if (blocked() || storage.visible()) return;
            if (!busy) { switchTo(route); return; }
            confirmation = new AlertDialog.Builder(this)
                    .setTitle(route.reload() ? "Ansicht neu laden?" : "Verbindung wechseln?")
                    .setMessage("Offene Fenster werden geschlossen. Nicht gespeicherte Eingaben oder laufende Übertragungen können verloren gehen.")
                    .setPositiveButton(route.reload() ? "Neu laden" : "Wechseln", (d,w) -> {
                        confirmation = null;
                        if (pending == route && !blocked()) switchTo(route);
                    })
                    .setNegativeButton("Später", (d,w) -> postpone())
                    .setOnCancelListener(d -> postpone()).show();
        });
    }

    private void postpone() {
        pending = null;
        confirmation = null;
        deferred = true;
        publish(false);
    }

    private void switchTo(Route route) {
        certificates.dismiss();
        pending = null;
        String old = current == null ? profile.lastServer() : current;
        actions.reset();
        current = route.origin();
        mobile = route.mobile();
        pages.open(old, current, profile.paired());
    }

    @Override public void status(String state) {
        status = state;
        publish(false);
    }

    @Override public void connected() {
        if (!pages.changing() && current != null) profile.remember(current);
        publish(false);
        handlePending();
    }

    @Override public void renderFailed() {
        if (closed) return;
        closed = true;
        ui.post(() -> { if (!isFinishing() && !isDestroyed()) recreate(); });
    }

    private void publish(boolean saved) {
        if (closed) return;
        JSONObject data = profile.message(mobile, deferred ? "deferred" : status, lock.enabled(), lock.biometric(), lock.minutes());
        try {
            data.put("saved", saved);
            data.put("certificateSaved", ServerTrust.stored(current) != null);
            data.put("reviewCertificate", status.equals("certificate") && ServerTrust.configurable(current));
            data.put("update", updates.state());
            actions.publish(data);
            storage.publish(data);
        } catch (JSONException impossible) { throw new AssertionError(impossible); }
        pages.publish(data);
    }

    @Override public void receive(WebView view, WebMessagePort port, String data) {
        if (closed || data == null || data.length() > 100000) return;
        try {
            JSONObject request = new JSONObject(data);
            String type = request.getString("type");
            if (type.equals("block") || type.equals("failed")) {
                documents.receive(view, port, current, request);
                return;
            }
            if (!pages.active(view) || storage.visible()) return;
            switch (type) {
                case "settings":
                    if (data.length() > 8192) throw new IllegalArgumentException();
                    boolean changed = profile.save(request);
                    publish(true);
                    if (changed) connections.saved();
                    break;
                case "retry": connections.retry(); break;
                case "reviewCertificate":
                    if ("certificate".equals(status) || ServerTrust.stored(current) != null)
                        certificates.show();
                    break;
                case "checkUpdate": updates.check(); break;
                case "downloadUpdate": updates.download(current, request.optString("token")); break;
                case "cancelUpdate": updates.cancel(); break;
                case "installUpdate": updates.install(); break;
                case "lockSettings": lock.settings(); break;
                case "lockNow": actions.pause(); lock.lock(); break;
                case "session": case "sample": case "approve": case "preview": case "documents":
                case "servers": case "widgets": case "manager": case "guard":
                    actions.handle(type,request,port,view); break;
                case "directory": documents.folders.reply(view, port, request.getString("step")); break;
                case "storage": storage.receive(view, port, current, request); break;
                case "download": case "blob": documents.receive(view, port, current, request); break;
            }
        } catch (JSONException | IllegalArgumentException e) {
            port.postMessage(new WebMessage("{\"error\":true}"));
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (!updates.result(requestCode, blocked()) && !storage.result(requestCode, resultCode, data)
                && !documents.result(requestCode, resultCode, data))
            super.onActivityResult(requestCode, resultCode, data);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (!media.result(code, results)) super.onRequestPermissionsResult(code, permissions, results);
    }

    // API 26–32 still call this legacy hook. Android 13+ uses the
    // OnBackInvokedDispatcher registered in onCreate, including Android 16.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() { pages.back(); }

    @Override protected void onStart() {
        super.onStart();
        lock.start();
    }

    @Override protected void onStop() {
        certificates.dismiss();
        actions.pause();
        storage.pause();
        documents.folders.pause();
        if (confirmation != null) { confirmation.dismiss(); confirmation = null; }
        lock.stop();
        pages.pause();
        CookieManager.getInstance().flush();
        super.onStop();
    }

    @Override public void onDestroy() {
        closed = true;
        ui.removeCallbacksAndMessages(null);
        NasDocuments.bind(this,null,null,false,null);
        if (running) connections.close();
        updates.close();
        certificates.close();
        pages.close();
        documents.close();
        storage.close();
        lock.close();
        super.onDestroy();
    }
}
