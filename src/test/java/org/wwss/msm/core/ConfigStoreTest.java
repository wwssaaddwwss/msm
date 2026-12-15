package org.wwss.msm.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigStoreTest {
    @TempDir
    Path tempDir;

    @Test
    void createsDefaultConfigAndRoundTrips() throws Exception {
        AppPaths paths = new AppPaths(tempDir);
        ConfigStore store = new ConfigStore(paths);
        store.load();
        assertTrue(Files.exists(paths.configFile()));
        assertEquals(1024, store.global().getDefaultMinMemoryMb());

        ServerConfig added = store.add(new ServerConfig(
                "survival", ServerType.FABRIC, "1.21.11", null, 8192, 25566));
        assertEquals(1, added.getId());

        // A fresh store over the same directory sees the same data and indexes.
        ConfigStore reloaded = new ConfigStore(paths);
        reloaded.load();
        ServerConfig found = reloaded.findById(1);
        assertEquals("survival", found.getName());
        assertEquals(ServerType.FABRIC, found.getType());
        assertEquals("1.21.11", found.getVersion());
        assertNull(found.getMinMemoryMb());
        assertEquals(1024, found.effectiveMinMemoryMb(reloaded.global()));
        assertEquals(8192, found.effectiveMaxMemoryMb(reloaded.global()));
        assertEquals(1, reloaded.findByName("survival").size());

        // Ids are never reused, even after removal and reload.
        assertTrue(reloaded.remove(1));
        ConfigStore again = new ConfigStore(paths);
        again.load();
        ServerConfig second = again.add(new ServerConfig(
                "creative", ServerType.VANILLA, "latest", 512, 2048, 25565));
        assertEquals(2, second.getId());
    }

    @Test
    void newModelFieldsRoundTrip() throws Exception {
        AppPaths paths = new AppPaths(tempDir);
        ConfigStore store = new ConfigStore(paths);
        store.load();
        store.global().setDefaultStopTimeoutSec(45);

        ServerConfig server = new ServerConfig(
                "modded", ServerType.FABRIC, "1.21.11", 2048, 8192, 25567);
        server.setJavaPath("/opt/java21/bin/java");
        server.setJvmArgs(List.of("-XX:+UseG1GC", "-Dfoo=bar"));
        server.setServerArgs(List.of("--bonusChest"));
        server.setAutoStart(true);
        server.setAutoRestart(true);
        server.setMaxRestartAttempts(5);
        server.setRestartDelaySec(9);
        server.setStopTimeoutSec(12);
        server.setLoaderVersion("0.16.14");
        server.setProperties(Map.of("motd", "hello", "max-players", "42"));
        server.setCreatedAt(1_700_000_000_000L);
        store.add(server);
        store.update();

        ConfigStore reloaded = new ConfigStore(paths);
        reloaded.load();
        ServerConfig found = reloaded.findById(1);
        assertEquals("/opt/java21/bin/java", found.getJavaPath());
        assertEquals(List.of("-XX:+UseG1GC", "-Dfoo=bar"), found.getJvmArgs());
        assertEquals(List.of("--bonusChest"), found.getServerArgs());
        assertTrue(found.isAutoStart());
        assertTrue(found.isAutoRestart());
        assertEquals(5, found.getMaxRestartAttempts());
        assertEquals(9, found.getRestartDelaySec());
        assertEquals(12, found.getStopTimeoutSec());
        assertEquals(12, found.effectiveStopTimeoutSec(reloaded.global()));
        assertEquals("0.16.14", found.getLoaderVersion());
        assertEquals(Map.of("motd", "hello", "max-players", "42"), found.getProperties());
        assertEquals(1_700_000_000_000L, found.getCreatedAt());
        assertEquals(45, reloaded.global().getDefaultStopTimeoutSec());
    }

    @Test
    void oldFormatJsonStillLoadsWithDefaults() throws Exception {
        AppPaths paths = new AppPaths(tempDir);
        Files.createDirectories(tempDir);
        // Exactly the shape written before the model expansion: no new fields.
        Files.writeString(paths.configFile(), """
                {
                  "global": {
                    "defaultMinMemoryMb": 1024,
                    "defaultMaxMemoryMb": 4096,
                    "nextId": 2
                  },
                  "servers": [
                    {
                      "id": 1,
                      "name": "old",
                      "type": "VANILLA",
                      "version": "1.21.11",
                      "port": 25565
                    }
                  ]
                }
                """);
        ConfigStore store = new ConfigStore(paths);
        store.load();
        ServerConfig found = store.findById(1);
        assertEquals("old", found.getName());
        assertNull(found.getJavaPath());
        assertTrue(found.getJvmArgs().isEmpty());
        assertTrue(found.getServerArgs().isEmpty());
        assertFalse(found.isAutoStart());
        assertFalse(found.isAutoRestart());
        assertEquals(ServerConfig.DEFAULT_MAX_RESTART_ATTEMPTS, found.getMaxRestartAttempts());
        assertEquals(ServerConfig.DEFAULT_RESTART_DELAY_SEC, found.getRestartDelaySec());
        assertNull(found.getStopTimeoutSec());
        assertNull(found.getLoaderVersion());
        assertTrue(found.getProperties().isEmpty());
        assertEquals(0, found.getCreatedAt());
        assertEquals(GlobalConfig.DEFAULT_STOP_TIMEOUT_SEC,
                store.global().getDefaultStopTimeoutSec());
        assertEquals(GlobalConfig.DEFAULT_STOP_TIMEOUT_SEC,
                found.effectiveStopTimeoutSec(store.global()));

        // Saving the upgraded config and reloading it must also work.
        store.update();
        ConfigStore reloaded = new ConfigStore(paths);
        reloaded.load();
        assertEquals("old", reloaded.findById(1).getName());
        assertTrue(reloaded.findById(1).getProperties().isEmpty());
    }
}
