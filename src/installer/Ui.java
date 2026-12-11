import java.io.IOException;
import java.util.Locale;

/**
 * The installer's terminal look: a header, numbered questions that fold into one line once answered,
 * a progress bar, and aligned "✔ label  value" steps.
 * Colours only on a real terminal that understands them (not with NO_COLOR); Unicode symbols everywhere but the
 * Windows console, which gets plain ASCII.
 */
final class Ui {
	static final boolean WIN = Installer.WIN;
	static final boolean TTY = System.console() != null && !"dumb".equals(System.getenv("TERM"));
	static final boolean COLOR = TTY && System.getenv("NO_COLOR") == null && (!WIN || System.getenv("WT_SESSION") != null);
	static final String OK = WIN ? "+" : "✔", ARROW = WIN ? ">" : "›", BAR = WIN ? "#" : "━", BAR_EMPTY = WIN ? "." : "─", DOT = WIN ? "-" : "·";

	private Ui() {
	}

	static String c(String code, String s) {
		return COLOR ? "\033[" + code + "m" + s + "\033[0m" : s;
	}

	static String bold(String s) {
		return c("1", s);
	}

	static String dim(String s) {
		return c("2", s);
	}

	static String green(String s) {
		return c("32", s);
	}

	static String cyan(String s) {
		return c("36", s);
	}

	static String yellow(String s) {
		return c("33", s);
	}

	static String red(String s) {
		return c("31", s);
	}

	/** Lines printed so far, so a menu can take back what it showed ("Back"). */
	static int printed;

	static void out(String s) {
		System.out.println(s);
		printed++;
	}

	/** "  aura-points installer                  v5.83.5" */
	static void header(String title, String right) {
		out("");
		out("  " + bold(cyan(title)) + (right == null ? "" : "  " + dim(right)));
		out("  " + dim((WIN ? "-" : "─").repeat(Math.max(title.length() + (right == null ? 0 : right.length() + 2), 24))));
		out("");
	}

	/** "  ✔ Launcher     Prism Launcher" */
	static void step(String label, String value) {
		out("  " + green(OK) + " " + bold(pad(label, 12)) + " " + value);
	}

	static void info(String s) {
		out("  " + dim(s));
	}

	static void warn(String s) {
		out("  " + yellow("! " + s));
	}

	static void error(String s) {
		out("");
		out("  " + red(bold("x ") + s));
	}

	/** The result: "✔ Done" and what to do next. Empty strings are blank lines. */
	static void done(String... lines) {
		out("");
		out("  " + green(bold(OK + " Done")));
		for (String l : lines) out(l.isEmpty() ? "" : "    " + l);
		out("");
	}

	/**
	 * A numbered list; returns 1..n (Enter = 1, --yes = 1). options[i] = {label, detail}. On a terminal with
	 * colours the list folds into "✔ question  answer" after the choice.
	 */
	static int choose(String label, String question, String[]... options) throws IOException {
		if (Installer.ARGS.containsKey("yes")) {
			step(label, options[0][0]);
			return 1;
		}
		int w = 0;
		for (String[] o : options) w = Math.max(w, o[0].length());
		out("  " + cyan("?") + " " + bold(question));
		for (int i = 0; i < options.length; i++) {
			String detail = options[i].length > 1 && options[i][1] != null ? "  " + dim(options[i][1]) : "";
			out("    " + cyan(String.valueOf(i + 1)) + "  " + pad(options[i][0], w) + detail);
		}
		int lines = options.length + 2;
		while (true) {
			String s = read("  " + cyan(ARROW) + " " + dim("1-" + options.length + ", Enter = 1") + "  ");
			int n = -1;
			try {
				n = s.isEmpty() ? 1 : Integer.parseInt(s);
			} catch (NumberFormatException ignored) {
				// asked again
			}
			if (n >= 1 && n <= options.length) {
				fold(lines);
				step(label, options[n - 1][0]);
				return n;
			}
			lines++;
		}
	}

	/** y/n; Enter = def, --yes = def. */
	static boolean confirm(String label, String question, boolean def) throws IOException {
		if (Installer.ARGS.containsKey("yes")) {
			step(label, def ? "yes" : "no");
			return def;
		}
		int lines = 1;
		while (true) {
			String a = read("  " + cyan("?") + " " + bold(question) + " " + dim(def ? "(Y/n)" : "(y/N)") + " ").toLowerCase(Locale.ROOT);
			Boolean v = a.isEmpty() ? Boolean.valueOf(def) : a.startsWith("y") || a.startsWith("j") ? Boolean.TRUE : a.startsWith("n") ? Boolean.FALSE : null;
			if (v != null) {
				fold(lines);
				step(label, v ? "yes" : "no");
				return v;
			}
			lines++;
		}
	}

	static void pressEnter(String message) throws IOException {
		if (Installer.ARGS.containsKey("yes")) return;
		read("  " + cyan("?") + " " + bold(message) + " " + dim("(Enter)") + " ");
		fold(1);
	}

	static String read(String prompt) throws IOException {
		System.out.print(prompt);
		System.out.flush();
		String s = Installer.IN.readLine();
		printed++; // the Enter
		if (s == null) throw new IOException("no input (run it in a terminal)");
		return s.trim();
	}

	/** Erases the last n lines (only where the terminal understands it). */
	static void fold(int n) {
		if (!COLOR || n <= 0) return;
		System.out.print("\033[" + n + "A\r\033[J");
		printed -= n;
	}

	// ---- progress ----

	static final class Progress {
		final String label;
		final int total;
		int done;

		Progress(String label, int total) {
			this.label = label;
			this.total = total;
			draw("");
		}

		synchronized void tick(String what) {
			done++;
			draw(what);
		}

		void draw(String what) {
			if (!COLOR) return; // a plain console gets only the result line
			int width = 24, full = total == 0 ? width : done * width / total;
			String bar = green(BAR.repeat(full)) + dim(BAR_EMPTY.repeat(width - full));
			String name = what.length() > 28 ? what.substring(0, 27) + "…" : what;
			System.out.print("\r\033[K  " + cyan(ARROW) + " " + bold(pad(label, 12)) + " " + bar + " " + done + "/" + total + "  " + dim(name));
			System.out.flush();
		}

		void finish(String value) {
			if (COLOR) System.out.print("\r\033[K");
			step(label, value);
		}
	}

	/** One line that says what is going on, replaced by the result line on a colour terminal. */
	static void busy(String label, String what) {
		String s = "  " + cyan(ARROW) + " " + bold(pad(label, 12)) + " " + dim(what);
		if (COLOR) {
			System.out.print(s);
			System.out.flush();
		} else {
			out(s);
		}
	}

	static void busyDone(String label, String value) {
		if (COLOR) System.out.print("\r\033[K");
		step(label, value);
	}

	static String pad(String s, int w) {
		return s.length() >= w ? s : s + " ".repeat(w - s.length());
	}
}
