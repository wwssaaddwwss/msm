package org.wwss.msm.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persistent manager-level settings for one registered server.
 *
 * Gameplay settings deliberately do NOT live here as individual fields:
 * they belong in server.properties, and the {@code properties} override map
 * is synced into that file before every start. Everything else here is
 * something only the manager cares about (how to launch, supervise and
 * restart the child process).
 *
 * Null/empty means "use the default / not enabled", so an msm.json written
 * before a field existed still loads unchanged.
 */
public class ServerConfig {
    public static final int DEFAULT_MAX_RESTART_ATTEMPTS = 3;
    public static final int DEFAULT_RESTART_DELAY_SEC = 5;

    private int id;
    private String name;
    private ServerType type;
    /** Resolved Minecraft version actually downloaded (never "latest" for new servers). */
    private String version;
    private Integer minMemoryMb;
    private Integer maxMemoryMb;
    private int port = 25565;

    /** Per-server Java executable; null/blank uses global.javaPath, then detection. */
    private String javaPath;
    /** Extra JVM arguments, inserted after -Xms/-Xmx and before -jar (e.g. Aikar's flags). */
    private List<String> jvmArgs = new ArrayList<>();
    /** Extra arguments passed to the server jar, after the built-in "nogui". */
    private List<String> serverArgs = new ArrayList<>();
    /** Start this server automatically when msm starts. */
    private boolean autoStart;
    /** Restart after a crash (not after a manual stop), up to maxRestartAttempts. */
    private boolean autoRestart;
    private int maxRestartAttempts = DEFAULT_MAX_RESTART_ATTEMPTS;
    private int restartDelaySec = DEFAULT_RESTART_DELAY_SEC;
    /** Graceful-stop timeout; null uses global.defaultStopTimeoutSec. */
    private Integer stopTimeoutSec;
    /** Fabric loader version resolved at add time; null for vanilla. */
    private String loaderVersion;
    /**
     * server.properties overrides (motd, max-players, online-mode,
     * view-distance, ...). Synced into server.properties before every
     * start, preserving other keys already in the file. server-port is
     * always taken from {@link #port}, not from this map.
     */
    private Map<String, String> properties = new LinkedHashMap<>();
    /** When the server was added, epoch millis; 0 for servers predating this field. */
    private long createdAt;

    public ServerConfig() {
    }

    public ServerConfig(String name, ServerType type, String version,
                        Integer minMemoryMb, Integer maxMemoryMb, int port) {
        this.name = name;
        this.type = type;
        this.version = version;
        this.minMemoryMb = minMemoryMb;
        this.maxMemoryMb = maxMemoryMb;
        this.port = port;
    }

    public int getId() { return id; }
    public void setId(int id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public ServerType getType() { return type; }
    public void setType(ServerType type) { this.type = type; }
    public String getVersion() { return version; }
    public void setVersion(String version) { this.version = version; }
    public Integer getMinMemoryMb() { return minMemoryMb; }
    public void setMinMemoryMb(Integer minMemoryMb) { this.minMemoryMb = minMemoryMb; }
    public Integer getMaxMemoryMb() { return maxMemoryMb; }
    public void setMaxMemoryMb(Integer maxMemoryMb) { this.maxMemoryMb = maxMemoryMb; }
    public int getPort() { return port; }
    public void setPort(int port) { this.port = port; }

    public String getJavaPath() { return javaPath; }
    public void setJavaPath(String javaPath) { this.javaPath = javaPath; }

    public List<String> getJvmArgs() {
        if (jvmArgs == null) {
            jvmArgs = new ArrayList<>();
        }
        return jvmArgs;
    }
    public void setJvmArgs(List<String> jvmArgs) {
        this.jvmArgs = jvmArgs != null ? new ArrayList<>(jvmArgs) : new ArrayList<>();
    }

    public List<String> getServerArgs() {
        if (serverArgs == null) {
            serverArgs = new ArrayList<>();
        }
        return serverArgs;
    }
    public void setServerArgs(List<String> serverArgs) {
        this.serverArgs = serverArgs != null ? new ArrayList<>(serverArgs) : new ArrayList<>();
    }

    public boolean isAutoStart() { return autoStart; }
    public void setAutoStart(boolean autoStart) { this.autoStart = autoStart; }
    public boolean isAutoRestart() { return autoRestart; }
    public void setAutoRestart(boolean autoRestart) { this.autoRestart = autoRestart; }
    public int getMaxRestartAttempts() { return maxRestartAttempts; }
    public void setMaxRestartAttempts(int maxRestartAttempts) {
        this.maxRestartAttempts = maxRestartAttempts;
    }
    public int getRestartDelaySec() { return restartDelaySec; }
    public void setRestartDelaySec(int restartDelaySec) { this.restartDelaySec = restartDelaySec; }

    public Integer getStopTimeoutSec() { return stopTimeoutSec; }
    public void setStopTimeoutSec(Integer stopTimeoutSec) { this.stopTimeoutSec = stopTimeoutSec; }

    public String getLoaderVersion() { return loaderVersion; }
    public void setLoaderVersion(String loaderVersion) { this.loaderVersion = loaderVersion; }

    public Map<String, String> getProperties() {
        if (properties == null) {
            properties = new LinkedHashMap<>();
        }
        return properties;
    }
    public void setProperties(Map<String, String> properties) {
        this.properties = properties != null ? new LinkedHashMap<>(properties) : new LinkedHashMap<>();
    }

    public long getCreatedAt() { return createdAt; }
    public void setCreatedAt(long createdAt) { this.createdAt = createdAt; }

    public int effectiveMinMemoryMb(GlobalConfig global) {
        return minMemoryMb != null ? minMemoryMb : global.getDefaultMinMemoryMb();
    }

    public int effectiveMaxMemoryMb(GlobalConfig global) {
        return maxMemoryMb != null ? maxMemoryMb : global.getDefaultMaxMemoryMb();
    }

    /** Per-server javaPath wins; otherwise the global one (may still be null = detect). */
    public String effectiveJavaPath(GlobalConfig global) {
        if (javaPath != null && !javaPath.isBlank()) {
            return javaPath.trim();
        }
        return global.getJavaPath();
    }

    public boolean hasCustomJavaPath() {
        return javaPath != null && !javaPath.isBlank();
    }

    public long effectiveStopTimeoutSec(GlobalConfig global) {
        if (stopTimeoutSec != null && stopTimeoutSec > 0) {
            return stopTimeoutSec;
        }
        return global.effectiveDefaultStopTimeoutSec();
    }

    /** Normalizes collections that an old/hand-edited JSON may have left null. */
    void normalize() {
        getJvmArgs();
        getServerArgs();
        getProperties();
    }
}
