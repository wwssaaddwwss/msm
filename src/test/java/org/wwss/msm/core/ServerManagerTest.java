package org.wwss.msm.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerManagerTest {
    @TempDir
    Path tempDir;

    @Test
    void addRejectsPortConflictBeforeDownloading() throws Exception {
        ServerManager manager = new ServerManager(new AppPaths(tempDir));
        manager.load();
        manager.store().add(new ServerConfig("existing", ServerType.VANILLA, "1.21.11",
                null, null, 25565));
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () ->
                manager.addServer("dupe", ServerType.VANILLA, "1.21.11",
                        null, null, 25565, true, null));
        assertTrue(error.getMessage().contains("25565"));
    }

    @Test
    void addRequiresEulaAcceptance() throws Exception {
        ServerManager manager = new ServerManager(new AppPaths(tempDir));
        manager.load();
        assertThrows(IllegalArgumentException.class, () ->
                manager.addServer("nope", ServerType.VANILLA, "1.21.11",
                        null, null, 25565, false, null));
    }
}
