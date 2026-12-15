package org.wwss.msm.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The single in-memory copy of the configuration. Loaded once at startup;
 * every mutation is saved immediately and the id/name indexes are rebuilt,
 * so the UI, process layer and disk never disagree.
 */
public class ConfigStore {
    private final AppPaths paths;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private MsmConfig config;
    private final Map<Integer, ServerConfig> byId = new HashMap<>();
    private final Map<String, List<ServerConfig>> byName = new HashMap<>();

    public ConfigStore(AppPaths paths) {
        this.paths = paths;
    }

    public synchronized void load() throws IOException {
        Files.createDirectories(paths.baseDir());
        Files.createDirectories(paths.serversDir());
        Path file = paths.configFile();
        if (Files.exists(file)) {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                config = gson.fromJson(reader, MsmConfig.class);
            }
            if (config == null) {
                throw new IOException("Config file is empty or broken: " + file);
            }
            if (config.getGlobal() == null) {
                config.setGlobal(new GlobalConfig());
            }
            if (config.getServers() == null) {
                config.setServers(new ArrayList<>());
            }
            // Old/hand-edited files may leave newer collection fields null.
            config.getServers().forEach(ServerConfig::normalize);
            // Keep nextId ahead of every existing id even if the file was hand-edited.
            int maxId = config.getServers().stream().mapToInt(ServerConfig::getId).max().orElse(0);
            if (config.getGlobal().getNextId() <= maxId) {
                config.getGlobal().setNextId(maxId + 1);
            }
        } else {
            config = new MsmConfig();
            save();
        }
        rebuildIndexes();
    }

    public synchronized void save() throws IOException {
        Files.createDirectories(paths.baseDir());
        Path file = paths.configFile();
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, gson.toJson(config), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException atomicFailed) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void rebuildIndexes() {
        byId.clear();
        byName.clear();
        for (ServerConfig server : config.getServers()) {
            byId.put(server.getId(), server);
            byName.computeIfAbsent(server.getName(), k -> new ArrayList<>()).add(server);
        }
    }

    public synchronized GlobalConfig global() {
        return config.getGlobal();
    }

    public synchronized List<ServerConfig> servers() {
        return Collections.unmodifiableList(new ArrayList<>(config.getServers()));
    }

    public synchronized ServerConfig findById(int id) {
        return byId.get(id);
    }

    public synchronized List<ServerConfig> findByName(String name) {
        return new ArrayList<>(byName.getOrDefault(name, Collections.emptyList()));
    }

    /** Assigns the next id, registers the server and saves. */
    public synchronized ServerConfig add(ServerConfig server) throws IOException {
        server.setId(config.getGlobal().getNextId());
        config.getGlobal().setNextId(server.getId() + 1);
        config.getServers().add(server);
        rebuildIndexes();
        save();
        return server;
    }

    public synchronized boolean remove(int id) throws IOException {
        boolean removed = config.getServers().removeIf(s -> s.getId() == id);
        if (removed) {
            rebuildIndexes();
            save();
        }
        return removed;
    }

    /** Persists changes made to an already-registered server (or global settings). */
    public synchronized void update() throws IOException {
        rebuildIndexes();
        save();
    }
}
