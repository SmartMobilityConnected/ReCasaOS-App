package local.recasaos.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.http.SslCertificate;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.util.Base64;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/** Approved self-signed end certificates. Never replace process or WebView trust defaults. */
final class ServerTrust {
    private static final String STORE = "local_server_certificates";
    private static final Map<String, Identity> saved = new ConcurrentHashMap<>();
    private record Identity(X509Certificate certificate, SSLSocketFactory factory) {}
    private ServerTrust() {}

    static boolean configurable(String origin) {
        return origin != null && origin.startsWith("https://")
                && !origin.equals(BuildConfig.WIFI) && !origin.equals(BuildConfig.MOBILE);
    }

    static void load(Context context) {
        saved.clear();
        for (Map.Entry<String, ?> item : context.getSharedPreferences(STORE, Context.MODE_PRIVATE).getAll().entrySet()) {
            try {
                String origin = item.getKey();
                if (configurable(origin)) {
                    byte[] data = Base64.decode((String) item.getValue(), Base64.NO_WRAP);
                    saved.put(origin, identity(decode(data)));
                }
            } catch (GeneralSecurityException | IOException | RuntimeException ignored) {
                // Invalid local entries never grant trust.
            }
        }
    }

    static X509Certificate stored(String origin) {
        Identity identity = origin == null ? null : saved.get(origin);
        return identity == null ? null : identity.certificate();
    }

    static void approve(Context context, List<String> origins, X509Certificate certificate)
            throws GeneralSecurityException, IOException {
        Identity trusted = identity(certificate);
        String data = Base64.encodeToString(certificate.getEncoded(), Base64.NO_WRAP);
        SharedPreferences.Editor editor = context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit();
        for (String origin : origins) {
            if (!configurable(origin) || !validFor(origin, certificate)
                    || stored(origin) != null && !certificate.equals(stored(origin))) throw new CertificateException();
            editor.putString(origin, data);
        }
        editor.apply();
        for (String origin : origins) saved.put(origin, trusted);
    }

    static void forget(Context context, String origin) {
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().remove(origin).apply();
        saved.remove(origin);
    }

