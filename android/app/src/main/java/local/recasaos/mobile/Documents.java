package local.recasaos.mobile;

import static local.recasaos.mobile.NativeUi.*;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.MimeTypeMap;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Scoped storage transfers. Only the files explicitly chosen by the user
 * are accessible. Temporary signed download URLs stay in process memory. */
final class Documents {
    private static final int OPEN = 8031, CREATE = 8032;
    private final Activity host;
    final FolderPicker folders;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LinearLayout bar;
    private final TextView label;
    private ValueCallback<Uri[]> picker;
    private WebView uploadPage;
    private boolean multiple;
    private volatile Job job;
    private boolean closed;

    Documents(Activity host, FrameLayout root) {
        this.host = host;
        folders = new FolderPicker(host);
        bar = new LinearLayout(host);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        int p = dp(host, 10);
        bar.setPadding(p, p, p, p);
        bar.setBackground(background(host, CARD, 18));
        label = label(host, "", 14, TEXT, false);
        bar.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(button(host, "Abbrechen", SURFACE, () -> cancel(job)));
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        params.setMargins(p, p, p, p);
        root.addView(bar, params);
        bar.setVisibility(View.GONE);
    }

    private void toast(String text) {
        if (!closed) Toast.makeText(host, text, Toast.LENGTH_SHORT).show();
    }

    boolean busy() { return picker != null || job != null || folders.busy(); }

    private static String mime(String name) {
        String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String known = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (known != null) return known;
        return switch (ext) {
            case "yaml", "yml" -> "application/yaml";
            case "log", "txt" -> "text/plain";
            default -> "application/octet-stream";
        };
    }

    boolean pick(WebView page, WebMessagePort port, ValueCallback<Uri[]> result, WebChromeClient.FileChooserParams params) {
        for (String pattern : params.getAcceptTypes())
            if (FolderPicker.MIME.equals(pattern)) return folders.pick(page, port, result);
        if (picker != null) picker.onReceiveValue(null);
        picker = result;
        uploadPage = page;
        multiple = params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE;
        Set<String> types = new LinkedHashSet<>();
        for (String pattern : params.getAcceptTypes()) {
            if (pattern == null) continue;
            for (String raw : pattern.split(",")) {
                String type = raw.trim().toLowerCase(Locale.ROOT);
                if (type.startsWith(".")) type = mime(type);
                if (type.matches("[a-z*]+/[a-z0-9+._*-]+") && !type.equals("application/octet-stream")) types.add(type);
            }
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(types.size() == 1 ? types.iterator().next() : "*/*");
        if (types.size() > 1) intent.putExtra(Intent.EXTRA_MIME_TYPES, types.toArray(new String[0]));
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { host.startActivityForResult(intent, OPEN); }
        catch (RuntimeException e) {
            finishPick(null);
            toast("Dateiauswahl ist nicht verfügbar.");
        }
        return true;
    }

    private void finishPick(Uri[] files) {
        ValueCallback<Uri[]> target = picker;
        picker = null;
        uploadPage = null;
        if (target != null) target.onReceiveValue(files);
    }

    private static boolean content(Uri uri) {
        return uri != null && "content".equals(uri.getScheme()) && uri.getAuthority() != null;
    }

    boolean result(int request, int code, Intent data) {
        Uri chosen = data != null && code == Activity.RESULT_OK ? data.getData() : null;
        if (request == FolderPicker.REQUEST) {
            folders.result(content(chosen) ? chosen : null);
            return true;
        }
        if (request == OPEN) {
            ArrayList<Uri> files = new ArrayList<>();
            ClipData items = code == Activity.RESULT_OK && data != null ? data.getClipData() : null;
            if (items != null) {
                for (int i = 0; i < items.getItemCount(); i++) {
                    Uri uri = items.getItemAt(i).getUri();
                    if (content(uri) && (multiple || files.isEmpty())) files.add(uri);
                }
            } else if (content(chosen)) files.add(chosen);
            finishPick(files.isEmpty() ? null : files.toArray(new Uri[0]));
            return true;
        }
        if (request != CREATE) return false;
        Job pending = job;
        if (pending == null) return true;
        if (!content(chosen)) { cancel(pending); return true; }
        label.setText(R.string.download_saving);
        bar.bringToFront();
        bar.setVisibility(View.VISIBLE);
        worker.execute(() -> pending.start(chosen));
        return true;
    }

    void download(WebView page, String url, String agent, String disposition, String type) {
        if (!Endpoint.isHttp(url)) {
            toast("Diese Datei konnte nicht geöffnet werden.");
            return;
        }
        String name = URLUtil.guessFileName(url, disposition, type);
        begin(new Job(page, null, "", url, agent), name, type);
    }

    void receive(WebView view, WebMessagePort port, String origin, JSONObject data) throws JSONException {
        String type = data.getString("type"), id = data.getString("id");
        if (id.isEmpty() || id.length() > 30) return;
        if ("blob".equals(type) || "download".equals(type)) {
            String url = null;
            if ("download".equals(type)) {
                url = data.getString("url");
                if (!Endpoint.sameOrigin(origin, url) || !Endpoint.isHttp(url)) return;
            }
            begin(new Job(view, port, id, url, view.getSettings().getUserAgentString()),
                    data.optString("name", "Download"), null);
            return;
        }
        Job active = job;
        if (active == null || active.port != port || !active.id.equals(id) || active.url != null) return;
        if ("failed".equals(type)) { cancel(active); return; }
        if (!"block".equals(type) || !active.asked) return;
        active.asked = false;
        ui.removeCallbacks(active.timeout);
        String bytes = data.getString("bytes");
        boolean last = data.getBoolean("last");
        long total = data.getLong("total");
        worker.execute(() -> active.block(bytes, last, total));
    }

    private void begin(Job next, String name, String type) {
        if (job != null) {
            next.signal("stop");
            toast("Es wird bereits eine Datei gespeichert.");
            return;
        }
        job = next;
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) name = "Download";
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(type != null && type.contains("/") ? type.split(";")[0] : mime(name))
                .putExtra(Intent.EXTRA_TITLE, name);
        try { host.startActivityForResult(intent, CREATE); }
        catch (RuntimeException e) {
            cancel(next);
            toast("Speicherort konnte nicht geöffnet werden.");
        }
    }

