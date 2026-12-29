package cheatcheck.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.HashMap;
import java.util.Map;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** Talks to the panel. Requests are JSON, replies are key=value lines. */
public final class Api {
    /** The certificate check passed the normal way, so the device's own list of authorities is used. */
    private static final String NORMAL = "normal";
    /** The plugin's default port, used when the player types an address without one. */
    private static final int PORT = 25596;
    private static final String ADDRESS_FILE = "https://raw.githubusercontent.com/Ftwhh/CheatCheck/main/core/resources/relay.txt";
    public static final String DISCORD = "https://discord.gg/TBd4QcgqH5";

    private final String base;
    private String pin;

    /** pin is what an earlier link() saw, or null when linking for the first time. */
    public Api(String base, String pin) {
        this.pin = pin == null || pin.isEmpty() ? null : pin;
        String b = base.trim();
        if (b.isEmpty()) throw new IllegalArgumentException("Type the server address first.");
        if (!b.contains("://")) b = "https://" + (b.contains(":") ? b : b + ":" + PORT);
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        if (!b.startsWith("https://") && !b.matches("http://(localhost|127\\.0\\.0\\.1)(:\\d+)?"))
            throw new IllegalArgumentException("Type the address like play.example.com:8164");
        this.base = b;
    }

    public static String defaultRelay() {
        String r = Signatures.resource("/relay.txt").trim();
        return r.contains("YOUR-PANEL-ADDRESS") ? "" : r;
    }

    /** Explains a failed connection in words a player can act on. */
    public String problem(IOException e) {
        if (e instanceof Refused) return e.getMessage();
        if (e instanceof java.net.UnknownHostException) return "Could not find the server. Check your internet, then try again.";
        if (e instanceof SSLException) return "The server's certificate changed or is not right. Ask staff on Discord.";
        return "The server did not answer. Try again soon, or ask staff on Discord.";
    }

    /** Save this after link() and pass it back in, so only the same server is trusted later. */
    public String pin() {
        return pin == null ? "" : pin;
    }

    private void trust(HttpsURLConnection c) throws IOException {
        if (NORMAL.equals(pin)) return;
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{new OneCertificate()}, null);
            c.setSSLSocketFactory(ctx.getSocketFactory());
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
        // Safe only because OneCertificate accepts a single exact certificate, whatever name it carries.
        c.setHostnameVerifier(new HostnameVerifier() {
            @Override
            public boolean verify(String host, SSLSession s) {
                return true;
            }
        });
    }

    /** The plugin signs its own certificate. The first one seen while linking is the only one accepted after that. */
    private final class OneCertificate implements X509TrustManager {
        @Override
        public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
            String seen;
            try {
                StringBuilder sb = new StringBuilder();
                for (byte b : MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded())) sb.append(String.format("%02x", b));
                seen = sb.toString();
            } catch (GeneralSecurityException e) {
                throw new CertificateException(e);
            }
            if (pin == null) pin = seen;
            else if (!pin.equals(seen)) throw new CertificateException("This is not the server this device was linked to");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
            throw new CertificateException("Not used");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    /**
     * The server address for linking. It is read from the project's GitHub page, so a new port does not need
     * new apps. Without an answer from there, the address built into the app is used.
     */
    public static String currentRelay() {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(ADDRESS_FILE).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            if (c.getResponseCode() == 200) {
                String a = read(c.getInputStream()).trim();
                if (a.matches("[A-Za-z0-9.-]{3,200}(:\\d{1,5})?")) return a;
            }
        } catch (IOException e) {
            // Falls through to the built-in address.
        }
        return defaultRelay();
    }

    /** Swaps the code shown on the Minecraft server for this device's own token. */
    public Map<String, String> link(String code, String device) throws IOException {
        probe();
        return lines(call("POST", "/api/app/link", null,
                "{\"code\":" + Finding.quote(code) + ",\"device\":" + Finding.quote(device) + ",\"consent\":true}"));
    }

    /** Finds out once whether the server has a normal certificate or its own. */
    private void probe() throws IOException {
        if (base.startsWith("https://") && pin == null) {
            pin = NORMAL;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(base + "/").openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(10000);
                c.getResponseCode();
                c.disconnect();
            } catch (SSLException e) {
                pin = null;
            } catch (IOException e) {
                pin = null;
                throw e;
            }
        }
    }

    /**
     * Links without a code. The app asks again and again until the server sees a player join from the
     * same internet connection. The player must have agreed before this is used.
     */
    public static final class Waiting {
        private final String key;
        public String relay = "";
        private Api api;

        public Waiting(String key) {
            this.key = key;
        }

        public static String newKey() {
            byte[] b = new byte[24];
            new java.security.SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            return sb.toString();
        }

        /** The answer holds token and name when linked, or many=1 when the server cannot tell players apart. */
        public Map<String, String> ask(String device) throws IOException {
            try {
                if (api == null) {
                    relay = currentRelay();
                    api = new Api(relay, null);
                    api.probe();
                }
                return lines(api.call("POST", "/api/app/auto", null,
                        "{\"key\":" + Finding.quote(key) + ",\"device\":" + Finding.quote(device) + ",\"consent\":true}"));
            } catch (Refused e) {
                throw e;
            } catch (IOException e) {
                String why = api == null ? "Could not find the server." : api.problem(e);
                api = null;
                throw new IOException(why, e);
            }
        }

        public String pin() {
            return api == null ? "" : api.pin();
        }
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
        if (c instanceof HttpsURLConnection) trust((HttpsURLConnection) c);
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
