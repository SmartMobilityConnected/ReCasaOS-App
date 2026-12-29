package local.recasaos.mobile;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Activity-owned update flow. Only fixed sources and verified packages reach the Android installer. */
final class AppUpdates {
    private static final int SOURCES = 49317;
    private static final boolean PERSONAL = !BuildConfig.UPDATE_FOLDER.isEmpty();
    private final Activity host;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable changed;
    private final File cache;
    private String phase = "idle", message = "";
    private int percent = -1;
    private GitHubReleases.Asset asset;
    private File ready;
    private AtomicBoolean cancelled = new AtomicBoolean();
    private boolean closed, waiting;

    AppUpdates(Activity host, Runnable changed) {
        this.host = host;
        this.changed = changed;
        cache = new File(host.getCacheDir(), "updates");
    }

    JSONObject state() throws JSONException {
        return new JSONObject().put("phase", phase).put("message", message)
                .put("version", asset == null ? "" : asset.version().name)
                .put("personal", PERSONAL).put("percent", percent);
    }

    private void show(String status, String reason) {
        phase = status;
        message = reason;
        changed.run();
    }

    private void post(AtomicBoolean stop, Runnable callback) {
        ui.post(() -> {
            if (!closed && !stop.get() && stop == cancelled) callback.run();
        });
    }

    void check() {
        if (closed || waiting || phase.equals("checking") || phase.equals("loading") || phase.equals("verifying")) return;
        ReleaseVersion installed = ReleaseVersion.parse(BuildConfig.VERSION_NAME);
        if (installed == null) {
            show("error", "App-Updates sind nur im Release verfügbar.");
            return;
        }
        AtomicBoolean stop = cancelled = new AtomicBoolean();
        ready = null;
        asset = null;
        percent = -1;
        show("checking", "");
        worker.execute(() -> {
            try {
                GitHubReleases.Asset result = GitHubReleases.check();
                post(stop, () -> {
                    asset = result;
                    show(result.version().compareTo(installed) > 0 ? "available" : "current", "");
                });
            } catch (IOException | RuntimeException e) {
                String reason = e instanceof GitHubReleases.Problem ? e.getMessage()
                        : "GitHub ist nicht erreichbar. Prüfe deine Internetverbindung.";
                post(stop, () -> show("error", reason));
            }
        });
    }

    void cancel() {
        if (!phase.equals("loading")) return;
        cancelled.set(true);
        percent = -1;
        show("available", "");
    }

    void download(String current, String token) {
        if (closed || !phase.equals("available") || asset == null) return;
        if (PERSONAL && !(BuildConfig.WIFI.equals(current) || BuildConfig.MOBILE.equals(current))) {
            show("error", "Verbinde dich zum Aktualisieren mit deinem eingerichteten NAS.");
            return;
        }
        GitHubReleases.Asset selected = asset;
        AtomicBoolean stop = cancelled = new AtomicBoolean();
        percent = -1;
        show("loading", "");
        worker.execute(() -> {
            File file = null;
            boolean keep = false;
            try {
                if (!cache.isDirectory() && !cache.mkdirs()) throw new IOException();
                File[] old = cache.listFiles();
                if (old != null) {
                    for (File item : old) {
                        if (item.getName().startsWith("recasa-") && item.getName().endsWith(".apk")) item.delete();
                    }
                }
                file = File.createTempFile("recasa-", ".apk", cache);
                if (PERSONAL) {
                    String path = BuildConfig.UPDATE_FOLDER + "/" + selected.version().file();
                    NasDisk nas = new NasDisk(current, token, false);
                    try (InputStream input = nas.read(path)) {
                        GitHubReleases.copy(input, file, -1, stop, ignored -> {});
                    }
                } else {
                    GitHubReleases.download(selected, file, stop, value -> post(stop, () -> {
                        percent = value;
                        changed.run();
                    }));
                }
                if (stop.get()) return;
                post(stop, () -> show("verifying", ""));
                verify(host.getPackageManager(), host.getPackageName(), file, selected.version().name);
                File verified = file;
                keep = !stop.get();
                post(stop, () -> {
                    ready = verified;
                    show("ready", "");
                });
            } catch (IOException | RuntimeException e) {
                String reason = e instanceof GitHubReleases.Problem ? e.getMessage()
                        : PERSONAL ? "Persönliche APK nicht verfügbar. Prüfe die NAS-Verbindung und den Dateizugriff."
                        : "Download fehlgeschlagen. Prüfe Verbindung und freien Speicher.";
                post(stop, () -> show("error", reason));
            } finally {
                if (!keep && file != null) file.delete();
            }
        });
    }

