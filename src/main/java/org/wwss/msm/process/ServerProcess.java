package org.wwss.msm.process;

import org.wwss.msm.core.MsmListener;
import org.wwss.msm.core.ServerState;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * One managed game-server child process. The game runs as a separate OS
 * process (never a thread inside msm); msm threads only read its log and
 * watch for exit.
 */
public class ServerProcess {
    public static final int DEFAULT_LOG_CAPACITY = 500;

    private final int serverId;
    private final Path logFile;
    private final MsmListener listener;
    private final int logCapacity;
    private final Deque<String> logBuffer = new ArrayDeque<>();

    private volatile ServerState state = ServerState.STOPPED;
    private volatile Integer exitCode;
    private Process process;
    private BufferedWriter stdin;
    private BufferedWriter logWriter;

    public ServerProcess(int serverId, Path logFile, MsmListener listener) {
        this(serverId, logFile, listener, DEFAULT_LOG_CAPACITY);
    }

    public ServerProcess(int serverId, Path logFile, MsmListener listener, int logCapacity) {
        this.serverId = serverId;
        this.logFile = logFile;
        this.listener = listener != null ? listener : new MsmListener() {
        };
        this.logCapacity = logCapacity;
    }

    public int serverId() { return serverId; }
    public ServerState state() { return state; }
    public Integer exitCode() { return exitCode; }

    public boolean isAlive() {
        return process != null && process.isAlive();
    }

    public synchronized void start(List<String> command, Path workingDir) throws IOException {
        if (isAlive()) {
            throw new IllegalStateException("Server " + serverId + " is already running");
        }
        Files.createDirectories(workingDir);
        if (logFile != null) {
            Files.createDirectories(logFile.toAbsolutePath().getParent());
            logWriter = Files.newBufferedWriter(logFile, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            writeLogLine("=== msm: starting server " + serverId + " at " + LocalDateTime.now() + " ===");
        }
        exitCode = null;
        setState(ServerState.STARTING);
        try {
            process = new ProcessBuilder(command)
                    .directory(workingDir.toFile())
                    .redirectErrorStream(true)
                    .start();
        } catch (IOException e) {
            setState(ServerState.CRASHED);
            closeLogWriter();
            throw e;
        }
        stdin = new BufferedWriter(new OutputStreamWriter(
                process.getOutputStream(), StandardCharsets.UTF_8));
        Process spawned = process;
        Thread reader = new Thread(() -> readLog(spawned), "msm-log-" + serverId);
        reader.setDaemon(true);
        reader.start();
        Thread watcher = new Thread(() -> watchExit(spawned), "msm-watch-" + serverId);
        watcher.setDaemon(true);
        watcher.start();
    }

    private void readLog(Process spawned) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(spawned.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                synchronized (logBuffer) {
                    logBuffer.addLast(line);
                    while (logBuffer.size() > logCapacity) {
                        logBuffer.removeFirst();
                    }
                }
                writeLogLine(line);
                listener.onLog(serverId, line);
                if (state == ServerState.STARTING
                        && line.contains("Done (") && line.contains(")!")) {
                    setState(ServerState.RUNNING);
                }
            }
        } catch (IOException ignored) {
            // Stream closes when the process exits; the watcher reports the outcome.
        }
    }

    private void watchExit(Process spawned) {
        try {
            int code = spawned.waitFor();
            exitCode = code;
            writeLogLine("=== msm: server " + serverId + " exited with code " + code + " ===");
            if (state == ServerState.STOPPING || code == 0) {
                setState(ServerState.STOPPED);
            } else {
                setState(ServerState.CRASHED);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            // Only the current process's watcher may close the log; a stale
            // watcher from a previous run must not close a fresh writer.
            if (process == spawned) {
                closeLogWriter();
            }
        }
    }

    public synchronized void sendCommand(String command) throws IOException {
        if (!isAlive() || stdin == null) {
            throw new IllegalStateException("Server " + serverId + " is not running");
        }
        stdin.write(command);
        stdin.newLine();
        stdin.flush();
    }

    /**
     * Graceful stop: send "stop" so the server saves the world, wait, and
     * only then escalate to destroy / destroyForcibly.
     */
    public void stop(long timeoutSeconds) throws IOException, InterruptedException {
        if (!isAlive()) {
            setState(ServerState.STOPPED);
            return;
        }
        setState(ServerState.STOPPING);
        try {
            sendCommand("stop");
        } catch (IOException ignored) {
            // stdin may already be closed; escalation below still applies.
        }
        if (process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            return;
        }
        process.destroy();
        if (process.waitFor(5, TimeUnit.SECONDS)) {
            return;
        }
        process.destroyForcibly();
        process.waitFor(5, TimeUnit.SECONDS);
    }

    public Long pid() {
        return process != null && process.isAlive() ? process.pid() : null;
    }

    /** Force-kill without the graceful "stop" handshake. */
    public void kill() throws InterruptedException {
        if (!isAlive()) {
            setState(ServerState.STOPPED);
            return;
        }
        setState(ServerState.STOPPING);
        process.destroyForcibly();
        process.waitFor(5, TimeUnit.SECONDS);
    }

    /** Manager-originated line (e.g. auto-restart notices) into buffer + log file. */
    public void appendLog(String line) {
        synchronized (logBuffer) {
            logBuffer.addLast(line);
            while (logBuffer.size() > logCapacity) {
                logBuffer.removeFirst();
            }
        }
        writeLogLine(line);
        listener.onLog(serverId, line);
    }

    public List<String> recentLog(int maxLines) {
        synchronized (logBuffer) {
            List<String> all = new ArrayList<>(logBuffer);
            int from = Math.max(0, all.size() - maxLines);
            return all.subList(from, all.size());
        }
    }

    private void setState(ServerState newState) {
        if (state != newState) {
            state = newState;
            listener.onStateChange(serverId, newState);
        }
    }

    private synchronized void writeLogLine(String line) {
        if (logWriter == null) {
            return;
        }
        try {
            logWriter.write(line);
            logWriter.newLine();
            logWriter.flush();
        } catch (IOException ignored) {
            // Log file problems must not take the manager down.
        }
    }

    private synchronized void closeLogWriter() {
        if (logWriter != null) {
            try {
                logWriter.close();
            } catch (IOException ignored) {
            }
            logWriter = null;
        }
    }
}
