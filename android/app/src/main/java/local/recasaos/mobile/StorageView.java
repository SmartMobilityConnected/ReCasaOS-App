package local.recasaos.mobile;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The original Vue FilePanel on a separate, offline origin. Only this panel
 * gets a device port. No directory entries are passed to the NAS page. */
@android.annotation.SuppressLint("ViewConstructor")
final class StorageView extends FrameLayout {
    private static final String ORIGIN = "https://android-files.invalid/";
    static boolean localPage(String url) {
        // Vue's hash history normalizes the packaged root to /#/ during startup.
        return ORIGIN.equals(url) || (ORIGIN + "#/").equals(url);
    }

    private final WebView view;
    private final StorageDesk desk;
    private WebMessagePort port;
    private JSONObject listing;
    private boolean ready, disposed;
    private volatile Thumbnails images;
    private record Thumbnails(int revision, Transfer.Volume volume, List<Transfer.Item> entries) {}

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    StorageView(Activity host, StorageDesk actions, boolean light, String lang) {
        super(host);
        desk = actions;
        setBackgroundColor(light ? 0xfffafafa : NativeUi.SURFACE);
        view = new WebView(host);
        view.setBackgroundColor(0);
        view.getSettings().setJavaScriptEnabled(true);
        view.getSettings().setDomStorageEnabled(true);
        view.getSettings().setAllowFileAccess(false);
        view.getSettings().setAllowContentAccess(false);
        view.getSettings().setCacheMode(android.webkit.WebSettings.LOAD_NO_CACHE);
        view.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView w, WebResourceRequest request) {
                return true;
            }
            @androidx.annotation.WorkerThread
            @Override public WebResourceResponse shouldInterceptRequest(WebView w, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (!url.startsWith(ORIGIN) || !"GET".equals(request.getMethod())) return missing();
                if (url.startsWith(ORIGIN + "thumb/")) return thumbnail(request.getUrl());
                WebResourceResponse result = Packaged.intercept(host.getAssets(), ORIGIN, request, true, false);
                if (result == null || result.getStatusCode() != 200) return missing();
                if (request.isForMainFrame()) {
                    if (!ORIGIN.equals(url)) return missing();
                    result.getResponseHeaders().put("Content-Security-Policy",
                        "default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; "
                        + "img-src 'self' data: blob:; font-src 'self' data:; connect-src 'none'; "
                        + "form-action 'none'; base-uri 'none'; frame-ancestors 'none'");
                }
                return result;
            }
            @Override public void onPageFinished(WebView w, String url) {
                if (disposed || !localPage(url) || !localPage(w.getUrl()) || port != null) return;
                WebMessagePort[] pair = w.createWebMessageChannel();
                port = pair[0];
                port.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
                    @Override public void onMessage(WebMessagePort sender, WebMessage message) {
                        if (disposed || sender != port || !localPage(w.getUrl())) return;
                        try {
                            JSONObject request = new JSONObject(message.getData());
                            switch (request.getString("action")) {
                                case "init": send(new JSONObject().put("type","init").put("light",light).put("lang",lang)); break;
                                case "ready": ready = true; send(listing); break;
                                default: if (ready) desk.local(StorageView.this, request);
                            }
                        } catch (JSONException | IOException | RuntimeException e) {
                            Toast.makeText(host,"Die Dateiauswahl ist nicht mehr verfügbar.",Toast.LENGTH_SHORT).show();
                        }
                    }
                });
                w.postWebMessage(new WebMessage("local-volumes", new WebMessagePort[]{pair[1]}),Uri.parse(ORIGIN));
            }
            @Override public boolean onRenderProcessGone(WebView w, RenderProcessGoneDetail detail) {
                if (!disposed) post(() -> { if (!disposed) desk.nas(); });
                return true;
            }
        });
        addView(view,new FrameLayout.LayoutParams(-1,-1));
        view.loadUrl(ORIGIN);
    }

    private static WebResourceResponse missing() {
        return new WebResourceResponse("text/plain","UTF-8",404,"Not Found",
                java.util.Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
    }

    // Image requests use transient indexes, never content URIs or filenames.
    @androidx.annotation.WorkerThread
    private WebResourceResponse thumbnail(Uri uri) {
        Thumbnails set = images;
        try {
            List<String> key = uri.getPathSegments();
            if (set == null || key.size()!=3 || Integer.parseInt(key.get(1))!=set.revision()) return missing();
            Transfer.Item item = set.entries().get(Integer.parseInt(key.get(2)));
            if (!preview(item)) return missing();
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            try (InputStream input = set.volume().read(item.path())) { BitmapFactory.decodeStream(input,null,options); }
            if (options.outWidth < 1 || options.outHeight < 1) return missing();
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 384) options.inSampleSize *= 2;
            options.inJustDecodeBounds = false;
            try (InputStream input = set.volume().read(item.path())) {
                Bitmap scaled = BitmapFactory.decodeStream(input,null,options);
                if (scaled == null) return missing();
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                try { scaled.compress(Bitmap.CompressFormat.JPEG,85,output); } finally { scaled.recycle(); }
                return new WebResourceResponse("image/jpeg",null,200,"OK",
                        java.util.Collections.singletonMap("Cache-Control","no-store"),new ByteArrayInputStream(output.toByteArray()));
            }
        } catch (IOException | RuntimeException bad) { return missing(); }
    }

    private static boolean preview(Transfer.Item item) {
        return !item.folder() && item.name().toLowerCase(Locale.ROOT).matches(".*\\.(jpe?g|png|webp|gif|bmp|heic)");
    }

    void location(Devices drives, Devices.Drive drive, String path, int revision) {
        images = null;
        try {
            listing = new JSONObject().put("type","listing").put("revision",revision).put("loading",true)
                    .put("drives",drives.message()).put("id",drive.id()).put("driveKey",Devices.key(drive))
                    .put("root",drives.rootLabel(drive)).put("path",path)
                    .put("readOnly",Environment.MEDIA_MOUNTED_READ_ONLY.equals(drive.volume().getState()))
                    .put("full", Build.VERSION.SDK_INT >= 30);
            if (ready) send(listing);
        } catch (JSONException impossible) { throw new AssertionError(impossible); }
    }

    void render(Transfer.Volume volume, List<Transfer.Item> files, int count, boolean moving, long[] space, String error) {
        try {
            JSONArray rows = new JSONArray();
            int revision = listing.getInt("revision");
            for (Transfer.Item file : files) {
                JSONObject row = new JSONObject().put("name",file.name()).put("path",file.path())
                        .put("is_dir",file.folder()).put("size",file.bytes() < 0 ? JSONObject.NULL : file.bytes());
                long time = 0;
                try { time = Long.parseLong(file.modified()); } catch (NumberFormatException ignored) { }
                row.put("modified",time > 0 && time <= 8640000000000000L ? time : 0);
                if (preview(file)) row.put("preview",ORIGIN+"thumb/"+revision+"/"+rows.length());
                rows.put(row);
            }
            if (volume != null) images = new Thumbnails(revision,volume,new ArrayList<>(files));
            listing.put("loading",false).put("access",volume == null && error == null)
                    .put("ready",volume != null).put("error",error).put("items",rows)
                    .put("free",space[0]).put("total",space[1]).put("count",count).put("moving",moving);
            if (ready) send(listing);
        } catch (JSONException impossible) { throw new AssertionError(impossible); }
    }

    void folderSize(int revision, int id, long bytes) {
        try {
            send(new JSONObject().put("type","folderSize").put("revision",revision)
                    .put("id",id).put("bytes",bytes < 0 ? JSONObject.NULL : bytes));
        } catch (JSONException impossible) { throw new AssertionError(impossible); }
    }

    private void send(JSONObject message) {
        if (message != null && !disposed && port != null) port.postMessage(new WebMessage(message.toString()));
    }

    void back() {
        if (!ready) { desk.nas(); return; }
        try { send(new JSONObject().put("type","back")); }
        catch (JSONException impossible) { throw new AssertionError(impossible); }
    }

    void dispose() {
        disposed = true;
        images = null;
        if (port != null) port.close();
        removeView(view);
        view.destroy();
    }
}
