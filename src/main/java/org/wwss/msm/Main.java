package org.wwss.msm;

import org.wwss.msm.core.AppPaths;
import org.wwss.msm.core.ServerManager;
import org.wwss.msm.shim.ShimServer;
import org.wwss.msm.ui.terminal.TerminalUi;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.List;

public class Main {
    public static void main(String[] args) throws Exception {
        if (System.getProperty("java.net.preferIPv4Stack") == null) {
            System.setProperty("java.net.preferIPv4Stack", "true");
        }
        List<String> argv = List.of(args);
        int shimIndex = argv.indexOf("--shim");
        if (shimIndex >= 0) {
            // Hidden daemon mode: one shim per server, spawned detached by
            // the manager. Not meant to be run by hand.
            int serverId = Integer.parseInt(argv.get(shimIndex + 1));
            AppPaths paths = AppPaths.detect();
            int homeIndex = argv.indexOf("--home");
            if (homeIndex >= 0 && homeIndex + 1 < argv.size()) {
                paths = new AppPaths(Paths.get(argv.get(homeIndex + 1)));
            }
            new ShimServer(paths, serverId).run();
            return;
        }

        AppPaths paths = AppPaths.detect();
        ServerManager manager = new ServerManager(paths);
        manager.load();
        // Servers live under their shims, not under this process: exiting
        // the manager only disconnects, it does not stop any server.
        Runtime.getRuntime().addShutdownHook(new Thread(manager::shutdown, "msm-disconnect"));
        BufferedReader in = new BufferedReader(
                new InputStreamReader(System.in, StandardCharsets.UTF_8));
        PrintWriter out = new PrintWriter(System.out, true, StandardCharsets.UTF_8);
        new TerminalUi(manager, in, out).run();
    }
}
