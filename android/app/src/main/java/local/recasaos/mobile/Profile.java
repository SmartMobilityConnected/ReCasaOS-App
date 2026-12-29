package local.recasaos.mobile;

import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;

/** Per-device options only. Never persist credentials from the server here. */
final class Profile {
    private final SharedPreferences prefs;

    Profile(SharedPreferences prefs) { this.prefs = prefs; }

    String mode() { return prefs.getString("mode", "auto"); }
    boolean fallback() { return "auto".equals(mode()) && prefs.getBoolean("fallback", false); }
    String address(boolean mobile) {
        return mobile ? prefs.getString("mobile", BuildConfig.MOBILE)
                      : prefs.getString("wifi", BuildConfig.WIFI);
    }

    boolean paired() {
        return !BuildConfig.PREVIEW && Endpoint.pair(address(false), address(true), BuildConfig.WIFI, BuildConfig.MOBILE);
    }

    void connect(String wifi, String mobile) {
        prefs.edit().putString("wifi", Endpoint.normalize(wifi))
                .putString("mobile", Endpoint.normalize(mobile)).apply();
    }

    String lastServer() { return prefs.getString("lastServer", null); }

    void remember(String url) {
        prefs.edit().putString("lastServer", paired() ? url : null).apply();
    }

    boolean save(JSONObject data) throws JSONException {
        String mode = data.getString("mode");
        String size = data.getString("size");
        if (!Arrays.asList("auto", "wifi", "mobile").contains(mode)
                || !Arrays.asList("small", "normal", "large").contains(size))
            throw new IllegalArgumentException();
        String wifi = Endpoint.normalize(data.getString("wifi"));
        String mobile = Endpoint.normalize(data.getString("mobile"));
        boolean fallback = data.optBoolean("fallback", false);
        boolean changed = !mode.equals(mode()) || !address(false).equals(wifi)
                || !address(true).equals(mobile) || prefs.getBoolean("fallback", false) != fallback;
        org.json.JSONArray tabs=data.optJSONArray("tabs");
        if(tabs!=null){
            java.util.Set<String> seen=new java.util.HashSet<>();
            for(int i=0;i<tabs.length();i++){
                String key=tabs.getString(i);
                if(!Arrays.asList("home","files","apps","settings","appstore").contains(key)||!seen.add(key))
                    throw new IllegalArgumentException();
            }
            if(!seen.contains("settings"))throw new IllegalArgumentException();
            prefs.edit().putString("tabs",tabs.toString()).apply();
        }
        prefs.edit().putString("wifi", wifi)
                .putString("mobile", mobile)
                .putString("mode", mode).putString("size", size)
                .putBoolean("shortcut", data.getBoolean("shortcut"))
                .putBoolean("fallback", fallback).apply();
        return changed;
    }

    JSONObject message(boolean mobile, String status, boolean locked, boolean biometric, int minutes) {
        try {
            return new JSONObject().put("type", "profile")
                    .put("wifi", address(false)).put("mobile", address(true))
                    .put("mode", mode()).put("active", mobile ? "mobile" : "wifi")
                    .put("status", status).put("size", prefs.getString("size", "normal"))
                    .put("tabs",new org.json.JSONArray(prefs.getString("tabs","[\"home\",\"apps\",\"files\",\"appstore\",\"settings\"]")))
                    .put("shortcut", prefs.getBoolean("shortcut", true))
                    .put("fallback", prefs.getBoolean("fallback", false))
                    .put("lock", locked).put("biometric", biometric).put("lockMinutes", minutes)
                    .put("paired", paired()).put("version", BuildConfig.VERSION_NAME);
        } catch (JSONException impossible) { throw new AssertionError(impossible); }
    }
}
