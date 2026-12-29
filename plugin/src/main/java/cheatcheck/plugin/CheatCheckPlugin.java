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
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Asks the panel about each player who joins and passes alerts to staff. */
public final class CheatCheckPlugin extends JavaPlugin implements Listener {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private volatile String lastEvent;

    // Copied from config.yml so the login thread never reads the live config.
    private volatile String panel, key, appLink;
    private volatile boolean require, requireBedrock, kickCheats;
    private volatile int maxAge;
    private volatile List<String> exempt = new ArrayList<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        load();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimerAsynchronously(this, this::pollEvents, 100L, 300L);
    }

    private void load() {
        reloadConfig();
        String p = getConfig().getString("panel-url", "").trim();
        panel = p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
        key = getConfig().getString("plugin-key", "").trim();
        appLink = getConfig().getString("app-download-link", "");
        require = getConfig().getBoolean("require-app", false);
        requireBedrock = getConfig().getBoolean("require-app-for-bedrock", false);
        kickCheats = getConfig().getBoolean("kick-when-cheat-found", false);
        maxAge = getConfig().getInt("max-scan-age-minutes", 60);
        List<String> names = new ArrayList<>();
        for (String n : getConfig().getStringList("exempt-players")) names.add(n.toLowerCase());
        exempt = names;
        lastEvent = null;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        load();
        sender.sendMessage(ChatColor.GREEN + "CheatCheck settings reloaded.");
        return true;
    }

    /** Floodgate gives Bedrock players UUIDs whose first half is zero. */
    private static boolean isBedrock(UUID id) {
        return id.getMostSignificantBits() == 0;
    }

    private Map<String, String> ask(UUID id, String name) throws IOException, InterruptedException {
        String body = "{\"uuid\":\"" + id + "\",\"name\":\"" + name.replaceAll("[\"\\\\\\p{Cntrl}]", "") + "\",\"bedrock\":"
                + isBedrock(id) + ",\"maxAge\":" + maxAge + "}";
        return parse(send(HttpRequest.newBuilder(URI.create(panel + "/api/plugin/join"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body))));
    }

    private String send(HttpRequest.Builder b) throws IOException, InterruptedException {
        HttpResponse<String> r = http.send(b.header("Authorization", "Bearer " + key).timeout(Duration.ofSeconds(4)).build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) throw new IOException("the panel answered " + r.statusCode());
        return r.body();
    }

    private static Map<String, String> parse(String text) {
        Map<String, String> m = new HashMap<>();
        for (String l : text.split("\n")) {
            int eq = l.indexOf('=');
            if (eq > 0) m.put(l.substring(0, eq), l.substring(eq + 1));
        }
        return m;
    }

    /** Runs off the main thread, so waiting for the panel does not lag the server. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        if (e.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) return;
        if (exempt.contains(e.getName().toLowerCase())) return;
        boolean must = require && (requireBedrock || !isBedrock(e.getUniqueId()));
        if (!must && !kickCheats) return;
        String kick = null;
        try {
            Map<String, String> r = ask(e.getUniqueId(), e.getName());
            String s = r.getOrDefault("status", "");
            if (must && s.equals("unlinked")) kick = "You need the CheatCheck app to play here.\n\nDownload: " + appLink
                    + "\nYour code: " + r.get("code") + "\n\nEnter the code in the app, then join again.";
            else if (must && s.equals("stale")) kick = "Your last check is too old.\n\nOpen the CheatCheck app, wait for it to finish, then join again.";
            else if (kickCheats && s.equals("high")) kick = "A cheat was found: " + r.get("found") + "\n\nRemove it, scan again in the app, or talk to staff.";
        } catch (IOException | IllegalArgumentException x) {
            // If the panel is down, players can still join.
            getLogger().warning("Could not check " + e.getName() + ": " + x.getMessage());
        } catch (InterruptedException x) {
            Thread.currentThread().interrupt();
        }
        if (kick != null) e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, kick);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();
        String name = p.getName();
        if (exempt.contains(name.toLowerCase())) return;
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try {
                Map<String, String> r = ask(id, name);
                String s = r.getOrDefault("status", "");
                Bukkit.getScheduler().runTask(this, () -> {
                    if (s.equals("unlinked")) {
                        Player on = Bukkit.getPlayer(id);
                        if (on != null) on.sendMessage(ChatColor.YELLOW + "This server uses CheatCheck. Get the app: " + appLink
                                + ChatColor.YELLOW + " Your code: " + ChatColor.WHITE + r.get("code"));
                        staff(ChatColor.GRAY + name + " joined without the CheatCheck app.");
                    } else if (s.equals("high") || s.equals("review")) {
                        staff((s.equals("high") ? ChatColor.RED : ChatColor.GOLD) + name + " joined with: " + r.get("found"));
                    }
                });
            } catch (IOException | IllegalArgumentException x) {
                getLogger().warning("Could not check " + name + ": " + x.getMessage());
            } catch (InterruptedException x) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private void staff(String msg) {
        String line = ChatColor.DARK_GREEN + "[CheatCheck] " + msg;
        for (Player p : Bukkit.getOnlinePlayers()) if (p.hasPermission("cheatcheck.alerts")) p.sendMessage(line);
        getLogger().info(ChatColor.stripColor(msg));
    }

    /** Scans finish after the player joined, so new results are fetched every 15 seconds. */
    private void pollEvents() {
        try {
            String text = send(HttpRequest.newBuilder(URI.create(panel + "/api/plugin/events"
                    + (lastEvent == null ? "" : "?since=" + lastEvent))).GET());
            String seq = parse(text).get("seq");
            if (seq != null) lastEvent = seq;
            for (String l : text.split("\n")) {
                if (!l.startsWith("event=")) continue;
                String[] p = l.substring(6).split(" ", 2);
                ChatColor c = p[0].equals("high") ? ChatColor.RED : p[0].equals("review") ? ChatColor.GOLD : ChatColor.GRAY;
                Bukkit.getScheduler().runTask(this, () -> staff(c + p[1]));
            }
        } catch (IOException | RuntimeException x) {
            getLogger().fine("Panel not reachable: " + x.getMessage());
        } catch (InterruptedException x) {
            Thread.currentThread().interrupt();
        }
    }
}
