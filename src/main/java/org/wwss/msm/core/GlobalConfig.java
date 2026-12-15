package org.wwss.msm.core;

public class GlobalConfig {
    public static final int DEFAULT_STOP_TIMEOUT_SEC = 30;

    private int defaultMinMemoryMb = 1024;
    private int defaultMaxMemoryMb = 4096;
    /** Explicit java executable; null/blank means detect from PATH, then JAVA_HOME. */
    private String javaPath;
    /** Graceful-stop timeout used when a server has no stopTimeoutSec of its own. */
    private int defaultStopTimeoutSec = DEFAULT_STOP_TIMEOUT_SEC;
    /** Next server id to hand out. Ids are never reused. */
    private int nextId = 1;

    public int getDefaultMinMemoryMb() { return defaultMinMemoryMb; }
    public void setDefaultMinMemoryMb(int v) { this.defaultMinMemoryMb = v; }
    public int getDefaultMaxMemoryMb() { return defaultMaxMemoryMb; }
    public void setDefaultMaxMemoryMb(int v) { this.defaultMaxMemoryMb = v; }
    public String getJavaPath() { return javaPath; }
    public void setJavaPath(String javaPath) { this.javaPath = javaPath; }
    public int getDefaultStopTimeoutSec() { return defaultStopTimeoutSec; }
    public void setDefaultStopTimeoutSec(int v) { this.defaultStopTimeoutSec = v; }
    public int getNextId() { return nextId; }
    public void setNextId(int nextId) { this.nextId = nextId; }

    public long effectiveDefaultStopTimeoutSec() {
        return defaultStopTimeoutSec > 0 ? defaultStopTimeoutSec : DEFAULT_STOP_TIMEOUT_SEC;
    }
}
