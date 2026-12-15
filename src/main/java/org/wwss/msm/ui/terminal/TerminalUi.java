package org.wwss.msm.ui.terminal;

import org.wwss.msm.core.MsmListener;
import org.wwss.msm.core.ServerConfig;
import org.wwss.msm.core.ServerManager;
import org.wwss.msm.core.ServerState;
import org.wwss.msm.core.ServerType;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Interactive terminal front-end. All operations go through ServerManager;
 * log/state events arrive via MsmListener. A future web UI would sit next
 * to this class and use the same API.
 *
 * UI language: English, continuing the original project's interface text.
 */
public class TerminalUi {
    private final ServerManager manager;
    private final BufferedReader in;
    private final PrintWriter out;
    private volatile int attachedId = -1;

    public TerminalUi(ServerManager manager, BufferedReader in, PrintWriter out) {
        this.manager = manager;
        this.in = in;
        this.out = out;
        manager.addListener(new MsmListener() {
            @Override
            public void onLog(int serverId, String line) {
                if (serverId == attachedId) {
                    print(line);
                }
            }

            @Override
            public void onStateChange(int serverId, ServerState state) {
                print("[msm] server " + serverId + " -> " + state);
            }

            @Override
            public void onAutoRestart(int serverId, int attempt, int maxAttempts, int delaySec) {
                if (attempt > maxAttempts) {
                    print("[msm] server " + serverId + " auto-restart limit ("
                            + maxAttempts + ") reached, giving up");
                } else {
                    print("[msm] server " + serverId + " crashed; auto-restart "
                            + attempt + "/" + maxAttempts + " in " + delaySec + "s");
                }
            }
        });
    }

    public void run() {
        print("msm - Minecraft Servers Manager");
        print("Type 'help' for commands.");
        List<Integer> alreadyRunning = manager.discoverShims();
        if (!alreadyRunning.isEmpty()) {
            print("Servers already running under their shims: " + alreadyRunning);
        }
        manager.startAutoStartServers(this::print);
        try {
            while (true) {
                out.print("msm> ");
                out.flush();
                String line = in.readLine();
                if (line == null) {
                    quit();
                    return;
                }
                CommandParser.ParsedCommand command = CommandParser.parse(line);
                if (command.name().isEmpty()) {
                    continue;
                }
                try {
                    if (!dispatch(command)) {
                        return;
                    }
                } catch (Exception e) {
                    print("Error: " + e.getMessage());
                }
            }
        } catch (IOException e) {
            print("Input closed: " + e.getMessage()
                    + " (servers keep running under their shims)");
            shutdownQuietly();
        }
    }

    /** Returns false when the REPL should exit. */
    private boolean dispatch(CommandParser.ParsedCommand command) throws Exception {
        switch (command.name()) {
            case "help" -> printHelp();
            case "list", "ls" -> printServers();
            case "status" -> printStatus(command);
            case "info" -> printInfo(requireId(command));
            case "add" -> addServer();
            case "remove", "rm" -> removeServer(command);
            case "start" -> {
                int id = requireId(command);
                manager.startServer(id);
                print("Starting server " + id + " (attach " + id + " to watch its log)");
            }
            case "stop" -> {
                int id = requireId(command);
                print("Stopping server " + id + " ...");
                manager.stopServer(id);
                print("Server " + id + " stopped.");
            }
            case "restart" -> {
                int id = requireId(command);
                print("Restarting server " + id + " ...");
                manager.restartServer(id);
                print("Server " + id + " starting.");
            }
            case "kill" -> {
                int id = requireId(command);
                manager.killServer(id);
                print("Server " + id + " killed.");
            }
            case "stopall" -> {
                manager.stopAllServers(this::print);
                print("All servers stopped.");
            }
            case "attach" -> attach(requireId(command));
            case "quit", "exit" -> {
                quit();
                return false;
            }
            default -> print("Unknown command: " + command.name() + " (type 'help')");
        }
        return true;
    }

