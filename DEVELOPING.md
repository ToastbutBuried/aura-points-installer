# Developing the installer

```
install-windows.bat  install.ps1      Windows: find/download Java, run aura-installer.jar
install.sh                            Linux/macOS (players, and servers with --server)
install-server.sh                     shortcut for install.sh --server
add-updater.sh  add-updater.ps1       add or update the updater in an existing Prism/MultiMC instance
aura-installer.jar  aura-updater.jar  built jars - committed, the scripts and instances download them from here
modpack-neoforge.json                 the server's mods: name, file, url, sha1/sha512, set needed|server, optional note
requires-neoforge.json  -fabric.json  mods Aura Points needs; publish.sh copies them into the update manifests
MODS.md                               what each installer option installs - made by build.sh from modpack-neoforge.json + requires-*.json
publish.sh                            release step, run by the mod's tools/deploy.sh
src/common/ModJar.java                reading mod ids/versions out of jars (both jars)
src/installer/                        Installer (flow), Ui (terminal look), Launchers, ServerSetup, Net, Json
src/updater/                          AuraUpdater (pre-launch updater), UpdateDialog (the update window)
```

Keep these paths: friends' scripts, instances and old installers use the raw GitHub URLs.

**Build:** `./build.sh` (Java 17 bytecode, no dependencies, warnings are errors), then commit the jars and push.
raw.githubusercontent.com caches ~5 minutes.

**Server mods changed:** edit `modpack-neoforge.json` (sha1 + sha512 + size from Modrinth), run `./build.sh` for MODS.md.

**Release:** `./publish.sh <version> "<notes>"` - GitHub release on ToastbutBuried/aura-points with both jars, then
`latest-neoforge.json` / `latest-fabric.json` (+ the legacy `latest.json` copy for updaters from before 2026-11-03) in
that repo. Manifest: `{version, file, url, sha256, loader, minecraft, loader_version, requires[]}`, `requires` last.

## Installer options

```
java -jar aura-installer.jar [--pack join|extras|neoforge|fabric] [--launcher prism|multimc|modrinth|atlauncher|official|folder]
                             [--name NAME] [--dest DIR] [--yes]
java -jar aura-installer.jar --server [--dir DIR] [--loader neoforge|fabric] [--ram 4G] [--eula] [--autoupdate no] [--yes]
tests: --modpack FILE|URL  --latest FOLDER|URL  --debug   build: --list-mods
```

Interactive: pick an option, then Install / List the mods / Back (Back erases the pick on a colour terminal).
`--pack` skips that step. `--yes` takes every default (option 1, first launcher, EULA no unless `--eula`). Colours only on a real terminal
(`NO_COLOR` turns them off); plain ASCII on the Windows console.

## How each launcher gets the updater

| Launcher | Installer makes | Updater runs as |
|---|---|---|
| Prism / MultiMC | the instance folder (built in `instances/.tmp`, moved in) | `PreLaunchCommand` in instance.cfg, jar in the instance folder |
| ATLauncher | a Prism-format zip (`instance.cfg` + `mmc-pack.json` + `minecraft/`) | its import turns `PreLaunchCommand` into an enabled instance command; jar in `minecraft/` (the only part it copies), command uses `$INST_MC_DIR` (= instance folder there) and `--loader` |
| Minecraft Launcher | profile in launcher_profiles.json + game folder `aura-instances/<name>` | Java agent: `javaArgs` ends with `-javaagent:aura-updater.jar=<loader>` (relative: the launcher starts the game in the game folder) |
| Modrinth App | `.mrpack`, updater in `overrides/` (= instance folder) | the player pastes the Pre-launch hook; hooks live in the app's SQLite db (schema changes monthly), so it isn't written |

Sources checked 2026-12-11: ATLauncher `CommandExecutor`, `InstanceInstaller` (MultiMC import), `ImportPackUtils`;
Modrinth `app-lib` `instance/run.rs`, `launcher/hooks.rs`, migrations.

## Updater

`java -jar aura-updater.jar <mods folder> [manifest folder url] [--loader neoforge|fabric] [--server] [--yes]`
or as a Java agent: `-javaagent:aura-updater.jar=<loader>` (mods folder = working directory's `mods`; never ends the JVM -
if it runs out of time it drops the update before touching the folder). macOS asks with `osascript`, not Swing.

Loader: `--loader` > Prism's `mmc-pack.json` > server files > most jars in the folder > NeoForge. A new version asks in
a window (No / Yes / Yes, don't ask again -> `ask=false` in `aura-updater.properties` next to the jar); servers,
`--yes`, no screen and an empty folder skip the question. The window closes as No after 2 minutes. New jar in first,
then every other copy out (by name `aura-points-*` or mod id). Missing `requires` are added, never replaced. Never
blocks a launch: exit code always 0, a 45 s watchdog (paused while the window is open).

Test against a local manifest: serve a folder with `latest-neoforge.json` (url `http://127.0.0.1:<port>/...`) via
`python3 -m http.server`, then `java -jar aura-updater.jar <mods> http://127.0.0.1:<port>/`.
