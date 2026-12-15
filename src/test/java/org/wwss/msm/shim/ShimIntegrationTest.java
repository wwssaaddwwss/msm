package org.wwss.msm.shim;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.wwss.msm.core.AppPaths;
import org.wwss.msm.core.MsmListener;
import org.wwss.msm.core.ServerConfig;
import org.wwss.msm.core.ServerManager;
import org.wwss.msm.core.ServerState;
import org.wwss.msm.core.ServerType;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end shim tests with a fake "java" game server: the shim is a real
 * detached subprocess, so these cover spawn, discovery via shim.json,
 * manager restart rediscovery, multi-listener events, token auth and
 * stale-file cleanup.
 */
class ShimIntegrationTest {
    @TempDir
    Path tempDir;

    private final List<ServerManager> managers = new ArrayList<>();

    @AfterEach
    void stopEverything() throws Exception {
        for (ServerManager manager : managers) {
            try {
                manager.stopAllServers(null);
            } catch (Exception ignored) {
            }
            manager.shutdown();
        }
        managers.clear();
    }

    private ServerManager newManager() throws Exception {
        ServerManager manager = new ServerManager(new AppPaths(tempDir));
        manager.load();
        managers.add(manager);
        return manager;
    }

    /** Registers one fake server; returns its id. */
    private int registerFakeServer(ServerManager manager) throws Exception {
        Assumptions.assumeFalse(System.getProperty("os.name", "").toLowerCase().contains("win"),
                "fake java script needs a POSIX shell");
        Path fakeJava = tempDir.resolve("fake-java.sh");
        Files.writeString(fakeJava, "#!/bin/sh\n"
                + "if [ \"$1\" = \"-version\" ]; then\n"
                + "  echo 'openjdk version \"21.0.1\" 2023-10-17' >&2\n"
                + "  exit 0\n"
                + "fi\n"
                + "echo '[Server thread/INFO]: Done (1.0s)! For help, type \"help\"'\n"
                + "while IFS= read -r line; do\n"
                + "  if [ \"$line\" = \"stop\" ]; then echo stopping; exit 0; fi\n"
                + "  echo \"got: $line\"\n"
                + "done\n");
        assertTrue(fakeJava.toFile().setExecutable(true));
        manager.store().global().setJavaPath(fakeJava.toString());
        manager.store().update();
        ServerConfig added = manager.store().add(new ServerConfig(
                "fake", ServerType.VANILLA, "1.21.11", null, null, 25565));
        Path dir = manager.paths().serverDir(added.getId());
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("server.jar"), "fake");
        Files.writeString(dir.resolve("eula.txt"), "eula=true\n");
        return added.getId();
    }

    @Test
    void serverSurvivesManagerRestartAndIsRediscovered() throws Exception {
        ServerManager first = newManager();
        int id = registerFakeServer(first);
        first.startServer(id);
        waitFor(() -> first.stateOf(id) == ServerState.RUNNING);
        assertTrue(Files.exists(ShimFiles.infoFile(first.paths(), id)),
                "shim.json published");

        // Manager exits: disconnect only, shim + game keep running.
        first.shutdown();
        managers.remove(first);
        assertTrue(Files.exists(ShimFiles.infoFile(first.paths(), id)),
                "shim.json remains after manager exit");

        ServerManager second = newManager();
        assertEquals(ServerState.RUNNING, second.stateOf(id),
                "new manager rediscovers the running server");
        assertTrue(second.runningIds().contains(id));
        assertTrue(second.recentLog(id, 50).stream().anyMatch(l -> l.contains("Done (")),
                "attach log available after rediscovery");

        List<String> heard = new CopyOnWriteArrayList<>();
        second.addListener(new MsmListener() {
            @Override
            public void onLog(int serverId, String line) {
                heard.add(line);
            }
        });
        second.sendCommand(id, "say hello");
        waitFor(() -> heard.stream().anyMatch(l -> l.equals("got: say hello")));

        second.stopServer(id);
        waitFor(() -> !Files.exists(ShimFiles.infoFile(second.paths(), id)));
        assertEquals(ServerState.STOPPED, second.stateOf(id));
    }

    @Test
    void wrongTokenIsRejected() throws Exception {
        ServerManager manager = newManager();
        int id = registerFakeServer(manager);
        manager.startServer(id);
        waitFor(() -> manager.stateOf(id) == ServerState.RUNNING);
        ShimInfo info = ShimFiles.read(manager.paths(), id).orElseThrow();

        try (Socket socket = new Socket("127.0.0.1", info.getPort())) {
            socket.setSoTimeout(5_000);
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                    socket.getOutputStream(), StandardCharsets.UTF_8));
            BufferedReader reader = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.UTF_8));
            writer.write("{\"id\":1,\"type\":\"hello\",\"token\":\"wrong-token\"}\n");
            writer.flush();
            JsonObject response = JsonParser.parseString(reader.readLine()).getAsJsonObject();
            assertFalse(response.get("ok").getAsBoolean(), "wrong token must be rejected");
        }
        // The real client is unaffected.
        assertEquals(ServerState.RUNNING, manager.stateOf(id));
    }

    @Test
    void staleShimJsonIsCleanedUp() throws Exception {
        ServerManager manager = newManager();
        int id = registerFakeServer(manager);
        int closedPort;
        try (ServerSocket probe = new ServerSocket(0)) {
            closedPort = probe.getLocalPort();
        }
        ShimFiles.write(manager.paths(),
                new ShimInfo(id, 999_999, closedPort, "stale-token", 1L));
        assertTrue(Files.exists(ShimFiles.infoFile(manager.paths(), id)));

        assertEquals(ServerState.STOPPED, manager.stateOf(id));
        assertFalse(Files.exists(ShimFiles.infoFile(manager.paths(), id)),
                "stale shim.json removed");
    }

    @Test
    void twoSubscribersBothReceiveEvents() throws Exception {
        ServerManager manager = newManager();
        int id = registerFakeServer(manager);
        List<String> managerHeard = new CopyOnWriteArrayList<>();
        manager.addListener(new MsmListener() {
            @Override
            public void onLog(int serverId, String line) {
                managerHeard.add(line);
            }
        });
        manager.startServer(id);
        waitFor(() -> manager.stateOf(id) == ServerState.RUNNING);
        ShimInfo info = ShimFiles.read(manager.paths(), id).orElseThrow();

        // Second, independent client (the future web backend's seat).
        try (Socket socket = new Socket("127.0.0.1", info.getPort())) {
            socket.setSoTimeout(10_000);
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                    socket.getOutputStream(), StandardCharsets.UTF_8));
            BufferedReader reader = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.UTF_8));
            writer.write("{\"id\":1,\"type\":\"hello\",\"token\":\"" + info.getToken() + "\"}\n");
            writer.write("{\"id\":2,\"type\":\"subscribe\"}\n");
            writer.flush();
            // hello + subscribe responses
            assertTrue(JsonParser.parseString(reader.readLine())
                    .getAsJsonObject().get("ok").getAsBoolean());
            assertTrue(JsonParser.parseString(reader.readLine())
                    .getAsJsonObject().get("ok").getAsBoolean());

            manager.sendCommand(id, "say both");
            boolean secondHeard = false;
            String line;
            while ((line = reader.readLine()) != null) {
                JsonObject message = JsonParser.parseString(line).getAsJsonObject();
                if ("event".equals(message.get("type").getAsString())
                        && message.has("line")
                        && message.get("line").getAsString().equals("got: say both")) {
                    secondHeard = true;
                    break;
                }
            }
            assertTrue(secondHeard, "second subscriber receives the log event");
        }
        waitFor(() -> managerHeard.stream().anyMatch(l -> l.equals("got: say both")));
    }

    private static void waitFor(Check condition) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        while (!condition.test()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("condition not met within 20s");
            }
            Thread.sleep(50);
        }
    }

    @FunctionalInterface
    private interface Check {
        boolean test() throws Exception;
    }
}
