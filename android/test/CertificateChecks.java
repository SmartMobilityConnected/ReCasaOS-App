package local.recasaos.mobile;

import java.io.BufferedInputStream;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;

/** JVM regression checks. OpenSSL creates a new test leaf in each case.
 * The private test key is discarded in the pipe, without writing any files. */
public final class CertificateChecks {
    private static int count;

    private static void test(boolean condition) {
        if (!condition) throw new AssertionError("Certificate check " + (count + 1));
        count++;
    }

    private static X509Certificate leaf(String... extensions) throws Exception {
        List<String> command = new ArrayList<>(List.of("openssl", "req", "-x509",
                "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes",
                "-subj", "/CN=nas.test", "-days", "1", "-sha256", "-outform", "PEM",
                "-keyout", "-", "-out", "-", "-addext", "basicConstraints=critical,CA:FALSE"));
        for (String extension : extensions) {
            command.add("-addext");
            command.add(extension);
        }
        Process process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try (BufferedInputStream stream = new BufferedInputStream(process.getInputStream())) {
            byte[] header = "-----BEGIN CERTIFICATE-----".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            while (true) {
                stream.mark(header.length + 1);
                boolean certificate = java.util.Arrays.equals(header, stream.readNBytes(header.length));
                stream.reset();
                if (certificate) break;
                int c;
                do { c = stream.read(); } while (c != -1 && c != '\n');
                if (c == -1) throw new IllegalStateException("OpenSSL test fixture failed");
            }
            X509Certificate result = (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(stream);
            if (process.waitFor() != 0) throw new IllegalStateException("OpenSSL failed");
            return result;
        }
    }

    public static void main(String[] args) throws Exception {
        String url = "https://nas.test/";
        String sans = "subjectAltName=DNS:nas.test,IP:192.0.2.1,IP:2001:db8::1";
        X509Certificate cert = leaf(sans, "extendedKeyUsage=serverAuth", "keyUsage=digitalSignature");
        test(ServerTrust.validFor(url, cert));
        test(ServerTrust.validFor("https://192.0.2.1/", cert));
        test(ServerTrust.validFor("https://[2001:db8::1]/", cert));
        test(!ServerTrust.validFor("http://nas.test/", cert));
        test(!ServerTrust.validFor("https://nas.test.evil.test/", cert));
        test(!ServerTrust.validFor("https://192.0.2.10/", cert));
        test(!ServerTrust.validFor("https://nas.test:8443/path", cert));
        test(!ServerTrust.validFor("https://nas.test@other.test/", cert));
        test(!ServerTrust.validFor(url, leaf()));
        test(!ServerTrust.validFor(url, leaf("subjectAltName=DNS:*.test")));
        test(!ServerTrust.validFor(url, leaf(sans, "extendedKeyUsage=clientAuth")));
        test(!ServerTrust.validFor(url, leaf(sans, "keyUsage=keyCertSign")));
        test(!ServerTrust.validFor(url, leaf(sans, "1.2.3.4.5=critical,DER:01:01:FF")));
        test(!ServerTrust.validFor("https://192.0.2.1/", leaf("subjectAltName=DNS:192.0.2.1")));
        String displayed = ServerTrust.fingerprint(cert);
        test(displayed.lines().count() == 4);
        String raw = java.util.HexFormat.of().withUpperCase().formatHex(
                MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()));
        test(displayed.replaceAll("\\s", "").equals(raw));
        test(!ServerTrust.fingerprint(leaf(sans)).equals(displayed));
        System.out.println(count + " certificate checks passed");
    }
}
