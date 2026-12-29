package local.recasaos.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;

/**
 * The UI never obtains the Android Keystore key. A salted password verifier
 * and lock preferences live in a separate private, non-backed-up preference file.
 * No setting from the dashboard's message channel may toggle the lock.
 */
final class LockStore {
    private static final String KEY = "phone.lock.verifier.v1";
    private final SharedPreferences data;
    private final SecureRandom random = new SecureRandom();

    LockStore(Context context) { data = context.getSharedPreferences("lock", Context.MODE_PRIVATE); }
    boolean enabled() { return data.contains("verifier"); }
    boolean biometric() { return enabled() && data.getBoolean("bio", false); }
    int delay() { return data.getInt("delay", 0); }
    long remaining() { return Math.min(64000, data.getLong("next", 0) - System.currentTimeMillis()); }

    private byte[] verifier(char[] password, byte[] salt, boolean setup) throws GeneralSecurityException, IOException {
        byte[] raw = Password.derive(password, salt);
        try {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            SecretKey key = (SecretKey) store.getKey(KEY, null);
            if (key == null && setup) {
                KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore");
                generator.init(new KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_SIGN).build());
                key = generator.generateKey();
            }
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(raw);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    /** All changes and password checks are serialized on the lock's worker. */
    boolean check(char[] value) throws GeneralSecurityException, IOException {
        if (!enabled() || remaining() > 0) return false;
        byte[] actual = verifier(value, Base64.decode(data.getString("salt", ""), Base64.NO_WRAP), false);
        byte[] expected = Base64.decode(data.getString("verifier", ""), Base64.NO_WRAP);
        boolean result = MessageDigest.isEqual(actual, expected);
        Arrays.fill(actual, (byte) 0);
        Arrays.fill(expected, (byte) 0);
        if (result) clearFailures();
        else {
            int failures = data.getInt("failures", 0) + 1;
            if (!data.edit().putInt("failures", failures)
                    .putLong("next", System.currentTimeMillis() + Password.delayMillis(failures)).commit())
                throw new IOException();
        }
        return result;
    }

    void clearFailures() { data.edit().remove("failures").remove("next").apply(); }

    void configure(char[] value, int minutes, boolean bio) throws GeneralSecurityException, IOException {
        if (!enabled() && value.length == 0) throw new IllegalArgumentException();
        SharedPreferences.Editor edit = data.edit();
        if (value.length > 0) {
            byte[] salt = new byte[24];
            random.nextBytes(salt);
            byte[] check = verifier(value, salt, true);
            edit.putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
                    .putString("verifier", Base64.encodeToString(check, Base64.NO_WRAP));
            Arrays.fill(check, (byte) 0);
        }
        if (bio) Biometrics.prepare();
        if (!edit.putInt("delay", minutes).putBoolean("bio", bio).commit()) throw new IOException();
        if (!bio) Biometrics.remove();
    }

    void remove() throws IOException {
        if (!data.edit().clear().commit()) throw new IOException();
        Biometrics.remove();
        try {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            store.deleteEntry(KEY);
        } catch (IOException | GeneralSecurityException ignored) {
            // The verifier and random salt have already been removed.
        }
    }
}
