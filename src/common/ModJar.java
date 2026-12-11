import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Looks inside mod jars. Shared by the installer and the updater. */
final class ModJar {
	static final String AURA_ID = "aurapoints";

	private ModJar() {
	}

	/** Some jar in this folder declares the mod id. */
	static boolean folderHas(Path mods, String modid) throws IOException {
		try (DirectoryStream<Path> jars = Files.newDirectoryStream(mods, "*.jar")) {
			for (Path p : jars) if (declares(p, modid)) return true;
		}
		return false;
	}

	/** Any copy of Aura Points, for either loader, whatever it is called. */
	static boolean isAuraPoints(Path jar) {
		return jar.getFileName().toString().toLowerCase(Locale.ROOT).startsWith("aura-points-") || declares(jar, AURA_ID);
	}

	/** The jar declares this mod id: neoforge.mods.toml modId, or fabric.mod.json id / provides. */
	static boolean declares(Path jar, String modid) {
		try (ZipFile zip = new ZipFile(jar.toFile())) {
			String q = Pattern.quote(modid);
			String toml = text(zip, "META-INF/neoforge.mods.toml");
			if (toml != null && tomlDeclares(toml, modid)) return true;
			String fmj = text(zip, "fabric.mod.json");
			return fmj != null && (Pattern.compile("\"id\"\\s*:\\s*\"" + q + "\"").matcher(fmj).find()
					|| Pattern.compile("\"provides\"\\s*:\\s*\\[[^\\]]*\"" + q + "\"").matcher(fmj).find());
		} catch (Exception e) {
			return false; // not a readable jar - not ours to touch
		}
	}

	/** modId = "x" inside a [[mods]] table - not the [[dependencies.*]] ones, which name other mods. */
	static boolean tomlDeclares(String toml, String modid) {
		boolean inMods = false;
		Pattern p = Pattern.compile("^modId\\s*=\\s*[\"']" + Pattern.quote(modid) + "[\"']");
		for (String line : toml.split("\\R")) {
			String t = line.trim();
			if (t.startsWith("[")) inMods = t.replace(" ", "").equals("[[mods]]");
			else if (inMods && p.matcher(t).find()) return true;
		}
		return false;
	}

	static String text(ZipFile zip, String name) throws IOException {
		ZipEntry e = zip.getEntry(name);
		if (e == null) return null;
		try (InputStream in = zip.getInputStream(e)) {
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	/** The version an Aura Points jar says it is (from its name, else its metadata), or null. */
	static String auraVersion(Path jar) {
		var m = Pattern.compile("^aura-points-(?:neoforge-|fabric-)?(\\d[A-Za-z0-9.+_-]*)\\.jar$").matcher(jar.getFileName().toString());
		if (m.find()) return m.group(1);
		try (ZipFile zip = new ZipFile(jar.toFile())) {
			for (String f : new String[]{"fabric.mod.json", "META-INF/neoforge.mods.toml"}) {
				String s = text(zip, f);
				if (s == null) continue;
				var v = Pattern.compile("\"?version\"?\\s*[:=]\\s*[\"'](\\d[^\"']*)[\"']").matcher(s);
				if (v.find()) return v.group(1);
			}
		} catch (Exception ignored) {
			// unknown
		}
		return null;
	}
}
