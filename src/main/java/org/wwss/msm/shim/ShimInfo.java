package org.wwss.msm.shim;

/**
 * Discovery record a shim daemon writes to {@code Servers/<id>/shim.json}
 * so any manager (terminal today, a web backend later) can find the shim's
 * localhost port and authenticate to it. The token is a per-shim secret:
 * it is never printed to the terminal, and the file is owner-only where
 * the filesystem supports POSIX permissions.
 */
public class ShimInfo {
    private int serverId;
    private long pid;
    private int port;
    private String token;
    private long startedAt;

    public ShimInfo() {
    }

    public ShimInfo(int serverId, long pid, int port, String token, long startedAt) {
        this.serverId = serverId;
        this.pid = pid;
        this.port = port;
        this.token = token;
        this.startedAt = startedAt;
    }

    public int getServerId() { return serverId; }
    public void setServerId(int serverId) { this.serverId = serverId; }
    public long getPid() { return pid; }
    public void setPid(long pid) { this.pid = pid; }
    public int getPort() { return port; }
    public void setPort(int port) { this.port = port; }
    public String getToken() { return token; }
    public void setToken(String token) { this.token = token; }
    public long getStartedAt() { return startedAt; }
    public void setStartedAt(long startedAt) { this.startedAt = startedAt; }

    public boolean looksValid(int expectedServerId) {
        return serverId == expectedServerId && port > 0 && port <= 65535
                && token != null && !token.isBlank();
    }
}
