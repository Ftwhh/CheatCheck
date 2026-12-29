package cheatcheck.desktop;

import cheatcheck.core.Api;
import cheatcheck.core.Finding;
import cheatcheck.core.Scanner;
import cheatcheck.core.Signatures;
import cheatcheck.core.Source;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Windows app: links to a player, then scans when the server asks. */
public final class Main {
    private static final int POLL_SECONDS = 20;
    private static final long RESCAN_NANOS = TimeUnit.MINUTES.toNanos(10);
    private static java.nio.channels.FileLock lock;

    private final File home = dataFolder();
    private final File configFile = new File(home, "config.properties");
    private final Properties config = new Properties();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "scanner");
        t.setPriority(Thread.MIN_PRIORITY);
        t.setDaemon(true);
        return t;
    });

    private long lastScan;
    private final JFrame frame = new JFrame("CheatCheck");
    private final JTextField address = new JTextField(24);
    private final JTextField code = new JTextField(12);
    private final JCheckBox agree = new JCheckBox("I agree to these checks");
    private final JButton link = new JButton("Link this PC");
    private final JButton scan = new JButton("Scan now");
    private final JButton stop = new JButton("Stop checks and unlink");
    private final JLabel status = new JLabel(" ");
    private final JTextArea results = new JTextArea(12, 50);

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("--scan")) {
            Scanner.Result r = new Scanner(Signatures.builtIn(), null).scan(roots());
            for (Finding f : r.findings) System.out.println(f);
            System.out.println("Checked " + r.checked + " files, " + r.findings.size() + " findings");
            return;
        }
        UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        lock = new java.io.RandomAccessFile(new File(dataFolder(), "lock"), "rw").getChannel().tryLock();
        if (lock == null) {
            JOptionPane.showMessageDialog(null, "CheatCheck is already running. Look for its icon near the clock.");
            return;
        }
        boolean quiet = args.length == 1 && args[0].equals("--tray");
        SwingUtilities.invokeLater(() -> new Main().start(quiet));
    }

    static File dataFolder() {
        String base = System.getenv("APPDATA");
        File f = new File(base != null ? base : System.getProperty("user.home"), "CheatCheck");
        f.mkdirs();
        return f;
    }

    /** The only folders that are ever scanned. The window lists them for the player. */
    static List<Scanner.Root> roots() {
        List<Scanner.Root> out = new ArrayList<>();
        File user = new File(System.getProperty("user.home"));
        String env = System.getenv("APPDATA");
        File roaming = env != null ? new File(env) : new File(user, "AppData/Roaming");
        add(out, new File(user, "Downloads"), "Downloads", 3);
        game(out, new File(roaming, ".minecraft"), "Minecraft");
        game(out, new File(roaming, ".tlauncher/legacy/Minecraft/game"), "TLauncher");
        for (File i : list(new File(roaming, "PrismLauncher/instances"))) {
            game(out, new File(i, ".minecraft"), "Prism Launcher");
            game(out, new File(i, "minecraft"), "Prism Launcher");
        }
        for (File i : list(new File(roaming, "ModrinthApp/profiles"))) game(out, i, "Modrinth App");
        for (File i : list(new File(user, "curseforge/minecraft/Instances"))) game(out, i, "CurseForge");
        return out;
    }

    private static void game(List<Scanner.Root> out, File g, String place) {
        add(out, g, place, 0);
        add(out, new File(g, "mods"), place + " mods", 2);
        add(out, new File(g, "versions"), place + " versions", 2);
        add(out, new File(g, "resourcepacks"), place + " resource packs", 0);
    }

    private static void add(List<Scanner.Root> out, File f, String place, int depth) {
        if (f.isDirectory()) out.add(new Scanner.Root(new Source.OnDisk(f), place, depth));
    }

    private static File[] list(File f) {
        File[] l = f.listFiles(File::isDirectory);
        return l == null ? new File[0] : l;
    }

    /** While linked, a small file in the player's Startup folder opens the app when Windows starts. */
    private static void startWithWindows(boolean on) throws IOException {
        String roaming = System.getenv("APPDATA");
        String exe = System.getProperty("jpackage.app-path");
        if (roaming == null || exe == null) return;
        java.nio.file.Path f = new File(roaming, "Microsoft/Windows/Start Menu/Programs/Startup/CheatCheck.cmd").toPath();
        if (!on) java.nio.file.Files.deleteIfExists(f);
        else if (f.getParent().toFile().isDirectory())
            java.nio.file.Files.write(f, ("@chcp 65001 >nul\r\n@start \"\" \"" + exe.replace("%", "%%") + "\" --tray\r\n")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private void start(boolean quiet) {
        if (configFile.isFile()) {
            try (FileInputStream in = new FileInputStream(configFile)) {
                config.load(in);
            } catch (IOException e) {
                status.setText("Could not read the saved settings. Please link again.");
            }
        }
        address.setText(config.getProperty("relay", Api.defaultRelay()));
        build();
        // Without a tray icon the window must show, so the app never runs unseen.
        boolean hide = quiet && !get("token").isEmpty() && frame.getDefaultCloseOperation() == JFrame.HIDE_ON_CLOSE;
        frame.setVisible(!hide);
        worker.scheduleWithFixedDelay(this::poll, 2, POLL_SECONDS, TimeUnit.SECONDS);
    }

    private void build() {
        JTextArea about = new JTextArea(
                "This app checks your PC for Minecraft cheats when you join the server.\n\n"
                + "It looks in: Downloads, .minecraft, TLauncher, Prism, Modrinth and CurseForge folders.\n"
                + "It sends staff: suspicious file names, where they were found, and how many files were checked.\n"
                + "It never sends the files, full paths, or anything about other files.\n"
                + "While linked it starts with Windows, runs in the system tray, and checks by itself when you\n"
                + "join and every 10 minutes. You can stop it here at any time.");
        about.setEditable(false);
        about.setOpaque(false);
        about.setLineWrap(true);
        about.setWrapStyleWord(true);
        results.setEditable(false);
        results.setText("No scan yet. Whatever is sent to staff is shown here.");

        JPanel form = new JPanel(new GridLayout(0, 1, 4, 4));
        form.add(row(new JLabel("Server address"), address));
        form.add(row(new JLabel("Code from the server"), code));
        form.add(row(agree, link));
        form.add(row(scan, stop));
        form.add(status);

        JPanel top = new JPanel(new BorderLayout(8, 8));
        top.add(about, BorderLayout.NORTH);
        top.add(form, BorderLayout.CENTER);
        JPanel all = new JPanel(new BorderLayout(8, 8));
        all.setBorder(BorderFactory.createEmptyBorder(14, 14, 14, 14));
        all.add(top, BorderLayout.NORTH);
        all.add(new JScrollPane(results), BorderLayout.CENTER);
        frame.setContentPane(all);
        frame.setSize(620, 640);
        frame.setLocationRelativeTo(null);

        link.addActionListener(e -> doLink());
        scan.addActionListener(e -> worker.execute(this::runScan));
        stop.addActionListener(e -> worker.execute(this::doUnlink));
        tray();
        refresh();
    }

    private static JPanel row(Component a, Component b) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        p.add(a);
        p.add(b);
        return p;
    }

    private void tray() {
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        if (!SystemTray.isSupported()) return;
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(0x2E7D5B));
        g.fillRoundRect(0, 0, 16, 16, 5, 5);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(2));
        g.drawPolyline(new int[]{4, 7, 12}, new int[]{8, 11, 5}, 3);
        g.dispose();
        PopupMenu menu = new PopupMenu();
        MenuItem open = new MenuItem("Open");
        MenuItem quit = new MenuItem("Quit");
        open.addActionListener(e -> frame.setVisible(true));
        quit.addActionListener(e -> System.exit(0));
        menu.add(open);
        menu.add(quit);
        TrayIcon icon = new TrayIcon(img, "CheatCheck is running", menu);
        icon.addActionListener(e -> frame.setVisible(true));
        try {
            SystemTray.getSystemTray().add(icon);
            frame.setDefaultCloseOperation(JFrame.HIDE_ON_CLOSE);
        } catch (AWTException e) {
            // No tray: closing the window quits the app, so it never runs unseen.
        }
    }

    private synchronized String get(String k) {
        return config.getProperty(k, "");
    }

    private synchronized void put(String k, String v) throws IOException {
        if (v == null) config.remove(k);
        else config.setProperty(k, v);
        try (FileOutputStream out = new FileOutputStream(configFile)) {
            config.store(out, "CheatCheck");
        }
    }

    private void refresh() {
        boolean linked = !get("token").isEmpty();
        link.setEnabled(!linked);
        code.setEnabled(!linked);
        address.setEnabled(!linked);
        agree.setEnabled(!linked);
        agree.setSelected(linked);
        scan.setEnabled(linked);
        stop.setEnabled(linked);
        say(linked ? "Linked to " + get("name") : "Not linked. Join the server to get a code.");
    }

    private void say(String s) {
        SwingUtilities.invokeLater(() -> status.setText(s));
    }

    private void doLink() {
        if (!agree.isSelected()) {
            say("Tick the box if you agree. Nothing is scanned until you do.");
            return;
        }
        String where = address.getText();
        String typed = code.getText().trim();
        worker.execute(() -> {
            try {
                Api api = new Api(where, null);
                Map<String, String> r = api.link(typed, "Windows");
                put("pin", api.pin());
                put("relay", where);
                put("name", r.get("name"));
                put("token", r.get("token"));
                startWithWindows(true);
                SwingUtilities.invokeLater(this::refresh);
                runScan();
            } catch (IOException | IllegalArgumentException e) {
                say(e instanceof Api.Refused || e instanceof IllegalArgumentException ? e.getMessage() : "Could not reach the server.");
            }
        });
    }

    private void doUnlink() {
        try {
            new Api(get("relay"), get("pin")).unlink(get("token"));
        } catch (IOException e) {
            // Unlinking on this PC must work even if the panel is down.
        }
        try {
            put("token", null);
            startWithWindows(false);
        } catch (IOException e) {
            say("Could not save the change.");
            return;
        }
        SwingUtilities.invokeLater(this::refresh);
    }

    private void poll() {
        String token = get("token");
        if (token.isEmpty()) return;
        try {
            boolean due = lastScan == 0 || System.nanoTime() - lastScan > RESCAN_NANOS;
            if (due || new Api(get("relay"), get("pin")).scanWanted(token)) runScan();
        } catch (IOException | RuntimeException e) {
            offline(e);
        }
    }

    private void offline(Exception e) {
        if (e instanceof Api.Refused && ((Api.Refused) e).status == 401) {
            try {
                put("token", null);
                startWithWindows(false);
            } catch (IOException ignored) {
                return;
            }
            SwingUtilities.invokeLater(() -> {
                refresh();
                status.setText("Staff unlinked this PC. Join the server for a new code.");
            });
        } else {
            say("Could not reach the server. Trying again soon.");
        }
    }

    private void runScan() {
        String token = get("token");
        if (token.isEmpty()) return;
        try {
            say("Checking...");
            Api api = new Api(get("relay"), get("pin"));
            Scanner.Result r = new Scanner(api.signatures(token), new File(home, "cache.txt")).scan(roots());
            api.report(token, r);
            lastScan = System.nanoTime();
            StringBuilder sb = new StringBuilder("Sent to staff: " + r.checked + " files checked, "
                    + r.findings.size() + " suspicious.\n\n");
            for (Finding f : r.findings) sb.append(f).append('\n');
            SwingUtilities.invokeLater(() -> results.setText(sb.toString()));
            say("Linked to " + get("name") + ". Last check finished.");
        } catch (IOException | RuntimeException e) {
            offline(e);
        }
    }
}
