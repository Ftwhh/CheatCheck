package cheatcheck.plugin;

import java.lang.reflect.InvocationTargetException;
import java.util.UUID;

/** What a player plays on, and whether the CheatCheck app exists for it. */
final class Device {
    /** YES: the app must run. NO: no app exists. UNKNOWN: Bedrock without Floodgate on this server. */
    enum App { YES, NO, UNKNOWN }

    final String name;
    final App app;

    private Device(String name, App app) {
        this.name = name;
        this.app = app;
    }

    static Device of(UUID id) {
        // Floodgate gives Bedrock players UUIDs whose first half is zero.
        if (id.getMostSignificantBits() != 0) return new Device("Java", App.YES);
        return named(ask(id));
    }

    /** Floodgate's names changed between versions, so both old and new ones are listed. */
    static Device named(String os) {
        switch (os) {
            case "GOOGLE":
            case "ANDROID":
                return new Device("Android", App.YES);
            case "AMAZON":
            case "FIREOS":
                return new Device("Fire tablet", App.YES);
            case "UWP":
            case "WIN10":
            case "WIN32":
                return new Device("Windows", App.YES);
            case "IOS":
                return new Device("iPhone or iPad", App.NO);
            case "OSX":
                return new Device("Mac", App.NO);
            case "TVOS":
                return new Device("Apple TV", App.NO);
            case "XBOX":
                return new Device("Xbox", App.NO);
            case "PS4":
            case "ORBIS":
                return new Device("PlayStation", App.NO);
            case "NX":
            case "SWITCH":
                return new Device("Nintendo Switch", App.NO);
            case "GEARVR":
            case "HOLOLENS":
            case "WINDOWS_PHONE":
                return new Device("other device", App.NO);
            default:
                return new Device("Bedrock", App.UNKNOWN);
        }
    }

    /** Uses Floodgate only if it is installed, so CheatCheck also runs without it. */
    private static String ask(UUID id) {
        try {
            Class<?> api = Class.forName("org.geysermc.floodgate.api.FloodgateApi");
            Object player = api.getMethod("getPlayer", UUID.class).invoke(api.getMethod("getInstance").invoke(null), id);
            if (player == null) return "";
            Object os = Class.forName("org.geysermc.floodgate.api.player.FloodgatePlayer").getMethod("getDeviceOs").invoke(player);
            return os instanceof Enum ? ((Enum<?>) os).name() : "";
        } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException | InvocationTargetException | LinkageError | NullPointerException e) {
            return "";
        }
    }
}
