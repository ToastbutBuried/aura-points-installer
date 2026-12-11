import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** The launchers the installer knows, and how to make a new instance in each. Existing instances are never touched. */
final class Launchers {
	private Launchers() {
	}

	abstract static class Launcher {
		final String id, label;
		final Path dir;

		Launcher(String id, String label, Path dir) {
			this.id = id;
			this.label = label;
			this.dir = dir;
		}

		/** What you get in this launcher, for the "which launcher?" list. */
		String hint() {
			return switch (id) {
				case "prism", "multimc" -> "new instance, updates itself";
				case "official" -> "new installation, updates itself";
				case "atlauncher" -> "instance file to import, updates itself";
				default -> "modpack file to import, + one line to paste";
			};
		}

		abstract void install(String name, Installer.Loader loader, List<Installer.Mod> mods, Path stage) throws Exception;
	}

	/** Every launcher on this computer, the easiest first. */
	static List<Launcher> detect() {
		Path home = Installer.HOME;
		boolean win = Installer.WIN, mac = Installer.MAC;
		Path appData = Path.of(Installer.env("APPDATA", home.resolve("AppData/Roaming").toString()));
		Path support = home.resolve("Library/Application Support");
		Path share = Path.of(Installer.env("XDG_DATA_HOME", home.resolve(".local/share").toString()));
		Path base = win ? appData : mac ? support : share;
		List<Launcher> out = new ArrayList<>();

		// Prism (normal, Flatpak, Scoop) and MultiMC share one instance format
		List<Path> prism = win ? List.of(appData.resolve("PrismLauncher"), home.resolve("scoop/persist/prismlauncher"))
				: mac ? List.of(support.resolve("PrismLauncher"))
				: List.of(share.resolve("PrismLauncher"), home.resolve(".var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher"));
		for (Path p : prism) if (Files.isRegularFile(p.resolve("prismlauncher.cfg"))) out.add(new MMC("prism", "Prism Launcher", p, "prismlauncher.cfg"));
		List<Path> multimc = new ArrayList<>(List.of(home.resolve("MultiMC"), home.resolve("Desktop/MultiMC"), home.resolve("Downloads/MultiMC")));
		if (win) multimc.add(Path.of("C:/MultiMC"));
		if (mac) multimc.add(Path.of("/Applications/MultiMC.app/Data"));
		if (!win && !mac) multimc.add(share.resolve("multimc"));
		for (Path p : multimc) if (Files.isRegularFile(p.resolve("multimc.cfg"))) out.add(new MMC("multimc", "MultiMC", p, "multimc.cfg"));

		// the Modrinth App and ATLauncher import .mrpack files
		for (String n : List.of("ModrinthApp", "com.modrinth.theseus")) {
			if (Files.isDirectory(base.resolve(n))) {
				out.add(new Mrpack("modrinth", "Modrinth App", base.resolve(n)));
				break;
			}
		}
		for (Path p : List.of(base.resolve("ATLauncher"), base.resolve("atlauncher"), home.resolve(".atlauncher"))) {
			if (Files.isDirectory(p)) {
				out.add(new AtlZip(p));
				break;
			}
		}

		Path dotmc = win ? appData.resolve(".minecraft") : mac ? support.resolve("minecraft") : home.resolve(".minecraft");
		if (Files.isRegularFile(dotmc.resolve("launcher_profiles.json"))) out.add(new Official(dotmc));
		return out;
	}


	static void copyMods(List<Installer.Mod> mods, Path to) throws IOException {
		Files.createDirectories(to);
		for (Installer.Mod m : mods) Files.copy(m.path(), to.resolve(m.file()), StandardCopyOption.REPLACE_EXISTING);
	}

	/** Prism Launcher / MultiMC: a folder with instance.cfg, mmc-pack.json and minecraft/mods, updater wired in. */
	static final class MMC extends Launcher {
		final String cfg;

		MMC(String id, String label, Path dir, String cfg) {
			super(id, label, dir);
			this.cfg = cfg;
		}

		Path instances() throws IOException {
			String instDir = "instances";
			for (String line : Files.readAllLines(dir.resolve(cfg))) {
				if (line.startsWith("InstanceDir=")) instDir = unquote(line.substring("InstanceDir=".length()).trim());
			}
			Path p = Path.of(instDir);
			return p.isAbsolute() ? p : dir.resolve(instDir);
		}

