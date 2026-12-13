import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Opt-in crash reports. Runs after the update step: finds Minecraft crash reports that are new since the last run,
 * cleans them (names, user folders, worlds, addresses, tokens) and posts them to the Discord webhook the manifest
 * names in "crash_webhook". No webhook in the manifest = nothing happens.
 *
 * aura-updater.properties: crashreports=true (send) / false (never ask) / missing (ask when there is a crash),
 * crash.last=<ms> (newest crash already handled), install=<random id>. Every sent report is saved, exactly as
 * sent, in aura-crash-sent/ next to that file.
 */
final class CrashReports {
	static final int MAX_PER_LAUNCH = 3, MAX_CHARS = 128 * 1024, SEND_SECONDS = 6, ASK_SECONDS = 60;
	static final long LOOK_BACK_MS = 7L * 24 * 3600 * 1000;
	static final Pattern WEBHOOK = Pattern.compile("https://(?:discord|discordapp)\\.com/api/webhooks/\\d+/[A-Za-z0-9_-]+");
	static final String SENT_DIR = "aura-crash-sent";
	static final String WHATS_SENT = """
			When Minecraft crashes it writes a crash report. If you allow it, the next time you start the game
			this updater sends that report to Toast (who makes Aura Points) through Discord, so the crash can be fixed.

			Sent: the crash report (the error, where in the code it happened, your mod list, OS, Java, CPU/GPU
			and memory), the Aura Points and updater versions, the loader and a random install number.

			Removed first: player names, world names, your user folder name, IP and server addresses,
			e-mail addresses and login tokens.

			Never sent: your game logs, chat, screenshots, worlds or Minecraft account.

			Every report that was sent is saved, exactly as sent, in the aura-crash-sent folder next to
			aura-updater.jar. Turn it off: untick the box in the update window, or set crashreports=false
			in aura-updater.properties.""";

	private CrashReports() {
	}

	/** One crash report, read and cleaned. */
	record Crash(Path file, long time, String text) {
	}

	static void run() throws Exception {
		String hook = AuraUpdater.webhook;
		if (hook == null || AuraUpdater.abandoned || AuraUpdater.mods == null) return;
		Map<String, String> s = AuraUpdater.settings();
		String choice = s.get("crashreports");
		if ("false".equalsIgnoreCase(choice)) return;
		Path game = AuraUpdater.mods.getParent();
		if (game == null) return;
		List<Path> fresh = newCrashes(game.resolve("crash-reports"), since(s));
		if (fresh.isEmpty()) return;
		Set<String> names = names(game);
		List<Crash> crashes = new ArrayList<>();
		for (Path p : fresh) crashes.add(new Crash(p, Files.getLastModifiedTime(p).toMillis(), clean(Files.readString(p, StandardCharsets.UTF_8), names)));

		if (!"true".equalsIgnoreCase(choice)) {
			// only someone at a screen can say yes; servers and --yes only send with crashreports=true in the file
			if (AuraUpdater.server || AuraUpdater.noAsk || java.awt.GraphicsEnvironment.isHeadless()) return;
			int a = ask(crashes);
			long newest = crashes.get(crashes.size() - 1).time();
			switch (a) {
				case UpdateDialog.CRASH_NEVER -> {
					AuraUpdater.saveSetting("crashreports", "false");
					AuraUpdater.log("crash reports: you picked Never - not asking again");
					return;
				}
				case UpdateDialog.CRASH_ALWAYS -> AuraUpdater.saveSetting("crashreports", "true");
				case UpdateDialog.CRASH_YES -> {
					// send these, ask again next time
				}
				default -> {
					AuraUpdater.saveSetting("crash.last", Long.toString(newest));
					AuraUpdater.log("crash reports: not sent (you said No)");
					return;
				}
			}
		}
		send(hook, crashes);
	}

	/** Shows the crash question (answer No if it can't be shown). */
	static int ask(List<Crash> crashes) {
		AuraUpdater.extendDeadline(ASK_SECONDS + AuraUpdater.WATCHDOG_SECONDS);
		try {
			return UpdateDialog.askCrash(crashes.size(), crashes.get(crashes.size() - 1).text(), ASK_SECONDS);
		} catch (Throwable t) {
			AuraUpdater.log("couldn't show the crash report question (" + t.getMessage() + ") - not sending");
			return UpdateDialog.CRASH_NO;
		} finally {
			AuraUpdater.extendDeadline(AuraUpdater.WATCHDOG_SECONDS);
		}
	}

