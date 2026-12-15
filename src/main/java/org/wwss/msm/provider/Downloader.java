package org.wwss.msm.provider;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.Consumer;

/**
 * Downloads to a caller-provided temporary path and verifies SHA1 when the
 * provider supplies one. On any failure the partial file is deleted, so a
 * failed download never leaves a half-written server.jar behind.
 */
public final class Downloader {
    private Downloader() {
    }

    public static void download(ResolvedJar jar, Path tempDest, Consumer<String> progress)
            throws IOException {
        Files.createDirectories(tempDest.toAbsolutePath().getParent());
        URLConnection conn = java.net.URI.create(jar.url()).toURL().openConnection();
        conn.setRequestProperty("User-Agent", "msm/1.0 (+https://github.com/wwssaaddwwss/msm)");
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(60_000);
        long total = conn.getContentLengthLong();
        MessageDigest sha1 = newSha1();
        long done = 0;
        int lastPercent = -1;
        try (InputStream in = conn.getInputStream();
             OutputStream out = Files.newOutputStream(tempDest)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                sha1.update(buffer, 0, read);
                done += read;
                if (progress != null && total > 0) {
                    int percent = (int) (done * 100 / total);
                    if (percent >= lastPercent + 10 || percent == 100) {
                        lastPercent = percent;
                        progress.accept("Downloading " + jar.description() + ": " + percent
                                + "% (" + (done / 1024 / 1024) + "/" + (total / 1024 / 1024) + " MB)");
                    }
                }
            }
        } catch (IOException e) {
            Files.deleteIfExists(tempDest);
            throw e;
        }
        if (jar.sha1() != null) {
            String actual = HexFormat.of().formatHex(sha1.digest());
            if (!actual.equalsIgnoreCase(jar.sha1())) {
                Files.deleteIfExists(tempDest);
                throw new IOException("SHA1 mismatch for " + jar.description()
                        + ": expected " + jar.sha1() + ", got " + actual);
            }
            if (progress != null) {
                progress.accept("SHA1 verified for " + jar.description());
            }
        }
        if (progress != null) {
            progress.accept("Download complete: " + jar.description()
                    + " (" + (done / 1024 / 1024) + " MB)");
        }
    }

    private static MessageDigest newSha1() {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 not available", e);
        }
    }
}
