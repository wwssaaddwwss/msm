package org.wwss.msm.provider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DownloaderTest {
    @TempDir
    Path tempDir;

    @Test
    void downloadsAndVerifiesSha1() throws Exception {
        byte[] content = "fake server jar".getBytes(StandardCharsets.UTF_8);
        Path source = tempDir.resolve("source.jar");
        Files.write(source, content);
        String sha1 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(content));

        Path dest = tempDir.resolve("out/server.jar.part");
        Downloader.download(new ResolvedJar(source.toUri().toString(), sha1, "test jar"),
                dest, null);
        assertEquals("fake server jar", Files.readString(dest));
    }

    @Test
    void sha1MismatchDeletesPartialFile() throws Exception {
        Path source = tempDir.resolve("source.jar");
        Files.writeString(source, "fake server jar");
        Path dest = tempDir.resolve("out/server.jar.part");
        assertThrows(Exception.class, () -> Downloader.download(
                new ResolvedJar(source.toUri().toString(), "0000000000000000000000000000000000000000", "test jar"),
                dest, null));
        assertFalse(Files.exists(dest));
    }
}
