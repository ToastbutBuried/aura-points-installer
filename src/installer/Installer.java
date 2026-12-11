import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Aura Points installer.
 *
 * Players: one question (what to install), then it finds the launcher and makes a new instance there.
 *   1) Join the Aura server             - the server's needed mods (modpack-neoforge.json, set "needed")
 *   2) Join the Aura server, with extras - plus the map, JEI, Distant Horizons ... (set "server")
 *   3) Only Aura Points, NeoForge       - Aura Points + what it needs (latest-neoforge.json "requires")
 *   4) Only Aura Points, Fabric         - the same from latest-fabric.json
 * If there is one launcher it is used; with several it asks which one; with none the mods go into a folder.
 *
 * Servers: --server sets up (or updates) a dedicated server, see {@link ServerSetup}.
 *
 * Options (all optional, for scripts and tests):
 *   --pack join|extras|neoforge|fabric  --launcher prism|multimc|modrinth|atlauncher|official|folder  --name NAME  --dest DIR
 *   --server [--dir DIR] [--loader neoforge|fabric] [--ram 4G] [--java PATH] [--eula] [--autoupdate no]
 *   --yes (take every default)  --list-mods (print MODS.md)  --modpack FILE|URL  --latest FOLDER|URL  --debug
 * Java 17+, no dependencies.
 */
public final class Installer {

