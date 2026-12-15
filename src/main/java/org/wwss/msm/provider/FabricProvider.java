package org.wwss.msm.provider;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.wwss.msm.core.ServerType;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Fabric server launcher jars from the official Fabric Meta API:
 *   GET /v2/versions/loader/{mc}                    -> loader versions for that game version
 *   GET /v2/versions/installer                      -> installer versions
 *   GET /v2/versions/loader/{mc}/{loader}/{installer}/server/jar -> launcher jar
 * The launcher downloads the vanilla server and loader libraries on first
 * start. Fabric publishes no checksum for it, so downloads are HTTPS-only.
 */
public class FabricProvider implements ServerProvider {
    static final String META_BASE = "https://meta.fabricmc.net/v2/versions";

    @Override
    public ServerType type() {
        return ServerType.FABRIC;
    }

    @Override
    public ResolvedJar resolve(String mcVersion) throws IOException {
        if (mcVersion == null || mcVersion.isBlank() || mcVersion.equalsIgnoreCase("latest")) {
            throw new IOException("Fabric needs an explicit Minecraft version (e.g. 1.21.11)");
        }
        String mc = URLEncoder.encode(mcVersion.trim(), StandardCharsets.UTF_8);
        String loader = pickStableLoader(mc);
        String installer = pickStableInstaller();
        String url = META_BASE + "/loader/" + mc + "/" + loader + "/" + installer + "/server/jar";
        return new ResolvedJar(url, null,
                "fabric mc=" + mcVersion.trim() + " loader=" + loader + " installer=" + installer,
                mcVersion.trim(),
                loader);
    }

    private String pickStableLoader(String encodedMc) throws IOException {
        JsonElement result = HttpJson.get(META_BASE + "/loader/" + encodedMc);
        if (!result.isJsonArray() || result.getAsJsonArray().isEmpty()) {
            throw new IOException("No Fabric loader available for this Minecraft version");
        }
        JsonArray entries = result.getAsJsonArray();
        String first = null;
        for (JsonElement element : entries) {
            JsonObject loader = element.getAsJsonObject().getAsJsonObject("loader");
            if (loader == null) {
                continue;
            }
            String version = loader.get("version").getAsString();
            if (first == null) {
                first = version;
            }
            if (loader.has("stable") && loader.get("stable").getAsBoolean()) {
                return version;
            }
        }
        return first;
    }

    private String pickStableInstaller() throws IOException {
        JsonElement result = HttpJson.get(META_BASE + "/installer");
        if (!result.isJsonArray() || result.getAsJsonArray().isEmpty()) {
            throw new IOException("Fabric Meta returned no installer versions");
        }
        String first = null;
        for (JsonElement element : result.getAsJsonArray()) {
            JsonObject installer = element.getAsJsonObject();
            String version = installer.get("version").getAsString();
            if (first == null) {
                first = version;
            }
            if (installer.has("stable") && installer.get("stable").getAsBoolean()) {
                return version;
            }
        }
        return first;
    }
}
