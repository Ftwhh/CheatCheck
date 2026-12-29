package cheatcheck.core;

/** One suspicious item. Holds a file name and a general place, never a full path. */
public final class Finding {
    public final String file, place, label, level, reason;

    public Finding(String file, String place, String label, String level, String reason) {
        this.file = file;
        this.place = place;
        this.label = label;
        this.level = level;
        this.reason = reason;
    }

    public String toJson() {
        return "{\"file\":" + quote(file) + ",\"place\":" + quote(place) + ",\"label\":" + quote(label)
                + ",\"level\":" + quote(level) + ",\"reason\":" + quote(reason) + "}";
    }

    @Override
    public String toString() {
        return (level.equals("high") ? "[CHEAT] " : "[CHECK] ") + label + ": " + file + " in " + place + " (" + reason + ")";
    }

    public static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\').append(c);
            else if (c < 32) sb.append(String.format("\\u%04x", (int) c));
            else sb.append(c);
        }
        return sb.append('"').toString();
    }
}
