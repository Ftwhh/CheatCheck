package cheatcheck.android;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import cheatcheck.core.Api;
import cheatcheck.core.Finding;
import cheatcheck.core.Scanner;
import cheatcheck.core.Signatures;
import cheatcheck.core.Source;

/** Does the checks for both the open app and the background job. Never call it on the main thread. */
final class Checker {
    private static final int JOB = 1;

    private Checker() {
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("cheatcheck", Context.MODE_PRIVATE);
    }

    static boolean canReadDownloads(Context c) {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return c.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    /** Starts the automatic checks. */
    static void watch(Context c) {
        Intent i = new Intent(c, WatchService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    /** Backup in case the phone stops WatchService. Android allows this every 15 minutes at most. */
    static void schedule(Context c, boolean on) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (!on) {
            js.cancel(JOB);
            return;
        }
        js.schedule(new JobInfo.Builder(JOB, new ComponentName(c, CheckJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15 * 60 * 1000L)
                .setPersisted(true)
                .build());
    }

    /** The only places that are scanned: these folders and the ones the player picked. */
    private static List<Scanner.Root> roots(Context c) {
        List<Scanner.Root> out = new ArrayList<>();
        if (canReadDownloads(c)) {
            add(out, Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Downloads", 3);
            File sd = Environment.getExternalStorageDirectory();
            add(out, new File(sd, "FCL/.minecraft"), "Fold Craft Launcher", 4);
            add(out, new File(sd, "games/PojavLauncher"), "PojavLauncher", 5);
            add(out, new File(sd, "games/com.mojang/resource_packs"), "Bedrock packs", 1);
        }
        for (UriPermission p : c.getContentResolver().getPersistedUriPermissions()) {
            if (p.isReadPermission()) out.add(new Scanner.Root(Picked.root(c, p.getUri()), "Picked game folder", 6));
        }
        return out;
    }

    private static void add(List<Scanner.Root> out, File f, String place, int depth) {
        if (f.isDirectory()) out.add(new Scanner.Root(new Source.OnDisk(f), place, depth));
    }

    /** Scans, sends the report, and returns the text shown to the player. */
    static synchronized String scan(Context c) throws IOException {
        SharedPreferences prefs = prefs(c);
        String token = prefs.getString("token", "");
        if (token.isEmpty()) return "Not linked.";
        Api api = new Api(prefs.getString("relay", ""), prefs.getString("pin", ""));
        Signatures sigs = api.signatures(token);
        List<Scanner.Root> roots = roots(c);
        Scanner.Result r = new Scanner(sigs, new File(c.getFilesDir(), "cache.txt")).scan(roots);
        if (!canReadDownloads(c)) {
            r.unreadable++;
            r.findings.add(new Finding("Downloads", "Android", "Downloads not allowed", "review", "permission is off"));
        }
        for (Signatures.Rule rule : sigs.rules) {
            if (rule.kind.equals("app") && installed(c, rule.value))
                r.findings.add(new Finding(rule.value, "Installed apps", rule.label, rule.level, "app is installed"));
        }
        api.report(token, r);
        StringBuilder sb = new StringBuilder("Sent to staff: " + r.checked + " files checked, "
                + r.findings.size() + " suspicious.\n");
        for (Finding f : r.findings) sb.append('\n').append(f).append('\n');
        prefs.edit().putString("last", sb.toString()).apply();
        return sb.toString();
    }

    private static boolean installed(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    static void linked(Context c, String relay, String pin, java.util.Map<String, String> r) {
        prefs(c).edit().remove("waiting").putString("relay", relay).putString("pin", pin)
                .putString("name", r.get("name")).putString("token", r.get("token")).apply();
        schedule(c, true);
    }

    static void forget(Context c) {
        schedule(c, false);
        c.stopService(new Intent(c, WatchService.class));
        prefs(c).edit().remove("token").remove("name").remove("last").remove("waiting").apply();
    }
}
