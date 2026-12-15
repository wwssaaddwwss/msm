package org.wwss.msm.process;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the user-provided Java used to run game servers. msm itself ships as
 * a native executable and never downloads a JRE; it only detects and checks.
 * Candidate order: configured javaPaths (per-server first, then global),
 * "java" on PATH, then JAVA_HOME. A configured path that does not probe
 * as a working Java falls through to the next candidate.
 */
public final class JavaDetector {
    public record JavaInfo(String command, int majorVersion, String versionOutput) {
    }

    private static final Pattern VERSION_PATTERN = Pattern.compile("version \"([^\"]+)\"");

    private JavaDetector() {
    }

    public static Optional<JavaInfo> detect(String... configuredJavaPaths) {
        List<String> candidates = new ArrayList<>();
        if (configuredJavaPaths != null) {
            for (String configured : configuredJavaPaths) {
                if (configured != null && !configured.isBlank()
                        && !candidates.contains(configured.trim())) {
                    candidates.add(configured.trim());
                }
            }
        }
        candidates.add(isWindows() ? "java.exe" : "java");
        String javaHome = System.getenv("JAVA_HOME");
        if (javaHome != null && !javaHome.isBlank()) {
            Path java = Paths.get(javaHome, "bin", isWindows() ? "java.exe" : "java");
            candidates.add(java.toString());
        }
        for (String candidate : candidates) {
            Optional<JavaInfo> info = probe(candidate);
            if (info.isPresent()) {
                return info;
            }
        }
        return Optional.empty();
    }

    static Optional<JavaInfo> probe(String command) {
        try {
            Process process = new ProcessBuilder(command, "-version")
                    .redirectErrorStream(true)
                    .start();
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                }
            }
            if (process.waitFor() != 0) {
                return Optional.empty();
            }
            return parseMajorVersion(output.toString())
                    .stream()
                    .mapToObj(major -> new JavaInfo(command, major, output.toString().strip()))
                    .findFirst();
        } catch (IOException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    /** Parses the major version out of `java -version` output (both 1.8 and 21 styles). */
    public static java.util.OptionalInt parseMajorVersion(String versionOutput) {
        if (versionOutput == null) {
            return java.util.OptionalInt.empty();
        }
        Matcher m = VERSION_PATTERN.matcher(versionOutput);
        if (!m.find()) {
            return java.util.OptionalInt.empty();
        }
        String version = m.group(1);
        String[] parts = version.split("[-+]")[0].split("[._]");
        try {
            int first = Integer.parseInt(parts[0]);
            if (first == 1 && parts.length > 1) {
                return java.util.OptionalInt.of(Integer.parseInt(parts[1]));
            }
            return java.util.OptionalInt.of(first);
        } catch (NumberFormatException e) {
            return java.util.OptionalInt.empty();
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }
}