    private void cancel(Job active) {
        if (active == null || job != active) return;
        active.cancelled = true;
        finish(active, null);
        HttpURLConnection conn = active.conn;
        if (conn != null) new Thread(conn::disconnect, "DownloadCancel").start();
        worker.execute(active::closeStream);
    }

    private void finish(Job active, String text) {
        if (active == null || active != job) return;
        ui.removeCallbacks(active.timeout);
        active.signal("stop");
        job = null;
        bar.setVisibility(View.GONE);
        if (text != null) toast(text);
    }

    void leaving(WebView page) {
        folders.leaving(page);
        if (uploadPage == page) finishPick(null);
        if (job != null && job.page == page && job.url == null) cancel(job);
    }

    void close() {
        closed = true;
        folders.close();
        finishPick(null);
        cancel(job);
        worker.shutdown();
    }

    private final class Job {
        final WebView page;
        final WebMessagePort port;
        final String id, url, agent;
        final Runnable timeout = () -> cancel(this);
        volatile boolean cancelled;
        volatile HttpURLConnection conn;
        OutputStream output;
        boolean asked;
        long count, lastUpdate;

        Job(WebView page, WebMessagePort port, String id, String url, String agent) {
            this.page = page;
            this.port = port;
            this.id = id;
            this.url = url;
            this.agent = agent;
        }

        void start(Uri uri) {
            if (cancelled) return;
            try {
                output = host.getContentResolver().openOutputStream(uri, "wt");
                if (output == null) throw new IOException();
                if (url == null) ui.post(this::request);
                else stream();
            } catch (IOException | RuntimeException e) { end(false); }
        }

        void stream() throws IOException {
            try {
                conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setUseCaches(false);
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(60000);
                conn.setRequestProperty("Accept-Encoding", "identity");
                if (agent != null) conn.setRequestProperty("User-Agent", agent);
                String cookies = CookieManager.getInstance().getCookie(url);
                if (cookies != null) conn.setRequestProperty("Cookie", cookies);
                if (cancelled || conn.getResponseCode() != 200) throw new IOException();
                long length = conn.getContentLengthLong();
                try (InputStream input = conn.getInputStream()) {
                    byte[] data = new byte[65536];
                    for (int n; !cancelled && (n = input.read(data)) != -1;) {
                        output.write(data, 0, n);
                        count += n;
                        progress(length);
                    }
                }
                end(!cancelled && (length < 0 || count == length));
            } finally {
                if (conn != null) conn.disconnect();
                conn = null;
            }
        }

        void progress(long total) {
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - lastUpdate < 400) return;
            lastUpdate = now;
            String value = total > 0 ? Math.min(100, (int) (count * 100.0 / total)) + " %"
                    : android.text.format.Formatter.formatShortFileSize(host, count);
            ui.post(() -> {
                if (job == this) label.setText(host.getString(R.string.download_progress, value));
            });
        }

        void request() {
            if (cancelled || this != job) return;
            asked = true;
            ui.postDelayed(timeout, 45000);
            signal("read");
        }

        void signal(String action) {
            if (port == null) return;
            try {
                port.postMessage(new WebMessage(new JSONObject().put("type", "transfer")
                        .put("id", id).put("action", action).toString()));
            } catch (IllegalStateException | JSONException ignored) { }
        }

        void block(String base64, boolean last, long total) {
            if (cancelled || output == null) return;
            try {
                byte[] part = Base64.decode(base64, Base64.NO_WRAP);
                if (part.length > 65536 || count + part.length > total || (!last && part.length == 0))
                    throw new IOException();
                output.write(part);
                count += part.length;
                progress(total);
                if (last) end(count == total);
                else ui.post(this::request);
            } catch (IOException | RuntimeException e) { end(false); }
        }

        boolean closeStream() {
            try {
                if (output != null) output.close();
                return true;
            } catch (IOException | RuntimeException e) { return false; }
            finally { output = null; }
        }

        void end(boolean complete) {
            boolean ok = closeStream() && complete;
            ui.post(() -> finish(this, ok ? "Datei gespeichert." : "Datei konnte nicht vollständig gespeichert werden."));
        }
    }
}
