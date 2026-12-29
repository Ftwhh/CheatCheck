package cheatcheck.android;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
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

    private static final int NIGHT = 0xFF0E1A2B, CARD = 0xFF16263C, FIELD = 0xFF0A1422, LINE = 0xFF3A5677,
            SNOW = 0xFFEEF5FB, DIM = 0xFFA5BAD0, GOLD = 0xFFF2C230, INK = 0xFF1B1504, BLURPLE = 0xFF5865F2;

    private LinearLayout setup, linked;
    private EditText address, code;
    private CheckBox agree;
    private Button downloads, linkButton;
    private TextView linkedAs, status, results;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout all = column();
        all.setBackgroundColor(NIGHT);
        all.setPadding(dp(20), dp(20), dp(20), dp(28));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        logo.setContentDescription("Crawford");
        logo.setBackground(round(CARD, 18, 0));
        logo.setClipToOutline(true);
        head.addView(logo, new LinearLayout.LayoutParams(dp(96), dp(96)));
        LinearLayout names = column();
        names.setPadding(dp(16), 0, 0, 0);
        text(names, "CheatCheck", 28, SNOW, true, 0);
        text(names, "Keeps Crawford fair for everyone.", 15, DIM, false, 2);
        head.addView(names, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        all.addView(head);

        setup = card(all);
        text(setup, "Link this phone", 22, SNOW, true, 0);
        text(setup, "Join the server, then type the code you see in chat.", 15, DIM, false, 4);
        text(setup, "Code from chat", 14, SNOW, true, 18);
        code = input(setup, 24, InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        text(setup, "Server address", 14, SNOW, true, 14);
        address = input(setup, 16, InputType.TYPE_TEXT_VARIATION_URI);
        address.setText(Api.defaultRelay());
        agree = new CheckBox(this);
        agree.setText("I agree to the checks listed below");
        agree.setTextColor(SNOW);
        agree.setTextSize(16);
        agree.setButtonTintList(ColorStateList.valueOf(GOLD));
        agree.setMinHeight(dp(48));
        add(setup, agree, 12);
        linkButton = button(setup, "Link this phone", GOLD, INK, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                link();
            }
        });

        linked = card(all);
        linkedAs = text(linked, "", 22, SNOW, true, 0);
        text(linked, "Checks run by themselves. You can close the app and just play.", 15, DIM, false, 4);
        downloads = button(linked, "Allow checking Downloads", GOLD, INK, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                askDownloads();
            }
        });
        button(linked, "Scan now", 0, SNOW, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                work(true);
            }
        });
        text(linked, "Zalith or Pojav player? Tap below, open the menu in the top corner, choose your launcher, then pick its .minecraft folder.", 14, DIM, false, 18);
        button(linked, "Add my launcher folder", 0, SNOW, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK);
                } catch (ActivityNotFoundException e) {
                    status.setText("This phone has no folder picker.");
                }
            }
        });
        text(linked, "What staff received", 14, SNOW, true, 20);
        results = text(linked, "", 14, DIM, false, 6);
        results.setTextIsSelectable(true);
        button(linked, "Stop checks and unlink", 0, SNOW, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                unlink();
            }
        });

        status = text(all, "", 16, GOLD, true, 14);

        LinearLayout facts = card(all);
        text(facts, "What it checks", 18, SNOW, true, 0);
        fact(facts, "Looks in", "Downloads, Fold Craft Launcher, PojavLauncher, Bedrock packs, folders you pick, and whether known cheat apps are installed.");
        fact(facts, "Staff get", "Suspicious file or app names, where they were found, and how many files were checked.");
        fact(facts, "Never sent", "Your files, or anything about your other files.");
        fact(facts, "When", "When you join the server, and every 10 minutes while the screen is on. A notification shows that it is running. You can stop it here at any time.");

        button(all, "Join our Discord", BLURPLE, 0xFFFFFFFF, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(Api.DISCORD)));
                } catch (ActivityNotFoundException e) {
                    status.setText("Open this in your browser: " + Api.DISCORD);
                }
            }
        });

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(NIGHT);
        scroll.addView(all);
        setContentView(scroll);
    }

    private int dp(int n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable round(int color, int radius, int line) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        if (line != 0) d.setStroke(dp(2), line);
        return d;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private void add(LinearLayout to, View v, int gap) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(gap);
        to.addView(v, p);
    }

    private LinearLayout card(LinearLayout to) {
        LinearLayout c = column();
        c.setBackground(round(CARD, 18, 0));
        c.setPadding(dp(18), dp(18), dp(18), dp(18));
        add(to, c, 16);
        return c;
    }

    private TextView text(LinearLayout to, String s, int sp, int color, boolean bold, int gap) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        add(to, t, gap);
        return t;
    }

    private void fact(LinearLayout to, String name, String what) {
        text(to, name, 14, GOLD, true, 12);
        text(to, what, 15, DIM, false, 2);
    }

    private EditText input(LinearLayout to, int sp, int type) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | type);
        e.setTextSize(sp);
        e.setTextColor(SNOW);
        e.setTypeface(Typeface.DEFAULT_BOLD);
        e.setBackground(round(FIELD, 12, LINE));
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        add(to, e, 6);
        return e;
    }

    /** back 0 draws an outlined button. */
    private Button button(LinearLayout to, String s, int back, int ink, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTextColor(ink);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setStateListAnimator(null);
        b.setMinHeight(dp(52));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), round(back, 12, back == 0 ? LINE : 0), round(0xFFFFFFFF, 12, 0)));
        b.setOnClickListener(l);
        add(to, b, 14);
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
        linkedAs.setText("Linked to " + Checker.prefs(this).getString("name", ""));
        status.setText("");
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
        final String where = address.getText().toString().trim();
        final String typed = code.getText().toString().trim();
        if (typed.isEmpty()) {
            status.setText("Type the code first. Join the server and look in chat.");
            return;
        }
        linkButton.setEnabled(false);
        status.setText("Linking...");
        worker.execute(new Runnable() {
            @Override
            public void run() {
                Api api = null;
                try {
                    api = new Api(where, null);
                    Map<String, String> r = api.link(typed, "Android " + Build.VERSION.RELEASE);
                    Checker.prefs(MainActivity.this).edit().putString("relay", where).putString("pin", api.pin()).putString("name", r.get("name"))
                            .putString("token", r.get("token")).apply();
                    Checker.schedule(MainActivity.this, true);
                    startWatching();
                } catch (IllegalArgumentException e) {
                    say(e.getMessage());
                } catch (IOException e) {
                    say(api.problem(e));
                }
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        linkButton.setEnabled(true);
                    }
                });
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
