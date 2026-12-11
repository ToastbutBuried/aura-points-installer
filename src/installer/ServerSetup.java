import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * --server: sets up a dedicated server in --dir (default: the current folder), or updates the one there.
 *
 * Empty folder: asks the loader and the EULA, then installs the loader's server, Aura Points and the server-side
 * mods it needs, eula.txt (only if accepted) and start.sh / start.bat, which run the updater before every start.
 * Memory defaults to 4G (--ram), auto-update to on (--autoupdate no).
 *
 * A folder with a NeoForge or Fabric server: no questions - the newest Aura Points goes in (old copies out) and
 * any missing needed mod is added; everything else stays as it is. Running it again later updates it.
 */
final class ServerSetup {
	private ServerSetup() {
	}

	static void run() throws Exception {
		Ui.header("Aura Points server setup", "the Aura mod for Minecraft");
		Path dir = Path.of(Installer.ARGS.getOrDefault("dir", ".")).toAbsolutePath().normalize();
		Files.createDirectories(dir);
		String found = loaderIn(dir);
		String wanted = Installer.ARGS.containsKey("loader") ? Installer.ARGS.get("loader").toLowerCase(Locale.ROOT) : null;
		if (wanted != null && !wanted.equals("neoforge") && !wanted.equals("fabric")) throw new IllegalArgumentException("--loader must be neoforge or fabric");
		boolean fresh = found == null;
		String loaderId;
		if (!fresh) {
			Ui.step("Server", (found.equals("fabric") ? "Fabric" : "NeoForge") + " server found  " + Ui.dim(dir.toString()));
			Ui.info("  Only Aura Points and the mods it needs are updated - nothing else changes.");
			if (wanted != null && !wanted.equals(found)) throw new IllegalStateException("--loader " + wanted + ", but the server here runs " + found);
			loaderId = found;
		} else {
			if (Files.isRegularFile(dir.resolve("server.properties"))) {
				throw new IllegalStateException("the server in " + dir + " isn't NeoForge or Fabric (Aura Points needs one of them)");
			}
			Ui.step("Server", "new  " + Ui.dim(dir.toString()));
			if (!isEmpty(dir) && !Ui.confirm("Folder", "This folder isn't empty. Set up the server here anyway?", false)) {
				Ui.info("Stopped. Make an empty folder, go into it and run the command again.");
				return;
			}
			if (wanted == null) {
				wanted = Ui.choose("Loader", "Which mod loader?", new String[]{"NeoForge", "like our server"}, new String[]{"Fabric", null}) == 1
						? "neoforge" : "fabric";
			}
			loaderId = wanted;
		}

		Map<String, Object> latest = Installer.latest(loaderId);
		Installer.Loader loader = new Installer.Loader(loaderId, Json.str(latest.get("minecraft")), Json.str(latest.get("loader_version")));
		if (!fresh) checkMinecraft(dir, loader);
		List<Map<String, Object>> needs = new ArrayList<>();
		for (Object o : Json.list(latest.get("requires"))) {
			Map<String, Object> m = Json.obj(o);
			if (!"client".equals(m.get("side"))) needs.add(m); // Player Animator is client-only
		}

		String ram = Installer.ARGS.getOrDefault("ram", "4G").trim().toUpperCase(Locale.ROOT);
		if (!ram.matches("\\d{1,3}[GM]")) throw new IllegalArgumentException("--ram should look like 4G or 4096M, not " + ram);
		boolean autoUpdate = !"no".equals(Installer.ARGS.get("autoupdate"));
		boolean eula = false;
		if (fresh) {
			if (Installer.ARGS.containsKey("eula")) {
				eula = true;
				Ui.step("EULA", "accepted");
			} else {
				eula = Ui.confirm("EULA", "Accept the Minecraft EULA (aka.ms/MinecraftEULA)? The server needs it", false);
			}
		}

		Path stage = Files.createTempDirectory("aura-server");
		try {
			if (fresh) installLoader(dir, loader, stage);
			Path modsDir = dir.resolve("mods");
			Files.createDirectories(modsDir);
			// a needed mod that is there in any version stays; only missing ones are downloaded
			List<Map<String, Object>> missing = new ArrayList<>();
			for (Map<String, Object> m : needs) if (!ModJar.folderHas(modsDir, Json.str(m.get("modid")))) missing.add(m);
			List<Installer.Mod> files = Net.download(missing, latest, stage.resolve("mods"));
			String auraFile = files.get(files.size() - 1).file();
			// new jar in first, then every other copy of Aura Points out (two copies would crash the server)
			for (Installer.Mod m : files) Files.copy(m.path(), modsDir.resolve(m.file()), StandardCopyOption.REPLACE_EXISTING);
			try (DirectoryStream<Path> jars = Files.newDirectoryStream(modsDir, "*.jar")) {
				for (Path p : jars) {
					if (!p.getFileName().toString().equals(auraFile) && ModJar.isAuraPoints(p)) {
						Files.delete(p);
						Ui.step("Removed", p.getFileName().toString());
					}
				}
			}
			if (autoUpdate) {
				byte[] jar = Net.updaterJar();
				if (jar != null) {
					Files.write(dir.resolve("aura-updater.jar"), jar);
					Ui.step("Auto-update", "on - every server start");
				} else {
					autoUpdate = false;
				}
			}
			if (fresh) {
				if (eula) Files.writeString(dir.resolve("eula.txt"), "# accepted in the Aura Points server installer, see https://aka.ms/MinecraftEULA\neula=true\n");
				writeStartScripts(dir, loader, ram, autoUpdate);
				Ui.step("Start script", (Installer.WIN ? "start.bat" : "start.sh") + ", " + ram + " memory");
			}
		} finally {
			Installer.deleteTree(stage);
		}

		Ui.step("Aura Points", latest.get("version") + " on " + loader.label() + ", Minecraft " + loader.mc());
		if (fresh) {
			List<String> next = new ArrayList<>();
			if (!eula) next.add("First set " + Ui.bold("eula=true") + " in eula.txt (= you accept https://aka.ms/MinecraftEULA).");
			next.add("Start it:  " + Ui.bold("cd " + quoteArg(dir.toString()) + " && " + (Installer.WIN ? "start.bat" : "./start.sh")));
			next.add(Ui.dim("Memory: -Xmx in " + (loader.fabric() ? "start.sh" : "user_jvm_args.txt") + ". Port 25565, settings in server.properties."));
			next.add(Ui.dim("Players need " + loader.label() + " + Aura Points: github.com/ToastbutBuried/aura-points-installer"));
			Ui.done(next.toArray(String[]::new));
		} else if (autoUpdate) {
			Ui.done("Restart the server to load it.",
					"To update on every start, add this to your start script before the server's java line:",
					"  " + Ui.bold(quoteArg(javaPath()) + " -jar aura-updater.jar mods --server"));
		} else {
			Ui.done("Restart the server to load it. Run this command again later to update.");
		}
	}

