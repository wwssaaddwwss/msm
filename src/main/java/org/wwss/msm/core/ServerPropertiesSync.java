package org.wwss.msm.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Syncs manager-owned values into a server's server.properties without
 * taking the file over: existing lines (comments, keys msm does not know
 * about, ordering) are preserved, override keys are replaced in place or
 * appended when missing, and server-port always comes from the model.
 */
public final class ServerPropertiesSync {
    private ServerPropertiesSync() {
    }

    public static void sync(Path file, int port, Map<String, String> overrides) throws IOException {
        Map<String, String> wanted = new LinkedHashMap<>();
        if (overrides != null) {
            wanted.putAll(overrides);
        }
        // The model's port wins over any server-port in the override map.
        wanted.put("server-port", String.valueOf(port));

        List<String> lines = new ArrayList<>();
        if (Files.exists(file)) {
            lines.addAll(Files.readAllLines(file, StandardCharsets.UTF_8));
        }
        for (int i = 0; i < lines.size(); i++) {
            String key = keyOf(lines.get(i));
            if (key != null && wanted.containsKey(key)) {
                lines.set(i, key + "=" + wanted.remove(key));
            }
        }
        for (Map.Entry<String, String> entry : wanted.entrySet()) {
            lines.add(entry.getKey() + "=" + entry.getValue());
        }
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    /** The key of a "key=value" line, or null for comments/blank/malformed lines. */
    static String keyOf(String line) {
        String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
            return null;
        }
        int eq = trimmed.indexOf('=');
        int colon = trimmed.indexOf(':');
        int sep = eq >= 0 && colon >= 0 ? Math.min(eq, colon) : Math.max(eq, colon);
        if (sep <= 0) {
            return null;
        }
        return trimmed.substring(0, sep).trim();
    }
}
