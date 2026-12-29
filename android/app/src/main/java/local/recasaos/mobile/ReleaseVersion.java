package local.recasaos.mobile;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only the project's numbered Android releases. A final version follows its betas. */
final class ReleaseVersion implements Comparable<ReleaseVersion> {
    private static final Pattern NAME = Pattern.compile(
            "(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})(?:-beta\\.([1-9][0-9]{0,8}))?");
    final String name;
    private final int[] parts;

    private ReleaseVersion(String name, Matcher m) {
        this.name = name;
        parts = new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                Integer.parseInt(m.group(3)), m.group(4) == null ? Integer.MAX_VALUE : Integer.parseInt(m.group(4))};
    }

    static ReleaseVersion parse(String value) {
        if (value == null) return null;
        Matcher m = NAME.matcher(value);
        return m.matches() ? new ReleaseVersion(value, m) : null;
    }

    String file() { return "ReCasaOS-" + name + ".apk"; }

    @Override public int compareTo(ReleaseVersion that) {
        for (int i = 0; i < parts.length; i++) {
            int difference = Integer.compare(parts[i], that.parts[i]);
            if (difference != 0) return difference;
        }
        return 0;
    }
}
