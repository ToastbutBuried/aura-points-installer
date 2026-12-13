import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;

/** The updater's windows: "New version available" (No / Yes / Yes, don't ask again) and the crash report question. */
final class UpdateDialog {
	static final int NO = 0, YES = 1, YES_ALWAYS = 2;
	static final int CRASH_NO = 0, CRASH_YES = 1, CRASH_ALWAYS = 2, CRASH_NEVER = 3;
	static final int NOTICE_SECONDS = 60;
	static final String MOD_LINE = "Aura Points - the Aura mod for Minecraft";

	private UpdateDialog() {
	}

	/** The update answer, and the crash report checkbox (null when it wasn't shown). */
	record Answer(int answer, Boolean crash) {
	}

	static boolean mac() {
		return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
	}

	/**
	 * Shows the update window and waits. Closing it, or no answer within timeoutSeconds, counts as No.
	 * crashBox: null = no crash report checkbox, else whether it starts ticked.
	 */
	static Answer ask(String version, String have, int timeoutSeconds, Boolean crashBox) throws Exception {
		// macOS: the game's JVM runs with -XstartOnFirstThread, where Swing can hang - use the system's own dialog
		// (no checkbox there; Mac players get the crash question when a crash happens)
		if (mac()) return new Answer(askMac(version, have, timeoutSeconds), null);
		JCheckBox[] box = {null};
		int b = show("Aura Points mod update", d -> {
			JPanel text = column(grey(MOD_LINE), bold("New version available: " + version),
					new JLabel(have != null ? "You have " + have + ". Update before the game starts?" : "Update before the game starts?"));
			if (crashBox == null) return text;
			box[0] = new JCheckBox("Send crash reports to Toast (helps fix bugs)", crashBox);
			JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
			row.add(box[0]);
			row.add(link("What's sent?", () -> info(d, "What's sent", CrashReports.WHATS_SENT)));
			JPanel all = new JPanel(new BorderLayout(0, 12));
			all.add(text, BorderLayout.CENTER);
			all.add(row, BorderLayout.SOUTH);
			return all;
		}, new String[]{"No", "Yes", "Yes, don't ask again"}, 1, timeoutSeconds);
		int answer = b == 1 ? YES : b == 2 ? YES_ALWAYS : NO;
		return new Answer(answer, box[0] == null ? null : box[0].isSelected());
	}

	/**
	 * "Minecraft crashed last time - send the report?" Never / No / Yes / Always, plus "Show report" (the cleaned
	 * report exactly as it would be sent) and "What's sent?". Closing it or no answer counts as No.
	 */
	static int askCrash(int count, String report, int timeoutSeconds) throws Exception {
		if (mac()) return askCrashMac(count, timeoutSeconds);
		int b = show("Aura Points crash report", d -> {
			JPanel text = column(grey(MOD_LINE), bold(count == 1 ? "Minecraft crashed last time" : "Minecraft crashed " + count + " times recently"),
					new JLabel("Send the crash report to Toast so it can be fixed?"),
					new JLabel("Names, user folders and addresses are removed first."));
			JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
			row.add(link("Show report", () -> showReport(d, report)));
			row.add(link("What's sent?", () -> info(d, "What's sent", CrashReports.WHATS_SENT)));
			JPanel all = new JPanel(new BorderLayout(0, 10));
			all.add(text, BorderLayout.CENTER);
			all.add(row, BorderLayout.SOUTH);
			return all;
		}, new String[]{"Never", "No", "Yes", "Always"}, 2, timeoutSeconds);
		return switch (b) {
			case 0 -> CRASH_NEVER;
			case 2 -> CRASH_YES;
			case 3 -> CRASH_ALWAYS;
			default -> CRASH_NO;
		};
	}

