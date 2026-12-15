package org.wwss.msm.core;

/**
 * Pure decision logic for auto-restart, kept separate so the cap can be
 * unit-tested without running a process. The attempt counter is reset by a
 * manual start only, so a server that reaches "Done" and then crashes in a
 * loop still hits the cap instead of restarting forever.
 */
public final class RestartPolicy {
    private RestartPolicy() {
    }

    /**
     * @param attemptsSoFar auto-restarts already performed since the last manual start
     * @param manualStop    true when a human (or msm shutdown) stopped the server
     */
    public static boolean shouldAutoRestart(ServerConfig server, int attemptsSoFar,
                                            boolean manualStop) {
        if (manualStop || server == null || !server.isAutoRestart()) {
            return false;
        }
        return attemptsSoFar < Math.max(0, server.getMaxRestartAttempts());
    }

    public static int delaySec(ServerConfig server) {
        return Math.max(0, server.getRestartDelaySec());
    }
}
