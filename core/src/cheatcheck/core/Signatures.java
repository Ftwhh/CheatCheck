package cheatcheck.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The cheat list. One rule per line: kind|value|label|level (see signatures.txt). */
public final class Signatures {
    public static final class Rule {
        public final String kind, value, label, level;

        Rule(String kind, String value, String label, String level) {
            this.kind = kind;
            this.value = value;
            this.label = label;
            this.level = level;
        }
    }

    public final String text;
    public final List<Rule> rules = new ArrayList<Rule>();
    public final boolean hasHashes;

    private Signatures(String text) {
        this.text = text;
        boolean hashes = false;
        BufferedReader in = new BufferedReader(new StringReader(text));
        try {
            String line;
            while ((line = in.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] p = line.split("\\|", -1);
                if (p.length != 4 || p[1].trim().isEmpty()) continue;
                String kind = p[0].trim();
                String value = p[1].trim();
                if (kind.equals("name")) value = squash(value);
                else if (!kind.equals("class")) value = value.toLowerCase(Locale.ROOT);
                if (value.isEmpty()) continue;
                if (kind.equals("hash")) hashes = true;
                rules.add(new Rule(kind, value, p[2].trim(), p[3].trim().equals("high") ? "high" : "review"));
            }
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
        hasHashes = hashes;
    }

    public static Signatures parse(String text) {
        return new Signatures(text);
    }

    public static Signatures builtIn() {
        return parse(resource("/signatures.txt"));
    }

    public static String resource(String path) {
        try (InputStream in = Signatures.class.getResourceAsStream(path)) {
            if (in == null) return "";
            StringBuilder sb = new StringBuilder();
            InputStreamReader r = new InputStreamReader(in, StandardCharsets.UTF_8);
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
            return sb.toString();
        } catch (IOException e) {
            return "";
        }
    }

    /** Lower-case with separators removed, so "Meteor-Client 0.5" matches "meteorclient". */
    static String squash(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[\\s._()\\[\\]+-]", "");
    }

    /** First rule of this kind that matches exactly, or null. */
    public Rule exact(String kind, String value) {
        String v = value.toLowerCase(Locale.ROOT);
        for (Rule r : rules) if (r.kind.equals(kind) && r.value.equals(v)) return r;
        return null;
    }

    public Rule name(String fileName) {
        String v = squash(fileName);
        for (Rule r : rules) if (r.kind.equals("name") && v.contains(r.value)) return r;
        return null;
    }

    public Rule classPath(String entry) {
        for (Rule r : rules) if (r.kind.equals("class") && entry.startsWith(r.value)) return r;
        return null;
    }
}
