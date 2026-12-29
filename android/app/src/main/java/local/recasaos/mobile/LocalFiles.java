package local.recasaos.mobile;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Device-only file operations. Selected imports use the same verified transfer
 * engine as a copy between the NAS and Android. */
final class LocalFiles {
    private LocalFiles() {}

    static Intent open(Context context, Transfer.Volume volume, String path, boolean folder) throws IOException {
        String name = Transfer.base(path);
        String type = folder ? DocumentsContract.Document.MIME_TYPE_DIR :
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT));
        Uri uri;
        if (volume instanceof TreeDisk tree) uri = tree.locate(path);
        else if (volume instanceof DeviceDisk direct) {
            if (folder) {
                if (!direct.resolve(path).isDirectory()) throw new IOException();
                uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",
                        direct.id()+":"+path.substring(1));
            } else uri = LocalReadProvider.allow(context,direct,path,type);
        } else throw new IOException();
        return new Intent(Intent.ACTION_VIEW).setDataAndType(uri,type == null ? "*/*" : type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    static void remove(Transfer.Volume volume,List<Transfer.Item> selected) throws IOException {
        // Snapshot the complete subtree before deleting anything. Never follow
        // symlinks or silently accept new children on the way back out.
        List<Transfer.Item> plan = new ArrayList<>(selected);
        for (int i=0;i<plan.size();i++) {
            Transfer.Item item = plan.get(i);
            if (Transfer.path(item.path()).equals("/")) throw new IOException();
            if (item.folder()) plan.addAll(volume.children(item.path()));
        }
        Transfer.index(plan);
        for (int i=plan.size()-1;i>=0;i--) volume.remove(plan.get(i));
    }

    record Picked(Transfer.Volume volume,String title,List<String> paths) {}
    static Picked pick(Context context,String action,Intent data) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        Uri uri = data.getData();
        if ("importFiles".equals(action)) {
            Documents selected = new Documents(resolver);
            if (data.getClipData()!=null) {
                for (int i=0;i<data.getClipData().getItemCount();i++)
                    selected.add(data.getClipData().getItemAt(i).getUri());
            } else selected.add(uri);
            if (selected.paths.isEmpty()) throw new IOException();
            return new Picked(selected,"Android",new ArrayList<>(selected.paths.keySet()));
        }
        if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())
                || !DocumentsContract.isTreeUri(uri)) throw new IOException();
        TreeDisk tree = new TreeDisk(uri.toString(),resolver,uri);
        String title = name(resolver,tree.locate("/"));
        if ("export".equals(action)) return new Picked(tree,title,List.of());
        // Keep the selected folder itself, including when empty.
        Documents selected = new Documents(resolver);
        selected.folder = tree;
        selected.root = Transfer.child("/",title);
        return new Picked(selected,title,List.of(selected.root));
    }

    private static String name(ContentResolver resolver,Uri uri) throws IOException {
        if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) throw new IOException();
        try (Cursor row = resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)) {
            if (row == null || !row.moveToFirst() || row.isNull(0)) throw new IOException();
            return row.getString(0);
        }
    }

    private static final class Documents implements Transfer.Volume {
        private final ContentResolver resolver;
        private final Map<String,Uri> paths = new HashMap<>();
        private TreeDisk folder;
        private String root;
        Documents(ContentResolver resolver) { this.resolver = resolver; }
        void add(Uri uri) throws IOException {
            String path = Transfer.child("/",name(resolver,uri));
            if (paths.put(path,uri)!=null) throw new Transfer.Failure("Zwei Dateien haben denselben Namen.");
        }
        @Override public String id() { return "picked"; }
        private String relative(String path) throws IOException {
            if (path.equals(root)) return "/";
            if (!path.startsWith(root+"/")) throw new IOException();
            return Transfer.path(path.substring(root.length()));
        }
        @Override public List<Transfer.Item> children(String path) throws IOException {
            List<Transfer.Item> result = new ArrayList<>();
            if (folder == null) {
                if (!path.equals("/")) throw new IOException();
                for (String file : paths.keySet()) {
                    long size=-1;
                    try(Cursor cursor=resolver.query(paths.get(file),new String[]{OpenableColumns.SIZE},null,null,null)) {
                        if(cursor!=null && cursor.moveToFirst() && !cursor.isNull(0)) size=cursor.getLong(0);
                    } catch(RuntimeException ignored) { /* Stream-only provider. */ }
                    result.add(new Transfer.Item(file,false,size,null));
                }
            } else if (path.equals("/")) {
                result.add(new Transfer.Item(root,true,0,null));
            } else {
                for (Transfer.Item item : folder.children(relative(path)))
                    result.add(new Transfer.Item(root+item.path(),item.folder(),item.bytes(),item.modified()));
            }
            return result;
        }
        @Override public InputStream read(String path) throws IOException {
            if (folder != null) return folder.read(relative(path));
            Uri uri = paths.get(path);
            if (uri == null) throw new IOException();
            InputStream input = resolver.openInputStream(uri);
            if (input == null) throw new IOException();
            return input;
        }
        @Override public void folder(String path) throws IOException { throw new IOException(); }
        @Override public void put(String path,InputStream input,long length) throws IOException { throw new IOException(); }
        @Override public void remove(Transfer.Item item) throws IOException { throw new IOException(); }
    }
}
