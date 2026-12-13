# Aura Points installer

Installs **[Aura Points](https://github.com/ToastbutBuried/aura-points)** - the Aura mod for Minecraft 1.21.1 - in a few
seconds: our server's modpack ready to join, or just the mod on NeoForge or Fabric. Aura Points then keeps itself up to date.

## Install

**Windows** - pick one:

PowerShell:
```powershell
irm https://raw.githubusercontent.com/ToastbutBuried/aura-points-installer/main/install-windows.bat -OutFile $env:TEMP\aura-install.bat; & $env:TEMP\aura-install.bat
```

Command Prompt (cmd):
```bat
curl -fsSLo %TEMP%\aura-install.bat https://raw.githubusercontent.com/ToastbutBuried/aura-points-installer/main/install-windows.bat && %TEMP%\aura-install.bat
```

Or download **[install-windows.bat](https://github.com/ToastbutBuried/aura-points-installer/raw/main/install-windows.bat)** and double-click it.

**macOS / Linux** - paste this into a terminal:

```bash
curl -fsSL https://raw.githubusercontent.com/ToastbutBuried/aura-points-installer/main/install.sh | bash
```

It asks one thing:

```
  ? What do you want to install?
    1  Join the Aura server           36 mods, recommended
    2  Join the Aura server + extras  54 mods: Sodium, Iris, maps, JEI, ...
    3  Only Aura Points, NeoForge     the mod + what it needs, for your own worlds
    4  Only Aura Points, Fabric       the same on Fabric (can't join the server)
```

then lets you **Install**, **List the mods** first, or go **Back**. Every mod and version of each option is in
[MODS.md](MODS.md).

The installer finds your launcher and makes a **new** instance (your other instances are never touched):

| Launcher | You get | Updates itself |
|---|---|---|
| **Prism Launcher** / MultiMC | a ready instance - just press Launch | yes |
| ATLauncher | an instance file: Instances tab > Import > pick it | yes |
| Minecraft Launcher | a new installation with its own game folder | yes |
| Modrinth App | a `.mrpack` the app imports | after you paste one line it shows you* |
| none | a folder with the mods | no |

\* Modrinth keeps its launch settings in its own database, so the installer can't set them: instance > Settings >
**Launch hooks** > **Pre-launch**, paste the line (the installer copies it to your clipboard).

More than one launcher? It asks which. No launcher yet? Get [Prism Launcher](https://prismlauncher.org) - it's the easiest.
No Java needed: it uses the one your launcher came with, or downloads a temporary one.

## Updates

When a new Aura Points is out, a small window asks before the game starts:

> **New version available: 5.84.0** - You have 5.83.5. Update before the game starts?
> `No` `Yes` `Yes, don't ask again`

**Yes** downloads it (checksum-checked) and swaps the old jar. **Don't ask again** updates by itself from then on -
delete `aura-updater.properties` (next to `aura-updater.jar`) to be asked again. Offline, GitHub down, or anything
slow: the game just starts with the version you have.

**Crash reports (optional, off until you say yes).** The update window has a box *Send crash reports to Toast*, and
after a crash the next start asks *Minecraft crashed last time - send the report?* (`Never` `No` `Yes` `Always`,
with *Show report* to read exactly what would go out). If you say yes, the crash report is sent to Toast through
Discord with player names, world names, your user folder name, IP/server addresses, e-mails and login tokens removed;
your logs, chat, screenshots and worlds are never sent. A copy of each report sent is kept in `aura-crash-sent/` next
to `aura-updater.jar`. Turn it off: untick the box, or `crashreports=false` in `aura-updater.properties`.

**Old updater?** The updater can't replace itself. When a newer one is out, it tells you once in a small window
(*Download new updater* / *Open its folder*): put the new `aura-updater.jar` in place of the old one while the game
is running or closed. For Prism/MultiMC, running the add-updater line below again does the same.

## Already have an instance? Add auto-updates to it

This makes your own instance ask you before it starts whenever a new Aura Points is out.
It works with **Prism Launcher** and **MultiMC**.

1. **Close the launcher** completely.
2. **Open a terminal.**
   Windows: press the Windows key, type `PowerShell`, press Enter. macOS / Linux: open **Terminal**.
3. **Paste the line for your system** and press Enter.

   Windows:
   ```powershell
   irm https://raw.githubusercontent.com/ToastbutBuried/aura-points-installer/main/add-updater.ps1 | iex
   ```
   macOS / Linux:
   ```bash
   curl -fsSL https://raw.githubusercontent.com/ToastbutBuried/aura-points-installer/main/add-updater.sh | bash
   ```
4. **Type the number** of your instance and press Enter. The ones with Aura Points are marked.
5. **Open the launcher** and start the game as usual.

You only do this once per instance. Running it again gets you the newest updater.

**If it says**
- *Close Prism Launcher / MultiMC first* - the launcher is still open. Close it and paste the line again.
- *already has its own pre-launch command* - the instance already runs something before starting, so nothing was
  changed. Use the steps by hand below if you want to replace it.
- *No Prism/MultiMC instances found* - this only works with those two launchers.

<details>
<summary>Do it by hand instead</summary>

1. Put [`aura-updater.jar`](https://github.com/ToastbutBuried/aura-points-installer/raw/main/aura-updater.jar) in the
   instance folder (right-click the instance -> **Folder**; next to `instance.cfg`).
2. Right-click the instance -> **Edit** -> **Settings** -> **Custom commands**, tick it, and set **Pre-launch command** to:
   ```
   "$INST_JAVA" -jar "$INST_DIR/aura-updater.jar" "$INST_MC_DIR/mods"
   ```

If you ever delete the jar, clear that command too, or Prism won't start the game.
</details>

## Run your own server

In an empty folder on a Linux/macOS server:

```bash
curl -fsSL https://raw.githubusercontent.com/ToastbutBuried/aura-points-installer/main/install-server.sh | bash
```

It asks NeoForge or Fabric and whether you accept the [Minecraft EULA](https://aka.ms/MinecraftEULA), then sets up the
server, Aura Points and what it needs, and a `start.sh` that updates Aura Points on every start. Run the same command in
an existing NeoForge/Fabric 1.21.1 server's folder to only add or update Aura Points.

No questions: `... | bash -s -- --loader fabric --eula --ram 6G --yes` (also `--dir <folder>`, `--autoupdate no`).

## More

- [What each option installs](MODS.md) - every mod and version, also for setting it up by hand
- [How to play Aura Points](https://github.com/ToastbutBuried/aura-points#readme) - auras, keys, quests, [datapack hooks](https://github.com/ToastbutBuried/aura-points/blob/main/docs/reference/datapacks.md)
- [Developing this installer](DEVELOPING.md)

## License

GPL-3.0-or-later, see [LICENSE](LICENSE). The mods in the modpack list belong to their own authors and keep their own licenses.
