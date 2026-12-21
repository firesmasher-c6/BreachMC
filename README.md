<p align="center">
  <img src="assets/banner.svg" alt="BreachMC" width="420">
</p>

<p align="center">
  Run an <a href="https://github.com/EndstoneMC/endstone">Endstone</a> Bedrock server on hosts that don't offer Endstone.
</p>

---

Some hosts only give you a Java container and nothing else. You can't install
Python, you don't have root, and Endstone isn't in their egg list. BreachMC is a
small jar that works around that: you start it like any Java program, and it
sets up Python and Endstone by itself, then launches your server.

BreachMC does not include or modify Endstone. It installs it from PyPI the same
way you would by hand, and starts it.

## Quick start

1. Upload `BreachMC.jar` to your server folder.
2. Set the startup command to:

   ```
   java -jar BreachMC.jar
   ```

3. Start the server. The first start takes a few minutes while Python and
   Endstone download. Later starts skip everything that is already installed.

That's it. Your server runs in the `server/` folder.

You need Java 25, a Linux x86_64 container with glibc 2.31 or newer, and a
writable folder. Alpine (musl) will not work, Bedrock Dedicated Server doesn't
support it.

## Folders

```
BreachMC.jar
breachmc.properties   settings, created on first start
todo/                 imports, see below
bds/                  your old vanilla Bedrock server (optional)
libs/                 everything BreachMC downloads
server/               the Endstone server
```

`libs/` holds Python, the virtual environment and the pip cache. HOME and temp
files are kept in there too, so nothing is written outside your server folder.
You can delete `libs/` at any time, it will simply be downloaded again.

## Moving from a vanilla Bedrock server

Put your old server files in a folder called `bds/` next to the jar before the
first start. BreachMC will let Endstone set up a fresh server in `server/`, then
copy over your worlds, `server.properties`, allowlist, permissions, custom packs
and `config/`.

Your `bds/` folder is left as it was, so you have a backup. If disk space is
tight, set `move-worlds=true` and the worlds are moved instead of copied (no
backup in that case).

This only happens once. If `server/` already exists it is left alone.

## Importing addons, packs and worlds

BreachMC creates a `todo/` folder:

```
todo/
  import/
    addons/           .zip / .mcaddon
    resourcespacks/   .mcpack
    behaviourpacks/   .zip
    world/            .mcworld
  tasks.json
```

Put a file in the matching folder and list it in `tasks.json`. Only listed files
are imported, anything else is ignored. Tasks run on start, before the server
launches.

```json
{
  "tasks": [
    { "type": "addon", "file": "cool.mcaddon", "after": "delete" },
    { "type": "resourcepack", "file": "faces.mcpack", "after": "move" },
    { "type": "behaviourpack", "file": "rules.zip", "after": "keep", "world": "Bedrock level" },
    { "type": "world", "file": "lobby.mcworld", "name": "lobby", "set-level": true, "overwrite": false }
  ]
}
```

