package org.wwss.msm.shim;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.wwss.msm.core.MsmListener;
import org.wwss.msm.core.ServerState;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Client side of the shim protocol. One connection carries both
 * request/response pairs (correlated by {@code id}) and, after
 * {@link #subscribe()}, a stream of log/state/autoRestart events that are
 * forwarded to the {@link MsmListener}. The terminal manager keeps one
 * client per running server; the future web backend will do the same and
 * relay events to browsers over WebSocket (browsers cannot speak raw TCP).
 */
public class ShimClient implements AutoCloseable {
    /** Snapshot returned by the shim's status request. */
    public record Status(int serverId, ServerState state, Long shimPid, Long gamePid,
                         Integer exitCode, int restartAttempts, String lastError) {
    }

    private static final long DEFAULT_TIMEOUT_MS = 10_000;

    static {
        // The shim binds 127.0.0.1 explicitly; preferring the IPv4 stack
        // avoids dual-stack loopback quirks seen on some systems where an
        // IPv6-mapped listener resets IPv4 connects.
        if (System.getProperty("java.net.preferIPv4Stack") == null) {
            System.setProperty("java.net.preferIPv4Stack", "true");
        }
    }

    private final ShimInfo info;
    private final MsmListener listener;
    private final Runnable onDisconnect;
    private final Socket socket = new Socket();
    private final AtomicLong nextId = new AtomicLong(1);
    private final Map<Long, CompletableFuture<JsonObject>> pending = new ConcurrentHashMap<>();
    private BufferedWriter writer;
    private volatile boolean open;
    private volatile boolean subscribed;

    public ShimClient(ShimInfo info, MsmListener listener, Runnable onDisconnect) {
        this.info = info;
        this.listener = listener != null ? listener : new MsmListener() {
        };
        this.onDisconnect = onDisconnect != null ? onDisconnect : () -> {
        };
    }

    public ShimInfo info() { return info; }
    public boolean isOpen() { return open; }

    /** Connects and performs the token hello. Throws if unreachable/unauthorized. */
    public void connect() throws IOException {
        socket.connect(new InetSocketAddress("127.0.0.1", info.getPort()), 3_000);
        socket.setTcpNoDelay(true);
        writer = new BufferedWriter(new OutputStreamWriter(
                socket.getOutputStream(), StandardCharsets.UTF_8));
        open = true;
        Thread reader = new Thread(this::readLoop, "msm-shim-reader-" + info.getServerId());
        reader.setDaemon(true);
        reader.start();
        JsonObject hello = new JsonObject();
        hello.addProperty("token", info.getToken());
        try {
            request("hello", hello, DEFAULT_TIMEOUT_MS);
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    /** Subscribes to log/state/autoRestart events on this connection. */
    public Status subscribe() throws IOException {
        JsonObject response = request("subscribe", null, DEFAULT_TIMEOUT_MS);
        subscribed = true;
        return parseStatus(response.getAsJsonObject("status"));
    }

    public Status status() throws IOException {
        JsonObject response = request("status", null, DEFAULT_TIMEOUT_MS);
        return parseStatus(response.getAsJsonObject("status"));
    }

    public List<String> recentLog(int lines) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("lines", lines);
        JsonObject response = request("recentLog", body, DEFAULT_TIMEOUT_MS);
        List<String> result = new ArrayList<>();
        response.getAsJsonArray("lines").forEach(e -> result.add(e.getAsString()));
        return result;
    }

    public void sendCommand(String command) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("command", command);
        request("send", body, DEFAULT_TIMEOUT_MS);
    }

    /** Manual start inside the shim; resets its auto-restart counter. */
    public Status start() throws IOException {
        JsonObject response = request("start", null, 60_000);
        return parseStatus(response.getAsJsonObject("status"));
    }

    public Status restart(long stopTimeoutSec) throws IOException {
        JsonObject response = request("restart", null,
                (stopTimeoutSec + 30) * 1000);
        return parseStatus(response.getAsJsonObject("status"));
    }

    /** Graceful stop; the shim exits after answering. */
    public Status stop(long stopTimeoutSec) throws IOException {
        JsonObject response = request("stop", null, (stopTimeoutSec + 30) * 1000);
        return parseStatus(response.getAsJsonObject("status"));
    }

    /** Force-kill the game server; the shim exits after answering. */
    public Status kill() throws IOException {
        JsonObject response = request("kill", null, DEFAULT_TIMEOUT_MS);
        return parseStatus(response.getAsJsonObject("status"));
    }

    private JsonObject request(String type, JsonObject body, long timeoutMs) throws IOException {
        if (!open) {
            throw new IOException("Not connected to shim for server " + info.getServerId());
        }
        long id = nextId.getAndIncrement();
        JsonObject message = body != null ? body : new JsonObject();
        message.addProperty("id", id);
        message.addProperty("type", type);
        CompletableFuture<JsonObject> future = new CompletableFuture<>();
        pending.put(id, future);
        try {
            synchronized (this) {
                writer.write(new Gson().toJson(message));
                writer.newLine();
                writer.flush();
            }
        } catch (IOException e) {
            pending.remove(id);
            throw e;
        }
        JsonObject response;
        try {
            response = future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            pending.remove(id);
            throw new IOException("Shim for server " + info.getServerId()
                    + " did not answer '" + type + "' within " + timeoutMs + "ms");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted waiting for shim response", e);
        } catch (Exception e) {
            throw new IOException("Shim connection lost: " + e.getMessage(), e);
        }
        if (!response.has("ok") || !response.get("ok").getAsBoolean()) {
            String error = response.has("error")
                    ? response.get("error").getAsString() : "unknown shim error";
            throw new IOException(error);
        }
        return response;
    }

    private void readLoop() {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                socket.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                JsonObject message;
                try {
                    message = JsonParser.parseString(line).getAsJsonObject();
                } catch (Exception e) {
                    continue;
                }
                if ("event".equals(getString(message, "type"))) {
                    dispatchEvent(message);
                } else if (message.has("id")) {
                    CompletableFuture<JsonObject> future =
                            pending.remove(message.get("id").getAsLong());
                    if (future != null) {
                        future.complete(message);
                    }
                }
            }
        } catch (IOException ignored) {
            // Shim exited or connection dropped; handled below.
        } finally {
            boolean wasOpen = open;
            open = false;
            for (CompletableFuture<JsonObject> future : pending.values()) {
                future.completeExceptionally(new IOException("shim connection closed"));
            }
            pending.clear();
            if (wasOpen) {
                onDisconnect.run();
            }
        }
    }

    private void dispatchEvent(JsonObject event) {
        int serverId = event.has("serverId") ? event.get("serverId").getAsInt()
                : info.getServerId();
        switch (getString(event, "event")) {
            case "log" -> listener.onLog(serverId, getString(event, "line"));
            case "state" -> {
                try {
                    listener.onStateChange(serverId,
                            ServerState.valueOf(getString(event, "state")));
                } catch (IllegalArgumentException ignored) {
                }
            }
            case "autoRestart" -> listener.onAutoRestart(serverId,
                    event.get("attempt").getAsInt(),
                    event.get("maxAttempts").getAsInt(),
                    event.get("delaySec").getAsInt());
            default -> {
                // Unknown event kinds are ignored for forward compatibility.
            }
        }
    }

    private static Status parseStatus(JsonObject status) {
        return new Status(
                status.get("serverId").getAsInt(),
                ServerState.valueOf(status.get("state").getAsString()),
                status.has("shimPid") ? status.get("shimPid").getAsLong() : null,
                status.has("gamePid") ? status.get("gamePid").getAsLong() : null,
                status.has("exitCode") ? status.get("exitCode").getAsInt() : null,
                status.has("restartAttempts") ? status.get("restartAttempts").getAsInt() : 0,
                status.has("lastError") ? status.get("lastError").getAsString() : null);
    }

    private static String getString(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull()
                ? object.get(key).getAsString() : "";
    }

    @Override
    public void close() {
        open = false;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