	/** "Your updater is outdated": Download new updater / Open its folder / OK. Closes by itself after the timeout. */
	static void updaterNotice(String have, String latest, java.nio.file.Path jar, String url, int timeoutSeconds) throws Exception {
		if (mac()) {
			String out = osascript(MOD_LINE + "\n\nThe Aura Points updater is outdated (you have " + have + ", the newest is " + latest
					+ ").\n\nDownload the new aura-updater.jar and put it in place of the old one" + (jar != null ? ":\n" + jar : "")
					+ "\n\nIt keeps working until then.", "Aura Points updater", "\"OK\", \"Download new updater\"", "Download new updater", timeoutSeconds);
			if (out.contains("button returned:Download")) {
				new ProcessBuilder("open", url).start();
				if (jar != null) new ProcessBuilder("open", "-R", jar.toString()).start();
			}
			return;
		}
		show("Aura Points updater", d -> {
			JPanel text = column(grey(MOD_LINE), bold("The updater is outdated"),
					new JLabel("You have " + have + ", the newest is " + latest + ". This one keeps working until you swap it."),
					new JLabel("Download the new aura-updater.jar and put it in place of the old one"),
					new JLabel((jar != null ? "(in the folder that opens) " : "") + "while the game is running or closed."));
			JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
			row.add(link("Download new updater", () -> open(url)));
			if (jar != null && jar.getParent() != null) row.add(link("Open its folder", () -> open(jar.getParent().toUri().toString())));
			JPanel all = new JPanel(new BorderLayout(0, 10));
			all.add(text, BorderLayout.CENTER);
			all.add(row, BorderLayout.SOUTH);
			return all;
		}, new String[]{"OK"}, 0, timeoutSeconds);
	}

	/** Opens a web page or folder: the desktop's own way, else xdg-open / explorer. */
	static void open(String uri) {
		try {
			java.awt.Desktop desk = java.awt.Desktop.isDesktopSupported() ? java.awt.Desktop.getDesktop() : null;
			if (desk != null && desk.isSupported(java.awt.Desktop.Action.BROWSE)) {
				desk.browse(java.net.URI.create(uri));
				return;
			}
		} catch (Exception ignored) {
			// try the command below
		}
		try {
			boolean win = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
			new ProcessBuilder(win ? new String[]{"explorer", uri} : new String[]{"xdg-open", uri}).start();
		} catch (Exception e) {
			AuraUpdater.log("couldn't open " + uri + " (" + e.getMessage() + ")");
		}
	}

	// ---- Swing ----

