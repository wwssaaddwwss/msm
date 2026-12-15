package org.wwss.msm.shim;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.wwss.msm.core.AppPaths;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.Optional;

/** Reads/writes the per-server {@code shim.json} discovery file. */
public final class ShimFiles {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private ShimFiles() {
    }

    public static Path infoFile(AppPaths paths, int serverId) {
        return paths.serverDir(serverId).resolve("shim.json");
    }

    public static Path lockFile(AppPaths paths, int serverId) {
        return paths.serverDir(serverId).resolve("shim.lock");
    }

    public static Path shimLogFile(AppPaths paths, int serverId) {
        return paths.serverDir(serverId).resolve("shim.log");
    }

    /** Atomic write (temp file + move), owner-only permissions where supported. */
    public static void write(AppPaths paths, ShimInfo info) throws IOException {
        Path file = infoFile(paths, info.getServerId());
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, GSON.toJson(info), StandardCharsets.UTF_8);
        restrictPermissions(tmp);
        try {
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException atomicFailed) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
        restrictPermissions(file);
    }

    public static Optional<ShimInfo> read(AppPaths paths, int serverId) {
        Path file = infoFile(paths, serverId);
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            ShimInfo info = GSON.fromJson(reader, ShimInfo.class);
            if (info != null && info.looksValid(serverId)) {
                return Optional.of(info);
            }
        } catch (Exception ignored) {
            // Broken discovery file is treated as stale by the caller.
        }
        return Optional.empty();
    }

    public static void delete(AppPaths paths, int serverId) {
        try {
            Files.deleteIfExists(infoFile(paths, serverId));
        } catch (IOException ignored) {
            // Best effort; a leftover file is cleaned up as stale later.
        }
    }

    private static void restrictPermissions(Path file) {
        try {
            Files.setPosixFilePermissions(file, EnumSet.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (Exception ignored) {
            // Windows has no POSIX permissions; the file then relies on the
            // directory ACLs. The token still only ever travels over the
            // loopback connection, never to the terminal.
        }
    }
}
