package org.wwss.msm.core;

import org.wwss.msm.process.JavaDetector;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;

/**
 * Everything that must happen before a game server process can be spawned:
 * port conflict check, jar presence, Java detection + version check, EULA
 * check, server.properties sync, and command assembly. Runs inside the
 * shim daemon (the process that actually owns the game server), so the
 * checks use the config as it is on disk at launch time.
 */
public final class ServerLauncher {
    private ServerLauncher() {
    }

    /**
     * Validates and prepares, then returns the command to spawn.
     *
     * @param store freshly loaded config (the shim reloads before each launch)
     */
    public static List<String> prepareCommand(AppPaths paths, ConfigStore store,
                                              ServerConfig server) throws IOException {
        for (ServerConfig other : store.servers()) {
            if (other.getId() != server.getId() && other.getPort() == server.getPort()) {
                throw new IllegalStateException("Port " + server.getPort()
                        + " conflicts with server " + other.getId()
                        + " (" + other.getName() + ")");
            }
        }
        Path jar = paths.serverJar(server.getId());
        if (!Files.exists(jar)) {
            throw new IOException("server.jar not found: " + jar
                    + " (remove and re-add the server to download it again)");
        }
        JavaDetector.JavaInfo java = JavaDetector.detect(
                        server.getJavaPath(), store.global().getJavaPath())
                .orElseThrow(() -> new IOException(
                        "No Java found. Install Java and make sure `java` is on PATH, "
                                + "set JAVA_HOME, or set javaPath (per-server or global) in "
                                + paths.configFile()));
        OptionalInt required = JavaRequirements.requiredJava(server.getVersion());
        if (required.isPresent() && java.majorVersion() < required.getAsInt()) {
            throw new IOException("Minecraft " + server.getVersion() + " needs Java "
                    + required.getAsInt() + " or newer, but " + java.command()
                    + " is Java " + java.majorVersion()
                    + ". Install a newer Java or point javaPath (per-server or global) at one.");
        }
        prepareServerDir(paths, server);
        return buildCommand(java.command(), server, store.global(),
                jar.getFileName().toString());
    }

    /** java -Xms -Xmx [jvmArgs...] -jar server.jar nogui [serverArgs...] */
    public static List<String> buildCommand(String javaCommand, ServerConfig server,
                                            GlobalConfig global, String jarFileName) {
        List<String> command = new ArrayList<>();
        command.add(javaCommand);
        command.add("-Xms" + server.effectiveMinMemoryMb(global) + "M");
        command.add("-Xmx" + server.effectiveMaxMemoryMb(global) + "M");
        command.addAll(server.getJvmArgs());
        command.add("-jar");
        command.add(jarFileName);
        command.add("nogui");
        command.addAll(server.getServerArgs());
        return command;
    }

    private static void prepareServerDir(AppPaths paths, ServerConfig server) throws IOException {
        Path dir = paths.serverDir(server.getId());
        Files.createDirectories(dir);
        Path eula = dir.resolve("eula.txt");
        if (Files.exists(eula)) {
            String content = Files.readString(eula);
            if (!content.lines().anyMatch(line -> line.trim().equalsIgnoreCase("eula=true"))) {
                throw new IOException("EULA not accepted in " + eula
                        + " (set eula=true after reading https://aka.ms/MinecraftEULA)");
            }
        } else {
            throw new IOException("Missing " + eula
                    + "; accept the Minecraft EULA (https://aka.ms/MinecraftEULA) and set eula=true");
        }
        Path file = dir.resolve("server.properties");
        ServerPropertiesSync.sync(file, server.getPort(), server.getProperties());
    }
}
