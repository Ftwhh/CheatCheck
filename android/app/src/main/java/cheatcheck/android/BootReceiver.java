package cheatcheck.android;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Turns the automatic checks back on after a restart or an app update. */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) return;
        if (!Checker.prefs(c).getString("token", "").isEmpty() || !Checker.prefs(c).getString("waiting", "").isEmpty()) Checker.watch(c);
    }
}
