package local.recasaos.mobile;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

final class Endpoint {
    private Endpoint() {}

    static String normalize(String value) {
        String raw = value.trim();
        if (!raw.contains("://")) raw = "https://" + raw;
        try {
            URI uri = new URI(raw);
            if (uri.getScheme() == null) throw new IllegalArgumentException();
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            int port = uri.getPort();
            if ((!scheme.equals("https") && !scheme.equals("http")) ||
                    uri.getHost() == null || uri.getRawUserInfo() != null ||
                    uri.getRawQuery() != null ||
                    (uri.getRawFragment() != null && !uri.getRawFragment().startsWith("/")) ||
                    uri.getRawAuthority().endsWith(":") ||
                    !(uri.getRawPath().isEmpty() || uri.getRawPath().equals("/") || uri.getRawPath().equals("/index.html")) ||
                    port == 0 || port > 65535) throw new IllegalArgumentException();
            if ((scheme.equals("https") && port == 443) || (scheme.equals("http") && port == 80))
                port = -1;
            return new URI(scheme, null, uri.getHost().toLowerCase(Locale.ROOT), port, "/", null, null).toASCIIString();
        } catch (URISyntaxException ex) {
            throw new IllegalArgumentException("Invalid address");
        }
    }

    static boolean filePart(String value) {
        return !value.isEmpty() && !value.equals(".") && !value.equals("..")
                && value.indexOf('/') < 0 && value.indexOf('\\') < 0 && value.indexOf('\0') < 0;
    }

    static boolean useMobile(String mode, boolean local, boolean cellular) {
        if ("mobile".equals(mode)) return true;
        if ("wifi".equals(mode)) return false;
        return cellular && !local;
    }

    static boolean isHttp(String url) {
        if (url == null || url.indexOf('\\') >= 0) return false;
        try {
            URI u = new URI(url);
            return ("https".equalsIgnoreCase(u.getScheme()) || "http".equalsIgnoreCase(u.getScheme()))
                    && u.getHost() != null && u.getRawUserInfo() == null
                    && u.getPort() != 0 && u.getPort() <= 65535;
        } catch (URISyntaxException e) {
            return false;
        }
    }

    static boolean sameOrigin(String base, String url) {
        // All configured origins end with a slash. No prefix match on a second
        // host, a different port or userinfo can therefore pass this check.
        return base != null && base.endsWith("/") && url != null && url.startsWith(base);
    }

    static boolean isPage(String base, String url) {
        if (!sameOrigin(base, url)) return false;
        String s = url.substring(base.length());
        return s.isEmpty() || s.startsWith("#") || s.startsWith("?")
                || s.equals("index.html") || s.startsWith("index.html#");
    }

    static boolean pair(String a, String b, String lan, String tail) {
        return !lan.equals(tail) && lan.startsWith("https://") && tail.startsWith("https://")
                && ((lan.equals(a) && tail.equals(b)) || (tail.equals(a) && lan.equals(b)));
    }
}