	static final String INSTALLER_RAW = "https://raw.githubusercontent.com/ToastbutBuried/aura-points-installer/main/";
	/** latest-neoforge.json / latest-fabric.json, written by every release next to the mod's source. */
	static final String MOD_RAW = "https://raw.githubusercontent.com/ToastbutBuried/aura-points/main/";
	static final String OS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
	static final boolean WIN = OS.contains("win"), MAC = OS.contains("mac");
	static final Path HOME = Path.of(System.getProperty("user.home"));
	static final Map<String, String> ARGS = new LinkedHashMap<>();
	static final BufferedReader IN = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));

	/** A mod loader and its version, for one Minecraft version. */
	record Loader(String id, String mc, String version) {
		boolean fabric() {
			return id.equals("fabric");
		}

		String label() {
			return (fabric() ? "Fabric Loader " : "NeoForge ") + version;
		}
	}

	/** A downloaded mod: where it is now, where it came from, its hashes. */
	record Mod(String name, String file, String url, String sha1, String sha512, long size, Path path, boolean modrinthHost) {
	}

	/** What the player picked: the loader, the mods besides Aura Points, the Aura Points manifest. */
	record Plan(String name, Loader loader, List<Map<String, Object>> mods, Map<String, Object> aura) {
	}

	public static void main(String[] args) {
		for (int i = 0; i < args.length; i++) {
			if (!args[i].startsWith("--")) continue;
			String k = args[i].substring(2);
			ARGS.put(k, i + 1 < args.length && !args[i + 1].startsWith("--") ? args[++i] : "true");
		}
		boolean server = ARGS.containsKey("server");
		try {
			if (ARGS.containsKey("list-mods")) listMods();
			else if (server) ServerSetup.run();
			else installClient();
		} catch (Exception e) {
			Ui.error(e.getMessage() == null ? e.toString() : e.getMessage());
			Ui.info(server ? "Nothing was half-installed. Send this to Toast if it keeps happening."
					: "Nothing half-made was left in your launcher. Send this to Toast if it keeps happening.");
			Ui.out("");
			if (ARGS.containsKey("debug")) e.printStackTrace();
			pause();
			System.exit(1);
		}
		pause();
	}

	// ---------------------------------------------------------------
	// Players
	// ---------------------------------------------------------------

	static void installClient() throws Exception {
		Map<String, Object> modpack = Json.obj(Json.parse(Net.text(ARGS.getOrDefault("modpack", INSTALLER_RAW + "modpack-neoforge.json"))));
		Map<String, Object> neo = latest("neoforge");
		Ui.header("Aura Points installer", "the Aura mod for Minecraft, v" + neo.get("version"));
		List<Map<String, Object>> all = new ArrayList<>();
		for (Object o : Json.list(modpack.get("mods"))) all.add(Json.obj(o));
		long needed = all.stream().filter(m -> "needed".equals(m.get("set"))).count();

		String pack = ARGS.get("pack");
		if (pack == null) {
			pack = new String[]{"join", "extras", "neoforge", "fabric"}[Ui.choose("Install", "What do you want to install?",
					new String[]{"Join the Aura server", (needed + 1) + " mods, recommended"},
					new String[]{"Join the Aura server + extras", (all.size() + 1) + " mods: maps, JEI, Distant Horizons, ..."},
					new String[]{"Only Aura Points, NeoForge", "the mod + what it needs, for your own worlds"},
					new String[]{"Only Aura Points, Fabric", "the same on Fabric (can't join the server)"}) - 1];
		} else {
			Ui.step("Install", pack);
		}

		Plan plan;
		if (pack.equals("neoforge") || pack.equals("fabric")) {
			// the mod alone: Aura Points + its "requires" from latest-<loader>.json
			Map<String, Object> m = pack.equals("fabric") ? latest("fabric") : neo;
			List<Map<String, Object>> mods = new ArrayList<>();
			for (Object o : Json.list(m.get("requires"))) mods.add(Json.obj(o));
			plan = new Plan(pack.equals("fabric") ? "Aura Points Fabric" : "Aura Points NeoForge",
					new Loader(pack, Json.str(m.get("minecraft")), Json.str(m.get("loader_version"))), mods, m);
		} else if (pack.equals("join") || pack.equals("extras")) {
			boolean extras = pack.equals("extras");
			List<Map<String, Object>> mods = all.stream().filter(m -> extras || "needed".equals(m.get("set"))).toList();
			plan = new Plan("Aura Server", new Loader("neoforge", Json.str(modpack.get("minecraft")), Json.str(modpack.get("neoforge"))), mods, neo);
		} else {
			throw new IllegalArgumentException("--pack must be join, extras, neoforge or fabric");
		}
		String name = cleanName(ARGS.getOrDefault("name", plan.name()), plan.name());

		Launchers.Launcher target = chooseLauncher();
		Path stage = Files.createTempDirectory("aura-install");
		try {
			List<Mod> files = Net.download(plan.mods(), plan.aura(), stage.resolve("mods"));
			target.install(name, plan.loader(), files, stage);
		} finally {
			deleteTree(stage);
		}
	}

	/** One launcher: that one. Several: ask (Prism first). None: a folder. */
	static Launchers.Launcher chooseLauncher() throws IOException {
		List<Launchers.Launcher> found = Launchers.detect();
		String want = ARGS.get("launcher");
		if (want != null) {
			Launchers.Launcher l = want.equals("folder") ? new Launchers.Folder()
					: found.stream().filter(x -> x.id.equalsIgnoreCase(want)).findFirst()
							.orElseThrow(() -> new IllegalStateException("launcher '" + want + "' isn't on this computer"));
			Ui.step("Launcher", l.label);
			return l;
		}
		if (found.isEmpty()) {
			Ui.warn("No launcher found - the mods go into a folder.");
			Ui.info("  Tip: Prism Launcher (prismlauncher.org) is the easiest. Install it, start it once, run this again.");
			Ui.step("Launcher", "none, a folder in Downloads");
			return new Launchers.Folder();
		}
		if (found.size() == 1) {
			Ui.step("Launcher", found.get(0).label);
			return found.get(0);
		}
		String[][] options = new String[found.size()][];
		for (int i = 0; i < found.size(); i++) options[i] = new String[]{found.get(i).label, found.get(i).hint()};
		return found.get(Ui.choose("Launcher", "Which launcher?", options) - 1);
	}

	/** latest-neoforge.json or latest-fabric.json. */
	static Map<String, Object> latest(String loader) throws Exception {
		String base = ARGS.getOrDefault("latest", MOD_RAW);
		return Json.obj(Json.parse(Net.text((base.endsWith("/") ? base : base + "/") + "latest-" + loader + ".json")));
	}

	/** MODS.md: every mod of the server's modpack, made by build.sh. */
	static void listMods() throws Exception {
		Map<String, Object> pack = Json.obj(Json.parse(Net.text(ARGS.getOrDefault("modpack", "modpack-neoforge.json"))));
		StringBuilder b = new StringBuilder("# Mods of the Aura server\n\n<!-- made by build.sh from modpack-neoforge.json - edit that file, not this one -->\n\n");
		b.append("Minecraft **").append(pack.get("minecraft")).append("**, NeoForge **").append(pack.get("neoforge")).append("**. ");
		b.append("The installer sets all of this up. By hand: use these exact versions - a different version of a mod that adds ");
		b.append("blocks or items can stop you from joining.\n");
		for (String[] set : new String[][]{{"needed", "Needed to join"}, {"server", "Extras (option 2 in the installer)"}}) {
			b.append("\n## ").append(set[1]).append("\n\n| Mod | File |\n|---|---|\n");
			if (set[0].equals("needed")) b.append("| Aura Points | newest [release](https://github.com/ToastbutBuried/aura-points/releases) (updates itself) |\n");
			for (Object o : Json.list(pack.get("mods"))) {
				Map<String, Object> m = Json.obj(o);
				if (!set[0].equals(m.get("set"))) continue;
				b.append("| ").append(m.get("name")).append(" | `").append(m.get("file")).append('`');
				if (m.get("note") != null) b.append(" - ").append(m.get("note"));
				b.append(" |\n");
			}
		}
		b.append("\nServer-only (not needed on your side): NeoEssentials, Root Companion, InvHistory, ServerCore, spark, squaremap, SkinRestorer, Biome Replacer.\n");
		System.out.print(b);
	}

	// ---------------------------------------------------------------
	// Little helpers
	// ---------------------------------------------------------------

	/** Windows closes the console window right away: keep it open so the player can read the result. */
	static void pause() {
		if (ARGS.containsKey("yes") || !WIN) return;
		System.out.print("\n  " + Ui.dim("Press Enter to close."));
		try {
			IN.readLine();
		} catch (IOException ignored) {
			// closing anyway
		}
	}

	// ---------------------------------------------------------------
	// Files
	// ---------------------------------------------------------------

	/** No characters launchers or file systems choke on. */
	static String cleanName(String s, String def) {
		String c = s.replaceAll("[\\\\/:*?\"<>|;,=#\\[\\]\\p{Cntrl}]", "").trim();
		return c.isEmpty() ? def : c;
	}

	static String folderName(String name) {
		return name.replace(' ', '-');
	}

	/** {@code base/name}, or name-2, name-3 ... if that exists already. */
	static Path unique(Path base, String name, String ext) throws IOException {
		Files.createDirectories(base);
		Path p = base.resolve(name + ext);
		for (int i = 2; Files.exists(p); i++) p = base.resolve(name + "-" + i + ext);
		return p;
	}

	static Path downloads() {
		Path d = HOME.resolve("Downloads");
		return Files.isDirectory(d) ? d : HOME;
	}

	/** Opens a file or folder in the system's file manager / default app. */
	static void open(Path p) {
		if (ARGS.containsKey("yes")) return; // unattended / test runs
		try {
			String[] cmd = WIN ? new String[]{"explorer", p.toString()} : MAC ? new String[]{"open", p.toString()} : new String[]{"xdg-open", p.toString()};
			new ProcessBuilder(cmd).redirectErrorStream(true).start();
		} catch (Exception ignored) {
			// the path is printed anyway
		}
	}

	static void deleteTree(Path p) {
		try (var s = Files.walk(p)) {
			s.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
		} catch (IOException ignored) {
			// temp folder, the OS cleans it up
		}
	}

	static String env(String k, String def) {
		String v = System.getenv(k);
		return v == null || v.isBlank() ? def : v;
	}
}
