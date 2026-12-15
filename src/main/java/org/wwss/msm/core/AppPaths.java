package org.wwss.msm.core;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Resolves where msm keeps its data. Replaces the old jarDir() helper, which
 * assumed a jar file and breaks under GraalVM native-image.
 *
 * Order: MSM_HOME env var, msm.home system property, otherwise the directory
 * containing the running jar/executable, otherwise the working directory
 * (typical when running from IDE/Gradle classes).
 */
public class AppPaths {
    private final Path baseDir;

    public AppPaths(Path baseDir) {
        this.baseDir = baseDir.toAbsolutePath().normalize();
    }

    public static AppPaths detect() {
        String env = System.getenv("MSM_HOME");
        if (env != null && !env.isBlank()) {
            return new AppPaths(Paths.get(env));
        }
        String prop = System.getProperty("msm.home");
        if (prop != null && !prop.isBlank()) {
            return new AppPaths(Paths.get(prop));
        }
        try {
            Path codeSource = Paths.get(AppPaths.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            File f = codeSource.toFile();
            if (f.isFile() && f.getParentFile() != null) {
                // Running from a jar, or from the native executable.
                return new AppPaths(f.getParentFile().toPath());
            }
        } catch (Exception ignored) {
            // fall through to working directory
        }
        return new AppPaths(Paths.get("").toAbsolutePath());
    }

    public Path baseDir() { return baseDir; }
    public Path configFile() { return baseDir.resolve("msm.json"); }
    public Path serversDir() { return baseDir.resolve("Servers"); }
    public Path serverDir(int id) { return serversDir().resolve(String.valueOf(id)); }
    public Path serverJar(int id) { return serverDir(id).resolve("server.jar"); }
}
