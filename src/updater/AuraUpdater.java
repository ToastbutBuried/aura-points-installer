import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/**
 * Keeps Aura Points in a mods folder up to date. Prism runs it before every launch:
 *   "$INST_JAVA" -jar "$INST_DIR/aura-updater.jar" "$INST_MC_DIR/mods"
 * and a server's start script runs it the same way (with --server).
 *
 * 1. Works out the loader (--loader, Prism's mmc-pack.json, the server's files, or the jars in the folder).
 * 2. Reads latest-<loader>.json from the mod's repo.
 * 3. If a newer Aura Points is out, asks in a small window: No / Yes / Yes, don't ask again. Servers, machines
 *    without a screen and anyone who picked "don't ask again" get it without the question. A folder with no
 *    Aura Points in it at all gets it without asking too.
 * 4. Downloads it, checks the SHA-256, puts it in, then removes every other copy of the mod. Mods Aura Points
 *    needs that are missing are added; mods that are there in any version are never touched.
 *
 * 5. Tells the player when this updater itself is outdated (manifest "updater_version"), and - only if they said
 *    yes - sends new Minecraft crash reports, cleaned, to the manifest's "crash_webhook" (see CrashReports).
 *
 * It never stops the game from starting: every problem is only printed, the exit code is always 0, and a
 * watchdog ends it after WATCHDOG_SECONDS (the time the question window is open doesn't count).
 *
 * Usage: java -jar aura-updater.jar <mods folder> [manifest folder url] [--loader neoforge|fabric] [--server] [--yes]
 *
 * Java agent (launchers without a pre-launch hook, like the official Minecraft Launcher): add
 *   -javaagent:aura-updater.jar=neoforge
 * to the JVM arguments; it then runs inside the game before the mod loader starts, on the mods folder of the
 * working directory (the game folder). In that mode it never ends the JVM: if it takes too long, the game starts
 * and the update is dropped before it touches the mods folder.
 */
public final class AuraUpdater {

	/** This updater's own version. Bump it on every change: build.sh puts it in the jar, publish.sh into the manifests
	 * ("updater_version"), and older updaters then show the "your updater is outdated" notice. yyyy.mm.dd[.n] */
	static final String VERSION = "2026.12.13";
	static final String MANIFESTS = "https://raw.githubusercontent.com/ToastbutBuried/aura-points/main/";
	static final String UPDATER_URL = "https://github.com/ToastbutBuried/aura-points-installer/raw/main/aura-updater.jar";
	static final int WATCHDOG_SECONDS = 45;
	/** The question window closes by itself (= "No") after this long. */
	static final int ASK_SECONDS = 120;
	static final String TMP = ".aura-points-download.tmp"; // not a .jar, so the game never loads it half-written
	static final String SETTINGS = "aura-updater.properties";

	static volatile Path mods;
	static volatile long deadline;
	static volatile String loader;
	static volatile boolean server, noAsk;
	/** The Discord webhook for crash reports, from the manifest's "crash_webhook"; null = don't send. */
	static volatile String webhook;
	/** The newest updater version, from the manifest's "updater_version"; null = unknown. */
	static volatile String latestUpdater;
	/** Running inside the game (Java agent): never exit or halt. */
	static volatile boolean agent;
	/** Agent mode gave up waiting: the update must not touch the mods folder any more. */
	static volatile boolean abandoned;