    @SuppressWarnings("deprecation")
    private static Signature[] signers(PackageInfo info) {
        if (Build.VERSION.SDK_INT < 28) return info.signatures;
        return info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
    }

    @SuppressWarnings("deprecation")
    static void verify(PackageManager pm, String ownId, File file, String version) throws IOException {
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo installed;
        try { installed = pm.getPackageInfo(ownId, flags); }
        catch (PackageManager.NameNotFoundException ex) { throw new IOException(ex); }
        PackageInfo next = pm.getPackageArchiveInfo(file.getAbsolutePath(), flags);
        if (next == null || !ownId.equals(next.packageName) || !version.equals(next.versionName)
                || next.applicationInfo == null || (next.applicationInfo.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0
                || next.applicationInfo.minSdkVersion > Build.VERSION.SDK_INT)
            throw new GitHubReleases.Problem("Diese APK passt nicht zur installierten App oder Android-Version.");
        boolean newer = Build.VERSION.SDK_INT >= 28 ? next.getLongVersionCode() > installed.getLongVersionCode()
                : next.versionCode > installed.versionCode;
        if (!newer) throw new GitHubReleases.Problem("Die APK enthält keine neuere Version.");
        Signature[] original = signers(installed);
        if (original == null || original.length == 0 || !Arrays.equals(original, signers(next)))
            throw new GitHubReleases.Problem("Die App-Signatur stimmt nicht überein. Installation blockiert.");
    }

    @SuppressWarnings("deprecation")
    void install() {
        if (closed || waiting || !phase.equals("ready") || ready == null) return;
        if (!ready.isFile()) {
            show("error", "Die APK ist nicht mehr im Cache. Bitte lade sie erneut.");
            return;
        }
        try {
            if (!host.getPackageManager().canRequestPackageInstalls()) {
                show("ready", "Erlaube Android die Installation aus dieser Quelle und kehre zur App zurück.");
                waiting = true;
                host.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + host.getPackageName())), SOURCES);
                return;
            }
            Uri uri = FileProvider.getUriForFile(host, host.getPackageName() + ".updates", ready);
            Intent intent = new Intent(Intent.ACTION_INSTALL_PACKAGE, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            host.startActivity(intent);
            show("ready", "Bestätige die Installation in Android. Bei Abbruch kannst du es erneut versuchen.");
        } catch (RuntimeException unavailable) {
            waiting = false;
            show("ready", "Android konnte die Installation nicht öffnen. Prüfe die Installationsberechtigung.");
        }
    }

    boolean result(int requestCode, boolean blocked) {
        if (requestCode != SOURCES) return false;
        if (!waiting || closed) return true;
        waiting = false;
        if (!host.getPackageManager().canRequestPackageInstalls()) {
            show("ready", "Installation nicht erlaubt. Du kannst die Berechtigung erneut öffnen.");
        } else if (blocked) {
            show("ready", "Installation erlaubt. Tippe auf „Jetzt installieren“.");
        } else install();
        return true;
    }

    void close() {
        closed = true;
        cancelled.set(true);
        worker.shutdownNow();
        ui.removeCallbacksAndMessages(null);
    }
}
