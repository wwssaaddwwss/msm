package org.wwss.msm.core;

/**
 * Events pushed from the core to whatever UI is attached (terminal today,
 * a web UI later). The core never calls into a concrete UI.
 */
public interface MsmListener {
    default void onLog(int serverId, String line) {
    }

    default void onStateChange(int serverId, ServerState state) {
    }

    /**
     * A crashed server is about to be auto-restarted: attempt is 1-based,
     * the restart happens after delaySec. Also fired with attempt greater
     * than maxAttempts when the cap is reached and msm gives up.
     */
    default void onAutoRestart(int serverId, int attempt, int maxAttempts, int delaySec) {
    }
}
