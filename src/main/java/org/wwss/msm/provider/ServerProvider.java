package org.wwss.msm.provider;

import org.wwss.msm.core.ServerType;

import java.io.IOException;

public interface ServerProvider {
    ServerType type();

    /**
     * Resolves a Minecraft version (or "latest" where supported) to a
     * downloadable server jar. Does not download anything.
     */
    ResolvedJar resolve(String mcVersion) throws IOException;
}
