package local.recasaos.mobile;

import java.security.GeneralSecurityException;
import java.util.Arrays;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

final class Password {
    private Password() {}

    static final int ROUNDS = 600_000;

    static byte[] derive(char[] input, byte[] salt) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(input, salt, ROUNDS, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
            Arrays.fill(input, '\0');
        }
    }

    static long delayMillis(int failures) {
        return failures < 5 ? 0 : (1000L << Math.min(failures - 5, 6));
    }
}
