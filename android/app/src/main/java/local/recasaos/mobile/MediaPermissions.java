package local.recasaos.mobile;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.webkit.PermissionRequest;
import android.webkit.WebView;

import java.util.ArrayList;

/** Both a per-origin confirmation and the Android permission are required.
 * Unrequested resources (e.g. MIDI) are never included in the grant. */
final class MediaPermissions {
    private static final int REQUEST = 8041;
    private final Activity host;
    private PermissionRequest pending;
    private WebView page;
    private String[] resources;
    private String[] permissions;
    private AlertDialog dialog;

    MediaPermissions(Activity host) { this.host = host; }

    void request(WebView source, PermissionRequest request) {
        Uri origin = request.getOrigin();
        Uri top = Uri.parse(source.getUrl() == null ? "" : source.getUrl());
        if (pending != null || !"https".equals(origin.getScheme()) || !"https".equals(top.getScheme())
                || origin.getAuthority() == null || !origin.getAuthority().equalsIgnoreCase(top.getAuthority())) {
            request.deny();
            return;
        }
        ArrayList<String> items = new ArrayList<>(), access = new ArrayList<>(), names = new ArrayList<>();
        for (String resource : request.getResources()) {
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) {
                access.add(Manifest.permission.RECORD_AUDIO);
                names.add("Mikrofon");
            } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)) {
                access.add(Manifest.permission.CAMERA);
                names.add("Kamera");
            } else continue;
            items.add(resource);
        }
        if (items.isEmpty()) { request.deny(); return; }
        pending = request;
        page = source;
        permissions = access.toArray(new String[0]);
        resources = items.toArray(new String[0]);
        dialog = new AlertDialog.Builder(host)
                .setTitle(String.join(" und ", names))
                .setMessage("Zugriff für " + origin.getAuthority() + " einmalig erlauben?")
                .setPositiveButton("Erlauben", (d, w) -> {
                    if (pending != request) return;
                    if (granted()) finish(true);
                    else host.requestPermissions(permissions, REQUEST);
                })
                .setNegativeButton("Ablehnen", (d, w) -> finish(false))
                .setOnCancelListener(d -> finish(false)).show();
    }

    private boolean granted() {
        for (String permission : permissions)
            if (host.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }

    boolean result(int requestCode, int[] values) {
        if (requestCode != REQUEST) return false;
        if (pending != null) finish(values.length == permissions.length && granted());
        return true;
    }

    void cancelled(PermissionRequest request) {
        if (pending == request) { pending = null; finish(false); }
    }

    void leaving(WebView source) {
        if (source == page) finish(false);
    }

    private void finish(boolean ok) {
        PermissionRequest request = pending;
        pending = null;
        page = null;
        if (dialog != null) { dialog.dismiss(); dialog = null; }
        if (request != null) {
            if (ok) request.grant(resources);
            else request.deny();
        }
    }
}
