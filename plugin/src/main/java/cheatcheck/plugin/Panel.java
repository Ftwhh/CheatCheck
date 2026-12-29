package cheatcheck.plugin;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.logging.Logger;

/** The website and everything it stores. It never touches Bukkit, so it is safe off the server thread. */
final class Panel {
    static final class Finding {
        String file, place, label, reason, level;

        String key() {
            return label + "|" + file + "|" + place;
        }
    }

    static final class Player {
        String uuid, name, edition, token, device = "";
        long lastJoin, lastScan, agreed;
        int checked, unreadable;
        boolean cutShort, want, noApp;
        List<Finding> findings = new ArrayList<>();
        Set<String> allowed = new HashSet<>();

        List<Finding> open() {
            List<Finding> out = new ArrayList<>();
            for (Finding f : findings) if (!allowed.contains(f.key())) out.add(f);
            return out;
        }

        String verdict() {
            String v = "clean";
            for (Finding f : open()) {
                if (f.level.equals("high")) return "high";
                v = "review";
            }
            return v;
        }
    }

    static final class Event {
        long at;
        String name, level, msg;
    }

    static final class Db {
        Map<String, Player> players = new HashMap<>();
        List<Event> events = new ArrayList<>();
        String rules = "";
    }

    /** What the plugin needs to know about someone who joins. */
    static final class Status {
        String state, code, found;
    }

    private static final class Fail extends Exception {
        final int status;

        Fail(int status, String msg) {
            super(msg, null, false, false);
            this.status = status;
        }
    }

    /** Where a player is connected from. Only kept in memory, for up to 30 minutes after they leave. */
    private static final class Seen {
        String ip;
        long until;
    }

    /** An app whose owner tapped Link and is waiting to be recognized. */
    private static final class App {
        String ip, device, answer;
        long until;
    }

    private static final class Expiring {
        String value;
        long until;
        int count;

        Expiring(String value, long minutes) {
            this.value = value;
            this.until = System.currentTimeMillis() + minutes * MINUTE;
        }

        boolean over() {
            return until < System.currentTimeMillis();
        }
    }

    private static final long MINUTE = 60000, DAY = 86400000;
    private static final String LETTERS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final String RULE = "(id|class|name|dir|app|hash)\\|[^|]{3,200}\\|[^|]{1,60}\\|(high|review)";

    private final File folder;
    private final String baseRules;
    private final byte[] page;
    private final boolean secure;
    private final String webhook;
    private final BiConsumer<String, String> alert, linked;
    private final boolean autoLink;
    private final Logger log;
    private final Gson gson = new Gson();
    private final SecureRandom rng = new SecureRandom();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    private final Map<String, Expiring> codes = new HashMap<>(), keys = new HashMap<>(), sessions = new HashMap<>(), tries = new HashMap<>();
    private final Map<String, Seen> online = new HashMap<>();
    private final Map<String, App> waiting = new HashMap<>();
    private final HttpServer web;
    private final ExecutorService pool = Executors.newFixedThreadPool(16);
    private Db db = new Db();
    private boolean dirty;

    Panel(File folder, int port, boolean https, boolean secure, String webhook, String baseRules, byte[] page,
          boolean autoLink, BiConsumer<String, String> alert, BiConsumer<String, String> linked, Logger log) throws IOException, GeneralSecurityException {
        this.folder = folder;
        this.secure = secure;
        this.webhook = webhook;
        this.baseRules = baseRules;
        this.page = page;
        this.alert = alert;
        this.linked = linked;
        this.autoLink = autoLink;
        this.log = log;
        File data = new File(folder, "data.json");
        if (data.isFile()) {
            Db read = gson.fromJson(Files.readString(data.toPath()), Db.class);
            if (read != null) db = read;
        }
        if (https) {
            HttpsServer s = HttpsServer.create(new InetSocketAddress(port), 50);
            s.setHttpsConfigurator(new HttpsConfigurator(SelfSigned.context(new File(folder, "certificate.p12"))));
            web = s;
        } else {
            web = HttpServer.create(new InetSocketAddress(port), 50);
        }
        web.createContext("/", this::handle);
        web.setExecutor(pool);
        web.start();
    }

    void stop() {
        web.stop(0);
        pool.shutdownNow();
        save();
    }

