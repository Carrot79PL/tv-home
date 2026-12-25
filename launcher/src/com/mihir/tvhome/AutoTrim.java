package com.mihir.tvhome;

import android.app.ActivityManager;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.provider.Settings;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Closes apps that have sat unused in the background for a while. Runs from a periodic JobScheduler job (no
 * long-lived service), so the launcher still has no background process of its own.
 *
 * An app is left alone when it is in front, runs a foreground service (music, downloads), plays media, is a
 * keyboard/accessibility service, or belongs to the TV platform (see MainActivity.TM_KEEP).
 */
final class AutoTrim {
    static final int JOB_ID = 7301;
    static final String PREFS = "home";
    static final String K_ON = "autotrim", K_MIN = "autotrim_min", K_LAST = "autotrim_last";
    static final int[] MINUTES = {10, 30, 60, 180};
    static final String[] NAMES = {"10 min", "30 min", "1 godz.", "3 godz."};

    private static volatile String lastFront; // set by usage()

    private AutoTrim() { }

    static boolean enabled(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(K_ON, false); }

    static int minutesIndex(Context c) {
        int m = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(K_MIN, 30);
        for (int i = 0; i < MINUTES.length; i++) if (MINUTES[i] == m) return i;
        return 1;
    }

    /** Makes the periodic job match the setting. Safe to call often. */
    static void schedule(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        if (!enabled(c)) { js.cancel(JOB_ID); return; }
        if (js.getPendingJob(JOB_ID) != null) return;
        js.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(c, TrimJob.class))
                .setPeriodic(15 * 60 * 1000L)
                .setPersisted(true)
                .build());
    }

    /** One sweep. Returns a short human summary; blocks (call off the main thread). */
    static String run(Context c) { return run(c, null); }

    /**
     * With asleep given (the TV was just switched off) idle time does not matter and an app bound by the system
     * (paused Spotify) may go too; the app last on screen stays. Nothing is closed once asleep turns false.
     */
    static String run(Context c, java.util.function.BooleanSupplier asleep) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long idleMs = asleep != null ? 0 : MINUTES[minutesIndex(c)] * 60_000L;
        long now = System.currentTimeMillis();
        String result;
        try {
            Map<String, Long> idleSince = new HashMap<>();
            Set<String> busy = new HashSet<>();
            if (!usage(c, now, idleSince, busy)) return remember(sp, now, "brak dostępu do statystyk użycia");
            Set<String> playing = playingPackages(c);
            Set<String> paused = asleep != null ? pausedPackages(c) : new HashSet<>();
            busy.removeAll(paused);
            if (asleep != null) { if (lastFront != null) busy.add(lastFront); busy.add("com.mihir.airplay"); }

            String out = MainActivity.SONY ? quickProcs(c) : AdbSelf.exec(c.getFilesDir(), "dumpsys meminfo -c", m -> { }, 30_000);
            PackageManager pm = c.getPackageManager();
            Set<String> protect = protectedPkgs(c);
            Map<String, Integer> victims = new HashMap<>();
            Set<String> spared = new HashSet<>();
            for (String l : out.split("\n")) {
                if (!l.startsWith("proc,")) continue;
                String[] f = l.split(",");
                if (f.length < 5) continue;
                String cat = f[1];
                String pkg = f[2];
                int col = pkg.indexOf(':');
                if (col > 0) pkg = pkg.substring(0, col);
                if (spared.contains(pkg)) continue;
                boolean keepCat = cat.equals("native") || cat.equals("sys") || cat.equals("pers") || cat.equals("persvc")
                        || cat.equals("fore") || (cat.equals("vis") && asleep == null) || (cat.equals("percept") && !paused.contains(pkg)) || cat.equals("heavy");
                if (keepCat || busy.contains(pkg) || playing.contains(pkg) || !killable(c, pkg, pm, protect)) {
                    spared.add(pkg); victims.remove(pkg); continue;
                }
                Long since = idleSince.get(pkg);
                if (since != null && since == Long.MAX_VALUE) { spared.add(pkg); victims.remove(pkg); continue; }
                if (since != null && now - since < idleMs) { spared.add(pkg); victims.remove(pkg); continue; }
                int kb;
                try { kb = Integer.parseInt(f[4].trim()); } catch (NumberFormatException e) { continue; }
                Integer cur = victims.get(pkg);
                victims.put(pkg, (cur == null ? 0 : cur) + kb);
            }
            if (victims.isEmpty()) return remember(sp, now, "nic do zamknięcia");
            long kb = 0;
            for (Integer v : victims.values()) kb += v;
            String cmd = KillGuard.stopCommand(c, victims.keySet());
            if (cmd.isEmpty()) return remember(sp, now, "nic do zamknięcia");
            if (asleep != null && !asleep.getAsBoolean()) return "telewizor włączony, przerwane";
            android.util.Log.i("AutoTrim", cmd);
            try {
                AdbSelf.exec(c.getFilesDir(), cmd, m -> { }, 20_000);
            } catch (Throwable t) {
                ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
                for (String p : victims.keySet()) if (!KillGuard.neverKill(p)) try { am.killBackgroundProcesses(p); } catch (Throwable ignored) { }
            }
            result = "zamknięto " + victims.size() + " (~" + Math.round(kb / 1024.0) + " MB)";
        } catch (Throwable t) {
            android.util.Log.w("AutoTrim", "sweep failed", t);
            result = "wymaga debugowania sieciowego (ADB)";
        }
        return remember(sp, now, result);
    }

    private static final java.util.regex.Pattern PROC = java.util.regex.Pattern.compile("Proc # ?\\d+: +([a-z]+).* (\\d+):([^/ ]+)/");

    /**
     * The same "proc,category,name,pid,kB" lines as meminfo -c, made from the activity manager's list. On the Sony
     * meminfo takes 24 s and the system cuts it off after 10 s with nothing printed.
     */
    private static String quickProcs(Context c) throws Exception {
        String out = AdbSelf.exec(c.getFilesDir(), "ps -A -o PID,RSS; dumpsys activity processes | grep 'Proc #'", m -> { }, 15_000);
        Map<String, String> rss = new HashMap<>();
        StringBuilder sb = new StringBuilder();
        for (String l : out.split("\n")) {
            java.util.regex.Matcher m = PROC.matcher(l);
            if (!m.find()) {
                String[] f = l.trim().split("\\s+");
                if (f.length == 2) rss.put(f[0], f[1]);
                continue;
            }
            String cat = m.group(1);
            switch (cat) {
                case "psvc": cat = "persvc"; break;
                case "prcp": cat = "percept"; break;
                case "hvy": case "bkup": cat = "heavy"; break;
                case "home": cat = "fore"; break;
                default: break;
            }
            String kb = rss.get(m.group(2));
            sb.append("proc,").append(cat).append(',').append(m.group(3)).append(',').append(m.group(2)).append(',').append(kb == null ? "0" : kb).append('\n');
        }
        return sb.toString();
    }

    private static String remember(SharedPreferences sp, long now, String s) {
        sp.edit().putString(K_LAST, new java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(new java.util.Date(now)) + " · " + s).apply();
        return s;
    }

    /**
     * Fills idleSince (package -> time it left the foreground; MAX_VALUE when in front now) and busy (packages with
     * a running foreground service). False when usage stats are not accessible.
     */
    private static boolean usage(Context c, long now, Map<String, Long> idleSince, Set<String> busy) {
        UsageStatsManager um = (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
        if (um == null) return false;
        UsageEvents ev = um.queryEvents(now - 24L * 3600_000L, now);
        if (ev == null) return false;
        Map<String, Long> fg = new HashMap<>(), bg = new HashMap<>(), fsStart = new HashMap<>(), fsStop = new HashMap<>();
        UsageEvents.Event e = new UsageEvents.Event();
        int seen = 0;
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e);
            seen++;
            String p = e.getPackageName();
            long t = e.getTimeStamp();
            switch (e.getEventType()) {
                case 1: fg.put(p, t); break;        // ACTIVITY_RESUMED
                case 2: bg.put(p, t); break;        // ACTIVITY_PAUSED
                case 19: fsStart.put(p, t); break;  // FOREGROUND_SERVICE_START
                case 20: fsStop.put(p, t); break;   // FOREGROUND_SERVICE_STOP
                default: break;
            }
        }
        if (seen == 0) return false;
        for (String p : fsStart.keySet()) {
            Long stop = fsStop.get(p);
            if (stop == null || stop < fsStart.get(p)) busy.add(p);
        }
        lastFront = null;
        for (String p : fg.keySet()) if (lastFront == null || fg.get(p) > fg.get(lastFront)) lastFront = p;
        for (String p : fg.keySet()) {
            Long b = bg.get(p);
            idleSince.put(p, b == null || b < fg.get(p) ? Long.MAX_VALUE : b);
        }
        for (Map.Entry<String, Long> en : bg.entrySet()) if (!idleSince.containsKey(en.getKey())) idleSince.put(en.getKey(), en.getValue());
        return true;
    }

    private static Set<String> playingPackages(Context c) {
        Set<String> s = new HashSet<>();
        try {
            MediaSessionManager msm = (MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE);
            List<MediaController> l = msm.getActiveSessions(new ComponentName(c, NowService.class));
            for (MediaController mc : l) {
                PlaybackState st = mc.getPlaybackState();
                if (st == null) continue;
                int state = st.getState();
                if (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING
                        || state == PlaybackState.STATE_CONNECTING || state == PlaybackState.STATE_FAST_FORWARDING
                        || state == PlaybackState.STATE_REWINDING) s.add(mc.getPackageName());
            }
        } catch (Throwable ignored) { }
        return s;
    }

    /** Players that hold their playback service although nothing plays (Spotify does so for hours). */
    private static Set<String> pausedPackages(Context c) {
        Set<String> s = new HashSet<>();
        try {
            MediaSessionManager msm = (MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE);
            for (MediaController mc : msm.getActiveSessions(new ComponentName(c, NowService.class))) {
                PlaybackState st = mc.getPlaybackState();
                if (st != null && (st.getState() == PlaybackState.STATE_PAUSED || st.getState() == PlaybackState.STATE_STOPPED)) s.add(mc.getPackageName());
            }
        } catch (Throwable ignored) { }
        s.removeAll(playingPackages(c));
        return s;
    }

    /** Keyboard and accessibility services stay running (stopping them breaks input). */
    static Set<String> protectedPkgs(Context c) {
        Set<String> s = new HashSet<>();
        String[] keys = {Settings.Secure.DEFAULT_INPUT_METHOD, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES};
        for (String k : keys) {
            String v = Settings.Secure.getString(c.getContentResolver(), k);
            if (v == null) continue;
            for (String part : v.split(":")) { int sl = part.indexOf('/'); if (sl > 0) s.add(part.substring(0, sl)); }
        }
        return s;
    }

    static boolean killable(Context c, String pkg, PackageManager pm, Set<String> protect) {
        if (pkg.equals(c.getPackageName()) || protect.contains(pkg) || KillGuard.neverKill(pkg)) return false;
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            if ((ai.flags & ApplicationInfo.FLAG_PERSISTENT) != 0) return false;
            boolean user = (ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0;
            return user || pm.getLeanbackLaunchIntentForPackage(pkg) != null || pm.getLaunchIntentForPackage(pkg) != null;
        } catch (PackageManager.NameNotFoundException e) { return false; }
    }
}
