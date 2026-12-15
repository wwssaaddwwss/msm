package org.wwss.msm.process;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.wwss.msm.core.ServerState;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerProcessTest {
    @TempDir
    Path tempDir;

    @Test
    void fakeServerReachesRunningAndStopsGracefully() throws Exception {
        Assumptions.assumeFalse(System.getProperty("os.name", "").toLowerCase().contains("win"),
                "fake server script needs a POSIX shell");
        Path script = tempDir.resolve("fake-server.sh");
        Files.writeString(script, """
                #!/bin/sh
                echo '[Server thread/INFO]: Done (1.234s)! For help, type "help"'
                while IFS= read -r line; do
                  echo "got: $line"
                  if [ "$line" = "stop" ]; then
                    echo 'Stopping the server'
                    exit 0
                  fi
                done
                """);

        List<ServerState> states = new CopyOnWriteArrayList<>();
        ServerProcess process = new ServerProcess(1, tempDir.resolve("msm.log"),
                new org.wwss.msm.core.MsmListener() {
                    @Override
                    public void onStateChange(int serverId, ServerState state) {
                        states.add(state);
                    }
                });
        process.start(List.of("sh", script.toString()), tempDir);

        waitFor(() -> process.state() == ServerState.RUNNING);
        process.sendCommand("say hello");
        waitFor(() -> process.recentLog(50).stream().anyMatch(l -> l.equals("got: say hello")));

        process.stop(5);
        waitFor(() -> process.state() == ServerState.STOPPED);
        assertEquals(0, process.exitCode());
        assertTrue(states.contains(ServerState.STARTING));
        assertTrue(states.contains(ServerState.RUNNING));
        assertTrue(Files.readString(tempDir.resolve("msm.log")).contains("Done ("));
    }

    @Test
    void crashingServerIsMarkedCrashed() throws Exception {
        Assumptions.assumeFalse(System.getProperty("os.name", "").toLowerCase().contains("win"),
                "fake server script needs a POSIX shell");
        ServerProcess process = new ServerProcess(2, tempDir.resolve("crash.log"), null);
        process.start(List.of("sh", "-c", "echo boom; exit 3"), tempDir);
        waitFor(() -> process.state() == ServerState.CRASHED);
        assertEquals(3, process.exitCode());
    }

    private static void waitFor(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("condition not met within 10s");
            }
            Thread.sleep(50);
        }
    }
}