	/**
	 * Builds a window (body from the function, closing buttons left to right), shows it and waits. Returns the index
	 * of the button pressed, -1 if it was closed or timed out.
	 */
	static int show(String title, Function<JDialog, JComponent> body, String[] buttons, int defaultButton, int timeoutSeconds) throws Exception {
		if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
			try {
				javax.swing.UIManager.setLookAndFeel(javax.swing.UIManager.getSystemLookAndFeelClassName());
			} catch (Exception ignored) {
				// the default look is fine
			}
		}
		AtomicInteger answer = new AtomicInteger(-1);
		Object done = new Object();
		boolean[] closed = {false};
		SwingUtilities.invokeAndWait(() -> {
			JDialog d = new JDialog((java.awt.Frame) null, title, false);
			d.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
			d.setAlwaysOnTop(true);

			JPanel row = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
			JButton def = null;
			for (int i = 0; i < buttons.length; i++) {
				int idx = i;
				JButton b = new JButton(buttons[i]);
				b.addActionListener(e -> {
					answer.set(idx);
					d.dispose();
				});
				row.add(b);
				if (i == defaultButton) def = b;
			}

			JPanel root = new JPanel(new BorderLayout(0, 18));
			root.setBorder(BorderFactory.createEmptyBorder(18, 22, 14, 22));
			root.add(body.apply(d), BorderLayout.CENTER);
			root.add(row, BorderLayout.SOUTH);
			d.setContentPane(root);
			if (def != null) d.getRootPane().setDefaultButton(def);
			d.pack();
			d.setMinimumSize(new Dimension(Math.max(d.getWidth(), 380), d.getHeight()));
			d.setLocationRelativeTo(null);

			Timer timeout = new Timer(timeoutSeconds * 1000, e -> d.dispose());
			timeout.setRepeats(false);
			d.addWindowListener(new WindowAdapter() {
				@Override
				public void windowClosed(WindowEvent e) {
					timeout.stop();
					synchronized (done) {
						closed[0] = true;
						done.notifyAll();
					}
				}
			});
			timeout.start();
			d.setVisible(true);
			if (def != null) def.requestFocusInWindow();
		});
		synchronized (done) {
			while (!closed[0]) done.wait();
		}
		return answer.get();
	}

	static JPanel column(JComponent... parts) {
		JPanel p = new JPanel(new GridLayout(0, 1, 0, 6));
		for (JComponent c : parts) p.add(c);
		return p;
	}

	static JLabel grey(String s) {
		JLabel l = new JLabel(s);
		l.setForeground(new Color(0x6a, 0x6a, 0x6a));
		return l;
	}

	static JLabel bold(String s) {
		JLabel l = new JLabel(s);
		l.setFont(l.getFont().deriveFont(Font.BOLD, l.getFont().getSize2D() * 1.25f));
		return l;
	}

	/** A button that looks like a link. */
	static JButton link(String s, Runnable action) {
		JButton b = new JButton("<html><u>" + s + "</u></html>");
		b.setBorderPainted(false);
		b.setContentAreaFilled(false);
		b.setFocusPainted(false);
		b.setForeground(new Color(0x2a, 0x6f, 0xdb));
		b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		b.setBorder(BorderFactory.createEmptyBorder(2, 10, 2, 6));
		b.addActionListener(e -> action.run());
		return b;
	}

	static void info(JDialog owner, String title, String text) {
		textWindow(owner, title, text, false, 0, 0);
	}

	static void showReport(JDialog owner, String report) {
		textWindow(owner, "Crash report - exactly what would be sent", report, true, 26, 96);
	}

	/** A modal text window over the owner with a Close button. rows/cols 0 = fit the text. */
	static void textWindow(JDialog owner, String title, String text, boolean mono, int rows, int cols) {
		JDialog w = new JDialog(owner, title, true);
		w.setAlwaysOnTop(true);
		JTextArea area = rows > 0 ? new JTextArea(text, rows, cols) : new JTextArea(text);
		area.setEditable(false);
		if (mono) area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, area.getFont().getSize()));
		else {
			area.setOpaque(false);
			area.setFont(new JLabel().getFont());
		}
		area.setCaretPosition(0);
		JButton close = new JButton("Close");
		close.addActionListener(e -> w.dispose());
		JPanel row = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
		row.add(close);
		JPanel root = new JPanel(new BorderLayout(0, 12));
		root.setBorder(BorderFactory.createEmptyBorder(14, 16, 12, 16));
		root.add(rows > 0 ? new JScrollPane(area) : area, BorderLayout.CENTER);
		root.add(row, BorderLayout.SOUTH);
		w.setContentPane(root);
		w.getRootPane().setDefaultButton(close);
		w.pack();
		w.setLocationRelativeTo(owner);
		w.setVisible(true);
	}

	// ---- macOS: AppleScript dialogs (at most three buttons, give up after the timeout) ----

	static int askMac(String version, String have, int timeoutSeconds) throws Exception {
		String out = osascript(MOD_LINE + "\n\nNew version available: " + version + (have != null ? "\nYou have " + have + "." : "")
				+ "\n\nUpdate before the game starts?", "Aura Points mod update", "\"No\", \"Yes\", \"Yes, don't ask again\"", "Yes", timeoutSeconds);
		if (out.contains("gave up:true")) return NO;
		if (out.contains("button returned:Yes, don't ask again")) return YES_ALWAYS;
		if (out.contains("button returned:Yes")) return YES;
		return NO;
	}

	/** Mac: Never / No / Always send (no "once": AppleScript allows three buttons). */
	static int askCrashMac(int count, int timeoutSeconds) throws Exception {
		String out = osascript(MOD_LINE + "\n\n" + (count == 1 ? "Minecraft crashed last time." : "Minecraft crashed " + count + " times recently.")
				+ "\n\nSend crash reports to Toast so they can be fixed? Names, user folders and addresses are removed first; "
				+ "a copy of each one sent is kept in the aura-crash-sent folder next to aura-updater.jar.",
				"Aura Points crash report", "\"Never\", \"No\", \"Always send\"", "Always send", timeoutSeconds);
		if (out.contains("gave up:true")) return CRASH_NO;
		if (out.contains("button returned:Always send")) return CRASH_ALWAYS;
		if (out.contains("button returned:Never")) return CRASH_NEVER;
		return CRASH_NO;
	}

	static String osascript(String text, String title, String buttons, String def, int timeoutSeconds) throws Exception {
		String script = "display dialog \"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\" with title \"" + title
				+ "\" buttons {" + buttons + "} default button \"" + def + "\" giving up after " + timeoutSeconds;
		Process p = new ProcessBuilder("osascript", "-e", script).redirectErrorStream(true).start();
		String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
		p.waitFor();
		return out;
	}
}
