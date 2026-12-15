package org.wwss.msm.core;

import org.wwss.msm.provider.Downloader;
import org.wwss.msm.provider.FabricProvider;
import org.wwss.msm.provider.ResolvedJar;
import org.wwss.msm.provider.ServerProvider;
import org.wwss.msm.provider.VanillaProvider;
import org.wwss.msm.shim.ShimClient;
import org.wwss.msm.shim.ShimFiles;
import org.wwss.msm.shim.ShimInfo;
import org.wwss.msm.shim.ShimLauncher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * The single API every UI talks to. It owns the config store and the
 * download providers, and pushes log/state events to registered listeners.
 * It knows nothing about the terminal (or a future web UI).
 *
 * Game servers are NOT children of the manager: each running server is
 * owned by a detached per-server shim daemon (see org.wwss.msm.shim) with
 * its own 127.0.0.1 port. The manager is a shim client — start spawns or
 * reconnects to the shim, everything else is a request over that
 * connection, and log/state/auto-restart events arrive on the subscribed
 * connection. Quitting the manager therefore leaves servers running; a
 * later manager rediscovers them via Servers/<id>/shim.json.
 */
public class ServerManager {
    /** Kept for compatibility; the live default is global.defaultStopTimeoutSec. */
    public static final long STOP_TIMEOUT_SECONDS = GlobalConfig.DEFAULT_STOP_TIMEOUT_SEC;

    private final AppPaths paths;
    private final ConfigStore store;
    private final Map<ServerType, ServerProvider> providers = new EnumMap<>(ServerType.class);
    private final List<MsmListener> listeners = new CopyOnWriteArrayList<>();
    private final Map<Integer, ShimClient> clients = new ConcurrentHashMap<>();
    private final Map<Integer, ServerState> cachedStates = new ConcurrentHashMap<>();
    private final Map<Integer, Integer> cachedAttempts = new ConcurrentHashMap<>();
    private volatile boolean disconnecting;

    public ServerManager(AppPaths paths) {
        this.paths = paths;
        this.store = new ConfigStore(paths);
        providers.put(ServerType.VANILLA, new VanillaProvider());
        providers.put(ServerType.FABRIC, new FabricProvider());
    }

    public void load() throws IOException {
        store.load();
    }

    public AppPaths paths() { return paths; }
    public ConfigStore store() { return store; }
    public void addListener(MsmListener listener) { listeners.add(listener); }

    public List<ServerConfig> listServers() {
        return store.servers();
    }

    public ServerConfig getServer(int id) {
        return store.findById(id);
    }

    /**
     * Live state from the server's shim, rediscovering it via shim.json if
     * this manager has not connected yet. No reachable shim = STOPPED (a
     * stale shim.json is cleaned up along the way).
     */
    public ServerState stateOf(int id) {
        ShimClient client = ensureClient(id);
        if (client == null) {
            cachedStates.put(id, ServerState.STOPPED);
            return ServerState.STOPPED;
        }
        try {
            ShimClient.Status status = client.status();
            cacheStatus(status);
            return status.state();
        } catch (IOException e) {
            dropClient(id, client);
            cachedStates.put(id, ServerState.STOPPED);
            return ServerState.STOPPED;
        }
    }

    public List<Integer> runningIds() {
        List<Integer> running = new ArrayList<>();
        for (ServerConfig server : store.servers()) {
            ServerState state = stateOf(server.getId());
            if (state == ServerState.STARTING || state == ServerState.RUNNING
                    || state == ServerState.STOPPING) {
                running.add(server.getId());
            }
        }
        return running;
    }

    /** Connects to every shim left running by an earlier manager. */
    public List<Integer> discoverShims() {
        for (ServerConfig server : store.servers()) {
            ensureClient(server.getId());
        }
        return runningIds();
    }

    /** Auto-restarts performed since the last manual start of this server. */
    public int restartAttemptsOf(int id) {
        ShimClient client = ensureClient(id);
        if (client != null) {
            try {
                ShimClient.Status status = client.status();
                cacheStatus(status);
                return status.restartAttempts();
            } catch (IOException e) {
                dropClient(id, client);
            }
        }
        return cachedAttempts.getOrDefault(id, 0);
    }

