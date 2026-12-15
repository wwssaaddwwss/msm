package org.wwss.msm.shim;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.wwss.msm.core.AppPaths;
import org.wwss.msm.core.ConfigStore;
import org.wwss.msm.core.MsmListener;
import org.wwss.msm.core.RestartPolicy;
import org.wwss.msm.core.ServerConfig;
import org.wwss.msm.core.ServerLauncher;
import org.wwss.msm.core.ServerState;
import org.wwss.msm.process.ServerProcess;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Per-server shim daemon: the same msm program started in hidden
 * {@code --shim <serverId>} mode. It owns the game-server child process,
 * its log buffer/file, the state machine and auto-restart supervision, and
 * serves them over a line-delimited JSON protocol on an ephemeral
 * 127.0.0.1 port (see README "Shim protocol").
 *
 * The shim is detached from the manager: quitting the terminal manager
 * leaves shim + game server running, and any later manager (or the future
 * web backend) rediscovers it through {@code Servers/<id>/shim.json} and
 * connects to the port recorded there. The shim exits when it receives a
 * {@code stop}/{@code kill} request, deleting shim.json on the way out.
 * If the game crashes and auto-restart gives up (or is disabled), the shim
 * stays alive reporting CRASHED so status/log remain available until a
 * client stops it or starts the server again.
 */
public class ShimServer {
    public static final int PROTOCOL_VERSION = 1;

    private final AppPaths paths;
    private final int serverId;
    private final String token = newToken();
    private final ServerProcess process;
    private final Set<ClientConn> clients = new CopyOnWriteArraySet<>();
    private final ScheduledExecutorService scheduler;

    private volatile int restartAttempts;
    private volatile boolean manualStop;
    private volatile boolean exiting;
    private volatile String lastError;
    private ScheduledFuture<?> pendingRestart;
    private ServerSocket serverSocket;
    private FileChannel lockChannel;
    private FileLock lock;