| Field | Meaning |
|---|---|
| `type` | `addon`, `resourcepack`, `behaviourpack` or `world` |
| `file` | File name inside the matching `import/` folder |
| `after` | `move` (to `todo/done/`, default), `delete` or `keep` |
| `enable` | Packs: enable in the world (default `true`) |
| `world` | Packs: world to enable them in (default: `level-name`) |
| `name` | Worlds: folder name (default: the world's own name) |
| `set-level` | Worlds: set `level-name` to it (default `true`) |
| `overwrite` | Worlds: replace an existing world (default `false`) |

A finished task gets `"done": true` and is not run again. A failed task gets an
`"error"` and is retried on the next start. Set `todo=false` to turn this off.

## Removing things

Tasks can also remove something that is already installed. Tasks run in order, so
you can remove an old version and import the new one in the same `tasks.json`.

```json
{
  "tasks": [
    { "type": "remove", "target": "world", "name": "old-lobby" },
    { "type": "remove", "target": "resourcepack", "name": "faces" },
    { "type": "remove", "target": "behaviourpack", "uuid": "d4e6a1c2-93b7-4f08-a6d5-2c8e7b9f3a11" },
    { "type": "remove", "target": "addon", "name": "cool", "backup": true },
    { "type": "remove-world", "name": "test", "force": true }
  ]
}
```

| Field | Meaning |
|---|---|
| `type` | `remove` (with `target`), or `remove-world`, `remove-addon`, `remove-resourcepack`, `remove-behaviourpack` |
| `target` | `addon`, `resourcepack`, `behaviourpack` or `world` |
| `name` | Folder name (worlds and packs) or the pack's name from its manifest |
| `uuid` | Packs: the pack's header uuid, as an alternative to `name` |
| `backup` | Move to `todo/removed/` instead of deleting (default `false`) |
| `force` | Worlds: allow removing the active world (`level-name`), default `false` |
| `world` | Packs: only disable it in this world (default: every world) |

Removing a pack deletes it from `resource_packs/` / `behavior_packs/` and takes it
out of every world's `world_resource_packs.json` / `world_behavior_packs.json`.
`addon` removes both the resource and the behaviour pack that match. If nothing
matches, a warning is logged and the task is still marked done.

## Settings

Open `breachmc.properties` after the first start. Every line has a comment.
These are the keys:

| Key | Default | What it does |
|---|---|---|
| `update` | `false` | Upgrade Endstone on every start |
| `endstone-version` | empty | Pin a specific Endstone version |
| `reinstall` | `false` | Wipe `libs/venv` and reinstall Endstone. Set it back to `false` afterwards |
| `setup-only` | `false` | Install everything but don't start the server |
| `migrate` | `true` | Import `bds/` on first start |
| `force-migrate` | `false` | Import `bds/` even if `server/` already exists |
| `move-worlds` | `false` | Move worlds out of `bds/` instead of copying |
| `todo` | `true` | Run the tasks in `todo/tasks.json` on start |
| `bundled-python` | `false` | Always use the downloaded Python, not one from the system |
| `python-version` | `3.13` | Which Python to download |
| `server-dir` | `server` | Name of the server folder |
| `bds-dir` | `bds` | Name of the vanilla server folder |
| `auto-port` | `true` | Use the panel's `SERVER_PORT` as the server port |

Any key can also be set with an environment variable named `BREACHMC_<KEY>`,
in capitals with `-` turned into `_`. For example `BREACHMC_UPDATE=true` or
`BREACHMC_ENDSTONE_VERSION=0.11.15`. This works well with Pterodactyl egg
variables.

### Changing server.properties

You can set Bedrock options from `breachmc.properties` by writing them as
`server.<name>`:

```
server.max-players=50
server.gamemode=creative
server.server-name=My Server
```

They are applied to `server/server.properties` on every start. Everything else
in that file, including comments, stays as it is. Environment variables work
here too: `BREACHMC_PROP_MAX_PLAYERS=50`.

If `auto-port` is on and you haven't set `server.server-port` yourself, the port
from your panel is used.

## Web console

BreachMC starts a password-protected web console (Console, Resources + Activity) so you can
use the server when the panel gives you no terminal.

1. Open `http://<server-ip>:<web-port>/` (default port: the panel's `SERVER_PORT`, TCP).
2. First start with no password set prints a random one once in the console.
3. To set your own, write `web-password=...` in `breachmc.properties`. On the next
   start it is hashed (PBKDF2-SHA256) into `web-password-hash` and the plain text is removed.

Keys: `web-enabled`, `web-port`, `web-host`, `web-password`, `web-password-hash`,
`web-session-hours`, `web-trust-proxy`. Wrong passwords are rate limited. Use a
reverse proxy with HTTPS if the panel is exposed to the internet.

## Stopping the server

Console input is passed through to Endstone, so you can type commands as usual.
When the container is stopped (for example `docker stop`), BreachMC sends `stop`
first so the world is saved properly.

## Troubleshooting

**It can't download anything.** The container needs outbound access to
`pypi.org`, `files.pythonhosted.org`, `github.com`,
`raw.githubusercontent.com`, `release-assets.githubusercontent.com` and the
Endstone / Microsoft download hosts for the Bedrock server.

**Python won't run.** If `libs/` is on a `noexec` mount, nothing inside it can
be executed. Ask your host for a writable volume that allows execution.

**Missing `libcurl.so.4` or similar.** Put the library file in `libs/native/`.
BreachMC adds that folder to `LD_LIBRARY_PATH` for you.

**Colors look wrong in the console.** Set `NO_COLOR=1` to turn them off.

**Server fails to start after changing Python.** Set `reinstall=true` for one
start, or `bundled-python=true`.

## License

MIT, see [LICENSE](LICENSE). Endstone has its own license, and Bedrock Dedicated
Server is covered by the Minecraft EULA, which BreachMC accepts on your behalf
with the `-y` flag when it starts Endstone. By running it you agree to that EULA.

---

## For developers

Requires JDK 25 and Maven.

```
mvn -q clean package
```

The result is `target/BreachMC.jar`, a single shaded jar (jansi,
commons-compress, commons-io).

Source layout, under `src/main/java/com/firesmasher/breachmc`:

```
Main.java        startup flow
Options.java     breachmc.properties + environment overrides
install/         Python provisioning, Endstone install, sandbox env
todo/            todo/ imports (addons, packs, worlds)
server/          server start/stop, BDS migration, server.properties
util/            http, tar, exec, logging, platform checks
```

Every class has a header comment explaining what it is for. Author: firesmasher-c6.