	/** Java agent entry: runs before the game's main class. agentArgs = the loader (neoforge|fabric), optional. */
	public static void premain(String agentArgs) {
		agent = true;
		extendDeadline(WATCHDOG_SECONDS);
		Thread worker = new Thread(() -> {
			try {
				mods = Path.of("mods").toAbsolutePath().normalize();
				Files.createDirectories(mods);
				loader = agentArgs != null && !agentArgs.isBlank() ? agentArgs.trim().toLowerCase(Locale.ROOT) : detectLoader();
				if (!loader.equals("neoforge") && !loader.equals("fabric")) throw new IllegalStateException("unknown loader " + loader);
				log((loader.equals("fabric") ? "Fabric" : "NeoForge") + " game folder " + mods.getParent());
				run(MANIFESTS + "latest-" + loader + ".json");
			} catch (Throwable t) {
				log("skipped (" + t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage())
						+ ") - starting with the jar you have");
				cleanTmp();
			}
			crashReports();
		}, "aura-updater");
		worker.setDaemon(true);
		worker.start();
		try {
			while (worker.isAlive() && System.currentTimeMillis() < deadline) worker.join(250);
		} catch (InterruptedException ignored) {
			// start the game
		}
		if (worker.isAlive()) {
			abandoned = true;
			log("took too long - skipped, starting with the jar you have");
		}
	}

	/** After the update: the "updater outdated" notice, then opt-in crash reports. Never throws. */
	static void crashReports() {
		try {
			updaterNotice();
		} catch (Throwable t) {
			log("updater notice skipped (" + t.getClass().getSimpleName() + ")");
		}
		try {
			CrashReports.run();
		} catch (Throwable t) {
			log("crash reports skipped (" + t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage()) + ")");
		}
	}

	public static void premain(String agentArgs, java.lang.instrument.Instrumentation inst) {
		premain(agentArgs);
	}

	public static void main(String[] args) {
		extendDeadline(WATCHDOG_SECONDS);
		Thread watchdog = new Thread(() -> {
			try {
				while (System.currentTimeMillis() < deadline) Thread.sleep(500);
			} catch (InterruptedException e) {
				return;
			}
			log("took too long - skipped, starting with the jar you have");
			cleanTmp();
			Runtime.getRuntime().halt(0);
		});
		watchdog.setDaemon(true);
		watchdog.start();
		try {
			List<String> pos = new ArrayList<>();
			String forced = null;
			for (int i = 0; i < args.length; i++) {
				switch (args[i]) {
					case "--server" -> server = true;
					case "--yes" -> noAsk = true;
					case "--loader" -> forced = i + 1 < args.length ? args[++i].toLowerCase(Locale.ROOT) : null;
					default -> pos.add(args[i]);
				}
			}
			if (pos.isEmpty()) {
				log("usage: java -jar aura-updater.jar <mods folder> [manifest folder url] [--loader neoforge|fabric] [--server] [--yes]");
			} else {
				mods = Path.of(pos.get(0)).toAbsolutePath().normalize();
				if (!server) server = looksLikeServer();
				loader = forced != null ? forced : detectLoader();
				if (!loader.equals("neoforge") && !loader.equals("fabric")) throw new IllegalStateException("unknown loader " + loader);
				String base = pos.size() > 1 ? pos.get(1) : MANIFESTS;
				log((loader.equals("fabric") ? "Fabric" : "NeoForge") + (server ? " server" : "") + " instance");
				run((base.endsWith("/") ? base : base + "/") + "latest-" + loader + ".json");
			}
		} catch (Throwable t) {
			log("skipped (" + t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage())
					+ ") - starting with the jar you have");
			cleanTmp();
		}
		crashReports();
		System.exit(0);
	}

	static void extendDeadline(int seconds) {
		deadline = System.currentTimeMillis() + seconds * 1000L;
	}

	static void run(String manifestUrl) throws Exception {
		if (!Files.isDirectory(mods)) throw new IllegalStateException("no mods folder at " + mods);
		cleanTmp(); // a leftover from a run that was cut off
		HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NORMAL).build();

		// a query string so GitHub's raw cache never hands out an old manifest
		HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(manifestUrl + "?t=" + System.currentTimeMillis()))
				.timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
		if (res.statusCode() != 200) throw new IllegalStateException(res.uri().getPath() + " returned HTTP " + res.statusCode());
		String json = res.body();
		String version = field(json, "version"), file = field(json, "file"), url = field(json, "url"), sha = field(json, "sha256");
		String forLoader = optField(json, "loader");
		if (forLoader != null && !forLoader.equals(loader)) throw new IllegalStateException("that manifest is for " + forLoader + ", this instance is " + loader);
		String upd = optField(json, "updater_version");
		latestUpdater = upd != null && upd.matches("\\d+(\\.\\d+){0,4}") ? upd : null;
		String hook = optField(json, "crash_webhook");
		webhook = hook != null && (CrashReports.WEBHOOK.matcher(hook).matches() || hook.startsWith("http://127.0.0.1:")) ? hook : null;
		if (!file.matches("aura-points-[A-Za-z0-9.+_-]+\\.jar")) throw new IllegalStateException("odd file name in the manifest: " + file);
		if (!sha.matches("[0-9a-fA-F]{64}")) throw new IllegalStateException("odd checksum in the manifest");
		if (!url.startsWith("https://") && !url.startsWith("http://127.0.0.1")) throw new IllegalStateException("download url must be https");

		Path target = mods.resolve(file);
		if (Files.isRegularFile(target) && sha256(target).equalsIgnoreCase(sha)) {
			ensureRequired(http, json); // a needed mod someone deleted comes back
			removeOthers(target);
			log("Aura Points " + version + " is up to date");
			return;
		}

		Path current = currentAura(target);
		if (current != null && !mayUpdate(version, ModJar.auraVersion(current))) {
			log("Aura Points " + version + " is out - not now (you said No), starting with the jar you have");
			return;
		}

		log("downloading Aura Points " + version + " ...");
		Path tmp = download(http, url, sha, 15);

		if (abandoned) {
			cleanTmp();
			return;
		}
		// the new jar goes in first; only once it is there do the old ones go - and if that fails,
		// the new one is taken back out, so there are never two copies of the mod (that would crash)
		boolean hadTarget = Files.exists(target);
		Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
		try {
			removeOthers(target);
		} catch (Exception e) {
			if (!hadTarget) Files.deleteIfExists(target);
			throw e;
		}
		log("installed Aura Points " + version);
		ensureRequired(http, json);
	}

	// ---- the updater itself ----

	/**
	 * The updater can't replace itself (Windows locks a running jar), so when the manifest names a newer one it says
	 * so: always in the log, and once per new version in a window with Download / Open its folder.
	 */
	static void updaterNotice() throws Exception {
		String latest = latestUpdater;
		if (latest == null || compareVersions(latest, VERSION) <= 0 || abandoned) return;
		Path jar = ownJar();
		log("this updater is outdated (" + VERSION + ", newest " + latest + ") - get the new one: " + UPDATER_URL
				+ (jar != null ? " and put it in place of " + jar : ""));
		if (server || noAsk || java.awt.GraphicsEnvironment.isHeadless()) return;
		if (latest.equals(settings().get("updater.notified"))) return;
		extendDeadline(UpdateDialog.NOTICE_SECONDS + WATCHDOG_SECONDS);
		try {
			UpdateDialog.updaterNotice(VERSION, latest, jar, UPDATER_URL, UpdateDialog.NOTICE_SECONDS);
		} finally {
			extendDeadline(WATCHDOG_SECONDS);
		}
		saveSetting("updater.notified", latest);
	}

	/** The jar this runs from, or null (run from classes). */
	static Path ownJar() {
		try {
			Path jar = Path.of(AuraUpdater.class.getProtectionDomain().getCodeSource().getLocation().toURI());
			return Files.isRegularFile(jar) ? jar : null;
		} catch (Exception e) {
			return null;
		}
	}

	/** Dotted number versions: 2026.12.13 < 2026.12.13.1 < 2026.12.14. */
	static int compareVersions(String a, String b) {
		String[] x = a.split("\\."), y = b.split("\\.");
		for (int i = 0; i < Math.max(x.length, y.length); i++) {
			long p = i < x.length ? Long.parseLong(x[i]) : 0, q = i < y.length ? Long.parseLong(y[i]) : 0;
			if (p != q) return Long.compare(p, q);
		}
		return 0;
	}

	// ---- asking ----

	/** Whether to install the new version: asks unless this is a server, has no screen, or the player said "don't ask again". */
	static boolean mayUpdate(String version, String have) {
		if (server || noAsk || !askEnabled()) return true;
		if (java.awt.GraphicsEnvironment.isHeadless()) return true;
		extendDeadline(ASK_SECONDS + WATCHDOG_SECONDS);
		try {
			// the crash report box only when there is somewhere to send them; ticked if the player said yes before
			boolean crashOn = "true".equalsIgnoreCase(settings().get("crashreports"));
			UpdateDialog.Answer a = UpdateDialog.ask(version, have, ASK_SECONDS, webhook != null ? crashOn : null);
			int answer = a.answer();
			// saved only when changed: leaving it unticked keeps "not decided", so the crash question can still come
			if (a.crash() != null && a.crash() != crashOn) {
				saveSetting("crashreports", Boolean.toString(a.crash()));
				log(a.crash() ? "crash reports on" : "crash reports off");
			}
			if (answer == UpdateDialog.YES_ALWAYS) {
				saveAskEnabled(false);
				log("you picked \"don't ask again\" - from now on updates install by themselves (delete "
						+ settingsFile() + " to be asked again)");
			}
			return answer != UpdateDialog.NO;
		} catch (Throwable t) {
			log("couldn't show the update question (" + t.getMessage() + ") - updating");
			return true;
		} finally {
			extendDeadline(WATCHDOG_SECONDS);
		}
	}

	/** aura-updater.properties next to the updater jar (the Prism instance folder), else next to the mods folder. */
	static Path settingsFile() {
		Path jar = ownJar();
		if (jar != null && jar.getParent() != null) return jar.getParent().resolve(SETTINGS);
		Path parent = mods.getParent();
		return (parent != null ? parent : mods).resolve(SETTINGS);
	}

	static boolean askEnabled() {
		return !"false".equalsIgnoreCase(settings().get("ask"));
	}

	static void saveAskEnabled(boolean ask) {
		saveSetting("ask", Boolean.toString(ask));
	}

	/** aura-updater.properties as key=value pairs (missing or unreadable file = none). */
	static synchronized java.util.Map<String, String> settings() {
		java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
		try {
			Path f = settingsFile();
			if (!Files.isRegularFile(f)) return m;
			for (String line : Files.readAllLines(f)) {
				String t = line.trim();
				int eq = t.indexOf('=');
				if (t.startsWith("#") || eq <= 0) continue;
				m.put(t.substring(0, eq).trim(), t.substring(eq + 1).trim());
			}
		} catch (Exception ignored) {
			// none
		}
		return m;
	}

	/** Sets one key in aura-updater.properties and keeps the others. */
	static synchronized void saveSetting(String key, String value) {
		java.util.Map<String, String> m = settings();
		m.put(key, value);
		StringBuilder b = new StringBuilder("""
				# Aura Points updater. Delete this file to be asked everything again.
				# ask=false: install new versions without asking.
				# crashreports=true: send Minecraft crash reports to Toast (cleaned first, copies in aura-crash-sent/). false: never ask.
				""");
		m.forEach((k, v) -> b.append(k).append('=').append(v).append('\n'));
		try {
			Files.writeString(settingsFile(), b);
		} catch (Exception e) {
			log("couldn't save that choice (" + e.getMessage() + ")");
		}
	}

	// ---- downloads ----

	/** Downloads into the temp file in the mods folder and checks the checksum. */
	static Path download(HttpClient http, String url, String sha, int timeoutSeconds) throws Exception {
		Path tmp = mods.resolve(TMP);
		HttpResponse<InputStream> res = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(timeoutSeconds)).build(),
				HttpResponse.BodyHandlers.ofInputStream());
		if (res.statusCode() != 200) throw new IllegalStateException("download returned HTTP " + res.statusCode());
		try (InputStream in = res.body()) {
			Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
		}
		if (!sha256(tmp).equalsIgnoreCase(sha)) {
			Files.deleteIfExists(tmp);
			throw new IllegalStateException("checksum mismatch, download thrown away");
		}
		return tmp;
	}

	/**
	 * The manifest ends with "requires": [{"modid", "name", "side", "file", "url", "sha256"}, ...] - mods Aura Points
	 * needs. Each one no jar in the folder declares is downloaded and put in; one that is there in any version is
	 * left alone. Client-only ones are skipped on a server. One failing doesn't stop the others.
	 */
	static void ensureRequired(HttpClient http, String json) {
		if (abandoned) return;
		int at = json.indexOf("\"requires\"");
		if (at < 0) return;
		Matcher obj = Pattern.compile("\\{[^{}]*\\}").matcher(json.substring(at));
		while (obj.find()) {
			String o = obj.group();
			try {
				String modid = field(o, "modid"), name = field(o, "name"), file = field(o, "file"), url = field(o, "url"), sha = field(o, "sha256");
				if (server && "client".equals(optField(o, "side"))) continue;
				if (!modid.matches("[a-z0-9_-]+") || !file.matches("[A-Za-z0-9.+_-]+\\.jar") || !sha.matches("[0-9a-fA-F]{64}")
						|| !url.startsWith("https://")) throw new IllegalStateException("odd entry");
				if (ModJar.folderHas(mods, modid)) continue;
				log("downloading " + name + " (needed by Aura Points) ...");
				Files.move(download(http, url, sha, 30), mods.resolve(file), StandardCopyOption.REPLACE_EXISTING);
				log("installed " + name);
			} catch (Exception e) {
				cleanTmp();
				log("could not install a needed mod (" + e.getMessage() + ") - install it by hand if the game says it's missing");
			}
		}
	}

	// ---- which loader, which side, which jars ----

	/**
	 * Prism/MultiMC: mmc-pack.json in the instance folder (two up from mods). A server: its launcher files next to
	 * mods. Anything else: whichever loader most jars in the folder are made for. NeoForge if nothing says.
	 */
	static String detectLoader() {
		Path mc = mods.getParent(), inst = mc == null ? null : mc.getParent();
		for (Path dir : new Path[]{inst, mc}) {
			if (dir == null) continue;
			try {
				Path pack = dir.resolve("mmc-pack.json");
				if (Files.isRegularFile(pack)) {
					String s = Files.readString(pack);
					if (s.contains("\"net.neoforged\"")) return "neoforge";
					if (s.contains("\"net.fabricmc.fabric-loader\"") || s.contains("\"org.quiltmc.quilt-loader\"")) return "fabric";
				}
			} catch (Exception ignored) {
				// fall through to the other checks
			}
		}
		if (mc != null) {
			if (Files.exists(mc.resolve("fabric-server-launch.jar")) || Files.isDirectory(mc.resolve(".fabric"))) return "fabric";
			if (Files.isDirectory(mc.resolve("libraries/net/neoforged"))) return "neoforge";
		}
		int neo = 0, fabric = 0;
		try (DirectoryStream<Path> jars = Files.newDirectoryStream(mods, "*.jar")) {
			for (Path p : jars) {
				try (ZipFile zip = new ZipFile(p.toFile())) {
					// NeoForge first: Forgified Fabric API style jars carry both files
					if (zip.getEntry("META-INF/neoforge.mods.toml") != null) neo++;
					else if (zip.getEntry("fabric.mod.json") != null) fabric++;
				} catch (Exception ignored) {
					// not a jar
				}
			}
		} catch (Exception ignored) {
			// no answer from the jars
		}
		return fabric > neo ? "fabric" : "neoforge";
	}

	/** A dedicated server folder: server.properties / eula.txt / a server launcher next to mods. */
	static boolean looksLikeServer() {
		Path dir = mods.getParent();
		if (dir == null || Files.isRegularFile(dir.resolve("options.txt"))) return false;
		return Files.isRegularFile(dir.resolve("server.properties")) || Files.isRegularFile(dir.resolve("eula.txt"))
				|| Files.exists(dir.resolve("fabric-server-launch.jar"));
	}

	/** An Aura Points jar in the folder other than target, or null. */
	static Path currentAura(Path target) throws Exception {
		try (DirectoryStream<Path> jars = Files.newDirectoryStream(mods, "*.jar")) {
			for (Path p : jars) if (!p.getFileName().equals(target.getFileName()) && ModJar.isAuraPoints(p)) return p;
		}
		return null;
	}

	/** Every other copy of the mod goes, whatever it is named (a NeoForge jar in a Fabric folder too). */
	static void removeOthers(Path keep) throws Exception {
		List<Path> old = new ArrayList<>();
		try (DirectoryStream<Path> jars = Files.newDirectoryStream(mods, "*.jar")) {
			for (Path p : jars) if (!p.getFileName().equals(keep.getFileName()) && ModJar.isAuraPoints(p)) old.add(p);
		}
		for (Path p : old) {
			Files.delete(p);
			log("removed old " + p.getFileName());
		}
	}

	static void cleanTmp() {
		try {
			if (mods != null) Files.deleteIfExists(mods.resolve(TMP));
		} catch (Exception ignored) {
			// nothing to do
		}
	}

	static String field(String json, String key) {
		String v = optField(json, key);
		if (v == null) throw new IllegalStateException("the manifest has no " + key);
		return v;
	}

	static String optField(String json, String key) {
		Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
		return m.find() ? m.group(1) : null;
	}

	static String sha256(Path p) throws Exception {
		return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
	}

	static void log(String s) {
		System.out.println("[aura-updater] " + s);
		System.out.flush();
	}
}
