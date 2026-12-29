package local.recasaos.mobile;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.DocumentsContract;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class Devices {
    static final int CHOOSE = 8035;
    record Drive(String id, String label, boolean removable, StorageVolume volume) {}
    private final Activity host;
    private final SharedPreferences preferences;

    Devices(Activity host) {
        this.host = host;
        preferences = host.getSharedPreferences("volumes", Context.MODE_PRIVATE);
    }

    List<Drive> list() {
        StorageManager manager = host.getSystemService(StorageManager.class);
        List<Drive> list = new ArrayList<>();
        int number = 0;
        for (StorageVolume volume : manager.getStorageVolumes()) {
            String state = volume.getState();
            if (!(Environment.MEDIA_MOUNTED.equals(state) || Environment.MEDIA_MOUNTED_READ_ONLY.equals(state))) continue;
            if (volume.isPrimary()) {
                list.add(0, new Drive("phone", "Handyspeicher", false, volume));
            } else if (volume.isRemovable()) {
                String description = volume.getDescription(host).toLowerCase(Locale.ROOT);
                String label = description.contains("usb") ? "USB-Speicher" : "SD-Karte";
                number++;
                list.add(new Drive("card-" + number, number > 1 ? label + " " + number : label, true, volume));
            }
        }
        return list;
    }

    Drive get(String id) {
        for (Drive drive : list()) if (drive.id().equals(id)) return drive;
        return null;
    }

    JSONArray message() throws JSONException {
        JSONArray array = new JSONArray();
        for (Drive drive : list()) array.put(new JSONObject().put("id",drive.id())
                .put("label",drive.label()).put("removable",drive.removable()));
        return array;
    }

    static boolean full() { return Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager(); }

    static String key(Drive drive) {
        if (drive.volume().isPrimary()) return "primary";
        String uuid = drive.volume().getUuid();
        return uuid != null ? uuid : drive.id();
    }

    private Uri selected(Drive drive) {
        String saved = preferences.getString(key(drive),null);
        if (saved == null) return null;
        for (UriPermission p : host.getContentResolver().getPersistedUriPermissions())
            if (p.isReadPermission() && saved.equals(p.getUri().toString())) return p.getUri();
        return null;
    }

    Transfer.Volume disk(Drive drive) throws IOException {
        if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) {
            File dir = drive.volume().getDirectory();
            if (dir != null) return new DeviceDisk(key(drive),dir);
        }
        Uri tree = selected(drive);
        if (tree != null) return new TreeDisk(key(drive),host.getContentResolver(),tree);
        return null;
    }

    String rootLabel(Drive drive) {
        Uri tree = full() ? null : selected(drive);
        if (tree == null) return drive.label();
        String id = DocumentsContract.getTreeDocumentId(tree);
        String sub = id.substring(id.indexOf(':') + 1);
        return sub.isEmpty() ? drive.label() : drive.label() + " / " + sub;
    }

    private static long[] space(File directory) {
        android.os.StatFs stats = new android.os.StatFs(directory.getAbsolutePath());
        return new long[]{stats.getAvailableBytes(), stats.getTotalBytes()};
    }

    long[] space(Drive drive) {
        try {
            if (Build.VERSION.SDK_INT >= 30 && drive.volume().getDirectory() != null) {
                return space(drive.volume().getDirectory());
            }
            for (File app : host.getExternalFilesDirs(null)) {
                if (app == null) continue;
                StorageVolume volume = host.getSystemService(StorageManager.class).getStorageVolume(app);
                if (drive.volume().equals(volume)) return space(app);
            }
        } catch (RuntimeException unavailable) { /* No invented size. */ }
        return new long[2];
    }

    void select(Drive drive) {
        Intent intent = Build.VERSION.SDK_INT >= 29 ? drive.volume().createOpenDocumentTreeIntent()
                : new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        host.startActivityForResult(intent,CHOOSE);
    }

    void grantFull() {
        if (Build.VERSION.SDK_INT < 30) return;
        try {
            host.startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + host.getPackageName())));
        } catch (android.content.ActivityNotFoundException e) {
            host.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
        }
    }

    void remember(Drive drive, Intent result) throws IOException {
        Uri tree = result.getData();
        if (tree == null || !DocumentsContract.isTreeUri(tree)
                || !"com.android.externalstorage.documents".equals(tree.getAuthority()))
            throw new Transfer.Failure("Wähle einen Ordner auf diesem Gerät.");
        String id = DocumentsContract.getTreeDocumentId(tree);
        if (!id.toLowerCase(Locale.ROOT).startsWith(key(drive).toLowerCase(Locale.ROOT) + ":"))
            throw new Transfer.Failure("Wähle einen Ordner unter „" + drive.label() + "“.");
        ContentResolver resolver = host.getContentResolver();
        Uri previous = selected(drive);
        if ((result.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0)
            throw new Transfer.Failure("Android hat den Ordner nicht zum Lesen freigegeben.");
        if ((result.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0)
            resolver.takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        else resolver.takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        preferences.edit().putString(key(drive), tree.toString()).apply();
        if (previous != null && !previous.equals(tree)) release(previous);
    }

    private void release(Uri tree) {
        for (UriPermission p : host.getContentResolver().getPersistedUriPermissions()) {
            if (!tree.equals(p.getUri())) continue;
            if (!p.isReadPermission() && !p.isWritePermission()) continue;
            try {
                if (p.isReadPermission() && p.isWritePermission()) {
                    host.getContentResolver().releasePersistableUriPermission(tree,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                } else {
                    host.getContentResolver().releasePersistableUriPermission(tree,
                            p.isReadPermission() ? Intent.FLAG_GRANT_READ_URI_PERMISSION : Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                }
            }
            catch (SecurityException ignored) { }
        }
    }

    void forget(Drive drive) {
        Uri tree = selected(drive);
        if (tree != null) release(tree);
        preferences.edit().remove(key(drive)).apply();
    }
}
