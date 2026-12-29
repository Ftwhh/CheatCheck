package cheatcheck.plugin;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Runs the CheatCheck website and connects it to the Minecraft server. */
public final class CheatCheckPlugin extends JavaPlugin implements Listener {
    private volatile Panel panel;
    /** Players whose app linked while they were on another server. Only used on the server thread. */
    private final java.util.Map<String, String> untold = new java.util.HashMap<>();

    // Copied from config.yml so the login thread never reads the live config.
    private volatile String address = "", appLink = "";
    private volatile boolean require, requireBedrock, kickCheats;
    private volatile int maxAge = 60;
    private volatile List<String> exempt = new ArrayList<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        load();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimerAsynchronously(this, () -> {
            Panel p = panel;
            if (p != null) p.save();
        }, 200L, 200L);
    }

    @Override
    public void onDisable() {
        if (panel != null) panel.stop();
        panel = null;
    }

    private boolean load() {
        reloadConfig();
        boolean https = getConfig().getBoolean("https", true);
        int port = getConfig().getInt("port", 8164);
        String a = getConfig().getString("address", "").trim().replaceAll("/+$", "");
        if (!a.isEmpty() && !a.contains("://")) a = (https ? "https://" : "http://") + a;
        address = a;
        appLink = getConfig().getString("app-download-link", "").trim();
        if (!appLink.startsWith("http")) appLink = "https://discord.gg/TBd4QcgqH5";
        require = getConfig().getBoolean("require-app", false);
        requireBedrock = getConfig().getBoolean("require-app-for-bedrock", false);
        kickCheats = getConfig().getBoolean("kick-when-cheat-found", false);
        maxAge = Math.max(15, getConfig().getInt("max-scan-age-minutes", 60));
        List<String> names = new ArrayList<>();
        for (String n : getConfig().getStringList("exempt-players")) names.add(n.toLowerCase(Locale.ROOT));
        exempt = names;
        String hook = getConfig().getString("discord-webhook", "").trim();
        if (!hook.isEmpty() && !hook.matches("https://(\\w+\\.)?discord(app)?\\.com/api/webhooks/\\S+")) {
            getLogger().warning("discord-webhook is not a Discord webhook link, so it is ignored.");
            hook = "";
        }
        if (panel != null) panel.stop();
        panel = null;
        try {
            panel = new Panel(getDataFolder(), port, https, https || a.startsWith("https://"), hook,
                    new String(file("signatures.txt"), StandardCharsets.UTF_8), file("web/index.html"),
                    getConfig().getBoolean("auto-link", true), this::alert, this::linked, getLogger());
            for (Player on : Bukkit.getOnlinePlayers())
                if (on.getAddress() != null) panel.seen(on.getUniqueId().toString(), on.getAddress().getAddress(), 0);
            getLogger().info("Website is running on port " + port + ".");
            if (address.isEmpty()) getLogger().warning("Set \"address\" in config.yml, for example play.example.com:" + port);
            return true;
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            getLogger().severe("Could not start the website on port " + port + ": " + e.getMessage());
            return false;
        }
    }

    private byte[] file(String name) throws IOException {
        try (InputStream in = getResource(name)) {
            if (in == null) throw new IOException(name + " is missing from the plugin");
            return in.readAllBytes();
        }
    }

    @Override
    public boolean onCommand(CommandSender s, Command command, String label, String[] args) {
        String what = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        boolean admin = s.hasPermission("cheatcheck.admin");
        Panel p = panel;
        if (what.equals("reload") && admin) {
            s.sendMessage(load() ? ChatColor.GREEN + "CheatCheck reloaded." : ChatColor.RED + "The website could not start. See the console.");
        } else if (what.equals("panel") && admin) {
            if (p == null) s.sendMessage(ChatColor.RED + "The website is not running. See the console.");
            else if (address.isEmpty()) s.sendMessage(ChatColor.RED + "Set \"address\" in plugins/CheatCheck/config.yml first, then type /cheatcheck reload.");
            else {
                s.sendMessage(ChatColor.GREEN + "Open this link within 10 minutes. It works once, so do not share it:");
                s.sendMessage(address + "/#" + p.loginKey(s.getName()));
            }
        } else if (s instanceof Player && p != null) {
            Player pl = (Player) s;
            Device on = Device.of(pl.getUniqueId());
            Panel.Status st = p.joined(pl.getUniqueId().toString(), pl.getName(), on, maxAge);
            if (what.equals("unlink")) {
                s.sendMessage(p.unlink(pl.getUniqueId().toString()) ? ChatColor.GREEN + "Unlinked." : ChatColor.GRAY + "No app is linked to you.");
                return true;
            }
            if (st.state.equals("unlinked") && on.app == Device.App.NO)
                s.sendMessage(ChatColor.GREEN + "There is no CheatCheck app for your device, so you have nothing to do.");
            else if (st.state.equals("unlinked")) {
                invite(pl);
                s.sendMessage(ChatColor.GRAY + "If it does not find you, type this code in the app: " + ChatColor.WHITE + st.code);
            }
            else s.sendMessage(ChatColor.GREEN + "Your CheatCheck app is linked.");
            if (admin) s.sendMessage(ChatColor.GRAY + "Staff: /cheatcheck panel, /cheatcheck reload");
        } else s.sendMessage("Use: cheatcheck panel, cheatcheck reload");
        return true;
    }

    private void invite(Player p) {
        p.sendMessage(ChatColor.GOLD + "This server uses the CheatCheck app. " + ChatColor.WHITE + "Open the app and tap Link. It finds you by itself.");
        if (!appLink.isEmpty()) p.sendMessage(ChatColor.GRAY + "No app yet? Get it here: " + appLink);
    }

    /** Called from the website's threads after an app found its player. */
    private void linked(String uuid, String device) {
        if (!isEnabled()) return;
        Bukkit.getScheduler().runTask(this, () -> {
            Player p = Bukkit.getPlayer(UUID.fromString(uuid));
            // On another server right now: tell them when they are back, so a wrong link gets noticed.
            if (p == null) untold.put(uuid, device);
            else p.sendMessage(ChatColor.GREEN + "CheatCheck linked to your " + device + " device. " + ChatColor.GRAY + "Not yours? Type /cheatcheck unlink");
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Panel p = panel;
        if (p != null) p.left(e.getPlayer().getUniqueId().toString());
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        Panel p = panel;
        if (p == null || e.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) return;
        if (exempt.contains(e.getName().toLowerCase(Locale.ROOT))) return;
        Device on = Device.of(e.getUniqueId());
        // Only asked of devices the app exists for. When the device is unknown, the player is let in.
        boolean must = require && on.app == Device.App.YES && (requireBedrock || on.name.equals("Java"));
        if (!must && !kickCheats) return;
        Panel.Status s = p.joined(e.getUniqueId().toString(), e.getName(), on, maxAge);
        // A blocked player is remembered for a few minutes, so the app can still find them.
        if (s.state.equals("unlinked")) p.seen(e.getUniqueId().toString(), e.getAddress(), 5);
        String kick = null;
        if (must && s.state.equals("unlinked"))
            kick = "You need the CheatCheck app to play here.\n\nGet it: " + appLink + "\n\nOpen the app, tap Link, wait until it says Linked, then join again."
                    + "\n\nIf it does not find you, use this code: " + s.code;
        else if (must && s.state.equals("stale"))
            kick = "Your last check is too old.\n\nMake sure the CheatCheck app is running, wait 30 seconds, then join again.";
        else if (kickCheats && s.state.equals("high"))
            kick = "A cheat was found: " + s.found + "\n\nRemove it, scan again in the app, or talk to staff.";
        if (kick != null) e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, kick);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player pl = e.getPlayer();
        Panel p = panel;
        if (p == null || exempt.contains(pl.getName().toLowerCase(Locale.ROOT))) return;
        String device = untold.remove(pl.getUniqueId().toString());
        if (device != null) linked(pl.getUniqueId().toString(), device);
        Device on = Device.of(pl.getUniqueId());
        Panel.Status s = p.joined(pl.getUniqueId().toString(), pl.getName(), on, maxAge);
        if (pl.getAddress() != null) p.seen(pl.getUniqueId().toString(), pl.getAddress().getAddress(), 0);
        if (s.state.equals("unlinked")) {
            if (on.app == Device.App.NO) return;
            invite(pl);
            staff(ChatColor.GRAY + pl.getName() + " (" + on.name + ") joined without the CheatCheck app.");
        } else if (s.found != null && !s.found.isEmpty()) {
            staff((s.state.equals("high") ? ChatColor.RED : ChatColor.GOLD) + pl.getName() + " joined with: " + s.found);
        }
    }

    /** Called from the website's threads, so it moves to the server thread first. */
    private void alert(String level, String msg) {
        if (!isEnabled()) return;
        ChatColor c = level.equals("high") ? ChatColor.RED : level.equals("review") ? ChatColor.GOLD : ChatColor.GRAY;
        Bukkit.getScheduler().runTask(this, () -> staff(c + msg));
    }

    private void staff(String msg) {
        String line = ChatColor.DARK_GREEN + "[CheatCheck] " + msg;
        for (Player p : Bukkit.getOnlinePlayers()) if (p.hasPermission("cheatcheck.alerts")) p.sendMessage(line);
        getLogger().info(ChatColor.stripColor(msg));
    }
}
