package cheatcheck.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;

import java.io.IOException;

import cheatcheck.core.Api;

/**
 * Scans by itself when the player joins, and every 10 minutes while the screen is on.
 * Android requires a visible notification for this, so the player always knows it is running.
 */
public final class WatchService extends Service {
    private static final long POLL_MS = 20000, WAIT_MS = 5000;
    private static final long RESCAN_MS = 10 * 60 * 1000;
    private static final String CHANNEL = "watch";

    private HandlerThread thread;
    private Handler worker;
    private long lastScan;
    private volatile boolean stopped;
    private Api.Waiting waiting;
    /** Shown in the open app while it looks for the player. */
    static volatile String waitingNote = "";
    static volatile boolean needsCode;

    private final Runnable check = new Runnable() {
        @Override
        public void run() {
            Context c = getApplicationContext();
            try {
                String token = Checker.prefs(c).getString("token", "");
                if (token.isEmpty()) {
                    String key = Checker.prefs(c).getString("waiting", "");
                    if (key.isEmpty()) {
                        stopSelf();
                        return;
                    }
                    lookForPlayer(c, key);
                    if (!stopped) worker.postDelayed(this, WAIT_MS);
                    return;
                }
                // Nobody is playing with the screen off, so save the battery.
                if (((PowerManager) getSystemService(POWER_SERVICE)).isInteractive()) {
                    boolean due = lastScan == 0 || SystemClock.elapsedRealtime() - lastScan > RESCAN_MS;
                    if (due || new Api(Checker.prefs(c).getString("relay", ""), Checker.prefs(c).getString("pin", "")).scanWanted(token)) {
                        Checker.scan(c);
                        lastScan = SystemClock.elapsedRealtime();
                    }
                }
            } catch (Api.Refused e) {
                if (e.status == 401) {
                    Checker.forget(c);
                    return;
                }
            } catch (IOException | RuntimeException e) {
                // Offline. The next round tries again.
            }
            if (!stopped) worker.postDelayed(this, POLL_MS);
        }
    };

    /** The player agreed and tapped Link. Ask until the server recognizes them. */
    private void lookForPlayer(Context c, String key) {
        try {
            if (waiting == null) waiting = new Api.Waiting(key);
            java.util.Map<String, String> r = waiting.ask("Android " + Build.VERSION.RELEASE);
            if (r.containsKey("token")) {
                // The player may have cancelled while the answer was on its way.
                if (Checker.prefs(c).getString("waiting", "").isEmpty()) return;
                Checker.linked(c, waiting.relay, waiting.pin(), r);
                waiting = null;
                waitingNote = "";
            } else if (r.containsKey("wait")) {
                waitingNote = "Ready. Join the server now and it links by itself.";
            } else {
                needsCode = true;
                waitingNote = "The server cannot tell which player is you. Use a code this time.";
            }
        } catch (IOException | RuntimeException e) {
            waitingNote = e.getMessage() == null ? "Trying again soon." : e.getMessage();
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Automatic checks", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        Notification n = b.setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("CheatCheck is on")
                .setContentText("Links and checks when you join the server. Tap to see results or stop.")
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(1, n);

        thread = new HandlerThread("checks", Process.THREAD_PRIORITY_BACKGROUND);
        thread.start();
        worker = new Handler(thread.getLooper());
        worker.post(check);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopped = true;
        worker.removeCallbacks(check);
        thread.quitSafely();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