	/** crash.last, but never further back than LOOK_BACK_MS. */
	static long since(Map<String, String> s) {
		long floor = System.currentTimeMillis() - LOOK_BACK_MS;
		try {
			return Math.max(floor, Long.parseLong(s.getOrDefault("crash.last", "0").trim()));
		} catch (NumberFormatException e) {
			return floor;
		}
	}

	/** crash-*.txt newer than since, oldest first. */
	static List<Path> newCrashes(Path dir, long since) throws Exception {
		List<Path> out = new ArrayList<>();
		if (!Files.isDirectory(dir)) return out;
		try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "crash-*.txt")) {
			for (Path p : files) if (Files.isRegularFile(p) && Files.getLastModifiedTime(p).toMillis() > since) out.add(p);
		}
		out.sort(Comparator.comparingLong(p -> {
			try {
				return Files.getLastModifiedTime(p).toMillis();
			} catch (Exception e) {
				return 0L;
			}
		}));
		return out;
	}

	// ---- sending ----

	static void send(String hook, List<Crash> crashes) {
		AuraUpdater.extendDeadline(Math.max(SEND_SECONDS + 4, (int) ((AuraUpdater.deadline - System.currentTimeMillis()) / 1000)));
		long until = System.currentTimeMillis() + SEND_SECONDS * 1000L;
		HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
		String install = install();
		int sent = 0;
		for (Crash c : crashes) {
			if (sent >= MAX_PER_LAUNCH || AuraUpdater.abandoned) break;
			long left = until - System.currentTimeMillis();
			if (left < 1000) {
				AuraUpdater.log("crash reports: out of time - the rest go next launch");
				break;
			}
			try {
				String boundary = "aura" + UUID.randomUUID().toString().replace("-", "");
				byte[] body = multipart(boundary, payload(c, install), fileName(c.file()), c.text());
				HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(hook + "?wait=true"))
						.timeout(Duration.ofMillis(Math.min(left, 5000)))
						.header("Content-Type", "multipart/form-data; boundary=" + boundary)
						.header("User-Agent", "aura-updater")
						.POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofString());
				if (res.statusCode() / 100 != 2) {
					AuraUpdater.log("crash reports: Discord said HTTP " + res.statusCode() + " - trying again next launch");
					break;
				}
				keepCopy(c);
				AuraUpdater.saveSetting("crash.last", Long.toString(c.time()));
				sent++;
				AuraUpdater.log("crash reports: sent " + c.file().getFileName() + " (copy in " + SENT_DIR + "/)");
			} catch (Exception e) {
				AuraUpdater.log("crash reports: couldn't send (" + e.getClass().getSimpleName() + ") - trying again next launch");
				break;
			}
		}
	}

	static String install() {
		String id = AuraUpdater.settings().get("install");
		if (id == null || !id.matches("[0-9a-f-]{36}")) {
			id = UUID.randomUUID().toString();
			AuraUpdater.saveSetting("install", id);
		}
		return id;
	}

	static void keepCopy(Crash c) {
		try {
			Path dir = AuraUpdater.settingsFile().getParent().resolve(SENT_DIR);
			Files.createDirectories(dir);
			Files.writeString(dir.resolve(fileName(c.file())), c.text(), StandardCharsets.UTF_8);
		} catch (Exception e) {
			AuraUpdater.log("crash reports: couldn't keep a copy (" + e.getMessage() + ")");
		}
	}

	static String fileName(Path p) {
		return p.getFileName().toString().replaceAll("[^A-Za-z0-9._-]", "_");
	}

	/** The Discord message: an embed with the facts; the report itself is the attached file. */
	static String payload(Crash c, String install) {
		String r = c.text();
		boolean aura = auraInTrace(r);
		String desc = line(r, "Description:");
		String err = firstError(r);
		StringBuilder f = new StringBuilder();
		field(f, "Aura Points", auraVersion(r));
		field(f, "Loader", AuraUpdater.loader == null ? "?" : AuraUpdater.loader);
		field(f, "Side", side(c.file()));
		field(f, "Aura in trace", aura ? "yes" : "no");
		field(f, "OS", line(r, "Operating System:"));
		field(f, "Java", line(r, "Java Version:"));
		field(f, "Updater", AuraUpdater.VERSION);
		field(f, "Install", install.substring(0, 8));
		return "{\"username\":\"Aura crash reports\",\"allowed_mentions\":{\"parse\":[]},\"embeds\":[{"
				+ "\"title\":" + json(cut("Crash: " + (desc.isEmpty() ? "unknown" : desc), 250)) + ","
				+ "\"description\":" + json(err.isEmpty() ? "(no error line)" : "```\n" + cut(err.replace("```", "'''"), 1000) + "\n```") + ","
				+ "\"color\":" + (aura ? 0xE0533D : 0x8A8A8A) + ","
				+ "\"timestamp\":" + json(Instant.ofEpochMilli(c.time()).toString()) + ","
				+ "\"fields\":[" + f + "]}]}";
	}

	static void field(StringBuilder f, String name, String value) {
		if (f.length() > 0) f.append(',');
		f.append("{\"name\":").append(json(name)).append(",\"value\":").append(json(cut(value.isEmpty() ? "?" : value, 200)))
				.append(",\"inline\":true}");
	}

	static byte[] multipart(String b, String payload, String file, String text) throws Exception {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		String head = "--" + b + "\r\nContent-Disposition: form-data; name=\"payload_json\"\r\nContent-Type: application/json\r\n\r\n"
				+ payload + "\r\n--" + b + "\r\nContent-Disposition: form-data; name=\"files[0]\"; filename=\"" + file
				+ "\"\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n";
		out.write(head.getBytes(StandardCharsets.UTF_8));
		out.write(text.getBytes(StandardCharsets.UTF_8));
		out.write(("\r\n--" + b + "--\r\n").getBytes(StandardCharsets.UTF_8));
		return out.toByteArray();
	}

	static String json(String s) {
		StringBuilder b = new StringBuilder("\"");
		for (char ch : s.toCharArray()) {
			switch (ch) {
				case '"' -> b.append("\\\"");
				case '\\' -> b.append("\\\\");
				case '\n' -> b.append("\\n");
				case '\r' -> b.append("\\r");
				case '\t' -> b.append("\\t");
				default -> {
					if (ch < 0x20) b.append(String.format("\\u%04x", (int) ch));
					else b.append(ch);
				}
			}
		}
		return b.append('"').toString();
	}

	static String cut(String s, int max) {
		return s.length() <= max ? s : s.substring(0, max - 1) + "…";
	}

	// ---- reading a report ----

	static String line(String r, String key) {
		Matcher m = Pattern.compile("(?m)^\\s*" + Pattern.quote(key) + "\\s*(.*)$").matcher(r);
		return m.find() ? m.group(1).trim() : "";
	}

	/** The first non-empty line after "Description:" - the exception. */
	static String firstError(String r) {
		Matcher m = Pattern.compile("(?m)^Description:.*\\R+\\s*(\\S.*)$").matcher(r);
		return m.find() ? m.group(1).trim() : "";
	}

	static boolean auraInTrace(String r) {
		int sys = r.indexOf("-- System Details --");
		String top = sys > 0 ? r.substring(0, sys) : r;
		return top.contains("com.toast.aurapoints") || top.contains("aurapoints@")
				|| Pattern.compile("(?im)^\\s*Suspected Mods?:.*aura").matcher(r).find();
	}

	/** The Aura Points version from the report's mod list or stack trace (the jar in the folder may already be newer). */
	static String auraVersion(String r) {
		for (String re : new String[]{"\\|\\s*aurapoints\\s*\\|\\s*(\\d[^\\s|]*)", "aurapoints@(\\d[^/\\s]*)", "(?m)^\\s*-?\\s*aurapoints[ :]+(\\d\\S*)"}) {
			Matcher m = Pattern.compile(re).matcher(r);
			if (m.find()) return m.group(1);
		}
		return "?";
	}

	static String side(Path p) {
		String n = p.getFileName().toString();
		if (n.endsWith("-client.txt")) return "client";
		if (n.endsWith("-server.txt")) return "server";
		return AuraUpdater.server ? "server" : n.endsWith("-fml.txt") ? "startup" : "?";
	}

	// ---- cleaning ----

	/** Words never treated as a name to hide (a user or player called "minecraft" would wreck the report). */
	static final Set<String> NOT_NAMES = Set.of("minecraft", "java", "user", "users", "admin", "administrator", "root", "server",
			"client", "player", "owner", "default", "neoforge", "fabric", "forge", "home", "public", "guest");

	/** Names to hide everywhere: the account from latest.log ("Setting user: X") and the computer's user name. */
	static Set<String> names(Path game) {
		Set<String> out = new LinkedHashSet<>();
		try {
			Path log = game.resolve("logs/latest.log");
			if (Files.isRegularFile(log)) {
				try (var lines = Files.lines(log, StandardCharsets.UTF_8)) {
					lines.limit(3000).forEach(l -> {
						Matcher m = Pattern.compile("Setting user: (\\S+)").matcher(l);
						if (m.find()) out.add(m.group(1));
					});
				}
			}
		} catch (Exception ignored) {
			// a log in an odd encoding - the patterns below still catch most names
		}
		String os = System.getProperty("user.name", "");
		if (!os.isBlank()) out.add(os);
		return out;
	}

	static final Pattern PLAYER = Pattern.compile("Player\\['([^'/]{1,32})'");
	static final Pattern IPV4 = Pattern.compile("(?<![\\w.])(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)(?![\\w.])");
	static final Pattern IPV4_CONTEXT = Pattern.compile("(?<=/)" + IPV4.pattern() + "|" + IPV4.pattern() + "(?=:\\d)");
	static final Pattern IPV6 = Pattern.compile("(?i)(?<![\\w:.])(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){7}|(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4})*)?::(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4})*)?)(?![\\w:])");
	static final Pattern HOST_PORT = Pattern.compile("(?i)(?<![\\w.-])(?:[a-z0-9-]+\\.)+(?!(?:java|kt|kts|class|scala|groovy|json|toml|mixins|jar|txt|cfg|js)\\b)[a-z]{2,}:\\d{2,5}(?!\\d)");
	static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}\\b");
	static final Pattern UUIDS = Pattern.compile("(?i)\\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\b");

	/** The report with private bits replaced by <player>, <world>, ~, <ip>, <server>, <email>, <hidden>, <uuid>. */
	static String clean(String r, Set<String> known) {
		// user folders: C:\Users\Name, /home/name, /Users/name -> ~
		r = r.replaceAll("(?i)[A-Z]:[\\\\/]+(?:Users|Documents and Settings)[\\\\/]+[^\\\\/\\r\\n'\"|<>]+", "~");
		r = r.replaceAll("(?<![\\w.])/(?:var/home|home|Users)/[^/\\s'\"|<>]+", "~");
		// login bits on command lines / in properties
		r = r.replaceAll("(?i)(--(?:accessToken|uuid|username|xuid|clientId|session)[ =])\\S+", "$1<hidden>");
		r = r.replaceAll("(?i)\\b(access_?token|session_?id|auth_?token)([\"']?\\s*[=:]\\s*[\"']?)[^\\s,\"'}]+", "$1$2<hidden>");
		// worlds
		r = r.replaceAll("ServerLevel\\[[^\\]\\r\\n]*\\]", "ServerLevel[<world>]");
		r = r.replaceAll("(?m)^(\\s*Level name:).*$", "$1 <world>");
		r = r.replaceAll("(?i)(saves[\\\\/]+)[^\\\\/\\r\\n'\"]+", "$1<world>");
		// players: every name seen as Player['Name' plus the known ones, anywhere as a whole word
		Set<String> names = new LinkedHashSet<>(known);
		Matcher pm = PLAYER.matcher(r);
		while (pm.find()) names.add(pm.group(1));
		for (String n : names) {
			if (n.length() < 3 || NOT_NAMES.contains(n.toLowerCase(Locale.ROOT))) continue;
			// not inside package names (com.toast.aurapoints) or paths
			r = r.replaceAll("(?<![\\w.$/@-])" + Pattern.quote(n) + "(?![\\w$@-])", "<player>");
		}
		r = EMAIL.matcher(r).replaceAll("<email>");
		r = HOST_PORT.matcher(r).replaceAll("<server>");
		r = IPV6.matcher(r).replaceAll(m -> m.group().matches("(?s).*\\d.*") && m.group().length() >= 5 ? "<ip>" : Matcher.quoteReplacement(m.group()));
		// IPv4: everywhere except version lines ("Java Version: 21.0.5.1" looks like one), where only /1.2.3.4 and 1.2.3.4:port go
		StringBuilder out = new StringBuilder(r.length());
		for (String l : r.split("(?<=\\n)")) {
			out.append(l.toLowerCase(Locale.ROOT).contains("version") ? IPV4_CONTEXT.matcher(l).replaceAll("<ip>") : IPV4.matcher(l).replaceAll("<ip>"));
		}
		r = out.toString();
		// UUIDs (player ids) - not the report's own id
		StringBuilder u = new StringBuilder(r.length());
		for (String l : r.split("(?<=\\n)")) u.append(l.contains("Crash Report UUID") ? l : UUIDS.matcher(l).replaceAll("<uuid>"));
		r = u.toString();
		if (r.length() > MAX_CHARS) r = r.substring(0, MAX_CHARS) + "\n[... cut, the report was longer]\n";
		return r;
	}
}
