package cheatcheck.core;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Looks for cheats in the given folders. Built to stay light: it only opens mod-like files,
 * remembers files that have not changed, and pauses briefly after each file it opens.
 */
public final class Scanner {
    public static final class Root {
        final Source dir;
        final String place;
        final int depth;

        public Root(Source dir, String place, int depth) {
            this.dir = dir;
            this.place = place;
            this.depth = depth;
        }
    }

    public static final class Result {
        public final List<Finding> findings = new ArrayList<Finding>();
        public int checked, opened, unreadable;
        public boolean cutShort;
    }

    private static final int MAX_ITEMS = 30000;
    private static final long MAX_ARCHIVE = 400L * 1024 * 1024;
    private static final int MAX_METADATA = 512 * 1024;
    private static final long MAX_INFLATED = 1500L * 1024 * 1024;
    private static final Pattern JSON_ID = Pattern.compile("\"(?:id|modid)\"\\s*:\\s*\"([^\"]{1,100})\"");
    private static final Pattern TOML_ID = Pattern.compile("(?m)^\\s*modId\\s*=\\s*[\"']([^\"']{1,100})[\"']");

    private final Signatures sigs;
    private final File cacheFile;
    private final Map<String, String[]> cache = new HashMap<String, String[]>();
    private int items;
    private long inflated;

    public Scanner(Signatures sigs, File cacheFile) {
        this.sigs = sigs;
        this.cacheFile = cacheFile;
        loadCache();
    }

    public Result scan(List<Root> roots) {
        Result out = new Result();
        items = 0;
        Map<String, String[]> next = new HashMap<String, String[]>();
        for (Root r : roots) walk(r.dir, r.place, r.depth, out, next);
        cache.clear();
        cache.putAll(next);
        saveCache();
        return out;
    }

    private void walk(Source dir, String place, int depth, Result out, Map<String, String[]> next) {
        for (Source s : dir.children()) {
            if (++items > MAX_ITEMS) {
                out.cutShort = true;
                return;
            }
            String name = s.name();
            if (s.isDir()) {
                Signatures.Rule r = sigs.exact("dir", name);
                if (r != null) add(out, new Finding(name, place, r.label, r.level, "folder made by a cheat"));
                // Big game folders that never load mods. Skipping them keeps phones fast.
                boolean skip = !place.equals("Downloads") && name.matches("assets|libraries|saves|screenshots|logs");
                if (depth > 0 && !skip) walk(s, place, depth - 1, out, next);
            } else if (interesting(name)) {
                file(s, place, out, next);
            }
        }
    }

    private static String extension(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        for (String tail : new String[]{".disabled", ".old", ".bak"})
            if (n.endsWith(tail)) n = n.substring(0, n.length() - tail.length());
        int dot = n.lastIndexOf('.');
        return dot < 0 ? "" : n.substring(dot + 1);
    }

    private static boolean interesting(String name) {
        String e = extension(name);
        return isJar(e) || e.equals("zip") || e.equals("mcpack") || e.equals("mcaddon") || e.equals("apk")
                || e.equals("exe") || e.equals("dll") || e.equals("msi") || e.equals("rar") || e.equals("7z");
    }

    private static boolean isJar(String e) {
        return e.equals("jar") || e.equals("litemod");
    }

    private void file(Source s, String place, Result out, Map<String, String[]> next) {
        out.checked++;
        String stamp = s.size() + ":" + s.modified();
        String[] hit = cache.get(s.key());
        if (hit == null || !hit[0].equals(stamp)) {
            Signatures.Rule rule = null;
            String reason = "";
            boolean readable = true;
            try {
                if (sigs.hasHashes && s.size() <= MAX_ARCHIVE) {
                    rule = sigs.exact("hash", sha256(s));
                    reason = "file fingerprint";
                }
                if (rule == null && s.size() <= MAX_ARCHIVE
                        && (isJar(extension(s.name())) || extension(s.name()).equals("zip"))) {
                    inflated = 0;
                    try (InputStream in = s.open()) {
                        rule = inside(in, 1);
                    }
                    reason = "found inside the file";
                    out.opened++;
                    pause();
                }
            } catch (IOException | IllegalArgumentException | SecurityException e) {
                readable = false;
                out.unreadable++;
            }
            if (rule == null || rule.level.equals("review")) {
                Signatures.Rule byName = sigs.name(s.name());
                if (rule == null && byName != null) {
                    rule = byName;
                    reason = "file name";
                }
            }
            hit = rule == null ? new String[]{stamp, "", "", ""}
                    : new String[]{stamp, rule.label, rule.level, reason};
            if (readable) next.put(s.key(), hit);
        } else {
            next.put(s.key(), hit);
        }
        if (!hit[1].isEmpty()) add(out, new Finding(s.name(), place, hit[1], hit[2], hit[3]));
    }

