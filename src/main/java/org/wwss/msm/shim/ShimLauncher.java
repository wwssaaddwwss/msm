package org.wwss.msm.shim;

import org.wwss.msm.Main;
import org.wwss.msm.core.AppPaths;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Spawns the shim daemon as a detached child of this same program
 * ({@code msm --shim <id> --home <dir>}). The manager does not wait for it;
 * stdin is closed off and stdout/stderr go to {@code Servers/<id>/shim.log},
 * so quitting the manager (or closing its terminal) leaves shim and game
 * server running.
 *
 * Detachment details: on POSIX the shim is wrapped in {@code setsid} when
 * available, giving it a new session with no controlling terminal, so
 * SIGHUP from a closing terminal cannot reach it. On Windows there is no
 * ProcessBuilder API for DETACHED_PROCESS/CREATE_NEW_PROCESS_GROUP, so the
 * shim is a plain child with redirected IO that the manager never waits
 * on; it survives the manager exiting, but closing the console window
 * with the X button may still deliver CTRL_CLOSE_EVENT to it (unverified
 * on Windows — see README).
 */
public final class ShimLauncher {
    private ShimLauncher() {
    }

    public static Process spawn(AppPaths paths, int serverId) throws IOException {
        Files.createDirectories(paths.serverDir(serverId));
        List<String> command = new ArrayList<>();
        if (!isWindows() && Files.isExecutable(Paths.get("/usr/bin/setsid"))) {
            command.add("/usr/bin/setsid");
        }
        command.addAll(selfCommand());
        command.add("--shim");
        command.add(String.valueOf(serverId));
        command.add("--home");
        command.add(paths.baseDir().toString());

        Path shimLog = ShimFiles.shimLogFile(paths, serverId);
        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(paths.baseDir().toFile())
                .redirectInput(new File(isWindows() ? "NUL" : "/dev/null"))
                .redirectOutput(ProcessBuilder.Redirect.appendTo(shimLog.toFile()))
                .redirectErrorStream(true);
        builder.environment().put("MSM_HOME", paths.baseDir().toString());
        return builder.start();
    }

    /**
     * Command line that re-invokes this program: the native executable
     * itself, {@code java -jar msm.jar}, or {@code java -cp ... Main} when
     * running from class files (IDE/Gradle/tests).
     */
    static List<String> selfCommand() {
        if (System.getProperty("org.graalvm.nativeimage.imagecode") != null) {
            // Native executable: re-invoke ourselves.
            return List.of(ProcessHandle.current().info().command()
                    .orElseThrow(() -> new IllegalStateException(
                            "Cannot determine native executable path")));
        }
        String java = Paths.get(System.getProperty("java.home"), "bin",
                isWindows() ? "java.exe" : "java").toString();
        try {
            Path codeSource = Paths.get(Main.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            if (Files.isRegularFile(codeSource)
                    && codeSource.getFileName().toString().endsWith(".jar")) {
                return List.of(java, "-Djava.net.preferIPv4Stack=true", "-jar", codeSource.toString());
            }
        } catch (Exception ignored) {
            // fall through to classpath form
        }
        // Class-files form (IDE/Gradle/tests): java.class.path alone is not
        // reliable (e.g. under the JUnit console launcher it names only the
        // launcher jar), so derive the entries from where Main and Gson
        // were actually loaded from.
        List<String> entries = new ArrayList<>();
        addCodeSource(entries, Main.class);
        addCodeSource(entries, com.google.gson.Gson.class);
        String classPath = System.getProperty("java.class.path");
        if (classPath != null && !classPath.isBlank()) {
            entries.add(classPath);
        }
        return List.of(java, "-Djava.net.preferIPv4Stack=true", "-cp", String.join(File.pathSeparator, entries),
                Main.class.getName());
    }

    private static void addCodeSource(List<String> entries, Class<?> type) {
        try {
            Path location = Paths.get(type.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            if (!entries.contains(location.toString())) {
                entries.add(location.toString());
            }
        } catch (Exception ignored) {
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }
}
