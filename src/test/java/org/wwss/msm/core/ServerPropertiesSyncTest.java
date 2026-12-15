package org.wwss.msm.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerPropertiesSyncTest {
    @TempDir
    Path tempDir;

    @Test
    void overridesReplaceInPlaceAndPreserveOtherKeys() throws Exception {
        Path file = tempDir.resolve("server.properties");
        Files.write(file, List.of(
                "#Minecraft server properties",
                "motd=A Minecraft Server",
                "server-port=25565",
                "difficulty=hard",
                "view-distance=10"));

        Map<String, String> overrides = new LinkedHashMap<>();
        overrides.put("motd", "hello msm");
        overrides.put("max-players", "42");
        overrides.put("server-port", "11111"); // must lose to the model port
        ServerPropertiesSync.sync(file, 25570, overrides);

        List<String> lines = Files.readAllLines(file);
        assertEquals(List.of(
                "#Minecraft server properties",
                "motd=hello msm",
                "server-port=25570",
                "difficulty=hard",
                "view-distance=10",
                "max-players=42"), lines);
    }

    @Test
    void createsFileWhenMissing() throws Exception {
        Path file = tempDir.resolve("sub/server.properties");
        ServerPropertiesSync.sync(file, 25565, Map.of("online-mode", "false"));
        String content = Files.readString(file);
        assertTrue(content.contains("online-mode=false"));
        assertTrue(content.contains("server-port=25565"));
    }
}
