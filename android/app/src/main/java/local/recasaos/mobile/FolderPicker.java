package local.recasaos.mobile;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.webkit.ValueCallback;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A tree is selected in Android, while the existing ReCasaOS uploader handles
 * actual transfers. It gets WebView files with their relative paths, never
 * access to arbitrary filesystem paths or a permanent directory permission. */
final class FolderPicker {
    static final String MIME = "application/x-recasa-folder";
    static final int REQUEST = 8033;
    private static final String[] INFO = {
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE
    };
    private final Activity host;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Selection active;
    private boolean foreground;

    FolderPicker(Activity host) { this.host = host; }

    private record Entry(Uri uri, String path) {}
    private record Directory(String id, String path) {}

    private static final class Selection {
        final WebView view;
        final WebMessagePort port;
        final ValueCallback<Uri[]> callback;
        final CancellationSignal cancel = new CancellationSignal();
        ArrayList<Entry> entries;
        boolean requested, sent;
        Selection(WebView view, WebMessagePort port, ValueCallback<Uri[]> callback) {
            this.view = view;
            this.port = port;
            this.callback = callback;
        }
    }

    boolean busy() { return active != null; }

    boolean pick(WebView view, WebMessagePort port, ValueCallback<Uri[]> callback) {
        if (port == null || !foreground) return false;
        if (active != null) finish(null, null);
        Selection sel = new Selection(view, port, callback);
        active = sel;
        // The dashboard must first confirm that the original upload control
        // was tapped. An accept type in an embedded app alone is insufficient.
        try {
            port.postMessage(new WebMessage("{\"type\":\"directory\",\"step\":\"ask\"}"));
            timeout(sel, false);
        } catch (IllegalStateException ex) { finish(null, null); }
        return true;
    }

    private void timeout(Selection sel, boolean sent) {
        ui.postDelayed(() -> {
            if (active == sel && (sent ? sel.sent : !sel.requested)) finish(null, "Ordnerauswahl abgebrochen.");
        }, 20000);
    }

    void reply(WebView view, WebMessagePort port, String step) {
        Selection sel = active;
        if (sel == null || sel.view != view || sel.port != port) return;
        if ("cancel".equals(step)) {
            finish(null, null);
        } else if ("pick".equals(step) && !sel.requested && foreground) {
            sel.requested = true;
            Intent open = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try { host.startActivityForResult(open, REQUEST); }
            catch (RuntimeException e) { finish(null, "Ordnerauswahl ist nicht verfügbar."); }
        } else if ("ready".equals(step) && sel.sent && foreground && sel.entries != null) {
            Uri[] files = new Uri[sel.entries.size()];
            for (int i = 0; i < files.length; i++) files[i] = sel.entries.get(i).uri();
            finish(files, null);
        }
    }

    void result(Uri tree) {
        Selection sel = active;
        if (sel == null || !sel.requested) return;
        if (tree == null || !DocumentsContract.isTreeUri(tree)) { finish(null, null); return; }
        worker.execute(() -> {
            try {
                ArrayList<Entry> files = walk(host.getContentResolver(), tree, sel.cancel);
                ui.post(() -> {
                    if (active != sel) return;
                    if (files.isEmpty()) { finish(null, "Der gewählte Ordner enthält keine Dateien."); return; }
                    sel.entries = files;
                    publish();
                });
            } catch (IOException | RuntimeException e) {
                ui.post(() -> {
                    if (active == sel) finish(null, "Der Ordner konnte nicht vollständig gelesen werden.");
                });
            }
        });
    }

    private static String name(Cursor row) throws IOException {
        String value = row.getString(1);
        if (value == null || !Endpoint.filePart(value)) throw new IOException();
        return value;
    }

    private static ArrayList<Entry> walk(ContentResolver resolver, Uri tree, CancellationSignal cancellation)
            throws IOException {
        ArrayList<Entry> files = new ArrayList<>();
        ArrayDeque<Directory> todo = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        String top = DocumentsContract.getTreeDocumentId(tree);
        Uri root = DocumentsContract.buildDocumentUriUsingTree(tree, top);
        try (Cursor row = resolver.query(root, INFO, null, null, null, cancellation)) {
            if (row == null || !row.moveToFirst() || !Document.MIME_TYPE_DIR.equals(row.getString(2)))
                throw new IOException();
            todo.add(new Directory(top, name(row)));
        }
        while (!todo.isEmpty()) {
            cancellation.throwIfCanceled();
            Directory folder = todo.removeFirst();
            if (!visited.add(folder.id())) throw new IOException();
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder.id());
            try (Cursor items = resolver.query(children, INFO, null, null, null, cancellation)) {
                if (items == null || items.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING, false))
                    throw new IOException();
                Set<String> names = new HashSet<>();
                while (items.moveToNext()) {
                    cancellation.throwIfCanceled();
                    String id = items.getString(0), part = name(items);
                    if (id == null || !names.add(part)) throw new IOException();
                    String path = folder.path() + "/" + part;
                    if (Document.MIME_TYPE_DIR.equals(items.getString(2)))
                        todo.add(new Directory(id, path));
                    else files.add(new Entry(DocumentsContract.buildDocumentUriUsingTree(tree, id), path));
                }
            }
        }
        return files;
    }

    void resume() { foreground = true; publish(); }
    void pause() { foreground = false; }

    private void publish() {
        Selection sel = active;
        if (!foreground || sel == null || sel.entries == null || sel.sent) return;
        sel.sent = true;
        try {
            // Batch the metadata. File contents stay with Android's provider.
            for (int i = 0; i < sel.entries.size();) {
                JSONArray names = new JSONArray();
                int start = i;
                while (i < sel.entries.size() && names.length() < 64)
                    names.put(sel.entries.get(i++).path());
                JSONObject data = new JSONObject().put("type","directory").put("step","paths")
                        .put("start",start).put("paths",names).put("last",i == sel.entries.size());
                sel.port.postMessage(new WebMessage(data.toString()));
            }
            timeout(sel, true);
        } catch (IllegalStateException | JSONException ex) { finish(null, "Ordner konnte nicht übergeben werden."); }
    }

    private void finish(Uri[] files, String message) {
        Selection sel = active;
        if (sel == null) return;
        active = null;
        ui.removeCallbacksAndMessages(null);
        sel.cancel.cancel();
        if (message != null) Toast.makeText(host, message, Toast.LENGTH_SHORT).show();
        sel.callback.onReceiveValue(files);
    }

    void leaving(WebView view) {
        if (active != null && active.view == view) finish(null, null);
    }

    void close() {
        finish(null, null);
        worker.shutdownNow();
    }
}