		@Override
		void install(String name, Installer.Loader loader, List<Installer.Mod> mods, Path stage) throws Exception {
			// The launcher watches its instances folder: an instance that shows up half-built (no instance.cfg yet)
			// is taken for broken and never looked at again. So, like Prism itself, build it in instances/.tmp
			// and move it in at the end in one step.
			Path instances = instances();
			Path inst = Installer.unique(instances, Installer.folderName(name), "");
			Path build = instances.resolve(".tmp").resolve("aura-" + Long.toHexString(System.nanoTime()));
			boolean updates = writeInstance(build, name, loader, mods, false);
			if (updates) Ui.step("Auto-update", "on - asks before installing a new version");
			try {
				Files.move(build, inst, StandardCopyOption.ATOMIC_MOVE);
			} catch (IOException e) {
				Files.move(build, inst);
			}
			Ui.step("Instance", "\"" + name + "\"");
			Ui.done("Open " + label + ", pick " + Ui.bold("\"" + name + "\"") + " and press " + Ui.bold("Launch") + ".",
					Ui.dim("Not showing? Restart " + label + ". The first start downloads Minecraft " + loader.mc()),
					Ui.dim("and " + loader.label() + " - give it a few minutes."),
					Ui.dim("Folder: " + inst));
		}
	}

	/**
	 * A Prism/MultiMC instance in folder build: instance.cfg, mmc-pack.json, minecraft/mods, and the updater as pre-launch
	 * command. forImport = for another launcher's import (ATLauncher): the updater goes inside minecraft/ (only that is
	 * copied over) and the command names the loader (there is no mmc-pack.json after the import). True if the updater is in.
	 */
	static boolean writeInstance(Path build, String name, Installer.Loader loader, List<Installer.Mod> mods, boolean forImport) throws IOException {
		copyMods(mods, build.resolve("minecraft/mods"));
		StringBuilder c = new StringBuilder("[General]\nConfigVersion=1.2\nInstanceType=OneSix\niconKey=default\n");
		c.append("name=").append(name).append('\n');
		byte[] jar = Net.updaterJar();
		if (jar != null) {
			// Aura Points keeps itself current: the updater runs before every launch (Qt's own escaping of the quotes)
			Files.write(forImport ? build.resolve("minecraft/aura-updater.jar") : build.resolve("aura-updater.jar"), jar);
			c.append("notes=Made by the Aura Points installer. When a new Aura Points is out, it asks before the game starts.\n");
			c.append("OverrideCommands=true\n");
			c.append(forImport
					? "PreLaunchCommand=\\\"$INST_JAVA\\\" -jar \\\"$INST_MC_DIR/aura-updater.jar\\\" \\\"$INST_MC_DIR/mods\\\" --loader " + loader.id() + "\n"
					: "PreLaunchCommand=\\\"$INST_JAVA\\\" -jar \\\"$INST_DIR/aura-updater.jar\\\" \\\"$INST_MC_DIR/mods\\\"\n");
			c.append("PostExitCommand=\nWrapperCommand=\n");
		}
		Files.writeString(build.resolve("instance.cfg"), c.toString());
		String components = loader.fabric()
				? "        { \"uid\": \"net.fabricmc.intermediary\", \"version\": \"" + loader.mc() + "\", \"dependencyOnly\": true },\n"
				+ "        { \"uid\": \"net.fabricmc.fabric-loader\", \"version\": \"" + loader.version() + "\" }"
				: "        { \"uid\": \"net.neoforged\", \"version\": \"" + loader.version() + "\" }";
		Files.writeString(build.resolve("mmc-pack.json"), "{\n    \"components\": [\n"
				+ "        { \"uid\": \"net.minecraft\", \"version\": \"" + loader.mc() + "\", \"important\": true },\n"
				+ components + "\n    ],\n    \"formatVersion\": 1\n}\n");
		return jar != null;
	}

	/** ATLauncher: a Prism-format instance zip. Its import keeps the pre-launch command and switches commands on. */
	static final class AtlZip extends Launcher {
		AtlZip(Path dir) {
			super("atlauncher", "ATLauncher", dir);
		}

