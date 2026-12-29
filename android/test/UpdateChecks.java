package local.recasaos.mobile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URL;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicBoolean;

/** JVM checks with org.json and the generated release BuildConfig. Live mode never uses NAS credentials. */
public final class UpdateChecks {
    private static int count;

    private static void test(boolean ok) {
        if (!ok) throw new AssertionError("Update check " + (count + 1));
        count++;
    }

    private static JSONObject release(String version) throws Exception {
        String tag = "v" + version, name = "ReCasaOS-" + version + ".apk";
        JSONObject asset = new JSONObject().put("name", name).put("state", "uploaded")
                .put("browser_download_url", "https://github.com/" + BuildConfig.REPOSITORY + "/releases/download/" + tag + "/" + name)
                .put("size", 3).put("digest", "sha256:" + "a".repeat(64));
        return new JSONObject().put("draft", false).put("tag_name", tag)
                .put("prerelease", version.contains("-beta.")).put("assets", new JSONArray().put(asset));
    }

    private static void rejected(JSONObject release) throws Exception {
        try {
            GitHubReleases.newest(new JSONArray().put(release));
            throw new AssertionError("Invalid asset accepted");
        } catch (GitHubReleases.Problem expected) { count++; }
    }

    public static void main(String[] args) throws Exception {
        for (String invalid : new String[]{"", "v1.0", "1.2.3-beta.0", "1.2.3-a", "01.2.3", "1.2.3/../", "2.0.0-beta.3.exe"})
            test(ReleaseVersion.parse(invalid) == null);
        JSONArray list = new JSONArray().put(release("1.0.1-beta.10")).put(release("1.0.1-beta.2"))
                .put(release("2.0.0").put("draft", true)).put(release("1.0.0"));
        test(GitHubReleases.newest(list).version().name.equals("1.0.1-beta.10"));
        test(GitHubReleases.newest(list.put(release("1.0.1"))).version().name.equals("1.0.1"));
        test(GitHubReleases.newest(list.put(release("1.0.2-beta.1"))).version().name.equals("1.0.2-beta.1"));
        for (String key : new String[]{"name","state","browser_download_url","size","digest"}) {
            JSONObject bad = release("1.0.1-beta.2");
            bad.getJSONArray("assets").getJSONObject(0).put(key, "https://example.invalid/");
            rejected(bad);
        }
        test(GitHubReleases.allowedRedirect(new URL("https://release-assets.githubusercontent.com/asset")));
        for (String url : new String[]{"http://release-assets.githubusercontent.com/a","https://objects.githubusercontent.com.evil.invalid/",
                "https://user@release-assets.githubusercontent.com/","https://objects.githubusercontent.com:9443/a"})
            test(!GitHubReleases.allowedRedirect(new URL(url)));
        File file = File.createTempFile("update-check-", ".apk");
        try {
            byte[] data = {97,98,99};
            String sha = GitHubReleases.copy(new ByteArrayInputStream(data), file, 3, new AtomicBoolean(), n -> {});
            test(sha.equals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"));
            for (int length : new int[]{2,4}) {
                try {
                    GitHubReleases.copy(new ByteArrayInputStream(data), file, length, new AtomicBoolean(), n -> {});
                    throw new AssertionError("Wrong length accepted");
                } catch (GitHubReleases.Problem expected) { count++; }
            }
            try {
                GitHubReleases.copy(new ByteArrayInputStream(data), file, 3, new AtomicBoolean(true), n -> {});
                throw new AssertionError("Cancel ignored");
            } catch (InterruptedIOException expected) { count++; }
            if (args.length == 1 && args[0].equals("--live")) {
                GitHubReleases.Asset asset = GitHubReleases.check();
                GitHubReleases.download(asset, file, new AtomicBoolean(), n -> {});
                test(file.length() == asset.size());
                System.out.println("Verified GitHub APK " + asset.version().name + " " + asset.sha256());
            }
        } finally { Files.deleteIfExists(file.toPath()); }
        System.out.println(count + " update checks passed");
    }
}