    /** Called every few seconds. Also clears old records and codes. */
    void save() {
        String json;
        synchronized (this) {
            for (Map<String, Expiring> m : List.of(codes, keys, sessions, tries)) m.values().removeIf(Expiring::over);
            long old = System.currentTimeMillis() - 90 * DAY;
            if (db.players.values().removeIf(p -> Math.max(p.lastJoin, p.lastScan) < old)) dirty = true;
            if (!dirty) return;
            dirty = false;
            json = gson.toJson(db);
        }
        synchronized (web) {
            try {
                File tmp = new File(folder, "data.json.tmp");
                Files.writeString(tmp.toPath(), json);
                Files.move(tmp.toPath(), new File(folder, "data.json").toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                log.severe("Could not save CheatCheck data: " + e.getMessage());
                synchronized (this) {
                    dirty = true;
                }
            }
        }
    }

    /** Records a join, asks the app for a scan, and says how the player stands. */
    synchronized Status joined(String uuid, String name, Device on, int maxAgeMinutes) {
        Player p = db.players.computeIfAbsent(uuid, k -> new Player());
        p.uuid = uuid;
        p.name = name;
        p.edition = on.name;
        p.noApp = on.app == Device.App.NO;
        p.lastJoin = System.currentTimeMillis();
        dirty = true;
        Status s = new Status();
        if (p.token == null) {
            s.state = "unlinked";
            s.code = code(uuid);
            return s;
        }
        long age = System.currentTimeMillis() - p.lastScan;
        if (age > 2 * MINUTE) p.want = true;
        s.state = age > maxAgeMinutes * MINUTE ? "stale" : p.verdict();
        Set<String> labels = new LinkedHashSet<>();
        for (Finding f : p.open()) labels.add(f.label);
        s.found = String.join(", ", labels);
        return s;
    }

    /** minutes 0 means until left() is called. */
    synchronized void seen(String uuid, InetAddress from, int minutes) {
        if (from == null || !isPublic(from)) return;
        Seen s = new Seen();
        s.ip = from.getHostAddress();
        s.until = minutes == 0 ? Long.MAX_VALUE : System.currentTimeMillis() + minutes * MINUTE;
        online.put(uuid, s);
    }

    /** Leaving a lobby usually means moving to another server on the same network, so the app may still link. */
    synchronized void left(String uuid) {
        Seen s = online.get(uuid);
        if (s != null) s.until = System.currentTimeMillis() + 30 * MINUTE;
    }

    /** Behind a proxy or container everyone can share one inner address, so those never count as a match. */
    private static boolean isPublic(InetAddress a) {
        byte[] b = a.getAddress();
        boolean carrier = b.length == 4 && (b[0] & 255) == 100 && (b[1] & 192) == 64;
        boolean local6 = b.length == 16 && (b[0] & 254) == 252;
        return !(a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress() || a.isAnyLocalAddress() || carrier || local6);
    }

    private String link(Player p, String device) {
        String token = random(48);
        p.token = sha(token);
        p.device = device;
        p.agreed = System.currentTimeMillis();
        p.lastScan = 0;
        p.want = true;
        event(p, "linked " + p.device, true);
        return "token=" + token + "\nname=" + p.name + "\n";
    }

    /** Links when exactly one unlinked player and exactly one waiting app share an internet connection. */
    private String auto(HttpExchange x, JsonObject in) throws Fail {
        limit("auto", x, 2400);
        if (in.get("consent") == null || !in.get("consent").getAsBoolean()) throw new Fail(400, "The player must agree first");
        String key = text(in, "key", 100);
        if (key.length() < 32) throw new Fail(400, "Bad request");
        InetAddress from = x.getRemoteAddress().getAddress();
        if (!autoLink || !isPublic(from)) return "code=1\n";
        long now = System.currentTimeMillis();
        waiting.values().removeIf(a -> a.until < now);
        online.values().removeIf(s -> s.until < now);
        App me = waiting.computeIfAbsent(key, k -> new App());
        // The same answer is given again for a minute, in case the first one got lost on a bad connection.
        if (me.answer != null) return me.answer;
        me.ip = from.getHostAddress();
        me.device = text(in, "device", 60);
        me.until = now + 45000;
        int apps = 0;
        for (App a : waiting.values()) if (a.answer == null && me.ip.equals(a.ip)) apps++;
        Player match = null;
        int players = 0;
        for (Map.Entry<String, Seen> e : online.entrySet()) {
            Player p = db.players.get(e.getKey());
            if (p != null && p.token == null && !p.noApp && e.getValue().ip.equals(me.ip)) {
                match = p;
                players++;
            }
        }
        if (players == 0) return "wait=1\n";
        if (players > 1 || apps > 1) return "many=1\n";
        me.answer = link(match, me.device);
        me.until = now + MINUTE;
        linked.accept(match.uuid, me.device);
        return me.answer;
    }

    synchronized boolean unlink(String uuid) {
        Player p = db.players.get(uuid);
        if (p == null || p.token == null) return false;
        p.token = null;
        p.want = false;
        event(p, "unlinked the app in game", true);
        return true;
    }

    private String code(String uuid) {
        codes.values().removeIf(Expiring::over);
        for (Map.Entry<String, Expiring> e : codes.entrySet()) if (e.getValue().value.equals(uuid)) return e.getKey();
        String c = random(8);
        codes.put(c, new Expiring(uuid, 10));
        return c;
    }

    private String random(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(LETTERS.charAt(rng.nextInt(LETTERS.length())));
        return sb.toString();
    }

    /** A login key that works once, for 10 minutes. */
    synchronized String loginKey(String staff) {
        String k = random(40);
        keys.put(k, new Expiring(staff, 10));
        return k;
    }

    // ---- Website ----

    private void handle(HttpExchange x) throws IOException {
        int status = 200;
        String type = "application/json";
        byte[] out;
        String path = x.getRequestURI().getPath(), what = x.getRequestMethod() + " " + path;
        try {
            if (what.equals("GET /")) {
                type = "text/html; charset=utf-8";
                out = page;
                x.getResponseHeaders().set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
            } else {
                JsonObject in = null;
                if (x.getRequestMethod().equals("POST")) {
                    byte[] b = x.getRequestBody().readNBytes(200001);
                    if (b.length > 200000) throw new Fail(413, "Too large");
                    in = JsonParser.parseString(new String(b, StandardCharsets.UTF_8)).getAsJsonObject();
                }
                String answer;
                synchronized (this) {
                    answer = path.startsWith("/api/app/") ? app(what, x, in) : staff(what, x, in);
                }
                if (path.startsWith("/api/app/")) type = "text/plain; charset=utf-8";
                out = answer.getBytes(StandardCharsets.UTF_8);
            }
        } catch (Fail | RuntimeException e) {
            status = e instanceof Fail ? ((Fail) e).status : 400;
            String msg = e instanceof Fail ? e.getMessage() : "Bad request";
            if (path.startsWith("/api/app/")) {
                type = "text/plain; charset=utf-8";
                out = ("error=" + msg + "\n").getBytes(StandardCharsets.UTF_8);
            } else {
                out = gson.toJson(Map.of("error", msg)).getBytes(StandardCharsets.UTF_8);
            }
        }
        x.getResponseHeaders().set("Content-Type", type);
        x.getResponseHeaders().set("Cache-Control", "no-store");
        x.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        x.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        x.sendResponseHeaders(status, out.length);
        x.getResponseBody().write(out);
        x.close();
    }

    private void limit(String kind, HttpExchange x, int max) throws Fail {
        String key = kind + x.getRemoteAddress().getAddress().getHostAddress();
        Expiring t = tries.get(key);
        if (t == null || t.over()) tries.put(key, t = new Expiring("", 10));
        if (++t.count > max) throw new Fail(429, "Too many tries. Wait 10 minutes.");
    }

    private static String sha(String s) {
        try {
            StringBuilder sb = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String text(JsonObject o, String k, int max) {
        JsonElement e = o.get(k);
        if (e == null || !e.isJsonPrimitive()) return "";
        String s = e.getAsString().replaceAll("[\\p{Cntrl}\u00a7]", " ");
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static int count(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e == null ? 0 : (int) Math.max(0, Math.min(10000000L, e.getAsLong()));
    }

    // ---- Player apps ----

    private String app(String what, HttpExchange x, JsonObject in) throws Fail {
        if (what.equals("POST /api/app/link")) {
            limit("link", x, 15);
            if (in.get("consent") == null || !in.get("consent").getAsBoolean()) throw new Fail(400, "The player must agree first");
            Expiring c = codes.remove(text(in, "code", 40).toUpperCase().replaceAll("[^A-Z0-9]", ""));
            Player p = c == null || c.over() ? null : db.players.get(c.value);
            if (p == null) throw new Fail(400, "That code is wrong or expired. Join the server for a new one.");
            return link(p, text(in, "device", 60));
        }
        if (what.equals("POST /api/app/auto")) return auto(x, in);
        String auth = x.getRequestHeaders().getFirst("Authorization");
        String hash = auth != null && auth.startsWith("Bearer ") ? sha(auth.substring(7)) : null;
        Player p = null;
        for (Player q : db.players.values()) if (hash != null && hash.equals(q.token)) p = q;
        if (p == null) throw new Fail(401, "This device is not linked");
        switch (what) {
            case "GET /api/app/poll":
                return "scan=" + (p.want ? 1 : 0) + "\n";
            case "GET /api/app/signatures":
                return baseRules + "\n" + db.rules;
            case "POST /api/app/unlink":
                p.token = null;
                p.want = false;
                event(p, "stopped the checks and unlinked", true);
                return "ok=1\n";
            case "POST /api/app/report":
                report(p, in);
                return "ok=1\n";
            default:
                throw new Fail(404, "Not found");
        }
    }

    private void report(Player p, JsonObject in) {
        Set<String> before = new HashSet<>();
        for (Finding f : p.findings) before.add(f.key());
        List<Finding> now = new ArrayList<>(), fresh = new ArrayList<>();
        JsonArray list = in.getAsJsonArray("findings");
        for (int i = 0; list != null && i < Math.min(100, list.size()); i++) {
            JsonObject o = list.get(i).getAsJsonObject();
            Finding f = new Finding();
            f.file = text(o, "file", 160);
            f.place = text(o, "place", 60);
            f.label = text(o, "label", 60);
            f.reason = text(o, "reason", 60);
            f.level = text(o, "level", 10).equals("high") ? "high" : "review";
            now.add(f);
            if (!before.contains(f.key()) && !p.allowed.contains(f.key())) fresh.add(f);
        }
        p.findings = now;
        p.checked = count(in, "checked");
        p.unreadable = count(in, "unreadable");
        p.cutShort = in.has("cutShort") && in.get("cutShort").getAsBoolean();
        p.lastScan = System.currentTimeMillis();
        p.want = false;
        dirty = true;
        if (fresh.isEmpty()) return;
        List<String> parts = new ArrayList<>();
        for (Finding f : fresh.subList(0, Math.min(5, fresh.size()))) parts.add(f.label + " (" + f.reason + ")");
        event(p, String.join(", ", parts), true);
        discord(p, fresh);
    }

    private void event(Player p, String msg, boolean tell) {
        Event e = new Event();
        e.at = System.currentTimeMillis();
        e.name = p.name;
        e.level = p.verdict();
        e.msg = msg;
        db.events.add(0, e);
        while (db.events.size() > 100) db.events.remove(db.events.size() - 1);
        dirty = true;
        if (tell) alert.accept(e.level, p.name + ": " + msg);
    }

    private static String clean(String s) {
        return s.replaceAll("[`*_~|<>@\\\\\\[\\]()]", " ");
    }

    private void discord(Player p, List<Finding> found) {
        if (webhook.isEmpty()) return;
        boolean high = false;
        StringBuilder sb = new StringBuilder();
        for (Finding f : found.subList(0, Math.min(10, found.size()))) {
            high |= f.level.equals("high");
            sb.append("**").append(clean(f.label)).append("** in ").append(clean(f.place)).append('\n')
                    .append(clean(f.file)).append(" (").append(clean(f.reason)).append(")\n");
        }
        Map<String, Object> embed = Map.of("title", clean(p.name) + (high ? ": cheat found" : ": needs a look"),
                "color", high ? 0xc0392b : 0xd68910, "description", sb.toString(),
                "footer", Map.of("text", p.device + ", " + p.checked + " files checked. Review before you ban."));
        String body = gson.toJson(Map.of("allowed_mentions", Map.of("parse", List.of()), "embeds", List.of(embed)));
        http.sendAsync(HttpRequest.newBuilder(URI.create(webhook)).timeout(Duration.ofSeconds(10))
                        .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.discarding()).whenComplete((r, e) -> {
            // The error text is left out because it can contain the secret webhook link.
            if (e != null) log.warning("Could not reach Discord.");
            else if (r.statusCode() >= 300) log.warning("Discord refused the alert (" + r.statusCode() + "). Check discord-webhook.");
        });
    }

    // ---- Staff website ----

    private String staff(String what, HttpExchange x, JsonObject in) throws Fail {
        if (what.equals("POST /api/panel/login")) {
            limit("login", x, 20);
            Expiring k = keys.remove(text(in, "key", 100));
            if (k == null || k.over()) throw new Fail(401, "That link was already used or is too old. Type /cheatcheck panel again.");
            String s = random(48);
            sessions.put(s, new Expiring(k.value, 720));
            x.getResponseHeaders().set("Set-Cookie", "cc=" + s + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=43200" + (secure ? "; Secure" : ""));
            return "{\"ok\":true}";
        }
        String cookie = x.getRequestHeaders().getFirst("Cookie"), session = null;
        if (cookie != null) for (String c : cookie.split("; ")) if (c.startsWith("cc=")) session = c.substring(3);
        Expiring s = session == null ? null : sessions.get(session);
        if (s == null || s.over()) throw new Fail(401, "Log in first");
        String type = x.getRequestHeaders().getFirst("Content-Type");
        if (in != null && (type == null || !type.startsWith("application/json"))) throw new Fail(400, "Bad request");
        switch (what) {
            case "GET /api/panel/state":
                return state();
            case "POST /api/panel/logout":
                sessions.remove(session);
                return "{\"ok\":true}";
            case "POST /api/panel/action":
                action(in);
                dirty = true;
                return "{\"ok\":true}";
            default:
                throw new Fail(404, "Not found");
        }
    }

    private String state() {
        List<Player> sorted = new ArrayList<>(db.players.values());
        sorted.sort(Comparator.comparingLong((Player p) -> p.lastJoin).reversed());
        JsonArray players = new JsonArray();
        for (Player p : sorted) {
            JsonObject o = gson.toJsonTree(p).getAsJsonObject();
            o.remove("token");
            o.remove("allowed");
            o.addProperty("linked", p.token != null);
            o.addProperty("verdict", p.verdict());
            for (int i = 0; i < p.findings.size(); i++) {
                JsonObject f = o.getAsJsonArray("findings").get(i).getAsJsonObject();
                f.addProperty("key", p.findings.get(i).key());
                f.addProperty("allowed", p.allowed.contains(p.findings.get(i).key()));
            }
            players.add(o);
        }
        JsonObject out = new JsonObject();
        out.add("players", players);
        out.add("events", gson.toJsonTree(db.events.subList(0, Math.min(50, db.events.size()))));
        out.addProperty("rules", db.rules);
        return gson.toJson(out);
    }

    private void action(JsonObject in) throws Fail {
        String todo = text(in, "do", 20);
        if (todo.equals("rules")) {
            String rules = in.get("rules").getAsString().replace("\r", "");
            if (rules.length() > 50000) throw new Fail(400, "Too many rules");
            int n = 0;
            for (String l : rules.split("\n")) {
                n++;
                if (!l.isBlank() && !l.startsWith("#") && !l.trim().matches(RULE))
                    throw new Fail(400, "Line " + n + " must look like: name|badclient|Bad Client|review");
            }
            db.rules = rules;
            for (Player p : db.players.values()) if (p.token != null) p.want = true;
            return;
        }
        Player p = db.players.get(text(in, "uuid", 40));
        if (p == null) throw new Fail(404, "No such player");
        switch (todo) {
            case "scan":
                p.want = p.token != null;
                break;
            case "unlink":
                p.token = null;
                p.want = false;
                break;
            case "delete":
                db.players.remove(p.uuid);
                break;
            case "allow":
                String k = in.get("key").getAsString();
                if (!p.allowed.remove(k)) for (Finding f : p.findings) if (f.key().equals(k)) p.allowed.add(k);
                break;
            default:
                throw new Fail(400, "Unknown action");
        }
    }
}