		@Override
		void install(String name, Installer.Loader loader, List<Installer.Mod> mods, Path stage) throws Exception {
			Path build = stage.resolve("instance");
			boolean updates = writeInstance(build, name, loader, mods, true);
			Path out = Installer.unique(Installer.downloads(), Installer.folderName(name), ".zip");
			try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(out)); var files = Files.walk(build)) {
				for (Path f : (Iterable<Path>) files.filter(Files::isRegularFile).sorted()::iterator) {
					zip.putNextEntry(new ZipEntry(build.relativize(f).toString().replace('\\', '/')));
					Files.copy(f, zip);
					zip.closeEntry();
				}
			}
			if (updates) Ui.step("Auto-update", "on - asks before installing a new version");
			Ui.step("Import file", out.getFileName().toString());
			Ui.done("In ATLauncher: " + Ui.bold("Instances") + " tab > " + Ui.bold("Import") + " > Browse > pick "
							+ Ui.bold(out.getFileName().toString()) + " > Import.",
					Ui.dim("File: " + out));
			Installer.open(out.getParent());
		}
	}

	/** Modrinth App: a .mrpack (with the updater inside) and the pre-launch hook to paste once. */
	static final class Mrpack extends Launcher {
		Mrpack(String id, String label, Path dir) {
			super(id, label, dir);
		}

		@Override
		void install(String name, Installer.Loader loader, List<Installer.Mod> mods, Path stage) throws Exception {
			Path out = Installer.unique(Installer.downloads(), Installer.folderName(name), ".mrpack");
			byte[] jar = Net.updaterJar();
			writeMrpack(out, name, loader, mods, jar);
			Ui.step("Modpack", out.getFileName().toString());
			if (jar == null) {
				Ui.done("The Modrinth App opens it now. If not: + (Create) > Import > From file > pick it.", Ui.dim("File: " + out));
			} else {
				String hook = "\"$INST_JAVA\" -jar \"$INST_DIR/aura-updater.jar\" \"$INST_DIR/mods\" --loader " + loader.id();
				boolean copied = copyToClipboard(hook);
				Ui.done("1. The Modrinth App opens the file now (if not: + Create > Import > From file).",
						"2. For auto-update: the new instance > Settings > " + Ui.bold("Launch hooks") + " > turn on custom hooks,",
						"   and paste this as " + Ui.bold("Pre-launch") + (copied ? " (it's on your clipboard):" : ":"),
						"",
						"   " + Ui.cyan(hook),
						"",
						Ui.dim("Skip step 2 and it still works - just run this installer again for a new Aura Points."));
			}
			Installer.open(out);
		}
	}

	/** Windows clip, macOS pbcopy, Linux wl-copy/xclip - these keep the text after the installer ends. */
	static boolean copyToClipboard(String text) {
		List<List<String>> tries = Installer.WIN ? List.of(List.of("clip")) : Installer.MAC ? List.of(List.of("pbcopy"))
				: List.of(List.of("wl-copy"), List.of("xclip", "-selection", "clipboard"));
		for (List<String> cmd : tries) {
			try {
				Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
				try (var in = p.getOutputStream()) {
					in.write(text.getBytes(StandardCharsets.UTF_8));
				}
				if (p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0) return true;
			} catch (Exception ignored) {
				// try the next one
			}
		}
		return false;
	}

	static void writeMrpack(Path out, String name, Installer.Loader loader, List<Installer.Mod> mods, byte[] updater) throws Exception {
		StringBuilder files = new StringBuilder();
		List<Installer.Mod> bundled = new ArrayList<>();
		for (Installer.Mod m : mods) {
			if (!m.modrinthHost()) {
				bundled.add(m);
				continue;
			}
			if (files.length() > 0) files.append(",\n");
			files.append("    {\"path\": ").append(Json.quote("mods/" + m.file()))
					.append(", \"hashes\": {\"sha1\": ").append(Json.quote(m.sha1())).append(", \"sha512\": ").append(Json.quote(m.sha512()))
					.append("}, \"downloads\": [").append(Json.quote(m.url())).append("], \"fileSize\": ").append(m.size()).append('}');
		}
		String index = "{\n  \"formatVersion\": 1,\n  \"game\": \"minecraft\",\n  \"versionId\": \"aura-" + Instant.now().getEpochSecond() + "\",\n"
				+ "  \"name\": " + Json.quote(name) + ",\n  \"summary\": \"Aura Points\",\n  \"files\": [\n" + files + "\n  ],\n"
				+ "  \"dependencies\": {\"minecraft\": " + Json.quote(loader.mc()) + ", " + Json.quote(loader.fabric() ? "fabric-loader" : "neoforge")
				+ ": " + Json.quote(loader.version()) + "}\n}\n";
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(out))) {
			zip.putNextEntry(new ZipEntry("modrinth.index.json"));
			zip.write(index.getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
			if (updater != null) {
				// overrides/ lands in the instance folder
				zip.putNextEntry(new ZipEntry("overrides/aura-updater.jar"));
				zip.write(updater);
				zip.closeEntry();
			}
			// mods from other hosts (FTB's own download server) go inside the pack
			for (Installer.Mod m : bundled) {
				zip.putNextEntry(new ZipEntry("overrides/mods/" + m.file()));
				Files.copy(m.path(), zip);
				zip.closeEntry();
			}
		}
	}

	/** The official Minecraft Launcher: the loader installed into .minecraft, a profile with its own game folder. */
	static final class Official extends Launcher {
		Official(Path dotmc) {
			super("official", "Minecraft Launcher", dotmc);
		}

		@Override
		void install(String name, Installer.Loader loader, List<Installer.Mod> mods, Path stage) throws Exception {
			Ui.pressEnter("Close the Minecraft Launcher if it's open, then press Enter");
			String v = loader.version();
			String versionId = loader.fabric() ? "fabric-loader-" + v + "-" + loader.mc() : "neoforge-" + v;
			Path versionJson = dir.resolve("versions/" + versionId + "/" + versionId + ".json");
			if (!Files.isRegularFile(versionJson)) {
				Ui.busy("Install", "installing " + loader.label() + " (takes a minute) ...");
				if (loader.fabric()) {
					// Fabric is just a version profile (the launcher fetches the libraries itself) - the file Fabric's installer writes
					byte[] profile = Net.bytes("https://meta.fabricmc.net/v2/versions/loader/" + loader.mc() + "/" + v + "/profile/json");
					if (!versionId.equals(Json.str(Json.obj(Json.parse(new String(profile, StandardCharsets.UTF_8))).get("id")))) {
						throw new IOException("Fabric's version list sent something unexpected");
					}
					Files.createDirectories(versionJson.getParent());
					Files.write(versionJson, profile);
				} else {
					Path installer = stage.resolve("neoforge-installer.jar");
					Files.write(installer, Net.bytes("https://maven.neoforged.net/releases/net/neoforged/neoforge/" + v + "/neoforge-" + v + "-installer.jar"));
					try {
						Net.runQuietly(stage, ProcessHandle.current().info().command().orElse("java"), "-jar", installer.toString(), "--install-client", dir.toString());
					} catch (IOException e) {
						throw new IOException("the NeoForge installer failed (" + e.getMessage() + ")");
					}
					if (!Files.isRegularFile(versionJson)) throw new IOException("the NeoForge installer failed");
				}
				Ui.busyDone("Install", loader.label());
			}
			Path game = Installer.unique(dir.resolve("aura-instances"), Installer.folderName(name), "");
			copyMods(mods, game.resolve("mods"));
			// no pre-launch hook here: the updater runs as a Java agent inside the game, before the mod loader.
			// The launcher starts the game in its game folder, so the relative path works (and has no spaces).
			byte[] jar = Net.updaterJar();
			if (jar != null) Files.write(game.resolve("aura-updater.jar"), jar);

			// add the profile (a backup of the file first)
			Path profiles = dir.resolve("launcher_profiles.json");
			Files.copy(profiles, dir.resolve("launcher_profiles.json.before-aura"), StandardCopyOption.REPLACE_EXISTING);
			Map<String, Object> root = Json.obj(Json.parse(Files.readString(profiles)));
			Map<String, Object> all = Json.obj(root.computeIfAbsent("profiles", k -> new LinkedHashMap<String, Object>()));
			Map<String, Object> prof = new LinkedHashMap<>();
			String now = Instant.now().toString();
			prof.put("created", now);
			prof.put("gameDir", game.toString());
			prof.put("icon", "Lightning");
			// the launcher's own default flags, more memory for the modpack, and the updater
			prof.put("javaArgs", "-Xmx4G -XX:+UnlockExperimentalVMOptions -XX:+UseG1GC -XX:G1NewSizePercent=20 -XX:G1ReservePercent=20"
					+ " -XX:MaxGCPauseMillis=50 -XX:G1HeapRegionSize=32M" + (jar != null ? " -javaagent:aura-updater.jar=" + loader.id() : ""));
			prof.put("lastUsed", now);
			prof.put("lastVersionId", versionId);
			prof.put("name", name);
			prof.put("type", "custom");
			all.put("aura-" + Long.toHexString(System.currentTimeMillis()), prof);
			Files.writeString(profiles, Json.write(root, 0) + "\n");
			if (jar != null) Ui.step("Auto-update", "on - asks before installing a new version");
			Ui.step("Profile", "\"" + name + "\", 4 GB memory");
			Ui.done("Open the Minecraft Launcher, pick " + Ui.bold("\"" + name + "\"") + " next to Play and press " + Ui.bold("Play") + ".",
					Ui.dim("Game folder: " + game));
		}
	}

	/** No launcher: just a folder with the mods. */
	static final class Folder extends Launcher {
		Folder() {
			super("folder", "a folder", null);
		}

		@Override
		void install(String name, Installer.Loader loader, List<Installer.Mod> mods, Path stage) throws Exception {
			Path base = Installer.ARGS.containsKey("dest") ? Path.of(Installer.ARGS.get("dest")) : Installer.downloads();
			Path out = Installer.unique(base, Installer.folderName(name) + "-mods", "");
			copyMods(mods, out);
			Ui.step("Folder", out.toString());
			Ui.done("Make a Minecraft " + loader.mc() + " + " + loader.label() + " instance in your launcher",
					"and copy these " + mods.size() + " mods into its mods folder.");
			Installer.open(out);
		}
	}

	static String unquote(String s) {
		return s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"") ? s.substring(1, s.length() - 1) : s;
	}
}