	/** "neoforge" / "fabric" for a server folder of that loader, else null. */
	static String loaderIn(Path dir) {
		if (Files.exists(dir.resolve("fabric-server-launch.jar")) || Files.isDirectory(dir.resolve(".fabric"))) return "fabric";
		if (Files.isDirectory(dir.resolve("libraries/net/neoforged/neoforge"))) return "neoforge";
		return null;
	}

	/** A server made for another Minecraft version can't load this Aura Points: say so before touching it. */
	static void checkMinecraft(Path dir, Installer.Loader loader) throws IOException {
		List<String> seen = new ArrayList<>();
		Path probe = loader.fabric() ? dir.resolve(".fabric/server") : dir.resolve("libraries/net/neoforged/neoforge");
		if (Files.isDirectory(probe)) {
			try (var s = Files.list(probe)) {
				s.forEach(p -> seen.add(p.getFileName().toString()));
			}
		}
		// NeoForge 21.1.x = Minecraft 1.21.1; Fabric keeps the vanilla server as <mc>-server.jar
		String want = loader.fabric() ? loader.mc() + "-server.jar" : "21.1.";
		if (seen.isEmpty() || seen.stream().anyMatch(n -> n.startsWith(want))) return;
		Ui.warn("This server doesn't look like Minecraft " + loader.mc() + " (found " + String.join(", ", seen) + ").");
		Ui.info("  Aura Points only runs on " + loader.mc() + ".");
		if (!Ui.confirm("Version", "Put it in anyway?", false)) throw new IllegalStateException("stopped - wrong Minecraft version");
	}

