package org.wwss.msm.provider;

/**
 * A downloadable server jar. sha1 is null when the provider publishes no
 * checksum (Fabric). mcVersion is the resolved Minecraft version actually
 * being downloaded (so "latest" is stored as the real version);
 * loaderVersion is the Fabric loader version, null for vanilla.
 */
public record ResolvedJar(String url, String sha1, String description,
                          String mcVersion, String loaderVersion) {
    public ResolvedJar(String url, String sha1, String description) {
        this(url, sha1, description, null, null);
    }
}