    /**
     * Downloads the server jar first (to a temp file); only after the
     * download succeeds is the server registered and the jar moved into
     * Servers/&lt;id&gt;/server.jar. A failed download leaves nothing behind.
     * The stored version is the resolved one (never "latest"), and for
     * Fabric the resolved loader version is stored too. All other new
     * model fields keep their defaults; edit msm.json to change them.
     */
    public ServerConfig addServer(String name, ServerType type, String version,
                                  Integer minMemoryMb, Integer maxMemoryMb, int port,
                                  boolean acceptEula, Consumer<String> progress)
            throws IOException {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Server name must not be empty");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Invalid port: " + port);
        }
        for (ServerConfig existing : store.servers()) {
            if (existing.getPort() == port) {
                throw new IllegalArgumentException("Port " + port + " is already used by server "
                        + existing.getId() + " (" + existing.getName() + ")");
            }
        }
        if (!acceptEula) {
            throw new IllegalArgumentException(
                    "You must accept the Minecraft EULA (https://aka.ms/MinecraftEULA) to add a server");
        }
        ServerProvider provider = providers.get(type);
        ResolvedJar jar = provider.resolve(version);
        if (progress != null) {
            progress.accept("Resolved " + jar.description());
        }
        Files.createDirectories(paths.serversDir());
        Path tempJar = Files.createTempFile(paths.serversDir(), ".download-", ".jar.part");
        try {
            Downloader.download(jar, tempJar, progress);
            String resolvedVersion = jar.mcVersion() != null ? jar.mcVersion() : version;
            ServerConfig newServer = new ServerConfig(
                    name.trim(), type, resolvedVersion, minMemoryMb, maxMemoryMb, port);
            newServer.setLoaderVersion(jar.loaderVersion());
            newServer.setCreatedAt(System.currentTimeMillis());
            ServerConfig server = store.add(newServer);
            try {
                Path dir = paths.serverDir(server.getId());
                Files.createDirectories(dir);
                Files.move(tempJar, paths.serverJar(server.getId()),
                        StandardCopyOption.REPLACE_EXISTING);
                Files.writeString(dir.resolve("eula.txt"),
                        "# Accepted via msm when the server was added\n"
                                + "# https://aka.ms/MinecraftEULA\neula=true\n");
                writeServerProperties(server);
            } catch (IOException e) {
                // Roll back the registration so config and disk stay in sync.
                store.remove(server.getId());
                deleteRecursively(paths.serverDir(server.getId()));
                throw e;
            }
            return server;
        } finally {
            Files.deleteIfExists(tempJar);
        }
    }


    /**
     * Removes a server. A running game server must be stopped first; a
     * leftover shim (e.g. reporting CRASHED) is shut down so no orphan
     * daemon or discovery file remains.
     */
    public void removeServer(int id, boolean deleteFiles)
            throws IOException, InterruptedException {
        ServerConfig server = requireServer(id);
        ShimClient client = ensureClient(id);
        if (client != null) {
            ServerState state = stateOf(id);
            if (state == ServerState.STARTING || state == ServerState.RUNNING
                    || state == ServerState.STOPPING) {
                throw new IllegalStateException(
                        "Server " + id + " (" + server.getName() + ") is running; stop it first");
            }
            stopShim(id, client, false);
        }
        cachedStates.remove(id);
        cachedAttempts.remove(id);
        store.remove(id);
        if (deleteFiles) {
            deleteRecursively(paths.serverDir(id));
        }
    }

    /**
     * Manual start: spawns the server's shim if needed (detached, so it
     * survives this manager), subscribes to its events, then asks it to
     * launch the game server. Resets the shim's auto-restart counter.
     */
    public synchronized void startServer(int id) throws IOException {
        ServerConfig server = requireServer(id);
        ShimClient client = ensureClient(id);
        if (client == null) {
            client = spawnShim(id);
        }
        ShimClient.Status status = client.status();
        cacheStatus(status);
        if (status.state() == ServerState.STARTING || status.state() == ServerState.RUNNING
                || status.state() == ServerState.STOPPING) {
            throw new IllegalStateException(
                    "Server " + id + " (" + server.getName() + ") is already running");
        }
        cacheStatus(client.start());
    }

    /** Starts every server flagged autoStart; one failure does not block the rest. */
    public void startAutoStartServers(Consumer<String> progress) {
        for (ServerConfig server : store.servers()) {
            if (!server.isAutoStart()) {
                continue;
            }
            ServerState state = stateOf(server.getId());
            if (state == ServerState.STARTING || state == ServerState.RUNNING) {
                continue; // left running by an earlier manager; do not respawn
            }
            if (progress != null) {
                progress.accept("Auto-starting server " + server.getId()
                        + " (" + server.getName() + ") ...");
            }
            try {
                startServer(server.getId());
            } catch (Exception e) {
                if (progress != null) {
                    progress.accept("Auto-start of server " + server.getId()
                            + " failed: " + e.getMessage());
                }
            }
        }
    }

    /** Kept for the wiring test; the real assembly lives in ServerLauncher. */
    static List<String> buildCommand(String javaCommand, ServerConfig server,
                                     GlobalConfig global, String jarFileName) {
        return ServerLauncher.buildCommand(javaCommand, server, global, jarFileName);
    }

    /**
     * Graceful stop via the shim; the shim exits afterwards. Stopping a
     * server with no shim is a no-op (it is already stopped).
     */
    public void stopServer(int id) throws IOException, InterruptedException {
        requireServer(id);
        ShimClient client = ensureClient(id);
        if (client != null) {
            stopShim(id, client, false);
        }
        cachedStates.put(id, ServerState.STOPPED);
    }

    /** Force-kill via the shim; the shim exits afterwards. */
    public void killServer(int id) throws IOException, InterruptedException {
        requireServer(id);
        ShimClient client = ensureClient(id);
        if (client != null) {
            stopShim(id, client, true);
        }
        cachedStates.put(id, ServerState.STOPPED);
    }

    public void restartServer(int id) throws IOException, InterruptedException {
        ServerConfig server = requireServer(id);
        ShimClient client = ensureClient(id);
        if (client == null) {
            startServer(id);
            return;
        }
        cacheStatus(client.restart(server.effectiveStopTimeoutSec(store.global())));
    }

    /** Gracefully stops every server that has a shim (running or crashed). */
    public void stopAllServers(Consumer<String> progress)
            throws IOException, InterruptedException {
        IOException failure = null;
        for (ServerConfig server : store.servers()) {
            ShimClient client = ensureClient(server.getId());
            if (client == null) {
                continue;
            }
            if (progress != null) {
                progress.accept("Stopping server " + server.getId()
                        + " (" + server.getName() + ") ...");
            }
            try {
                stopShim(server.getId(), client, false);
                cachedStates.put(server.getId(), ServerState.STOPPED);
            } catch (IOException e) {
                if (failure == null) {
                    failure = e;
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    public void sendCommand(int id, String command) throws IOException {
        requireServer(id);
        ShimClient client = ensureClient(id);
        if (client == null) {
            throw new IllegalStateException("Server " + id + " is not running");
        }
        client.sendCommand(command);
    }

    public List<String> recentLog(int id, int maxLines) {
        ShimClient client = ensureClient(id);
        if (client != null) {
            try {
                return client.recentLog(maxLines);
            } catch (IOException e) {
                dropClient(id, client);
            }
        }
        // No shim: fall back to the tail of the captured log file.
        Path logFile = paths.serverDir(id).resolve("msm.log");
        try {
            if (Files.exists(logFile)) {
                List<String> lines = Files.readAllLines(logFile, StandardCharsets.UTF_8);
                return lines.subList(Math.max(0, lines.size() - maxLines), lines.size());
            }
        } catch (IOException ignored) {
        }
        return List.of();
    }

    /**
     * Disconnects this manager from all shims. Servers keep running under
     * their shims — use stopAllServers() to actually stop them.
     */
    public void shutdown() {
        disconnecting = true;
        for (ShimClient client : clients.values()) {
            client.close();
        }
        clients.clear();
    }

    // ---- shim discovery / connection management ----

    /**
     * Returns a subscribed client for the server's shim, connecting via
     * shim.json if needed. Returns null when no shim is reachable; a
     * discovery file that does not answer is stale and removed.
     */
    synchronized ShimClient ensureClient(int id) {
        ShimClient existing = clients.get(id);
        if (existing != null && existing.isOpen()) {
            return existing;
        }
        if (existing != null) {
            clients.remove(id, existing);
        }
        Optional<ShimInfo> info = ShimFiles.read(paths, id);
        if (info.isEmpty()) {
            if (Files.exists(ShimFiles.infoFile(paths, id))) {
                ShimFiles.delete(paths, id); // unreadable/invalid = stale
            }
            return null;
        }
        ShimClient client = new ShimClient(info.get(), fanOutListener(),
                () -> onShimDisconnected(id));
        try {
            client.connect();
            cacheStatus(client.subscribe());
        } catch (IOException e) {
            client.close();
            // Stale only if the file still describes the shim we tried;
            // a newer shim may have replaced it in the meantime.
            Optional<ShimInfo> current = ShimFiles.read(paths, id);
            if (current.isPresent()
                    && current.get().getPort() == info.get().getPort()
                    && current.get().getToken().equals(info.get().getToken())) {
                ShimFiles.delete(paths, id);
            }
            return null;
        }
        clients.put(id, client);
        return client;
    }

    private ShimClient spawnShim(int id) throws IOException {
        Process spawned = ShimLauncher.spawn(paths, id);
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            ShimClient client = ensureClient(id);
            if (client != null) {
                return client;
            }
            if (!spawned.isAlive()) {
                // Another shim may have won the lock race; give discovery
                // one last chance before reporting failure.
                client = ensureClient(id);
                if (client != null) {
                    return client;
                }
                throw new IOException("Shim for server " + id + " exited during startup"
                        + shimLogTail(id));
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while starting shim for server " + id, e);
            }
        }
        throw new IOException("Shim for server " + id + " did not come up within 15s"
                + shimLogTail(id));
    }

    private String shimLogTail(int id) {
        try {
            Path log = ShimFiles.shimLogFile(paths, id);
            if (Files.exists(log)) {
                List<String> lines = Files.readAllLines(log, StandardCharsets.UTF_8);
                List<String> tail = lines.subList(Math.max(0, lines.size() - 5), lines.size());
                if (!tail.isEmpty()) {
                    return ": " + String.join(" | ", tail);
                }
            }
        } catch (IOException ignored) {
        }
        return "";
    }

    private void stopShim(int id, ShimClient client, boolean kill)
            throws IOException, InterruptedException {
        ServerConfig server = store.findById(id);
        long timeout = server != null
                ? server.effectiveStopTimeoutSec(store.global())
                : store.global().effectiveDefaultStopTimeoutSec();
        try {
            cacheStatus(kill ? client.kill() : client.stop(timeout));
        } finally {
            dropClient(id, client);
        }
        // The shim deletes shim.json as it exits; wait briefly so callers
        // (remove, tests) do not race a half-dead daemon.
        long deadline = System.currentTimeMillis() + 5_000;
        while (Files.exists(ShimFiles.infoFile(paths, id))
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
    }

    private void dropClient(int id, ShimClient client) {
        clients.remove(id, client);
        client.close();
    }

    private void onShimDisconnected(int id) {
        clients.remove(id);
        if (disconnecting) {
            return;
        }
        ServerState previous = cachedStates.put(id, ServerState.STOPPED);
        if (previous != null && previous != ServerState.STOPPED) {
            for (MsmListener listener : listeners) {
                listener.onStateChange(id, ServerState.STOPPED);
            }
        }
    }

    private MsmListener fanOutListener() {
        return new MsmListener() {
            @Override
            public void onLog(int serverId, String line) {
                for (MsmListener listener : listeners) {
                    listener.onLog(serverId, line);
                }
            }

            @Override
            public void onStateChange(int serverId, ServerState state) {
                cachedStates.put(serverId, state);
                for (MsmListener listener : listeners) {
                    listener.onStateChange(serverId, state);
                }
            }

            @Override
            public void onAutoRestart(int serverId, int attempt, int maxAttempts, int delaySec) {
                for (MsmListener listener : listeners) {
                    listener.onAutoRestart(serverId, attempt, maxAttempts, delaySec);
                }
            }
        };
    }

    private void cacheStatus(ShimClient.Status status) {
        cachedStates.put(status.serverId(), status.state());
        cachedAttempts.put(status.serverId(), status.restartAttempts());
    }

    private ServerConfig requireServer(int id) {
        ServerConfig server = store.findById(id);
        if (server == null) {
            throw new IllegalArgumentException("No server with id " + id);
        }
        return server;
    }

    private void writeServerProperties(ServerConfig server) throws IOException {
        Path file = paths.serverDir(server.getId()).resolve("server.properties");
        ServerPropertiesSync.sync(file, server.getPort(), server.getProperties());
    }

    private static void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