	static void installLoader(Path dir, Installer.Loader loader, Path stage) throws Exception {
		if (loader.fabric()) {
			Ui.busy("Install", "getting the " + loader.label() + " server launcher ...");
			String installer = null;
			for (Object o : Json.list(Json.parse(Net.text("https://meta.fabricmc.net/v2/versions/installer")))) {
				if (Boolean.TRUE.equals(Json.obj(o).get("stable"))) {
					installer = Json.str(Json.obj(o).get("version"));
					break;
				}
			}
			if (installer == null) throw new IOException("Fabric's version list has no installer");
			byte[] jar = Net.bytes("https://meta.fabricmc.net/v2/versions/loader/" + loader.mc() + "/" + loader.version() + "/" + installer + "/server/jar");
			if (!Net.isJar(jar)) throw new IOException("Fabric sent something that isn't a jar");
			Files.write(dir.resolve("fabric-server-launch.jar"), jar);
			Ui.busyDone("Install", loader.label());
			return;
		}
		Ui.busy("Install", "installing the " + loader.label() + " server (a minute or two) ...");
		Path installer = stage.resolve("neoforge-installer.jar");
		String v = loader.version();
		Files.write(installer, Net.bytes("https://maven.neoforged.net/releases/net/neoforged/neoforge/" + v + "/neoforge-" + v + "-installer.jar"));
		try {
			Net.runQuietly(stage, javaPath(), "-jar", installer.toString(), "--install-server", dir.toString());
		} catch (IOException e) {
			throw new IOException("the NeoForge installer failed (" + e.getMessage() + ")");
		}
		if (!Files.isDirectory(dir.resolve("libraries/net/neoforged/neoforge/" + v))) throw new IOException("the NeoForge installer failed");
		Files.deleteIfExists(dir.resolve("installer.log"));
		Ui.busyDone("Install", loader.label());
	}

	/** start.sh (and start.bat on Windows): the updater first if wanted, then the server. */
	static void writeStartScripts(Path dir, Installer.Loader loader, String ram, boolean autoUpdate) throws IOException {
		String java = javaPath();
		String launch, launchWin;
		if (loader.fabric()) {
			launch = launchWin = "-Xms" + ram + " -Xmx" + ram + " -jar fabric-server-launch.jar nogui";
		} else {
			// NeoForge reads its JVM flags from user_jvm_args.txt
			Path args = dir.resolve("user_jvm_args.txt");
			String old = Files.isRegularFile(args) ? Files.readString(args) : "";
			if (old.lines().noneMatch(l -> l.trim().startsWith("-Xmx"))) {
				Files.writeString(args, old + (old.isEmpty() || old.endsWith("\n") ? "" : "\n") + "-Xms" + ram + "\n-Xmx" + ram + "\n");
			}
			String lib = "libraries/net/neoforged/neoforge/" + loader.version() + "/";
			launch = "@user_jvm_args.txt @" + lib + "unix_args.txt nogui";
			launchWin = "@user_jvm_args.txt @" + lib + "win_args.txt nogui";
		}
		Path sh = dir.resolve("start.sh");
		Files.writeString(sh, "#!/bin/sh\n# Starts the Aura Points server (made by the Aura Points server installer).\n"
				+ "cd \"$(dirname \"$0\")\"\nJAVA=" + shQuote(java) + "\n"
				+ (autoUpdate ? "\"$JAVA\" -jar aura-updater.jar mods --server\n" : "") + "exec \"$JAVA\" " + launch + " \"$@\"\n");
		sh.toFile().setExecutable(true, false);
		if (Installer.WIN) {
			Files.writeString(dir.resolve("start.bat"), "@echo off\r\ncd /d \"%~dp0\"\r\nset JAVA=\"" + java + "\"\r\n"
					+ (autoUpdate ? "%JAVA% -jar aura-updater.jar mods --server\r\n" : "") + "%JAVA% " + launchWin + " %*\r\npause\r\n");
		}
	}

	/** The Java to run the server with: --java (the install script passes the Java 21 it found), else this one. */
	static String javaPath() {
		return Installer.ARGS.getOrDefault("java", ProcessHandle.current().info().command().orElse("java"));
	}

	static boolean isEmpty(Path dir) throws IOException {
		try (var s = Files.list(dir)) {
			return s.allMatch(p -> p.getFileName().toString().startsWith("."));
		}
	}

	static String shQuote(String s) {
		return "'" + s.replace("'", "'\\''") + "'";
	}

	static String quoteArg(String s) {
		return s.matches("[A-Za-z0-9_./:\\\\-]+") ? s : "\"" + s + "\"";
	}
}
