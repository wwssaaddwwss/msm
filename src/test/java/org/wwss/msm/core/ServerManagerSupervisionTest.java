package org.wwss.msm.core;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Auto-restart / auto-start wiring against a fake "java" executable, so no
 * real Minecraft server is involved. The fake answers -version like a
 * Java 21 and then behaves as the script body says. Since the shim
 * refactor the game process is owned by a detached shim subprocess, so
 * these tests also exercise manager<->shim communication end to end;
 * cleanup must stopAllServers() because shutdown() now only disconnects.
 */
class ServerManagerSupervisionTest {
    @TempDir
    Path tempDir;

    private Path countFile;

    private ServerManager managerWithFakeJava(String serverBody) throws Exception {
        Assumptions.assumeFalse(System.getProperty("os.name", "").toLowerCase().contains("win"),
                "fake java script needs a POSIX shell");
        countFile = tempDir.resolve("runs.txt");
        Path fakeJava = tempDir.resolve("fake-java.sh");
        Files.writeString(fakeJava, "#!/bin/sh\n"
                + "if [ \"$1\" = \"-version\" ]; then\n"
                + "  echo 'openjdk version \"21.0.1\" 2023-10-17' >&2\n"
                + "  exit 0\n"
                + "fi\n"
                + "echo run >> " + countFile + "\n"
                + serverBody);
        assertTrue(fakeJava.toFile().setExecutable(true));
        ServerManager manager = new ServerManager(new AppPaths(tempDir));
        manager.load();
        manager.store().global().setJavaPath(fakeJava.toString());
        // The shim is a separate process: it reads javaPath from msm.json.
        manager.store().update();
        return manager;
    }

    private ServerConfig register(ServerManager manager, ServerConfig server) throws Exception {
        ServerConfig added = manager.store().add(server);
        Path dir = manager.paths().serverDir(added.getId());
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("server.jar"), "fake");
        Files.writeString(dir.resolve("eula.txt"), "eula=true\n");
        return added;
    }

    private long runs() throws Exception {
        return Files.exists(countFile) ? Files.readAllLines(countFile).size() : 0;
    }

    @Test
    void crashingServerAutoRestartsUpToCapThenGivesUp() throws Exception {
        ServerManager manager = managerWithFakeJava("echo boom\nexit 3\n");
        List<Integer> restartEvents = new CopyOnWriteArrayList<>();
        manager.addListener(new MsmListener() {
            @Override
            public void onAutoRestart(int serverId, int attempt, int maxAttempts, int delaySec) {
                restartEvents.add(attempt);
            }
        });
        ServerConfig server = new ServerConfig("crasher", ServerType.VANILLA, "1.21.11",
                null, null, 25565);
        server.setAutoRestart(true);
        server.setMaxRestartAttempts(2);
        server.setRestartDelaySec(0);
        register(manager, server);

        manager.startServer(server.getId());
        waitFor(() -> runs() == 3); // initial start + 2 auto-restarts
        waitFor(() -> manager.stateOf(server.getId()) == ServerState.CRASHED
                && restartEvents.size() == 3);
        assertEquals(List.of(1, 2, 3), restartEvents); // 3rd event = cap reached
        assertEquals(2, manager.restartAttemptsOf(server.getId()));
        Thread.sleep(600);
        assertEquals(3, runs(), "no further restarts after the cap");
        manager.stopAllServers(null);
        manager.shutdown();
    }

    @Test
    void manualStopDoesNotAutoRestart() throws Exception {
        ServerManager manager = managerWithFakeJava(
                "echo '[Server thread/INFO]: Done (1.0s)! For help, type \"help\"'\n"
                        + "while IFS= read -r line; do\n"
                        + "  if [ \"$line\" = \"stop\" ]; then exit 0; fi\n"
                        + "done\n");
        ServerConfig server = new ServerConfig("manual", ServerType.VANILLA, "1.21.11",
                null, null, 25566);
        server.setAutoRestart(true);
        server.setMaxRestartAttempts(3);
        server.setRestartDelaySec(0);
        register(manager, server);

        manager.startServer(server.getId());
        waitFor(() -> manager.stateOf(server.getId()) == ServerState.RUNNING);
        manager.stopServer(server.getId());
        waitFor(() -> manager.stateOf(server.getId()) == ServerState.STOPPED);
        Thread.sleep(600);
        assertEquals(1, runs(), "manual stop must not trigger auto-restart");
        manager.stopAllServers(null);
        manager.shutdown();
    }

    @Test
    void autoStartServersStartOnDemand() throws Exception {
        ServerManager manager = managerWithFakeJava(
                "echo '[Server thread/INFO]: Done (1.0s)! For help, type \"help\"'\n"
                        + "while IFS= read -r line; do\n"
                        + "  if [ \"$line\" = \"stop\" ]; then exit 0; fi\n"
                        + "done\n");
        ServerConfig auto = new ServerConfig("auto", ServerType.VANILLA, "1.21.11",
                null, null, 25567);
        auto.setAutoStart(true);
        register(manager, auto);
        ServerConfig manual = new ServerConfig("manual", ServerType.VANILLA, "1.21.11",
                null, null, 25568);
        register(manager, manual);

        manager.startAutoStartServers(null);
        waitFor(() -> manager.stateOf(auto.getId()) == ServerState.RUNNING);
        assertEquals(ServerState.STOPPED, manager.stateOf(manual.getId()));
        assertTrue(manager.runningIds().contains(auto.getId()));
        manager.stopAllServers(null);
        manager.shutdown();
    }

    @Test
    void buildCommandIncludesJvmAndServerArgs() {
        ServerConfig server = new ServerConfig("s", ServerType.VANILLA, "1.21.11",
                1024, 4096, 25565);
        server.setJvmArgs(List.of("-XX:+UseG1GC", "-Dfoo=bar"));
        server.setServerArgs(List.of("--bonusChest"));
        List<String> command = ServerManager.buildCommand(
                "java", server, new GlobalConfig(), "server.jar");
        assertEquals(List.of("java", "-Xms1024M", "-Xmx4096M",
                "-XX:+UseG1GC", "-Dfoo=bar",
                "-jar", "server.jar", "nogui", "--bonusChest"), command);
    }

    private static void waitFor(Check condition) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000;
        while (!condition.test()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("condition not met within 15s");
            }
            Thread.sleep(50);
        }
    }

    @FunctionalInterface
    private interface Check {
        boolean test() throws Exception;
    }
}
