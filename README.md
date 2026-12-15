# msm — Minecraft Servers Manager

msm 是一個輕量的 Minecraft Java 版伺服器管理器：終端操作、可同時跑多台、
每台伺服器由一個背景 shim daemon 監管，關掉管理介面伺服器照常運行，
之後重開 msm 會自動重新接上。未來規劃接上網頁介面做遠端操作。

msm is a lightweight manager for Minecraft Java Edition servers. It runs
several servers at the same time from one terminal, watches their state
and logs, and sends them commands. It is not a one-shot launcher: each
server is owned by a detached per-server **shim daemon**, so quitting the
manager leaves servers running, and a later manager rediscovers and
reattaches to them automatically.

msm itself is meant to ship as a native executable (GraalVM
native-image), so running msm does not require a JVM. The game servers
still need Java — msm detects and checks the Java you provide, but never
downloads a JRE.

## Features

- Run multiple servers side by side; start / stop / restart / kill,
  attach to a live console, detach without stopping the server.
- Servers survive the manager: quit the terminal, reopen msm later, and
  running servers are rediscovered with state and log intact.
- One-click `add` for **vanilla** (official Mojang jar, SHA1-verified)
  and **fabric** (official Fabric Meta server launcher).
- Per-server settings: memory, port, own Java executable, JVM/server
  arguments, auto-start, crash auto-restart with an attempt cap,
  graceful-stop timeout, and `server.properties` overrides.
- Decoupled core: the terminal is one front-end over the `ServerManager`
  API; each shim exposes a documented localhost protocol (below) that a
  future web backend will connect to directly.
- Single native executable target; configuration is one JSON file.

## Architecture

```
                ┌─────────────────────────────────────────────┐
                │  manager (terminal UI today, web UI later)  │
                │  ServerManager API + events                 │
                └──────────────┬──────────────────────────────┘
                               │  line-delimited JSON over TCP
                               │  127.0.0.1:<ephemeral port> + token
              ┌────────────────┼────────────────┐
              ▼                ▼                ▼
        ┌───────────┐    ┌───────────┐    ┌───────────┐
        │ shim #1   │    │ shim #2   │    │ shim #3   │   one detached
        │ daemon    │    │ daemon    │    │ daemon    │   daemon per server
        └─────┬─────┘    └─────┬─────┘    └─────┬─────┘
              ▼                ▼                ▼
        game server      game server      game server   (child process,
        (java -jar)      (java -jar)      (java -jar)    never a thread)
```

- The **manager** owns the configuration (`msm.json`), downloads, and
  the UI. It holds no game processes.
- Each **shim** is the same msm program started in hidden
  `--shim <id>` mode, detached from the manager. It owns one game-server
  child process, its log buffer/file, the state machine
  (STOPPED/STARTING/RUNNING/STOPPING/CRASHED) and crash auto-restart
  supervision — so supervision keeps working while no manager is open.
- A shim listens on its own ephemeral **127.0.0.1 port** and publishes
  `{serverId, pid, port, token, startedAt}` to `Servers/<id>/shim.json`.
  Managers discover running servers through that file. Multiple clients
  may connect to the same shim at once (multi-listener): the terminal
  can be attached while a web backend is also subscribed.
- Code layout:

```
org.wwss.msm
├─ core          model, ConfigStore (single source of truth),
│                ServerManager API, events, launch preparation
├─ process       ServerProcess state machine, JavaDetector
├─ provider      Vanilla (Mojang piston-meta) / Fabric (Fabric Meta) downloads
├─ shim          shim daemon, protocol client, detached spawning
└─ ui.terminal   interactive terminal front-end
```

## Installation and building

