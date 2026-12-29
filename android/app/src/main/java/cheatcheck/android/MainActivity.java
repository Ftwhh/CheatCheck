package cheatcheck.android;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

import cheatcheck.core.Api;

public final class MainActivity extends Activity {
    private static final int PICK = 1;
    private static final long POLL_MS = 10000;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(final Runnable r) {
            return new Thread(new Runnable() {
                @Override
                public void run() {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    r.run();
                }
            });
        }
    });
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            work(false);
            ui.postDelayed(this, POLL_MS);
        }
    };

    private LinearLayout setup, linked;
    private EditText address, code;
    private CheckBox agree;
    private Button downloads;
    private TextView status, results;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout all = column();
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        all.setPadding(pad, pad, pad, pad);

        text(all, "This app checks your phone for Minecraft cheats when you play on the server.", 17);
        text(all, "It looks in: Downloads, Fold Craft Launcher, PojavLauncher, Bedrock packs, folders you pick, "
                + "and whether known cheat apps are installed.\n\n"
                + "It sends staff: suspicious file or app names, where they were found, and how many files were checked. "
                + "It never sends your files or anything about other files.\n\n"
                + "While linked it checks by itself when you join the server and every 10 minutes while the screen is on. A notification shows that it is running. You can stop it here at any time.", 14);
        status = text(all, "", 16);

        setup = column();
        address = input(setup, "Server address", InputType.TYPE_TEXT_VARIATION_URI);
        address.setText(Api.defaultRelay());
        code = input(setup, "Code from the server", InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        agree = new CheckBox(this);
        agree.setText("I agree to these checks");
        setup.addView(agree);
        button(setup, "Link this phone", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                link();
            }
        });
        all.addView(setup);

        linked = column();
        downloads = button(linked, "Allow checking Downloads", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                askDownloads();
            }
        });
        text(linked, "Zalith or Pojav player? Tap below, open the menu in the top corner, choose your launcher, then pick its .minecraft folder.", 14);
        button(linked, "Add my launcher folder", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK);
                } catch (ActivityNotFoundException e) {
                    status.setText("This phone has no folder picker.");
                }
            }
        });
        button(linked, "Scan now", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                work(true);
            }
        });
        button(linked, "Stop checks and unlink", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                unlink();
            }
        });
        results = text(linked, "", 14);
        results.setTextIsSelectable(true);
        all.addView(linked);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(all);
        setContentView(scroll);
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView text(LinearLayout to, String s, int sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setPadding(0, 12, 0, 12);
        to.addView(t);
        return t;
    }

    private EditText input(LinearLayout to, String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | type);
        to.addView(e);
        return e;
    }

    private Button button(LinearLayout to, String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        to.addView(b);
        return b;
    }

    private String token() {
        return Checker.prefs(this).getString("token", "");
    }

    private Api saved() {
        return new Api(Checker.prefs(this).getString("relay", ""), Checker.prefs(this).getString("pin", ""));
    }

    private void refresh() {
        boolean on = !token().isEmpty();
        setup.setVisibility(on ? View.GONE : View.VISIBLE);
        linked.setVisibility(on ? View.VISIBLE : View.GONE);
        downloads.setVisibility(Checker.canReadDownloads(this) ? View.GONE : View.VISIBLE);
        results.setText(Checker.prefs(this).getString("last", "No scan yet. Whatever is sent to staff is shown here."));
        status.setText(on ? "Linked to " + Checker.prefs(this).getString("name", "") : "Not linked. Join the server to get a code.");
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        if (!token().isEmpty()) Checker.watch(this);
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }

    private void askDownloads() {
        if (Build.VERSION.SDK_INT >= 30) {
            Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName()));
            try {
                startActivity(i);
            } catch (ActivityNotFoundException e) {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        } else {
            requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE}, 2);
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK && result == RESULT_OK && data != null && data.getData() != null) {
            getContentResolver().takePersistableUriPermission(data.getData(), Intent.FLAG_GRANT_READ_URI_PERMISSION);
            work(true);
        }
    }

    private void say(final String s) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                status.setText(s);
            }
        });
    }

    private void refreshLater() {
        ui.post(new Runnable() {
            @Override
            public void run() {
                refresh();
            }
        });
    }

    private void link() {
        if (!agree.isChecked()) {
            status.setText("Tick the box if you agree. Nothing is scanned until you do.");
            return;
        }
        final String where = address.getText().toString();
        final String typed = code.getText().toString();
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Api api = new Api(where, null);
                    Map<String, String> r = api.link(typed, "Android " + Build.VERSION.RELEASE);
                    Checker.prefs(MainActivity.this).edit().putString("relay", where).putString("pin", api.pin()).putString("name", r.get("name"))
                            .putString("token", r.get("token")).apply();
                    Checker.schedule(MainActivity.this, true);
                    startWatching();
                } catch (Api.Refused | IllegalArgumentException e) {
                    say(e.getMessage());
                } catch (IOException e) {
                    say("Could not reach the server.");
                }
            }
        });
    }

    private void startWatching() {
        ui.post(new Runnable() {
            @Override
            public void run() {
                refresh();
                if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 3);
                try {
                    Checker.watch(MainActivity.this);
                } catch (IllegalStateException e) {
                    // The app was closed while linking. Opening it again starts the checks.
                }
            }
        });
    }

    private void unlink() {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    saved().unlink(token());
                } catch (IOException | IllegalArgumentException e) {
                    // Stopping on this phone must work even if the panel is down.
                }
                Checker.forget(MainActivity.this);
                refreshLater();
            }
        });
    }

    /** Asks the panel if a scan is wanted, or scans right away when forced. */
    private void work(final boolean force) {
        if (token().isEmpty()) return;
        worker.execute(new Runnable() {
            @Override
            public void run() {
                if (token().isEmpty()) return;
                try {
                    if (force || saved().scanWanted(token())) {
                        say("Checking...");
                        Checker.scan(getApplicationContext());
                        refreshLater();
                    }
                } catch (Api.Refused e) {
                    if (e.status == 401) {
                        Checker.forget(MainActivity.this);
                        refreshLater();
                    } else {
                        say(e.getMessage());
                    }
                } catch (IOException | RuntimeException e) {
                    say("Could not reach the server. Trying again soon.");
                }
            }
        });
    }
}