    private static X509Certificate decode(byte[] der) throws CertificateException {
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(der));
    }

    static String fingerprint(X509Certificate certificate) throws GeneralSecurityException {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded());
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < digest.length; i++) {
            if (i > 0 && i % 2 == 0) text.append(i % 8 == 0 ? '\n' : ' ');
            text.append(String.format(Locale.ROOT, "%02X", digest[i] & 255));
        }
        return text.toString();
    }

    private static String hostname(String origin) {
        String host = URI.create(origin).getHost();
        return host.startsWith("[") ? host.substring(1,host.length()-1) : host;
    }

    /** Exact DNS or literal IP SAN, validity, server usage and self-signature.
     * No CN, wildcard, other ports or authority delegation. */
    static boolean validFor(String origin, X509Certificate cert) {
        try {
            if (!origin.equals(Endpoint.normalize(origin)) || !origin.startsWith("https://")) return false;
            cert.checkValidity();
            if (cert.hasUnsupportedCriticalExtension()) return false;
            if (!cert.getSubjectX500Principal().equals(cert.getIssuerX500Principal())) return false;
            String sig = cert.getSigAlgName().toUpperCase(Locale.ROOT);
            if (sig.contains("MD5") || sig.contains("SHA1") || sig.contains("SHA-1")) return false;
            cert.verify(cert.getPublicKey());
            List<String> usage = cert.getExtendedKeyUsage();
            if (usage != null && !usage.contains("1.3.6.1.5.5.7.3.1")) return false;
            boolean[] keys = cert.getKeyUsage();
            if (keys != null && !keys[0] && (keys.length <= 2 || !keys[2])) return false;
            String host = hostname(origin);
            boolean ip = host.contains(":") || host.matches("[0-9.]+");
            Collection<List<?>> names = cert.getSubjectAlternativeNames();
            if (names == null) return false;
            for (List<?> name : names) {
                if (name.size() != 2 || !(name.get(1) instanceof String)) continue;
                String value = (String) name.get(1);
                if (!ip && Integer.valueOf(2).equals(name.get(0)) && host.equalsIgnoreCase(value)) return true;
                if (ip && Integer.valueOf(7).equals(name.get(0)) && value.matches("[0-9a-fA-F:.]+")
                        && InetAddress.getByName(host).equals(InetAddress.getByName(value))) return true;
            }
        } catch (GeneralSecurityException | IOException | RuntimeException ignored) { }
        return false;
    }

    /** This collector always fails the TLS handshake. It never sends HTTP or credentials. */
    private static final class Inspect implements X509TrustManager {
        X509Certificate leaf;
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        @Override public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
            throw new CertificateException();
        }
        @Override public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
            if (chain != null && chain.length > 0) leaf = chain[0];
            throw new CertificateException("Inspection only");
        }
    }

    static X509Certificate inspect(String origin) throws IOException, GeneralSecurityException {
        if (!configurable(origin) || !origin.equals(Endpoint.normalize(origin))) throw new CertificateException();
        URI uri = URI.create(origin);
        int port = uri.getPort() < 0 ? 443 : uri.getPort();
        String host = hostname(origin);
        Inspect inspector = new Inspect();
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, new TrustManager[]{inspector}, null);
        try (Socket tcp = new Socket()) {
            tcp.connect(new InetSocketAddress(host, port), 6000);
            try (SSLSocket socket = (SSLSocket) ssl.getSocketFactory().createSocket(tcp, host, port, true)) {
                socket.setSoTimeout(7000);
                socket.startHandshake();
            } catch (SSLException expected) {
                if (inspector.leaf == null) throw expected;
            }
        }
        if (inspector.leaf == null || !validFor(origin, inspector.leaf)) throw new CertificateException();
        return inspector.leaf;
    }

    private static Identity identity(X509Certificate leaf) throws GeneralSecurityException, IOException {
        KeyStore anchors = KeyStore.getInstance(KeyStore.getDefaultType());
        anchors.load(null, null);
        anchors.setCertificateEntry("server", leaf);
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(anchors);
        X509TrustManager delegate = (X509TrustManager) factory.getTrustManagers()[0];
        X509TrustManager manager = new X509TrustManager() {
            @Override public X509Certificate[] getAcceptedIssuers() { return delegate.getAcceptedIssuers(); }
            @Override public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                throw new CertificateException();
            }
            @Override public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                if (chain == null || chain.length == 0 || !leaf.equals(chain[0])) throw new CertificateException();
                leaf.checkValidity();
                delegate.checkServerTrusted(chain, auth);
            }
        };
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, new TrustManager[]{manager}, null);
        return new Identity(leaf, ssl.getSocketFactory());
    }

    static HttpURLConnection open(String address) throws IOException {
        URL url = new URL(address);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        if (conn instanceof HttpsURLConnection && url.getUserInfo() == null) {
            String origin = Endpoint.normalize("https://" + url.getAuthority());
            Identity identity = saved.get(origin);
            if (identity != null) {
                if (!validFor(origin, identity.certificate())) throw new SSLException("Invalid stored certificate");
                ((HttpsURLConnection)conn).setSSLSocketFactory(identity.factory());
            }
        }
        return conn;
    }

    static boolean authenticates(String origin, SslError error) {
        if (!configurable(origin) || error == null || !Endpoint.sameOrigin(origin, error.getUrl())
                || error.getPrimaryError() != SslError.SSL_UNTRUSTED) return false;
        for (int i = 0; i <= SslError.SSL_INVALID; i++)
            if (i != SslError.SSL_UNTRUSTED && error.hasError(i)) return false;
        X509Certificate local = stored(origin);
        if (local == null || !validFor(origin, local)) return false;
        try {
            SslCertificate remote = error.getCertificate();
            if (remote == null) return false;
            if (Build.VERSION.SDK_INT >= 29) return local.equals(remote.getX509Certificate());
            Bundle state = SslCertificate.saveState(remote);
            return state != null && Arrays.equals(local.getEncoded(), state.getByteArray("x509-certificate"));
        } catch (GeneralSecurityException | RuntimeException invalid) { return false; }
    }
}
