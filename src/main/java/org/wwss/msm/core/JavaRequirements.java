package org.wwss.msm.core;

import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Maps a Minecraft version to the minimum Java major version it needs. */
public final class JavaRequirements {
    private static final Pattern VERSION = Pattern.compile("^(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?");

    private JavaRequirements() {
    }

    public static OptionalInt requiredJava(String mcVersion) {
        if (mcVersion == null) {
            return OptionalInt.empty();
        }
        Matcher m = VERSION.matcher(mcVersion.trim());
        if (!m.find()) {
            return OptionalInt.empty();
        }
        int major = Integer.parseInt(m.group(1));
        int minor = m.group(2) != null ? Integer.parseInt(m.group(2)) : 0;
        int patch = m.group(3) != null ? Integer.parseInt(m.group(3)) : 0;

        if (major >= 26) {
            // 26.x line (e.g. 26.1). Java 25 is the expected requirement;
            // not yet confirmed against an official Mojang statement.
            return OptionalInt.of(25);
        }
        if (major != 1) {
            return OptionalInt.empty();
        }
        if (minor >= 21 || (minor == 20 && patch >= 5)) {
            return OptionalInt.of(21);
        }
        if (minor >= 18) {
            return OptionalInt.of(17);
        }
        if (minor == 17) {
            return OptionalInt.of(16);
        }
        return OptionalInt.of(8);
    }
}