    public ShimServer(AppPaths paths, int serverId) {
        this.paths = paths;
        this.serverId = serverId;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "msm-shim-restart-" + serverId);
            thread.setDaemon(true);
            return thread;
        });
        Path logFile = paths.serverDir(serverId).resolve("msm.log");
        this.process = new ServerProcess(serverId, logFile, new MsmListener() {
            @Override
            public void onLog(int id, String line) {
                JsonObject event = event("log");
                event.addProperty("line", line);
                broadcast(event);
            }

            @Override
            public void onStateChange(int id, ServerState state) {
                JsonObject event = event("state");
                event.addProperty("state", state.name());
                broadcast(event);
                if (state == ServerState.CRASHED) {
                    maybeAutoRestart();
                }
            }
        });
    }

    /**
     * Binds the loopback port, publishes shim.json and serves until a
     * stop/kill request arrives. Returns false when another shim already
     * owns this server (lock held), in which case this process should exit
     * quietly and let clients use the existing shim.
     */
    public boolean run() throws IOException {
        Files.createDirectories(paths.serverDir(serverId));
        lockChannel = FileChannel.open(ShimFiles.lockFile(paths, serverId),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        lock = lockChannel.tryLock();
        if (lock == null) {
            System.out.println("[shim] server " + serverId + " already has a shim; exiting");
            lockChannel.close();
            return false;
        }
        serverSocket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        ShimInfo info = new ShimInfo(serverId, ProcessHandle.current().pid(),
                serverSocket.getLocalPort(), token, System.currentTimeMillis());
        ShimFiles.write(paths, info);
        System.out.println("[shim] server " + serverId + " listening on 127.0.0.1:"
                + info.getPort() + " (pid " + info.getPid() + ")");
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            // SIGTERM / console close: do not orphan a half-written
            // discovery file. The game server is a child process; on
            // POSIX it gets reparented, on Windows it keeps running.
            ShimFiles.delete(paths, serverId);
        }, "msm-shim-cleanup"));
        try {
            while (!exiting) {
                Socket socket;
                try {
                    socket = serverSocket.accept();
                } catch (IOException e) {
                    if (exiting) {
                        break;
                    }
                    throw e;
                }
                ClientConn conn = new ClientConn(socket);
                clients.add(conn);
                Thread thread = new Thread(conn, "msm-shim-client-" + serverId);
                thread.setDaemon(true);
                thread.start();
            }
        } finally {
            cleanup();
        }
        return true;
    }

    private void cleanup() {
        ShimFiles.delete(paths, serverId);
        scheduler.shutdownNow();
        for (ClientConn conn : clients) {
            conn.closeQuietly();
        }
        try {
            if (serverSocket != null) {
                serverSocket.close();
            }
        } catch (IOException ignored) {
        }
        try {
            if (lock != null) {
                lock.release();
            }
            if (lockChannel != null) {
                lockChannel.close();
            }
        } catch (IOException ignored) {
        }
    }

    /** Asks the accept loop to end after the current request is answered. */
    private void requestExit() {
        exiting = true;
        try {
            if (serverSocket != null) {
                serverSocket.close();
            }
        } catch (IOException ignored) {
        }
    }

    // ---- game server lifecycle (runs in the shim, not the manager) ----

    private synchronized void startGame(boolean manual) throws IOException {
        if (process.isAlive()) {
            throw new IllegalStateException("Server " + serverId + " is already running");
        }
        if (manual) {
            manualStop = false;
            cancelPendingRestart();
            restartAttempts = 0;
        }
        // Reload config so msm.json edits apply on (re)start without
        // needing to restart the shim.
        ConfigStore store = new ConfigStore(paths);
        store.load();
        ServerConfig server = store.findById(serverId);
        if (server == null) {
            throw new IllegalArgumentException("No server with id " + serverId);
        }
        List<String> command;
        try {
            command = ServerLauncher.prepareCommand(paths, store, server);
        } catch (IOException | RuntimeException e) {
            lastError = e.getMessage();
            throw e;
        }
        lastError = null;
        process.start(command, paths.serverDir(serverId));
    }

    private synchronized void stopGame(boolean kill) throws IOException, InterruptedException {
        manualStop = true;
        cancelPendingRestart();
        if (kill) {
            process.kill();
        } else {
            ConfigStore store = new ConfigStore(paths);
            store.load();
            ServerConfig server = store.findById(serverId);
            long timeout = server != null
                    ? server.effectiveStopTimeoutSec(store.global())
                    : store.global().effectiveDefaultStopTimeoutSec();
            process.stop(timeout);
        }
    }

    private void maybeAutoRestart() {
        if (exiting || manualStop) {
            return;
        }
        ServerConfig server;
        try {
            ConfigStore store = new ConfigStore(paths);
            store.load();
            server = store.findById(serverId);
        } catch (IOException e) {
            return;
        }
        if (server == null || !server.isAutoRestart()) {
            return;
        }
        int max = Math.max(0, server.getMaxRestartAttempts());
        if (!RestartPolicy.shouldAutoRestart(server, restartAttempts, manualStop)) {
            if (max > 0 && restartAttempts >= max) {
                process.appendLog("[msm] server " + serverId
                        + " crashed again; auto-restart limit (" + max + ") reached, giving up");
                broadcastAutoRestart(restartAttempts + 1, max, 0);
            }
            return;
        }
        int attempt = restartAttempts + 1;
        restartAttempts = attempt;
        int delay = RestartPolicy.delaySec(server);
        process.appendLog("[msm] server " + serverId + " crashed; auto-restart "
                + attempt + "/" + max + " in " + delay + "s");
        broadcastAutoRestart(attempt, max, delay);
        pendingRestart = scheduler.schedule(() -> {
            if (exiting || manualStop) {
                return;
            }
            try {
                startGame(false);
            } catch (Exception e) {
                process.appendLog("[msm] auto-restart of server " + serverId
                        + " failed: " + e.getMessage());
                // A failed relaunch counts as another crash for the cap.
                maybeAutoRestart();
            }
        }, delay, TimeUnit.SECONDS);
    }

    private synchronized void cancelPendingRestart() {
        if (pendingRestart != null) {
            pendingRestart.cancel(false);
            pendingRestart = null;
        }
    }

    private void broadcastAutoRestart(int attempt, int max, int delaySec) {
        JsonObject event = event("autoRestart");
        event.addProperty("attempt", attempt);
        event.addProperty("maxAttempts", max);
        event.addProperty("delaySec", delaySec);
        broadcast(event);
    }

    // ---- protocol ----

    private JsonObject event(String kind) {
        JsonObject event = new JsonObject();
        event.addProperty("type", "event");
        event.addProperty("event", kind);
        event.addProperty("serverId", serverId);
        return event;
    }

    private void broadcast(JsonObject event) {
        for (ClientConn conn : clients) {
            if (conn.subscribed) {
                conn.send(event);
            }
        }
    }

    private JsonObject statusJson() {
        JsonObject status = new JsonObject();
        status.addProperty("serverId", serverId);
        status.addProperty("state", process.state().name());
        status.addProperty("shimPid", ProcessHandle.current().pid());
        Long gamePid = process.pid();
        if (gamePid != null) {
            status.addProperty("gamePid", gamePid);
        }
        if (process.exitCode() != null) {
            status.addProperty("exitCode", process.exitCode());
        }
        status.addProperty("restartAttempts", restartAttempts);
        if (lastError != null) {
            status.addProperty("lastError", lastError);
        }
        return status;
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private boolean tokenMatches(String presented) {
        return presented != null && MessageDigest.isEqual(
                token.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }

    /** One connected client; requests and subscribed events share the line. */
    private class ClientConn implements Runnable {
        private final Socket socket;
        private BufferedWriter writer;
        private volatile boolean subscribed;
        private volatile boolean open = true;

        ClientConn(Socket socket) {
            this.socket = socket;
        }

        @Override
        public void run() {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.UTF_8))) {
                writer = new BufferedWriter(new OutputStreamWriter(
                        socket.getOutputStream(), StandardCharsets.UTF_8));
                String line;
                boolean greeted = false;
                while (open && (line = reader.readLine()) != null) {
                    JsonObject request;
                    try {
                        request = JsonParser.parseString(line).getAsJsonObject();
                    } catch (Exception e) {
                        send(error(0, "malformed JSON"));
                        continue;
                    }
                    long id = request.has("id") ? request.get("id").getAsLong() : 0;
                    String type = request.has("type") ? request.get("type").getAsString() : "";
                    if (!greeted) {
                        String presented = request.has("token")
                                ? request.get("token").getAsString() : null;
                        if (!"hello".equals(type) || !tokenMatches(presented)) {
                            send(error(id, "unauthorized"));
                            return;
                        }
                        greeted = true;
                        JsonObject hello = ok(id, "hello");
                        hello.addProperty("serverId", serverId);
                        hello.addProperty("protocol", PROTOCOL_VERSION);
                        send(hello);
                        continue;
                    }
                    if (!handle(id, type, request)) {
                        return; // stop/kill answered; shim is exiting
                    }
                }
            } catch (IOException ignored) {
                // Client went away; other listeners are unaffected.
            } finally {
                open = false;
                clients.remove(this);
                closeQuietly();
            }
        }

        /** Returns false when the shim should exit after this request. */
        private boolean handle(long id, String type, JsonObject request) {
            try {
                switch (type) {
                    case "status" -> {
                        JsonObject response = ok(id, "status");
                        response.add("status", statusJson());
                        send(response);
                    }
                    case "recentLog" -> {
                        int lines = request.has("lines")
                                ? request.get("lines").getAsInt() : 50;
                        JsonArray array = new JsonArray();
                        process.recentLog(Math.max(0, lines)).forEach(array::add);
                        JsonObject response = ok(id, "recentLog");
                        response.add("lines", array);
                        send(response);
                    }
                    case "send" -> {
                        String command = request.has("command")
                                ? request.get("command").getAsString() : "";
                        process.sendCommand(command);
                        send(ok(id, "send"));
                    }
                    case "start" -> {
                        startGame(true);
                        JsonObject response = ok(id, "start");
                        response.add("status", statusJson());
                        send(response);
                    }
                    case "restart" -> {
                        stopGame(false);
                        startGame(true);
                        JsonObject response = ok(id, "restart");
                        response.add("status", statusJson());
                        send(response);
                    }
                    case "subscribe" -> {
                        subscribed = true;
                        JsonObject response = ok(id, "subscribe");
                        response.add("status", statusJson());
                        send(response);
                    }
                    case "stop", "kill" -> {
                        stopGame("kill".equals(type));
                        JsonObject response = ok(id, type);
                        response.add("status", statusJson());
                        send(response);
                        // Answer first, then exit: deleting shim.json and
                        // closing the port is how clients see we are gone.
                        Thread exit = new Thread(ShimServer.this::requestExit,
                                "msm-shim-exit-" + serverId);
                        exit.setDaemon(true);
                        exit.start();
                        return false;
                    }
                    default -> send(error(id, "unknown request type: " + type));
                }
            } catch (Exception e) {
                send(error(id, e.getMessage() != null ? e.getMessage() : e.toString()));
            }
            return true;
        }

        private JsonObject ok(long id, String type) {
            JsonObject response = new JsonObject();
            response.addProperty("id", id);
            response.addProperty("type", type);
            response.addProperty("ok", true);
            return response;
        }

        private JsonObject error(long id, String message) {
            JsonObject response = new JsonObject();
            response.addProperty("id", id);
            response.addProperty("type", "error");
            response.addProperty("ok", false);
            response.addProperty("error", message);
            return response;
        }

        synchronized void send(JsonObject message) {
            if (!open || writer == null) {
                return;
            }
            try {
                writer.write(new Gson().toJson(message));
                writer.newLine();
                writer.flush();
            } catch (IOException e) {
                open = false;
                closeQuietly();
            }
        }

        void closeQuietly() {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }
}
