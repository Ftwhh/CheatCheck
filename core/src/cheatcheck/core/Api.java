package cheatcheck.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Talks to the panel. Requests are JSON, replies are key=value lines. */
public final class Api {
    private final String base;

    public Api(String base) {
        String b = base.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        if (!b.startsWith("https://") && !b.matches("http://(localhost|127\\.0\\.0\\.1)(:\\d+)?"))
            throw new IllegalArgumentException("The panel address must start with https://");
        this.base = b;
    }

    public static String defaultRelay() {
        String r = Signatures.resource("/relay.txt").trim();
        return r.contains("YOUR-PANEL-ADDRESS") ? "" : r;
    }

    /** Swaps the code shown on the Minecraft server for this device's own token. */
    public Map<String, String> link(String code, String device) throws IOException {
        return lines(call("POST", "/api/app/link", null,
                "{\"code\":" + Finding.quote(code) + ",\"device\":" + Finding.quote(device) + ",\"consent\":true}"));
    }

    public boolean scanWanted(String token) throws IOException {
        return "1".equals(lines(call("GET", "/api/app/poll", token, null)).get("scan"));
    }

    public Signatures signatures(String token) throws IOException {
        return Signatures.parse(call("GET", "/api/app/signatures", token, null));
    }

    public void report(String token, Scanner.Result r) throws IOException {
        call("POST", "/api/app/report", token, reportJson(r));
    }

    public void unlink(String token) throws IOException {
        call("POST", "/api/app/unlink", token, "{}");
    }

    /** Exactly what is sent. The apps show the same findings to the player. */
    public static String reportJson(Scanner.Result r) {
        StringBuilder sb = new StringBuilder("{\"checked\":" + r.checked + ",\"unreadable\":" + r.unreadable
                + ",\"cutShort\":" + r.cutShort + ",\"findings\":[");
        for (int i = 0; i < r.findings.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(r.findings.get(i).toJson());
        }
        return sb.append("]}").toString();
    }

    public static final class Refused extends IOException {
        public final int status;

        Refused(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private String call(String method, String path, String token, String body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setInstanceFollowRedirects(false);
        c.setRequestMethod(method);
        if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream o = c.getOutputStream()) {
                o.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }
        int status = c.getResponseCode();
        String text = read(status >= 400 ? c.getErrorStream() : c.getInputStream());
        if (status != 200) {
            String m = lines(text).get("error");
            throw new Refused(status, m != null ? m : "The panel answered with error " + status);
        }
        return text;
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream i = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while (out.size() < 1024 * 1024 && (n = i.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static Map<String, String> lines(String text) {
        Map<String, String> m = new HashMap<String, String>();
        for (String l : text.split("\n")) {
            int eq = l.indexOf('=');
            if (eq > 0) m.put(l.substring(0, eq), l.substring(eq + 1).trim());
        }
        return m;
    }
}
