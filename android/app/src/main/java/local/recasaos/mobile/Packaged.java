package local.recasaos.mobile;

import android.content.res.AssetManager;
import android.net.Uri;
import android.webkit.MimeTypeMap;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Resolve the application bundle on the selected server origin. The actual
 * API calls, sockets, user files and the NAS's additional launchers stay live. */
final class Packaged {
    static final String HANDOFF = "phone/handoff.html";
    private Packaged() {}

    static WebResourceResponse intercept(AssetManager assets, String origin, WebResourceRequest request,
                                         boolean primary, boolean handoff) {
        Uri url = request.getUrl();
        String address = url.toString();
        boolean main = request.isForMainFrame();
        if (!Endpoint.sameOrigin(origin, address))
            return primary && main ? missing() : null;
        String path = url.getPath();
        if (path == null || !path.startsWith("/") || path.contains("\\") || path.startsWith("//")
                || path.contains("/../") || path.endsWith("/..") || path.indexOf('\0') >= 0)
            return missing();
        String asset = "/".equals(path) ? "index.html" : path.substring(1);
        boolean dashboard = Endpoint.isPage(origin, address);
        boolean transfer = handoff && main && address.equals(origin + HANDOFF);
        if (asset.equals(HANDOFF) && !transfer) return missing();
        if (primary && main && !dashboard && !transfer) return missing();
        if (!"GET".equals(request.getMethod()))
            return main && (dashboard || transfer) ? missing() : null;
        if (asset.startsWith("v1/") || asset.startsWith("v2/") || asset.startsWith("v3/"))
            return null;
        try {
            InputStream data = assets.open(asset, AssetManager.ACCESS_STREAMING);
            Map<String, String> headers = new HashMap<>();
            headers.put("Cache-Control", "no-store");
            headers.put("X-Content-Type-Options", "nosniff");
            if (transfer) headers.put("Content-Security-Policy",
                    "default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'");
            return new WebResourceResponse(mime(asset), null, 200, "OK", headers, data);
        } catch (IOException e) {
            if (dashboard || transfer || asset.startsWith("phone/") || asset.startsWith("assets/"))
                return missing();
            return null;
        }
    }

    private static WebResourceResponse missing() {
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
    }

    private static String mime(String file) {
        String kind = file.substring(file.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        switch (kind) {
            case "js": case "mjs": return "application/javascript";
            case "css": return "text/css";
            case "html": return "text/html";
            case "svg": return "image/svg+xml";
            case "json": case "webmanifest": case "map": return "application/json";
            case "woff": case "woff2": case "ttf": return "font/" + kind;
            case "wasm": return "application/wasm";
            case "txt": return "text/plain";
            default:
                String found = MimeTypeMap.getSingleton().getMimeTypeFromExtension(kind);
                return found == null ? "application/octet-stream" : found;
        }
    }
}
