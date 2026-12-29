package local.recasaos.mobile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;

/** No NAS tokens, cookies from the dashboard, configurable hosts or browser-provided APK URLs. */
final class GitHubReleases {
    static final long MAX_APK = 256L * 1024 * 1024;
    private static final String WEB = "https://github.com/" + BuildConfig.REPOSITORY + "/releases/download/";
    private static final String LIST = "https://api.github.com/repos/" + BuildConfig.REPOSITORY + "/releases?per_page=100";
    record Asset(ReleaseVersion version, String url, String sha256, long size) {}

    static final class Problem extends IOException {
        Problem(String message) { super(message); }
    }

    static Asset newest(JSONArray releases) throws IOException {
        Asset best = null;
        for (int i = 0; i < releases.length(); i++) {
            JSONObject release = releases.optJSONObject(i);
            if (release == null || release.optBoolean("draft", true)) continue;
            String tag = release.optString("tag_name");
            ReleaseVersion version = tag.startsWith("v") ? ReleaseVersion.parse(tag.substring(1)) : null;
            if (version == null || best != null && version.compareTo(best.version()) <= 0) continue;
            JSONArray files = release.optJSONArray("assets");
            if (files == null) continue;
            String url = WEB + tag + "/" + version.file();
            for (int j = 0; j < files.length(); j++) {
                JSONObject file = files.optJSONObject(j);
                if (file == null || !"uploaded".equals(file.optString("state"))
                        || !version.file().equals(file.optString("name"))
                        || !url.equals(file.optString("browser_download_url"))) continue;
                long size = file.optLong("size", -1);
                String digest = file.optString("digest");
                if (size <= 0 || size > MAX_APK || !digest.matches("sha256:[a-f0-9]{64}")) continue;
                best = new Asset(version, url, digest.substring(7), size);
                break;
            }
        }
        if (best == null) throw new Problem("Auf GitHub wurde keine passende Android-Version gefunden.");
        return best;
    }

    private static HttpURLConnection connect(URL url, boolean json) throws IOException {
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(12000);
        c.setReadTimeout(25000);
        c.setUseCaches(false);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("User-Agent", "ReCasaOS-Android");
        c.setRequestProperty("Accept", json ? "application/vnd.github+json" : "application/octet-stream");
        c.setRequestProperty("Accept-Encoding", "identity");
        return c;
    }

    static Asset check() throws IOException {
        HttpURLConnection c = connect(new URL(LIST), true);
        try {
            int status = c.getResponseCode();
            if (status == 403 || status == 429)
                throw new Problem("GitHub begrenzt die Anfragen. Bitte versuche es später erneut.");
            if (status != 200) throw new Problem("GitHub ist zurzeit nicht verfügbar. Versuche es später erneut.");
            try (InputStream input = c.getInputStream(); ByteArrayOutputStream json = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[16384];
                for (int n; (n = input.read(buffer)) != -1;) {
                    if (json.size() + n > 6 * 1024 * 1024) throw new IOException();
                    json.write(buffer, 0, n);
                }
                return newest(new JSONArray(new String(json.toByteArray(), StandardCharsets.UTF_8)));
            } catch (JSONException invalid) {
                throw new Problem("GitHub hat keine gültige Versionsliste geliefert.");
            }
        } finally { c.disconnect(); }
    }

    static boolean allowedRedirect(URL url) {
        String host = url.getHost();
        return "https".equals(url.getProtocol()) && url.getUserInfo() == null
                && (url.getPort() == -1 || url.getPort() == 443)
                && ("release-assets.githubusercontent.com".equals(host) || "objects.githubusercontent.com".equals(host));
    }

    static void download(Asset asset, File target, AtomicBoolean stop, IntConsumer progress) throws IOException {
        URL url = new URL(asset.url());
        for (int attempt = 0; attempt < 4; attempt++) {
            if (stop.get()) throw new InterruptedIOException();
            HttpURLConnection c = connect(url, false);
            try {
                int status = c.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String destination = c.getHeaderField("Location");
                    if (destination == null) throw new IOException();
                    url = new URL(destination);
                    if (!allowedRedirect(url)) throw new Problem("Ungültiges Downloadziel. Update abgebrochen.");
                    continue;
                }
                if (status != 200) throw new Problem("GitHub konnte die APK nicht bereitstellen.");
                try (InputStream input = c.getInputStream()) {
                    String hash = copy(input, target, asset.size(), stop, progress);
                    if (!asset.sha256().equals(hash)) throw new Problem("Die Prüfsumme stimmt nicht mit GitHub überein.");
                }
                return;
            } finally { c.disconnect(); }
        }
        throw new IOException();
    }

    static String copy(InputStream input, File target, long expected, AtomicBoolean stop,
                       IntConsumer progress) throws IOException {
        MessageDigest sha;
        try { sha = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        long bytes = 0;
        int previous = -1;
        try (FileOutputStream output = new FileOutputStream(target)) {
            byte[] buffer = new byte[65536];
            for (int n; (n = input.read(buffer)) != -1;) {
                if (stop.get()) throw new InterruptedIOException();
                bytes += n;
                if (bytes > MAX_APK || (expected > 0 && bytes > expected))
                    throw new Problem("Unerwartete Größe der APK.");
                output.write(buffer, 0, n);
                sha.update(buffer, 0, n);
                int percent = expected > 0 ? (int) (bytes * 100 / expected) : -1;
                if (percent >= previous + 2 || percent == 100) {
                    progress.accept(percent);
                    previous = percent;
                }
            }
        }
        if (bytes == 0 || (expected > 0 && bytes != expected))
            throw new Problem("Der Download ist unvollständig.");
        StringBuilder result = new StringBuilder(64);
        for (byte b : sha.digest()) result.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return result.toString();
    }
}