Requires JDK 21 to build. Running the manager needs no JVM when using
the native executable; the game servers always need your own Java
(see [Java requirement](#java-requirement)).

```sh
./gradlew test     # unit + integration tests
./gradlew build    # fat jar at build/libs/msm-1.0.jar
java -jar build/libs/msm-1.0.jar
./gradlew run      # dev mode: msm home is the gitignored run/ directory
```

Like Minecraft mod development, manual testing data (`msm.json`,
`Servers/`, logs, downloaded jars) lives in `run/`, which is
gitignored and never committed.

### Native executable (Windows)

Install GraalVM (JDK 21) and Visual Studio Build Tools, point
`JAVA_HOME` at GraalVM, then:

```powershell
.\gradlew.bat nativeCompile
```

The executable is produced under `build/native/nativeCompile/msm.exe`.
Regular `build`/`test` do not require GraalVM. The shim re-invokes the
same executable with `--shim <id>`, so no extra files are needed.

> Note: native-image output and the Windows detached-process behavior
> have not yet been verified on a real Windows machine. On POSIX the
> shim is started via `setsid` (new session, immune to terminal SIGHUP);
> on Windows it is a plain child with redirected IO that the manager
> never waits on — it survives the manager exiting, but closing the
> console window with the X button may still deliver CTRL_CLOSE_EVENT.

## Commands

Start msm, then type commands at the `msm>` prompt:

| Command | Description |
| --- | --- |
| `help` | Show command help |
| `list` | List registered servers and their state |
| `add` | Add a server (interactive: name / type / version / memory / port) |
| `remove <id>` | Remove a server (asks whether to delete its files) |
| `start <id>` | Start a server (spawns its shim if needed) |
| `stop <id>` | Stop a server gracefully (sends `stop`, waits, then escalates; shim exits) |
| `restart <id>` | Restart a server |
| `kill <id>` | Force-kill a server (no graceful save; shim exits) |
| `stopall` | Gracefully stop every running server |
| `status [id]` | Show state of one server, or all servers |
| `info <id>` | Show all settings of one server |
| `attach <id>` | Watch a server's log and type commands to it. Type `/detach` to return to the main prompt; the server keeps running |
| `quit` | Exit msm; **servers keep running under their shims** (use `stopall` first if you want them stopped) |

Server types: `vanilla` (official Mojang server jar, SHA1-verified) and
`fabric` (official Fabric server launcher jar from the Fabric Meta API; it
downloads the vanilla server and loader on first start — put mods, including
Fabric API if needed, in the server's `mods/` folder yourself).

## Files and configuration

Everything lives next to the executable (or jar):

```
msm.exe / msm.jar
msm.json            configuration (global defaults + registered servers)
Servers/
  <id>/
    server.jar      downloaded server jar
    eula.txt        written when you accept the EULA during `add`
    server.properties   port + properties overrides synced from msm.json (see below)
    msm.log         game-server log captured by the shim
    shim.json       shim discovery file (port + token) while the shim runs
    shim.log        shim daemon's own stdout/stderr
    shim.lock       single-shim lock file
    ...             world data and everything the server itself creates
```

Set the `MSM_HOME` environment variable to use a different data directory
(useful for testing). `msm.json` is created with defaults on first run.
`add` only asks name/type/version/memory/port; every other setting below
starts at its default and is changed by editing `msm.json` (the shim
reloads it on every (re)start, so edits apply from the next start). Old
`msm.json` files without the newer fields still load — missing fields
mean "use the default".

### Global settings (`global`)

| Field | Default | Meaning |
| --- | --- | --- |
| `defaultMinMemoryMb` / `defaultMaxMemoryMb` | 1024 / 4096 | Memory for servers that do not set their own |
| `javaPath` | unset (detect) | Explicit Java executable for all servers |
| `defaultStopTimeoutSec` | 30 | Graceful-stop timeout when a server sets none |
| `nextId` | 1 | Next server id (managed by msm; ids are never reused) |

### Per-server settings (`servers[]`)

| Field | Default | Meaning |
| --- | --- | --- |
| `id`, `name`, `type`, `version`, `port` | from `add` | `version` is the resolved version actually downloaded (asking for `latest` stores e.g. `1.21.11`) |
| `minMemoryMb`, `maxMemoryMb` | unset | Unset = global defaults |
| `javaPath` | unset | Per-server Java executable; wins over `global.javaPath` (e.g. Java 8 for an old server, Java 21 for a new one) |
| `jvmArgs` | `[]` | Extra JVM arguments after `-Xms`/`-Xmx`, before `-jar` (e.g. Aikar's flags, one string per argument) |
| `serverArgs` | `[]` | Extra arguments for the server jar, after the built-in `nogui` |
| `autoStart` | `false` | Start automatically when msm starts (already-running servers are left alone) |
| `autoRestart` | `false` | Restart after a crash (never after a manual `stop`/`kill`); supervised by the shim, even with no manager open |
| `maxRestartAttempts` | 3 | Auto-restart cap since the last manual start; `0` disables restarting |
| `restartDelaySec` | 5 | Wait before each auto-restart |
| `stopTimeoutSec` | unset | Graceful-stop timeout; unset = `global.defaultStopTimeoutSec` |
| `loaderVersion` | unset | Fabric loader version resolved by `add` (informational; unset for vanilla) |
| `properties` | `{}` | `server.properties` overrides, synced before every start (see below) |
| `createdAt` | set by `add` | When the server was added (epoch millis) |

Example — a Fabric server with Aikar-style flags, auto-start/restart, its
own Java, and a few gameplay overrides:

```json
{
  "global": {
    "defaultMinMemoryMb": 1024,
    "defaultMaxMemoryMb": 4096,
    "defaultStopTimeoutSec": 30,
    "nextId": 2
  },
  "servers": [
    {
      "id": 1,
      "name": "survival",
      "type": "FABRIC",
      "version": "1.21.11",
      "minMemoryMb": 4096,
      "maxMemoryMb": 8192,
      "port": 25565,
      "javaPath": "C:\\Program Files\\Java\\jdk-21\\bin\\java.exe",
      "jvmArgs": ["-XX:+UseG1GC", "-XX:MaxGCPauseMillis=200"],
      "serverArgs": [],
      "autoStart": true,
      "autoRestart": true,
      "maxRestartAttempts": 3,
      "restartDelaySec": 5,
      "stopTimeoutSec": 60,
      "loaderVersion": "0.16.14",
      "properties": {
        "motd": "survival",
        "max-players": "20",
        "online-mode": "true",
        "view-distance": "10"
      },
      "createdAt": 1765800000000
    }
  ]
}
```

### `properties` overrides and server.properties

Gameplay settings are not copied into the model field by field; they stay
in `server.properties`, and the `properties` map is the manager-owned
override layer. Before every start the shim syncs it into the file:

- Keys in `properties` replace the existing line in place, or are appended
  if the file does not have them yet.
- Every other line — comments, keys msm does not know, ordering — is
  preserved exactly.
- `server-port` always comes from the model's `port`, even if `properties`
  contains a `server-port` entry.
- Removing a key from `properties` does **not** remove it from
  `server.properties`; edit the file directly for that.

In `list`/`status`, the FLAGS column shows `A` = autoStart,
`R` = autoRestart, `J` = custom per-server `javaPath`; `info <id>` shows
everything.

## Java requirement

msm looks for Java in this order: the server's own `javaPath`,
`global.javaPath` in `msm.json`, `java` on `PATH`, then
`$JAVA_HOME/bin/java`. A configured path that does not run as Java falls
through to the next candidate. Before starting a server it checks the
version against what the Minecraft version needs (for example 1.21.x needs
Java 21, 1.18–1.20.4 needs Java 17) and refuses with a clear message if the
Java it found is too old.

## Shim protocol

Each shim serves **line-delimited JSON over TCP on 127.0.0.1** (ephemeral
port). This is the interface the future web backend will use: it connects
to the shim port directly and relays to browsers over WebSocket
(browsers cannot speak raw TCP). The terminal manager is just another
client of the same protocol.

Discovery: read `Servers/<id>/shim.json`:

```json
{ "serverId": 1, "pid": 12345, "port": 41023, "token": "<secret>", "startedAt": 1765800000000 }
```

If the file exists but the port does not answer (or rejects the token),
it is stale — delete it and treat the server as stopped.

Handshake: the first line must be a hello with the token; a wrong token
is rejected and the connection closed.

```json
→ {"id":1,"type":"hello","token":"<secret>"}
← {"id":1,"type":"hello","ok":true,"serverId":1,"protocol":1}
```

Requests (each answered with the same `id`, `ok:true`, or
`{"id":N,"type":"error","ok":false,"error":"..."}`):

| Request | Body | Response |
| --- | --- | --- |
| `status` | — | `status`: `{serverId, state, shimPid, gamePid?, exitCode?, restartAttempts, lastError?}` |
| `recentLog` | `{"lines":50}` | `lines`: array of log lines |
| `send` | `{"command":"say hi"}` | ok |
| `start` | — | `status` (manual start; resets auto-restart counter) |
| `restart` | — | `status` |
| `stop` | — | `status`; graceful stop, then the shim exits and deletes `shim.json` |
| `kill` | — | `status`; force-kill, then the shim exits |
| `subscribe` | — | `status`, then event lines on the same connection |

Events (only to subscribed connections; requests still work on the same
connection, and any number of clients may subscribe at once):

```json
← {"type":"event","event":"log","serverId":1,"line":"[Server thread/INFO]: ..."}
← {"type":"event","event":"state","serverId":1,"state":"RUNNING"}
← {"type":"event","event":"autoRestart","serverId":1,"attempt":1,"maxAttempts":3,"delaySec":5}
```

Security: the shim binds **127.0.0.1 only** and requires the per-shim
random token. The token is never printed to the terminal; `shim.json` is
written owner-only (0600) where POSIX permissions are supported — on
Windows it relies on the directory ACLs, so keep the msm folder private.

## License

msm is free software licensed under the **GNU General Public License
v3.0** (GPL-3.0). See [LICENSE](LICENSE) for the full text.
