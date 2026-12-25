package com.mihir.tvhome;

import android.content.ComponentName;
import android.content.Context;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;

import java.io.File;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The single gate every "stop an app" path goes through (Task manager, "Close all", AutoTrim).
 *
 * Why it exists (Philips TA1, Android 14, ~2 GB RAM): when memory runs out the MediaTek Codec2 HAL
 * (android.hardware.media.c2@1.1-mediatek) gets restarted. After that restart the secure, tunnelled video
 * path never comes back until the TV reboots: Netflix, Canal+ and HBO Max open their Widevine session and
 * secure decoder but no frame or audio sample is ever played (endless loading screen). YouTube, which
 * doesn't use the secure decoder, keeps working. So: never stop anything the media/DRM/TV stack needs,
 * never touch native processes, and tell the user when the decoder has been restarted.
 */
final class KillGuard {
    private KillGuard() { }

    /** Hard list: package prefixes that are never stopped, whatever the caller thinks. */
    static final String[] NEVER_KILL = {
            // Android framework, TV platform (Philips/TPV, MediaTek), audio
            "android", "com.android.", "org.droidtv.", "com.mediatek.", "com.tpv.", "io.mimi.", "com.dolby.",
            // Sony BRAVIA platform: tuner, inputs, remote, audio output
            "com.sony.", "com.sonyericsson.", "com.uei.",
            // Google platform: Play services (DRM provisioning, SafetyNet), services framework, Play Store
            "com.google.android.gms", "com.google.android.gsf", "com.google.android.ext.", "com.google.android.webview",
            "com.google.android.configupdater", "com.google.android.syncadapters", "com.google.android.backdrop",
            // Cast, voice, remote, keyboard, text-to-speech, screensaver
            "com.google.android.apps.mediashell", "com.google.android.katniss", "com.google.android.tv.remote",
            "com.google.android.inputmethod", "com.google.android.tts", "com.google.android.apps.tv.dreamx",
            // Stock home/setup and recommendations
            "com.google.android.apps.tv.launcherx", "com.google.android.tvlauncher", "com.google.android.tungsten",
            "com.google.android.tvrecommendations", "com.google.android.leanbacklauncher",
            // Netflix's system helper (ESN/token for the Netflix button and app sign-in)
            "com.netflix.tokenmanager",
    };

    private static final Pattern PKG = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+");

    /** True when the package is on the hard list (exact name or prefix). */
    static boolean neverKill(String pkg) {
        if (pkg == null || !PKG.matcher(pkg).matches()) return true;
        for (String k : NEVER_KILL) {
            if (pkg.startsWith(k)) return true;
        }
        return false;
    }

    /** Packages that are playing (or buffering) media right now: stopping them would cut the picture. */
    static Set<String> playing(Context c) {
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

    /** "am force-stop a; am force-stop b" for the packages that pass the hard list; "" when none do. Never kill/PIDs. */
    static String stopCommand(Context c, Collection<String> pkgs) {
        Set<String> play = playing(c);
        StringBuilder cmd = new StringBuilder();
        for (String p : pkgs) {
            if (neverKill(p) || p.equals(c.getPackageName()) || play.contains(p)) {
                android.util.Log.i("KillGuard", "spared " + p);
                continue;
            }
            cmd.append(cmd.length() == 0 ? "" : "; ").append("am force-stop ").append(p);
        }
        return cmd.toString();
    }

    /**
     * Seconds since the video decoder HAL was (re)started, compared with the uptime. Returns how many minutes after
     * boot it was restarted, or -1 when it still runs from boot (healthy) or can't be read.
     */
    static long codecRestartedAfterBootMin(File dir) {
        try {
            String out = AdbSelf.exec(dir, "ps -A -o ETIME,NAME | grep -E 'media\\.c2|drm-service\\.widevine'", m -> { }, 8_000);
            long up = SystemClock.elapsedRealtime() / 1000;
            long worst = -1;
            for (String l : out.split("\n")) {
                l = l.trim();
                if (l.isEmpty()) continue;
                long age = etime(l.split("\\s+")[0]);
                if (age < 0) continue;
                long late = up - age;           // seconds after boot the process started
                if (late > 5 * 60) worst = Math.max(worst, late / 60);
            }
            return worst;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** toybox ps ETIME: [[dd-]hh:]mm:ss → seconds. */
    static long etime(String s) {
        try {
            long days = 0;
            int dash = s.indexOf('-');
            if (dash > 0) { days = Long.parseLong(s.substring(0, dash)); s = s.substring(dash + 1); }
            String[] p = s.split(":");
            long t = 0;
            for (String x : p) t = t * 60 + Long.parseLong(x);
            return days * 86400 + t;
        } catch (Exception e) {
            return -1;
        }
    }
}
