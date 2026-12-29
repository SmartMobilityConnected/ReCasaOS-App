package local.recasaos.mobile;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** One transient read grant per file opened with Android. No browsable directory,
 * file path parameters or write access, including for removable volumes. */
public final class LocalReadProvider extends ContentProvider {
    private record Grant(DeviceDisk disk, String path, String mime, long expires) {}
    private static final ConcurrentHashMap<Uri,Grant> grants = new ConcurrentHashMap<>();

    static Uri allow(Context context,DeviceDisk disk,String path,String type) throws IOException {
        if (!disk.resolve(path).isFile()) throw new IOException();
        long now = SystemClock.elapsedRealtime();
        for (Grant old : grants.values()) if (now >= old.expires()) grants.values().remove(old);
        Uri uri = new Uri.Builder().scheme("content").authority(context.getPackageName()+".device")
                .appendPath(UUID.randomUUID().toString()).appendPath(Transfer.base(path)).build();
        grants.put(uri,new Grant(disk,path,type == null ? "application/octet-stream" : type,now+3600000));
        return uri;
    }

    private static Grant find(Uri uri) {
        Grant selected = grants.get(uri);
        if (selected == null || SystemClock.elapsedRealtime() >= selected.expires()) return null;
        return selected;
    }

    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) {
        Grant grant = find(uri);
        return grant == null ? null : grant.mime();
    }
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode) throws FileNotFoundException {
        Grant grant = find(uri);
        if (grant != null && "r".equals(mode)) {
            try {
                File file = grant.disk().resolve(grant.path());
                if (file.isFile()) return ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY);
            } catch (IOException ignored) { }
        }
        throw new FileNotFoundException();
    }

    @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String order) {
        Grant grant = find(uri);
        if (grant == null) return null;
        try {
            File file = grant.disk().resolve(grant.path());
            if (!file.isFile()) return null;
            MatrixCursor cursor = new MatrixCursor(projection != null ? projection :
                    new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE});
            MatrixCursor.RowBuilder row = cursor.newRow();
            for (String column : cursor.getColumnNames()) {
                if (OpenableColumns.DISPLAY_NAME.equals(column)) row.add(file.getName());
                else if (OpenableColumns.SIZE.equals(column)) row.add(file.length());
                else row.add(null);
            }
            return cursor;
        } catch (IOException missing) { return null; }
    }
    @Override public Uri insert(Uri uri,ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri,ContentValues values,String clause,String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri,String clause,String[] args) { throw new UnsupportedOperationException(); }
}