    private void printHelp() {
        print("""
                Commands:
                  help                 Show this help
                  list                 List registered servers and their state
                  add                  Add a server (interactive: name/type/version/memory/port)
                  remove <id>          Remove a server (asks about deleting its files)
                  start <id>           Start a server
                  stop <id>            Stop a server gracefully (sends 'stop', then waits)
                  restart <id>         Restart a server
                  kill <id>            Force-kill a server (no graceful save)
                  stopall              Gracefully stop every running server
                  status [id]          Show state of one server, or all servers
                  info <id>            Show all settings of one server (edit msm.json to change them)
                  attach <id>          Watch a server's log and type commands to it.
                                       Type /detach to return here; the server keeps running.
                  quit                 Exit msm; servers keep running under their shims
                                       (use stopall first if you want them stopped)""");
    }

    private void printServers() {
        List<ServerConfig> servers = manager.listServers();
        if (servers.isEmpty()) {
            print("No servers yet. Use 'add' to create one.");
            return;
        }
        print(String.format("%-4s %-20s %-8s %-14s %-6s %-10s %-12s %s",
                "ID", "NAME", "TYPE", "VERSION", "PORT", "STATE", "MEMORY MB", "FLAGS"));
        for (ServerConfig server : servers) {
            print(String.format("%-4d %-20s %-8s %-14s %-6d %-10s %d-%-8d %s",
                    server.getId(), server.getName(), server.getType(), server.getVersion(),
                    server.getPort(), manager.stateOf(server.getId()),
                    server.effectiveMinMemoryMb(manager.store().global()),
                    server.effectiveMaxMemoryMb(manager.store().global()),
                    flags(server)));
        }
        print("FLAGS: A=autoStart R=autoRestart J=custom javaPath (see 'info <id>')");
    }

    private void printStatus(CommandParser.ParsedCommand command) {
        if (command.args().isEmpty()) {
            printServers();
            return;
        }
        int id = requireId(command);
        ServerConfig server = manager.getServer(id);
        if (server == null) {
            print("No server with id " + id);
            return;
        }
        print("Server " + id + " (" + server.getName() + "): " + manager.stateOf(id)
                + ", " + server.getType() + " " + server.getVersion()
                + ", port " + server.getPort()
                + ", flags " + flags(server)
                + " (A=autoStart R=autoRestart J=custom javaPath)");
    }

    private static String flags(ServerConfig server) {
        StringBuilder flags = new StringBuilder();
        if (server.isAutoStart()) {
            flags.append('A');
        }
        if (server.isAutoRestart()) {
            flags.append('R');
        }
        if (server.hasCustomJavaPath()) {
            flags.append('J');
        }
        return flags.isEmpty() ? "-" : flags.toString();
    }

    private void printInfo(int id) {
        ServerConfig server = manager.getServer(id);
        if (server == null) {
            print("No server with id " + id);
            return;
        }
        print("Server " + id + " (" + server.getName() + ")");
        print("  state:          " + manager.stateOf(id));
        print("  type/version:   " + server.getType() + " " + server.getVersion()
                + (server.getLoaderVersion() != null
                        ? " (loader " + server.getLoaderVersion() + ")" : ""));
        print("  port:           " + server.getPort());
        print("  memory MB:      " + server.effectiveMinMemoryMb(manager.store().global())
                + "-" + server.effectiveMaxMemoryMb(manager.store().global())
                + (server.getMinMemoryMb() == null && server.getMaxMemoryMb() == null
                        ? " (global default)" : ""));
        print("  javaPath:       " + (server.hasCustomJavaPath()
                ? server.getJavaPath() + " (per-server)"
                : manager.store().global().getJavaPath() != null
                        ? manager.store().global().getJavaPath() + " (global)"
                        : "(detected)"));
        print("  jvmArgs:        " + server.getJvmArgs());
        print("  serverArgs:     " + server.getServerArgs());
        print("  autoStart:      " + server.isAutoStart());
        print("  autoRestart:    " + server.isAutoRestart()
                + (server.isAutoRestart()
                        ? " (max " + server.getMaxRestartAttempts() + " attempts, delay "
                                + server.getRestartDelaySec() + "s, used "
                                + manager.restartAttemptsOf(id) + ")"
                        : ""));
        print("  stopTimeoutSec: " + server.effectiveStopTimeoutSec(manager.store().global())
                + (server.getStopTimeoutSec() == null ? " (global default)" : ""));
        print("  properties:     " + server.getProperties());
        print("  createdAt:      " + (server.getCreatedAt() > 0
                ? DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                        .withZone(ZoneId.systemDefault())
                        .format(Instant.ofEpochMilli(server.getCreatedAt()))
                : "(unknown)"));
    }

