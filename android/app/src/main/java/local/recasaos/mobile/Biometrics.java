package local.recasaos.mobile;

import android.app.Activity;
import android.content.Context;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.hardware.fingerprint.FingerprintManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.function.Consumer;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/** A biometric unlock requires a new Android Keystore operation each time. */
@SuppressWarnings("deprecation")
final class Biometrics {
    private static final String KEY = "phone.lock.biometric.v1";
    private static final String PROVIDER = "AndroidKeyStore";
    private static final String TRANSFORM = "AES/GCM/NoPadding";
    private Biometrics() {}

    static boolean available(Context context) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                BiometricManager manager = context.getSystemService(BiometricManager.class);
                if (manager == null) return false;
                int status = Build.VERSION.SDK_INT >= 30
                        ? manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                        : manager.canAuthenticate();
                return status == BiometricManager.BIOMETRIC_SUCCESS;
            }
            FingerprintManager reader = context.getSystemService(FingerprintManager.class);
            return reader != null && reader.isHardwareDetected() && reader.hasEnrolledFingerprints();
        } catch (RuntimeException e) { return false; }
    }

    static void prepare() throws GeneralSecurityException {
        prepare(KEY);
    }

    static void prepare(String alias) throws GeneralSecurityException {
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER);
        KeyGenParameterSpec.Builder spec = new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true);
        if (Build.VERSION.SDK_INT >= 30)
            spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG);
        generator.init(spec.build());
        generator.generateKey();
    }

    static void remove() {
        try {
            KeyStore store = KeyStore.getInstance(PROVIDER);
            store.load(null);
            if (store.containsAlias(KEY)) store.deleteEntry(KEY);
        } catch (IOException | GeneralSecurityException ignored) { }
    }

    static Cipher operation() throws GeneralSecurityException, IOException {
        return operation(KEY);
    }

    static Cipher operation(String alias) throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(PROVIDER);
        store.load(null);
        SecretKey key = (SecretKey) store.getKey(alias, null);
        Cipher cipher = Cipher.getInstance(TRANSFORM);
        cipher.init(Cipher.ENCRYPT_MODE, key);
        return cipher;
    }

    static boolean authorized(Cipher cipher) {
        try {
            byte[] challenge = new byte[32];
            new SecureRandom().nextBytes(challenge);
            return cipher != null && cipher.doFinal(challenge).length > challenge.length;
        } catch (GeneralSecurityException | RuntimeException e) {
            return false;
        }
    }

    static void prompt(Activity activity, Cipher cipher, CancellationSignal cancellation, Consumer<Boolean> result) {
        prompt(activity,cipher,cancellation,result,"ReCasaOS entsperren","Kennwort");
    }

    static void prompt(Activity activity, Cipher cipher, CancellationSignal cancellation, Consumer<Boolean> result,
                       String title, String negative) {
        if (Build.VERSION.SDK_INT >= 28) {
            BiometricPrompt.Builder builder = new BiometricPrompt.Builder(activity)
                    .setTitle(title)
                    .setNegativeButton(negative, activity.getMainExecutor(), (d, which) -> result.accept(false));
            if (Build.VERSION.SDK_INT >= 30)
                builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG);
            builder.build().authenticate(new BiometricPrompt.CryptoObject(cipher), cancellation,
                    activity.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                        @Override public void onAuthenticationError(int code, CharSequence error) { result.accept(false); }
                        @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult auth) {
                            result.accept(auth.getCryptoObject() != null && authorized(auth.getCryptoObject().getCipher()));
                        }
                    });
        } else {
            FingerprintManager reader = activity.getSystemService(FingerprintManager.class);
            reader.authenticate(new FingerprintManager.CryptoObject(cipher), cancellation, 0,
                    new FingerprintManager.AuthenticationCallback() {
                        @Override public void onAuthenticationError(int code, CharSequence error) { result.accept(false); }
                        @Override public void onAuthenticationSucceeded(FingerprintManager.AuthenticationResult auth) {
                            result.accept(auth.getCryptoObject() != null && authorized(auth.getCryptoObject().getCipher()));
                        }
                    }, null);
        }
    }
}
