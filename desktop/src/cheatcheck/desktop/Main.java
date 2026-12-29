package cheatcheck.desktop;

import cheatcheck.core.Api;
import cheatcheck.core.Finding;
import cheatcheck.core.Scanner;
import cheatcheck.core.Signatures;
import cheatcheck.core.Source;

import javax.swing.*;
import java.awt.*;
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
    private static final int TICK_SECONDS = 5, POLL_SECONDS = 20;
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

    private long lastScan, lastPoll;
    private Api.Waiting waiting;
    private boolean asked;
    private final JFrame frame = new JFrame("CheatCheck");
    private final JTextField code = new JTextField();
    private final JLabel codeLabel = Ui.label("Code (type /cheatcheck in game to see it)", Font.BOLD, 14, Ui.SNOW);
    private final JButton useCode = Ui.button("Not linking? Use a code", null, Ui.DIM);
    private final JCheckBox agree = new JCheckBox("I agree to these checks");
    private final JButton link = Ui.button("Link this PC", Ui.GOLD, Ui.INK);
    private final JButton scan = Ui.button("Scan now", Ui.GOLD, Ui.INK);
    private final JButton stop = Ui.button("Stop checks and unlink", null, Ui.SNOW);
    private final JLabel linkedAs = Ui.label(" ", Font.BOLD, 28, Ui.SNOW);
    private final JTextArea status = Ui.text(" ", 15, Ui.GOLD);
    private final JTextArea results = Ui.text("No scan yet. Whatever is sent to staff is shown here.", 14, Ui.SNOW);
    private final CardLayout cards = new CardLayout();
    private final JPanel pages = new JPanel(cards);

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
        build();
        // Without a tray icon the window must show, so the app never runs unseen.
        boolean hide = quiet && !get("token").isEmpty() && frame.getDefaultCloseOperation() == JFrame.HIDE_ON_CLOSE;
        frame.setVisible(!hide);
        worker.scheduleWithFixedDelay(this::poll, 1, TICK_SECONDS, TimeUnit.SECONDS);
    }

    private void build() {
        java.awt.image.BufferedImage logo = Ui.logo();
        frame.setIconImage(logo);

        JPanel side = column(Ui.SIDE, 30);
        put(side, Ui.picture(logo, 240), 0);
        put(side, Ui.label("CheatCheck", Font.BOLD, 30, Ui.SNOW), 22);
        put(side, Ui.text("Keeps Crawford fair for everyone.", 15, Ui.DIM), 4);
        fill(side);
        JButton discord = Ui.button("Join our Discord", Ui.BLURPLE, Color.WHITE);
        discord.addActionListener(e -> openDiscord());
        put(side, discord, 0);
        side.setPreferredSize(new Dimension(300, 0));

        Ui.style(code, 24);
        agree.setOpaque(false);
        agree.setForeground(Ui.SNOW);
        agree.setFont(Ui.font(Font.BOLD, 15));
        agree.setIcon(Ui.box(false));
        agree.setSelectedIcon(Ui.box(true));
        agree.setIconTextGap(10);
        agree.setFocusPainted(false);
        agree.setBorder(null);

        JPanel setup = column(Ui.NIGHT, 0);
        put(setup, Ui.label("Link this PC", Font.BOLD, 28, Ui.SNOW), 0);
        put(setup, Ui.text("Tick the box and click Link. It finds you by itself when you are on the server.", 15, Ui.DIM), 4);
        fact(setup, "Looks in", "Downloads, .minecraft, TLauncher, Prism, Modrinth and CurseForge folders.", 18);
        fact(setup, "Staff get", "Suspicious file names, where they were found, and how many files were checked.", 8);
        fact(setup, "Never sent", "Your files, full paths, or anything about your other files.", 8);
        fact(setup, "When", "Starts with Windows, stays in the system tray, and checks when you join and every 10 minutes. You can stop it here at any time.", 8);
        put(setup, agree, 18);
        put(setup, codeLabel, 14);
        put(setup, code, 6);
        put(setup, link, 14);
        put(setup, useCode, 10);
        showCode(false);
        useCode.addActionListener(e -> showCode(true));
        agree.addActionListener(e -> {
            if (!agree.isSelected()) worker.execute(this::cancelWaiting);
        });
        fill(setup);

        JPanel done = column(Ui.NIGHT, 0);
        put(done, linkedAs, 0);
        put(done, Ui.text("Checks run by themselves. You can close this window and just play.", 15, Ui.DIM), 4);
        JPanel buttons = new JPanel(new GridLayout(1, 2, 12, 0));
        buttons.setOpaque(false);
        buttons.add(scan);
        buttons.add(stop);
        put(done, buttons, 18);
        put(done, Ui.label("What staff received", Font.BOLD, 14, Ui.SNOW), 22);
        results.setFocusable(true);
        results.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        GridBagConstraints g = place(done, 8);
        g.weighty = 1;
        g.fill = GridBagConstraints.BOTH;
        done.add(Ui.scroll(results), g);

        pages.setOpaque(false);
        pages.add(setup, "setup");
        pages.add(done, "done");
        JPanel main = new JPanel(new BorderLayout(0, 14));
        main.setBackground(Ui.NIGHT);
        main.setBorder(BorderFactory.createEmptyBorder(30, 36, 24, 36));
        main.add(pages, BorderLayout.CENTER);
        main.add(status, BorderLayout.SOUTH);

        JPanel all = new JPanel(new BorderLayout());
        all.add(side, BorderLayout.WEST);
        all.add(main, BorderLayout.CENTER);
        frame.setContentPane(all);
        frame.getRootPane().setDefaultButton(link);
        frame.setSize(920, 600);
        frame.setMinimumSize(new Dimension(860, 580));
        frame.setLocationRelativeTo(null);

        link.addActionListener(e -> doLink());
        scan.addActionListener(e -> worker.execute(this::runScan));
        stop.addActionListener(e -> worker.execute(this::doUnlink));
        tray();
        refresh();
    }

    private void showCode(boolean on) {
        codeLabel.setVisible(on);
        code.setVisible(on);
        useCode.setVisible(!on);
        if (on) code.requestFocusInWindow();
    }

    /** The player agreed and clicked Link. The app now asks until the server recognizes them. */
    private void startWaiting() {
        try {
            if (get("waiting").isEmpty()) put("waiting", Api.Waiting.newKey());
            asked = false;
            say("Looking for you on the server...");
            lookForPlayer();
        } catch (IOException e) {
            say("Could not save the settings on this PC.");
        }
    }

    private void cancelWaiting() {
        waiting = null;
        if (get("waiting").isEmpty()) return;
        try {
            put("waiting", null);
            say("Stopped. Nothing is checked.");
        } catch (IOException e) {
            say("Could not save the settings on this PC.");
        }
    }

    private void lookForPlayer() throws IOException {
        if (waiting == null) waiting = new Api.Waiting(get("waiting"));
        try {
            Map<String, String> r = waiting.ask("Windows");
            if (r.containsKey("token")) {
                linked(waiting.relay, waiting.pin(), r);
                return;
            }
            if (r.containsKey("wait")) say("Ready. Join the server now and it links by itself. You can close this window.");
            else if (!asked) {
                asked = true;
                say("The server cannot tell which player is you. Use a code this time.");
                SwingUtilities.invokeLater(() -> showCode(true));
            }
        } catch (IOException e) {
            say(e.getMessage());
        }
    }

    private void linked(String relay, String pin, Map<String, String> r) throws IOException {
        waiting = null;
        put("waiting", null);
        put("relay", relay);
        put("pin", pin);
        put("name", r.get("name"));
        put("token", r.get("token"));
        startWithWindows(true);
        SwingUtilities.invokeLater(this::refresh);
        runScan();
    }

    private static JPanel column(Color back, int pad) {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBackground(back);
        p.setBorder(BorderFactory.createEmptyBorder(pad, pad, pad, pad));
        return p;
    }

    private static GridBagConstraints place(JPanel to, int gap) {
        GridBagConstraints g = new GridBagConstraints();
        g.gridx = 0;
        g.gridy = to.getComponentCount();
        g.weightx = 1;
        g.fill = GridBagConstraints.HORIZONTAL;
        g.anchor = GridBagConstraints.NORTHWEST;
        g.insets = new Insets(gap, 0, 0, 0);
        return g;
    }

    private static void put(JPanel to, JComponent c, int gap) {
        to.add(c, place(to, gap));
    }

    private static void fill(JPanel to) {
        GridBagConstraints g = place(to, 0);
        g.weighty = 1;
        to.add(Box.createGlue(), g);
    }

    private static void fact(JPanel to, String name, String what, int gap) {
        JPanel row = new JPanel(new BorderLayout(12, 0));
        row.setOpaque(false);
        JLabel l = Ui.label(name, Font.BOLD, 14, Ui.GOLD);
        l.setPreferredSize(new Dimension(82, 20));
        l.setVerticalAlignment(SwingConstants.TOP);
        JTextArea t = Ui.text(what, 14, Ui.DIM);
        t.setSize(410, 100);
        row.add(l, BorderLayout.WEST);
        row.add(t, BorderLayout.CENTER);
        put(to, row, gap);
    }

    private void openDiscord() {
        try {
            Desktop.getDesktop().browse(java.net.URI.create(Api.DISCORD));
        } catch (IOException | RuntimeException e) {
            say("Open this in your browser: " + Api.DISCORD);
        }
    }

    private void tray() {
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        if (!SystemTray.isSupported()) return;
        Dimension d = SystemTray.getSystemTray().getTrayIconSize();
        Image img = Ui.logo().getScaledInstance(d.width, d.height, Image.SCALE_SMOOTH);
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
        if (linked) linkedAs.setText("Linked to " + get("name"));
        else agree.setSelected(!get("waiting").isEmpty());
        cards.show(pages, linked ? "done" : "setup");
        frame.getRootPane().setDefaultButton(linked ? scan : link);
        say(linked ? "" : " ");
    }

    private void say(String s) {
        SwingUtilities.invokeLater(() -> status.setText(s));
    }

    private void doLink() {
        if (!agree.isSelected()) {
            say("Tick the box if you agree. Nothing is scanned until you do.");
            return;
        }
        String typed = code.getText().trim();
        if (typed.isEmpty()) {
            worker.execute(this::startWaiting);
            return;
        }
        link.setEnabled(false);
        say("Linking...");
        worker.execute(() -> {
            Api api = null;
            try {
                String where = Api.currentRelay();
                api = new Api(where, null);
                Map<String, String> r = api.link(typed, "Windows");
                linked(where, api.pin(), r);
            } catch (IOException | IllegalArgumentException e) {
                say(e instanceof IOException && api != null ? api.problem((IOException) e) : e.getMessage());
            } finally {
                SwingUtilities.invokeLater(() -> link.setEnabled(true));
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
        if (token.isEmpty()) {
            if (get("waiting").isEmpty()) return;
            try {
                lookForPlayer();
            } catch (IOException | RuntimeException e) {
                say("Could not save the settings on this PC.");
            }
            return;
        }
        if (lastPoll != 0 && System.nanoTime() - lastPoll < TimeUnit.SECONDS.toNanos(POLL_SECONDS - 1)) return;
        lastPoll = System.nanoTime();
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
                status.setText("This PC was unlinked. Click Link to connect it again.");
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
            say("Last check finished at " + java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")) + ".");
        } catch (IOException | RuntimeException e) {
            offline(e);
        }
    }
}
