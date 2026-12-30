package local.recasaos.mobile;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A user-chosen directory, including on devices without full volume access.
 * Paths and provider URIs stay inside Android. The selected tree is the root. */
final class TreeDisk implements Transfer.Volume {
    private static final String[] INFO = {
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED
    };
    private final ContentResolver resolver;
    private final String key;
    private final Uri tree;
    private final Map<String,Uri> paths = new ConcurrentHashMap<>();

    TreeDisk(String key, ContentResolver resolver, Uri tree) {
        this.key = key;
        this.resolver = resolver;
        this.tree = tree;
        paths.put("/", DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)));
    }

    @Override public String id() { return key; }

    Uri locate(String path) throws IOException {
        Transfer.path(path);
        if (!paths.containsKey(path)) children(Transfer.parent(path));
        Uri found = paths.get(path);
        if (found == null) throw new Transfer.Failure("Die Datei ist nicht mehr verfügbar.");
        return found;
    }

    @Override public List<Transfer.Item> children(String path) throws IOException {
        return children(path, locate(path), paths, null);
    }

    @Override public long folderSize(String path, AtomicBoolean stop) throws IOException {
        // Keep only pending subfolders. A scan must not fill the browser's
        // URI cache with every file on the selected volume.
        Map<String,Uri> pending = new HashMap<>();
        pending.put(path, locate(path));
        return Transfer.folderSize(path,stop,folder -> children(folder,pending.remove(folder),pending,stop));
    }

    private List<Transfer.Item> children(String path, Uri parent, Map<String,Uri> cache, AtomicBoolean stop) throws IOException {
        Uri listing = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent));
        List<Transfer.Item> items = new ArrayList<>();
        try (Cursor rows = resolver.query(listing, INFO, null,null,null)) {
            if (rows == null || rows.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING, false))
                throw new Transfer.Failure("Ordner nicht verfügbar.");
            if (stop != null && rows.getExtras().getString(DocumentsContract.EXTRA_ERROR) != null)
                throw new IOException();
            while (rows.moveToNext()) {
                if (stop != null) Transfer.check(stop);
                String part = rows.getString(1);
                String file = Transfer.child(path, part);
                boolean dir = Document.MIME_TYPE_DIR.equals(rows.getString(2));
                if (stop == null || dir)
                    cache.put(file, DocumentsContract.buildDocumentUriUsingTree(tree, rows.getString(0)));
                long length = dir ? 0 : rows.isNull(3) ? -1 : rows.getLong(3);
                items.add(new Transfer.Item(file, dir, length, rows.getString(4)));
            }
        }
        Transfer.index(items);
        return items;
    }

    @Override public InputStream read(String path) throws IOException {
        InputStream input = resolver.openInputStream(locate(path));
        if (input == null) throw new Transfer.Failure("Die Datei lässt sich nicht öffnen.");
        return input;
    }

    private void free(String path) throws IOException {
        String parent = Transfer.parent(Transfer.path(path));
        if (Transfer.index(children(parent)).containsKey(path)) throw new Transfer.Failure("Der Zielname ist bereits belegt.");
    }

    private void remember(Uri uri, String path) throws IOException {
        if (uri != null) {
            try (Cursor row = resolver.query(uri, INFO, null,null,null)) {
                if (row != null && row.moveToFirst() && Transfer.base(path).equals(row.getString(1))) {
                    paths.put(path, uri);
                    return;
                }
            }
        }
        throw new Transfer.Failure("Android konnte den gewählten Namen nicht verwenden.");
    }

    @Override public void folder(String path) throws IOException {
        free(path);
        Uri uri = DocumentsContract.createDocument(resolver, locate(Transfer.parent(path)),
                Document.MIME_TYPE_DIR, Transfer.base(path));
        remember(uri,path);
    }

    @Override public void put(String path, InputStream from, long length) throws IOException {
        String parent = Transfer.parent(path);
        Uri tmp = DocumentsContract.createDocument(resolver,locate(parent),"application/octet-stream",
                "recasa-" + UUID.randomUUID() + ".part");
        if (tmp == null) throw new Transfer.Failure("Zielordner ist nicht beschreibbar.");
        boolean renamed = false;
        try {
            try (OutputStream out = resolver.openOutputStream(tmp,"wt")) {
                if (out == null) throw new Transfer.Failure("Zielordner ist nicht beschreibbar.");
                Transfer.stream(from,out);
            }
            free(path);
            Uri result = DocumentsContract.renameDocument(resolver,tmp,Transfer.base(path));
            renamed = result != null;
            remember(result,path);
        } finally {
            if (!renamed) DocumentsContract.deleteDocument(resolver,tmp);
        }
    }

    void rename(Transfer.Item expected, String name) throws IOException {
        String old = expected.path();
        if (old.equals("/")) throw new IOException();
        String target = Transfer.child(Transfer.parent(old),name);
        free(target);
        if (!expected.equals(Transfer.index(children(Transfer.parent(old))).get(old))) throw new IOException();
        Uri result = DocumentsContract.renameDocument(resolver,locate(old),name);
        paths.clear();
        paths.put("/", DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)));
        remember(result,target);
    }

    @Override public void remove(Transfer.Item item) throws IOException {
        String path = item.path();
        if ("/".equals(path)) throw new IOException();
        Transfer.Item now = Transfer.index(children(Transfer.parent(path))).get(path);
        if (now == null || (item.folder() ? !now.folder() || !children(path).isEmpty() : !item.equals(now)))
            throw new Transfer.Failure("Die Quelldatei wurde geändert.");
        if (!DocumentsContract.deleteDocument(resolver, locate(path))) throw new Transfer.Failure("Die Quelle bleibt erhalten.");
        paths.remove(path);
    }
}