    private static void add(Result out, Finding f) {
        if (out.findings.size() < 100) out.findings.add(f);
        else out.cutShort = true;
    }

    /** Checks mod ids and package names in a jar, plus jars bundled one level inside it. */
    private Signatures.Rule inside(InputStream raw, int nested) throws IOException {
        Signatures.Rule best = null;
        ZipInputStream zip = new ZipInputStream(new BufferedInputStream(raw, 65536));
        ZipEntry e;
        int entries = 0;
        byte[] skip = new byte[65536];
        while ((e = zip.getNextEntry()) != null) {
            if (++entries > 100000) break;
            String n = e.getName();
            Signatures.Rule r = sigs.classPath(n);
            if (r == null) {
                if (n.equals("fabric.mod.json") || n.equals("quilt.mod.json") || n.equals("mcmod.info"))
                    r = ids(JSON_ID, readSome(zip));
                else if (n.equals("META-INF/mods.toml") || n.equals("META-INF/neoforge.mods.toml"))
                    r = ids(TOML_ID, readSome(zip));
                else if (nested > 0 && n.toLowerCase(Locale.ROOT).endsWith(".jar"))
                    r = inside(new Uncloseable(zip), nested - 1);
            }
            if (r != null) {
                if (r.level.equals("high")) return r;
                if (best == null) best = r;
            }
            int got;
            while ((got = zip.read(skip)) > 0) {
                inflated += got;
                if (inflated > MAX_INFLATED) throw new IOException("archive too large");
            }
        }
        return best;
    }

    private Signatures.Rule ids(Pattern p, String text) {
        Signatures.Rule best = null;
        Matcher m = p.matcher(text);
        while (m.find()) {
            Signatures.Rule r = sigs.exact("id", m.group(1));
            if (r != null && (best == null || r.level.equals("high"))) best = r;
        }
        return best;
    }

    private static String readSome(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while (out.size() < MAX_METADATA && (n = in.read(buf)) > 0) out.write(buf, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static final class Uncloseable extends java.io.FilterInputStream {
        Uncloseable(InputStream in) { super(in); }
        @Override public void close() { }
    }

    private static String sha256(Source s) throws IOException {
        try (InputStream in = s.open()) {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) d.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : d.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static void pause() {
        try {
            Thread.sleep(10);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // The cache stays on the player's device. It is dropped whenever the cheat list changes.
    private String cacheHeader() {
        return "v2 " + sigs.text.hashCode() + " " + sigs.text.length();
    }

    private void loadCache() {
        if (cacheFile == null || !cacheFile.isFile()) return;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(cacheFile), StandardCharsets.UTF_8))) {
            if (!cacheHeader().equals(r.readLine())) return;
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\t", -1);
                if (p.length == 5) cache.put(p[0], new String[]{p[1], p[2], p[3], p[4]});
            }
        } catch (IOException e) {
            cache.clear();
        }
    }

    private void saveCache() {
        if (cacheFile == null) return;
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(cacheFile), StandardCharsets.UTF_8))) {
            w.write(cacheHeader() + "\n");
            for (Map.Entry<String, String[]> e : cache.entrySet()) {
                String[] v = e.getValue();
                String line = e.getKey() + "\t" + v[0] + "\t" + v[1] + "\t" + v[2] + "\t" + v[3];
                if (line.indexOf('\n') < 0) w.write(line + "\n");
            }
        } catch (IOException ignored) {
            // Only costs speed on the next scan.
        }
    }
}