    private void addServer() throws IOException {
        String name = prompt("Server name: ");
        if (name == null || name.isBlank()) {
            print("Cancelled.");
            return;
        }
        String typeInput = prompt("Type (1=vanilla, 2=fabric) [1]: ");
        ServerType type = "2".equals(typeInput) || "fabric".equalsIgnoreCase(typeInput)
                ? ServerType.FABRIC : ServerType.VANILLA;
        String version = prompt(type == ServerType.VANILLA
                ? "Minecraft version [latest]: "
                : "Minecraft version (e.g. 1.21.11): ");
        if (version == null || version.isBlank()) {
            version = "latest";
        }
        Integer minMemory = parseOptionalInt(prompt("Min memory MB (blank = default "
                + manager.store().global().getDefaultMinMemoryMb() + "): "));
        Integer maxMemory = parseOptionalInt(prompt("Max memory MB (blank = default "
                + manager.store().global().getDefaultMaxMemoryMb() + "): "));
        String portInput = prompt("Port [25565]: ");
        int port = portInput == null || portInput.isBlank() ? 25565 : Integer.parseInt(portInput.trim());
        String eula = prompt("Accept the Minecraft EULA (https://aka.ms/MinecraftEULA)? (y/n): ");
        boolean acceptEula = eula != null && (eula.equalsIgnoreCase("y") || eula.equalsIgnoreCase("yes"));
        ServerConfig server = manager.addServer(name, type, version.trim(),
                minMemory, maxMemory, port, acceptEula, this::print);
        print("Added server " + server.getId() + " (" + server.getName() + "). "
                + "Start it with: start " + server.getId());
    }

    private void removeServer(CommandParser.ParsedCommand command) throws Exception {
        int id = requireId(command);
        ServerConfig server = manager.getServer(id);
        if (server == null) {
            print("No server with id " + id);
            return;
        }
        String answer = prompt("Remove server " + id + " (" + server.getName()
                + ") and delete its files? (y = delete files, n = keep files, c = cancel): ");
        if (answer == null || answer.equalsIgnoreCase("c")) {
            print("Cancelled.");
            return;
        }
        manager.removeServer(id, answer.equalsIgnoreCase("y"));
        print("Removed server " + id + ".");
    }

    private void attach(int id) throws IOException {
        ServerConfig server = manager.getServer(id);
        if (server == null) {
            print("No server with id " + id);
            return;
        }
        print("Attached to server " + id + " (" + server.getName() + "), state "
                + manager.stateOf(id) + ". Type /detach to return; the server keeps running.");
        for (String line : manager.recentLog(id, 50)) {
            print(line);
        }
        attachedId = id;
        try {
            while (true) {
                String line = in.readLine();
                if (line == null || line.trim().equals("/detach")) {
                    print("Detached from server " + id + ".");
                    return;
                }
                if (line.isBlank()) {
                    continue;
                }
                try {
                    manager.sendCommand(id, line);
                } catch (Exception e) {
                    print("Error: " + e.getMessage());
                }
            }
        } finally {
            attachedId = -1;
        }
    }

    private void quit() {
        List<Integer> running = manager.runningIds();
        if (!running.isEmpty()) {
            print("Servers " + running + " keep running under their shims; "
                    + "reopen msm to manage them, or use stopall to stop everything.");
        }
        shutdownQuietly();
        print("Bye.");
    }

    private void shutdownQuietly() {
        // Disconnect only: shims and game servers keep running.
        manager.shutdown();
    }

    private int requireId(CommandParser.ParsedCommand command) {
        String arg = command.arg(0, null);
        if (arg == null) {
            throw new IllegalArgumentException("Usage: " + command.name() + " <id>");
        }
        try {
            return Integer.parseInt(arg);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Server id must be a number: " + arg);
        }
    }

    private String prompt(String label) throws IOException {
        out.print(label);
        out.flush();
        String line = in.readLine();
        return line != null ? line.trim() : null;
    }

    private Integer parseOptionalInt(String input) {
        if (input == null || input.isBlank()) {
            return null;
        }
        return Integer.parseInt(input.trim());
    }

    private synchronized void print(String text) {
        out.println(text);
        out.flush();
    }
}
