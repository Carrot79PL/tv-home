package com.mihir.tvhome;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Philips: the Assistant shows film and video results inside Google's own launcher, which is disabled because it takes over the Home key.
 * The microphone key itself is announced only to Philips apps, so its trace in the log of Google's remote service is followed instead.
 * That launcher is enabled when the microphone key goes down and disabled again once this launcher is back on screen; in between the Home key,
 * and Back on the results page, are led here.
 */
final class VoiceResults {
    private static final String TAG = "VoiceResults", GOOGLE = "com.google.android.apps.tv.launcherx", FLAG = "voiceopen";
    private static final long IDLE_MS = 45_000, SETTLE_MS = 1_500;

    private final Context c;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(); // one at a time: enable and disable never overtake each other
    private final SharedPreferences prefs;
    private String pkg = "", cls = "";
    private boolean open, holding;
    private volatile boolean stopped;
    private volatile java.net.Socket sock;
    private final Runnable idle = new Runnable() {
        @Override public void run() {
            if (!open) return;
            if (front) close(); else h.postDelayed(this, IDLE_MS); // something is still being watched
        }
    };
    private final Runnable settle = () -> { if (open && front) close(); };
    private static VoiceResults inst;
    private static boolean front;

    /** This launcher's home screen came to the front or left it (main thread). */
    static void front(boolean f) {
        front = f;
        if (inst == null) return;
        inst.h.removeCallbacks(inst.settle);
        if (f && inst.open) inst.h.postDelayed(inst.settle, SETTLE_MS);
    }

    VoiceResults(Context c) {
        inst = this;
        this.c = c;
        prefs = c.getSharedPreferences("voice", Context.MODE_PRIVATE);
        Thread t = new Thread(this::listen, "voicekey");
        t.setDaemon(true);
        t.start();
        if (prefs.getBoolean(FLAG, false)) close(); // left enabled by a restart
    }

    void stop() {
        stopped = true;
        inst = null;
        java.net.Socket s = sock;
        if (s != null) try { s.close(); } catch (java.io.IOException ignored) { }
        h.removeCallbacksAndMessages(null);
        if (open) close();
        io.shutdown(); // a queued command still runs
    }

    /** Waits for the microphone key; the connection is made again when it breaks. */
    private void listen() {
        long wait = 2_000;
        while (!stopped) {
            long t = android.os.SystemClock.elapsedRealtime();
            try (java.net.Socket s = new java.net.Socket()) {
                sock = s;
                if (stopped) return;
                AdbSelf.follow(s, c.getFilesDir(), "logcat -T \"$(date '+%m-%d %H:%M:%S.000')\" -v raw -s AtvRemote.BleRemoteDevice:I", l -> {
                    if (l.contains("HTT session initiated")) h.post(this::pressed);
                });
            } catch (Exception e) { if (!stopped) Log.w(TAG, "listener: " + e); }
            wait = android.os.SystemClock.elapsedRealtime() - t > 60_000 ? 2_000 : Math.min(60_000, wait * 2);
            android.os.SystemClock.sleep(wait);
        }
    }

    private void pressed() {
        h.removeCallbacks(settle); h.removeCallbacks(idle);
        h.postDelayed(idle, IDLE_MS);
        Log.i(TAG, "microphone key, open=" + open);
        if (open) return;
        open = true;
        prefs.edit().putBoolean(FLAG, true).apply();
        run("pm enable " + GOOGLE);
    }

    private void close() {
        open = false;
        h.removeCallbacks(settle); h.removeCallbacks(idle);
        run("pm disable-user --user 0 " + GOOGLE);
        io.execute(() -> h.post(() -> { if (!open) prefs.edit().putBoolean(FLAG, false).apply(); }));
    }

    private void run(String cmd) {
        io.execute(() -> {
            long t = android.os.SystemClock.uptimeMillis();
            try { Log.i(TAG, cmd + " -> " + AdbSelf.exec(c.getFilesDir(), cmd, m -> { }, 8_000).trim() + " " + (android.os.SystemClock.uptimeMillis() - t) + " ms"); }
            catch (Exception e) { Log.w(TAG, cmd, e); }
        });
    }

    /** A window came to the front; only activities count, not volume bars or the Assistant's overlay. */
    void window(CharSequence p, CharSequence k) {
        if (p == null || k == null) return;
        String np = p.toString(), nk = k.toString();
        if (!GOOGLE.equals(np) && !"com.google.android.katniss".equals(np)) try { c.getPackageManager().getActivityInfo(new ComponentName(np, nk), 0); }
        catch (android.content.pm.PackageManager.NameNotFoundException e) { return; }
        pkg = np; cls = nk;
    }

    /** True when the key was used here. */
    boolean key(KeyEvent e) {
        int k = e.getKeyCode();
        if (k != KeyEvent.KEYCODE_HOME && k != KeyEvent.KEYCODE_BACK) return false;
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0)
            holding = open && (k == KeyEvent.KEYCODE_HOME || GOOGLE.equals(pkg) && cls.endsWith(".HomeActivity"));
        if (!holding) return false;
        if (e.getAction() == KeyEvent.ACTION_UP) {
            holding = false;
            Log.i(TAG, "key " + k + " -> own home");
            c.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setClass(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        return true;
    }
}
