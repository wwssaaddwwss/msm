package org.wwss.msm.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RestartPolicyTest {
    private ServerConfig server(boolean autoRestart, int maxAttempts) {
        ServerConfig server = new ServerConfig("s", ServerType.VANILLA, "1.21.11", null, null, 25565);
        server.setAutoRestart(autoRestart);
        server.setMaxRestartAttempts(maxAttempts);
        return server;
    }

    @Test
    void capAndManualStopAreRespected() {
        ServerConfig server = server(true, 3);
        assertTrue(RestartPolicy.shouldAutoRestart(server, 0, false));
        assertTrue(RestartPolicy.shouldAutoRestart(server, 2, false));
        assertFalse(RestartPolicy.shouldAutoRestart(server, 3, false));
        assertFalse(RestartPolicy.shouldAutoRestart(server, 0, true));
        assertFalse(RestartPolicy.shouldAutoRestart(server(false, 3), 0, false));
        assertFalse(RestartPolicy.shouldAutoRestart(server(true, 0), 0, false));
    }

    @Test
    void negativeDelayClampsToZero() {
        ServerConfig server = server(true, 3);
        server.setRestartDelaySec(-5);
        assertEquals(0, RestartPolicy.delaySec(server));
    }
}
