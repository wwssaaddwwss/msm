package org.wwss.msm.provider;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.wwss.msm.core.ServerType;

import java.io.IOException;

/**
 * Vanilla server jars from Mojang's official piston-meta manifest.
 * The manifest lists every version; each version document carries the
 * server.jar URL and its SHA1, which the downloader verifies.
 */
public class VanillaProvider implements ServerProvider {
    static final String MANIFEST_URL =
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";

    @Override
    public ServerType type() {
        return ServerType.VANILLA;
    }

    @Override
    public ResolvedJar resolve(String mcVersion) throws IOException {
        JsonObject manifest = HttpJson.get(MANIFEST_URL).getAsJsonObject();
        String wanted = mcVersion;
        if (wanted == null || wanted.isBlank() || wanted.equalsIgnoreCase("latest")) {
            wanted = manifest.getAsJsonObject("latest").get("release").getAsString();
        }
        JsonArray versions = manifest.getAsJsonArray("versions");
        String versionDocUrl = null;
        for (JsonElement element : versions) {
            JsonObject v = element.getAsJsonObject();
            if (wanted.equals(v.get("id").getAsString())) {
                versionDocUrl = v.get("url").getAsString();
                break;
            }
        }
        if (versionDocUrl == null) {
            throw new IOException("Unknown Minecraft version: " + wanted);
        }
        JsonObject doc = HttpJson.get(versionDocUrl).getAsJsonObject();
        JsonObject downloads = doc.getAsJsonObject("downloads");
        if (downloads == null || !downloads.has("server")) {
            throw new IOException("Minecraft " + wanted + " has no official server jar");
        }
        JsonObject server = downloads.getAsJsonObject("server");
        return new ResolvedJar(
                server.get("url").getAsString(),
                server.has("sha1") ? server.get("sha1").getAsString() : null,
                "vanilla " + wanted,
                wanted,
                null);
    }
}
