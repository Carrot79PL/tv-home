package com.mihir.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;

/**
 * Closes the apps left in the background a moment after the TV is switched off. The app that was on screen stays,
 * so the TV wakes up where it was left. Lives in MenuService (NowService on Sony), which runs anyway.
 */
final class SleepTrim extends BroadcastReceiver {
    static final String K_ON = "sleeptrim";
    private static final long DELAY_MS = 12_000; // off and on again by mistake: nothing happens

    private final Context c;
    private final PowerManager pm;
    private final PowerManager.WakeLock awake; // the TV suspends soon after the screen goes dark
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable sweep = this::sweep;

    static boolean enabled(Context c) {
        return c.getSharedPreferences(AutoTrim.PREFS, Context.MODE_PRIVATE)
                .getBoolean(K_ON, true);
    }

    SleepTrim(Context c) {
        this.c = c;
        pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        awake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tvhome:sleeptrim");
        awake.setReferenceCounted(false);
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        c.registerReceiver(this, f);
    }

    void stop() {
        try { c.unregisterReceiver(this); } catch (IllegalArgumentException ignored) { }
        h.removeCallbacks(sweep);
        if (awake.isHeld()) awake.release();
    }

    @Override public void onReceive(Context ctx, Intent i) {
        h.removeCallbacks(sweep);
        if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) {
            if (!enabled(c) || Updater.active) return;
            awake.acquire(75_000);
            h.postDelayed(sweep, DELAY_MS);
        } else if (awake.isHeld()) awake.release();
    }

    private void sweep() {
        new Thread(() -> {
            try {
                if (!pm.isInteractive() && !Updater.active) android.util.Log.i("SleepTrim", AutoTrim.run(c, () -> !pm.isInteractive()));
            } finally { if (awake.isHeld()) try { awake.release(); } catch (RuntimeException ignored) { } }
        }, "SleepTrim").start();
    }
}
