package org.wwss.msm.core;

import java.util.ArrayList;
import java.util.List;

public class MsmConfig {
    private GlobalConfig global = new GlobalConfig();
    private List<ServerConfig> servers = new ArrayList<>();

    public GlobalConfig getGlobal() { return global; }
    public void setGlobal(GlobalConfig global) { this.global = global; }
    public List<ServerConfig> getServers() { return servers; }
    public void setServers(List<ServerConfig> servers) { this.servers = servers; }
}
