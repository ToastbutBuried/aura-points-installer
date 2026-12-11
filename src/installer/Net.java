import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Downloads, always checked against a checksum. */
final class Net {
	static final String UA = "aura-points-installer";
	static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
			.connectTimeout(Duration.ofSeconds(20)).build();

	private Net() {
	}

	/**
	 * Downloads the mods (6 at a time) and Aura Points itself (always last in the result) into dir.
	 * Mod entries carry a sha1 (modpack-neoforge.json) or a sha256 (the "requires" of latest-*.json).
	 */
	static List<Installer.Mod> download(List<Map<String, Object>> mods, Map<String, Object> aura, Path dir) throws Exception {
		Files.createDirectories(dir);
		ExecutorService pool = Executors.newFixedThreadPool(6);
		List<Future<Installer.Mod>> jobs = new ArrayList<>();
		Ui.Progress bar = new Ui.Progress("Download", mods.size() + 1);
		for (Map<String, Object> m : mods) {
			jobs.add(pool.submit(() -> {
				String file = Json.str(m.get("file")), url = Json.str(m.get("url"));
				if (!file.matches("[A-Za-z0-9.+_-]+\\.jar")) throw new IOException("odd file name " + file);
				byte[] data = m.get("sha1") != null ? fetchVerified(url, "SHA-1", Json.str(m.get("sha1")), file)
						: fetchVerified(url, "SHA-256", Json.str(m.get("sha256")), file);
				return saved(dir, Json.str(m.get("name")), file, url, data, mrpackHost(url), bar);
			}));
		}
		jobs.add(pool.submit(() -> {
			String file = Json.str(aura.get("file")), url = Json.str(aura.get("url"));
			if (!file.matches("aura-points-[A-Za-z0-9.+_-]+\\.jar")) throw new IOException("odd file name " + file);
			byte[] data = fetchVerified(url, "SHA-256", Json.str(aura.get("sha256")), file);
			return saved(dir, "Aura Points " + aura.get("version"), file, url, data, true, bar);
		}));
		pool.shutdown();
		List<Installer.Mod> out = new ArrayList<>();
		try {
			for (Future<Installer.Mod> f : jobs) out.add(f.get());
		} catch (ExecutionException e) {
			pool.shutdownNow();
			if (Ui.COLOR) System.out.println();
			throw e.getCause() instanceof Exception ex ? ex : e;
		}
		bar.finish((mods.size() + 1) + " mods, checksums ok");
		return out;
	}

	private static Installer.Mod saved(Path dir, String name, String file, String url, byte[] data, boolean mrpackHost, Ui.Progress bar)
			throws Exception {
		Path p = dir.resolve(file);
		Files.write(p, data);
		bar.tick(name);
		return new Installer.Mod(name, file, url, hex("SHA-1", data), hex("SHA-512", data), data.length, p, mrpackHost);
	}

	/** Downloads, checks the hash, tries twice more on failure. */
	static byte[] fetchVerified(String url, String algo, String expect, String label) throws Exception {
		Exception last = null;
		for (int attempt = 0; attempt < 3; attempt++) {
			try {
				byte[] data = bytes(url);
				if (hex(algo, data).equalsIgnoreCase(expect)) return data;
				last = new IOException(label + " did not match its checksum");
			} catch (Exception e) {
				last = e;
			}
		}
		throw new IOException("could not download " + label + " (" + last.getMessage() + ")");
	}

	/** The auto-updater jar, or null after saying why it couldn't be fetched. */
	static byte[] updaterJar() {
		Exception last = null;
		for (String url : List.of(Installer.INSTALLER_RAW + "aura-updater.jar", "https://github.com/ToastbutBuried/aura-points-installer/raw/main/aura-updater.jar")) {
			for (int attempt = 0; attempt < 2; attempt++) {
				try {
					byte[] jar = bytes(url);
					if (isJar(jar)) return jar; // a zip, not an error page
					last = new IOException("got something that isn't a jar");
				} catch (Exception e) {
					last = e;
				}
			}
		}
		Ui.warn("Couldn't download the auto-updater (" + (last == null ? "?" : last.getMessage()) + ").");
		Ui.info("  Everything works, but Aura Points won't update by itself - run this installer again for a new version.");
		return null;
	}

	static boolean isJar(byte[] b) {
		return b.length > 4 && b[0] == 'P' && b[1] == 'K';
	}

	/** Modrinth packs may only link to these hosts; anything else is packed into the file itself. */
	static boolean mrpackHost(String url) {
		String host = URI.create(url).getHost();
		return host != null && (host.equals("cdn.modrinth.com") || host.equals("github.com")
				|| host.equals("raw.githubusercontent.com") || host.equals("gitlab.com"));
	}

	static byte[] bytes(String url) throws IOException, InterruptedException {
		HttpRequest req = HttpRequest.newBuilder(URI.create(url)).header("User-Agent", UA).timeout(Duration.ofMinutes(3)).GET().build();
		HttpResponse<byte[]> r = HTTP.send(req, HttpResponse.BodyHandlers.ofByteArray());
		if (r.statusCode() != 200) throw new IOException("HTTP " + r.statusCode() + " for " + url);
		return r.body();
	}

	/** A URL, or a local file (tests). */
	static String text(String urlOrFile) throws IOException, InterruptedException {
		if (!urlOrFile.startsWith("http")) return Files.readString(Path.of(urlOrFile));
		return new String(bytes(urlOrFile), StandardCharsets.UTF_8);
	}

	static String hex(String algo, byte[] data) throws Exception {
		return HexFormat.of().formatHex(MessageDigest.getInstance(algo).digest(data));
	}

	/** Runs a program (the NeoForge installer) and fails unless it exits 0. Its output only shows with --debug. */
	static void runQuietly(Path workDir, String... cmd) throws Exception {
		ProcessBuilder pb = new ProcessBuilder(cmd).directory(workDir.toFile()).redirectErrorStream(true);
		if (Installer.ARGS.containsKey("debug")) pb.inheritIO();
		else pb.redirectOutput(workDir.resolve("process.log").toFile());
		Process p = pb.start();
		if (p.waitFor() != 0) throw new IOException("exit code " + p.exitValue());
	}
}
