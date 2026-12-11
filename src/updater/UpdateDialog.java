import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;

/** The "New version available" window: No / Yes / Yes, don't ask again. */
final class UpdateDialog {
	static final int NO = 0, YES = 1, YES_ALWAYS = 2;

	private UpdateDialog() {
	}

	/** Shows the window and waits. Closing it, or no answer within timeoutSeconds, counts as No. */
	static int ask(String version, String have, int timeoutSeconds) throws Exception {
		String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
		// macOS: the game's JVM runs with -XstartOnFirstThread, where Swing can hang - use the system's own dialog
		if (os.contains("mac")) return askMac(version, have, timeoutSeconds);
		AtomicInteger answer = new AtomicInteger(NO);
		Object done = new Object();
		boolean[] closed = {false};
		if (os.contains("win")) {
			try {
				javax.swing.UIManager.setLookAndFeel(javax.swing.UIManager.getSystemLookAndFeelClassName());
			} catch (Exception ignored) {
				// the default look is fine
			}
		}
		SwingUtilities.invokeAndWait(() -> {
			JDialog d = new JDialog((java.awt.Frame) null, "Aura Points mod update", false);
			d.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
			d.setAlwaysOnTop(true);

			JLabel mod = new JLabel("Aura Points - the Aura mod for Minecraft");
			mod.setForeground(new java.awt.Color(0x6a, 0x6a, 0x6a));
			JLabel title = new JLabel("New version available: " + version);
			title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() * 1.25f));
			JLabel sub = new JLabel(have != null ? "You have " + have + ". Update before the game starts?" : "Update before the game starts?");
			JPanel text = new JPanel(new java.awt.GridLayout(0, 1, 0, 6));
			text.add(mod);
			text.add(title);
			text.add(sub);

			JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
			JButton no = new JButton("No"), yes = new JButton("Yes"), always = new JButton("Yes, don't ask again");
			no.addActionListener(e -> d.dispose());
			yes.addActionListener(e -> {
				answer.set(YES);
				d.dispose();
			});
			always.addActionListener(e -> {
				answer.set(YES_ALWAYS);
				d.dispose();
			});
			buttons.add(no);
			buttons.add(yes);
			buttons.add(always);

			JPanel root = new JPanel(new BorderLayout(0, 18));
			root.setBorder(BorderFactory.createEmptyBorder(18, 22, 14, 22));
			root.add(text, BorderLayout.CENTER);
			root.add(buttons, BorderLayout.SOUTH);
			d.setContentPane(root);
			d.getRootPane().setDefaultButton(yes);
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
			yes.requestFocusInWindow();
		});
		synchronized (done) {
			while (!closed[0]) done.wait();
		}
		return answer.get();
	}

	/** macOS: AppleScript's dialog (three buttons, closes as No after the timeout). */
	static int askMac(String version, String have, int timeoutSeconds) throws Exception {
		String text = "Aura Points - the Aura mod for Minecraft\n\nNew version available: " + version
				+ (have != null ? "\nYou have " + have + "." : "") + "\n\nUpdate before the game starts?";
		String script = "display dialog \"" + text.replace("\\", "\\\\").replace("\"", "\\\"")
				+ "\" with title \"Aura Points mod update\" buttons {\"No\", \"Yes\", \"Yes, don't ask again\"} default button \"Yes\""
				+ " giving up after " + timeoutSeconds;
		Process p = new ProcessBuilder("osascript", "-e", script).redirectErrorStream(true).start();
		String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
		p.waitFor();
		if (out.contains("gave up:true")) return NO;
		if (out.contains("button returned:Yes, don't ask again")) return YES_ALWAYS;
		if (out.contains("button returned:Yes")) return YES;
		return NO;
	}
}
