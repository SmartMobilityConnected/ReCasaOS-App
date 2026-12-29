package local.recasaos.mobile;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

public final class LocalChecks {
    private static int passed;
    private static void test(boolean ok) {
        if (!ok) throw new AssertionError("case " + (passed + 1));
        passed++;
    }

    private static void invalid(String url) {
        try {
            Endpoint.normalize(url);
            throw new AssertionError("Unexpected URL acceptance");
        } catch (IllegalArgumentException expected) { passed++; }
    }

    public static void main(String[] args) throws Exception {
        String lan = "https://nas.local/", mobile = "https://100.64.10.100/";
        test(Endpoint.normalize(" NAS.Local ").equals(lan));
        test(Endpoint.normalize("HTTPS://NAS.LOCAL:443/#/").equals(lan));
        test(Endpoint.normalize("http://server:80").equals("http://server/"));
        test(Endpoint.normalize("http://server:8080/index.html").equals("http://server:8080/"));
        test(Endpoint.normalize("[2001:db8::1]:9090").equals("https://[2001:db8::1]:9090/"));
        test(Endpoint.normalize(mobile).equals(mobile));
        for (String value : new String[] {"", " ", "https://", "ftp://server", "file:///test", "data:x",
                "https://user@server/", "https://user:other@server/", "server:/", "host:0", "host:65536",
                "host?value=x", "host#fragment", "host/path", "nas.local\\test", "host:test", "http://host//",
                "https://host:90/../", "javascript:alert(0)", "http://some host/"}) invalid(value);
        test(Endpoint.useMobile("auto", false, true));
        test(!Endpoint.useMobile("auto", true, true));
        test(!Endpoint.useMobile("auto", true, false));
        test(!Endpoint.useMobile("auto", false, false));
        test(Endpoint.useMobile("mobile", true, false));
        test(!Endpoint.useMobile("wifi", false, true));
        test(Endpoint.pair(lan, mobile, lan, mobile));
        test(Endpoint.pair(mobile, lan, lan, mobile));
        test(!Endpoint.pair(lan, lan, lan, mobile));
        test(!Endpoint.pair(lan, "https://other/", lan, mobile));
        test(!Endpoint.pair(lan, "https://100.64.10.100:8443/", lan, mobile));
        test(!Endpoint.pair(lan, "http://server/", lan, "http://server/"));
        test(Endpoint.isPage(lan, lan + "#/files?path=%2FDATA"));
        test(!Endpoint.isPage(lan, lan + "js/application.html"));
        test(!Endpoint.sameOrigin(lan,"https://nas.local:8080/"));
        test(!Endpoint.sameOrigin(lan,"https://nas.local.example.org/"));
        test(!Endpoint.sameOrigin(lan,"https://nas.local@example.org/"));
        test(Endpoint.isHttp(lan + "v3/file?path=one%20file"));
        test(!Endpoint.isHttp("intent://arbitrary"));
        test(!Endpoint.isHttp("javascript:alert(0)"));
        test(!Endpoint.isHttp("http://user@server/"));
        for (String name : new String[]{"", ".", "..", "a/b", "a\\b", "a\0b"}) test(!Endpoint.filePart(name));
        for (String name : new String[]{"Fotos 2026", "Ärger #1.png", ".daten"}) test(Endpoint.filePart(name));
        test(Password.delayMillis(0) == 0 && Password.delayMillis(4) == 0);
        test(Password.delayMillis(5) == 1000 && Password.delayMillis(12) == 64000);
        byte[] salt = new byte[24];
        new SecureRandom().nextBytes(salt);
        char[] first = java.util.UUID.randomUUID().toString().toCharArray(), second = first.clone();
        char[] other = first.clone();
        other[0] = 'ö';
        byte[] one = Password.derive(first, salt);
        test(Arrays.equals(first, new char[first.length]));
        test(MessageDigest.isEqual(one, Password.derive(second, salt)));
        test(!MessageDigest.isEqual(one, Password.derive(other, salt)));
        System.out.println(passed + " local checks passed");
    }
}
