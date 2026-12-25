package com.mihir.tvhome;

import android.content.ComponentName;
import android.content.SharedPreferences;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Holding this listener lets the launcher read media sessions. While the service lives it also remembers what was
 * watched (title, position, duration) so the home screen can show "continue watching" with a progress bar.
 */
public class NowService extends NotificationListenerService {
    private static final long MIN_DURATION_MS = 10 * 60 * 1000;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final List<MediaController> tracked = new ArrayList<>();
    private final List<MediaController.Callback> callbacks = new ArrayList<>();
    private MediaSessionManager msm;
    private SleepTrim sleep; // Sony only: MenuService, its usual home, is off there

    private final MediaSessionManager.OnActiveSessionsChangedListener listener = this::refresh;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            for (MediaController mc : new ArrayList<>(tracked)) save(mc);
            h.postDelayed(this, 20000);
        }
    };

    @Override
    public void onListenerConnected() {
        if (MainActivity.SONY && sleep == null) sleep = new SleepTrim(this);
        try {
            msm = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            ComponentName me = new ComponentName(this, NowService.class);
            msm.addOnActiveSessionsChangedListener(listener, me, h);
            refresh(msm.getActiveSessions(me));
            h.removeCallbacks(tick);
            h.postDelayed(tick, 20000);
        } catch (Throwable ignored) { }
    }

    @Override
    public void onListenerDisconnected() {
        if (sleep != null) { sleep.stop(); sleep = null; }
        try { if (msm != null) msm.removeOnActiveSessionsChangedListener(listener); } catch (Throwable ignored) { }
        h.removeCallbacks(tick);
        for (int i = 0; i < tracked.size(); i++) tracked.get(i).unregisterCallback(callbacks.get(i));
        tracked.clear(); callbacks.clear();
    }

    private void refresh(List<MediaController> list) {
        if (list == null) return;
        for (final MediaController mc : list) {
            boolean known = false;
            for (MediaController t : tracked) if (t.getSessionToken().equals(mc.getSessionToken())) known = true;
            if (known) continue;
            MediaController.Callback cb = new MediaController.Callback() {
                @Override public void onPlaybackStateChanged(PlaybackState s) { save(mc); }
                @Override public void onMetadataChanged(MediaMetadata m) { save(mc); }
            };
            mc.registerCallback(cb, h);
            tracked.add(mc); callbacks.add(cb);
            save(mc);
        }
    }

    private void save(MediaController mc) {
        try {
            PlaybackState st = mc.getPlaybackState();
            MediaMetadata md = mc.getMetadata();
            if (st == null) return;
            long dur = md == null ? 0 : md.getLong(MediaMetadata.METADATA_KEY_DURATION);
            CharSequence title = md == null ? null : md.getText(MediaMetadata.METADATA_KEY_TITLE);
            boolean noMeta = false;
            if (title == null) {
                // Apps like Netflix publish only position. Look for a title anywhere else, else keep a title-less entry.
                title = mc.getQueueTitle();
                android.os.Bundle[] bs = {mc.getExtras(), st.getExtras()};
                StringBuilder dbg = new StringBuilder();
                for (android.os.Bundle b : bs) if (b != null) for (String k : b.keySet()) {
                    Object v = b.get(k); dbg.append(k).append('=').append(String.valueOf(v)).append("; ");
                    if (title == null && v instanceof CharSequence && k.toLowerCase(java.util.Locale.ROOT).contains("title")) title = (CharSequence) v;
                }
                android.util.Log.i("TVWatch", "nometa " + mc.getPackageName() + " q=" + mc.getQueueTitle() + " extras: " + dbg);
                if (title == null) { title = "\u0001"; noMeta = true; }
                if (md == null) noMeta = true;
            }
            if (!noMeta && dur < MIN_DURATION_MS) return;
            if (noMeta && st.getPosition() < 60_000) return;
            int state = st.getState();
            if (state != PlaybackState.STATE_PLAYING && state != PlaybackState.STATE_PAUSED && state != PlaybackState.STATE_STOPPED) return;
            long pos = st.getPosition();
            if (state == PlaybackState.STATE_PLAYING)
                pos += (long) ((SystemClock.elapsedRealtime() - st.getLastPositionUpdateTime()) * st.getPlaybackSpeed());
            if (pos < 0) pos = 0;
            if (dur > 0 && pos > dur) pos = dur;
            String pkg = mc.getPackageName(), t = title.toString();
            SharedPreferences sp = getSharedPreferences("watch", MODE_PRIVATE);
            JSONArray old = new JSONArray(sp.getString("items", "[]"));
            JSONArray out = new JSONArray();
            JSONObject me = new JSONObject();
            long ts = System.currentTimeMillis();
            if (state != PlaybackState.STATE_PLAYING) {
                // A paused/stopped session must not jump to the front of the list on every tick.
                for (int i = 0; i < old.length(); i++) {
                    JSONObject o = old.getJSONObject(i);
                    if (o.getString("pkg").equals(pkg) && o.getString("title").equals(t)) { ts = o.optLong("ts", ts); break; }
                }
            }
            me.put("pkg", pkg).put("title", t).put("pos", pos).put("dur", dur).put("ts", ts);
            List<JSONObject> rest = new ArrayList<>();
            for (int i = 0; i < old.length(); i++) {
                JSONObject o = old.getJSONObject(i);
                if (o.getString("pkg").equals(pkg) && (o.getString("title").equals(t) || (dur > 0 && Math.abs(o.optLong("dur") - dur) < 3000))) continue;
                rest.add(o);
            }
            rest.add(me);
            java.util.Collections.sort(rest, (a, b) -> Long.compare(b.optLong("ts"), a.optLong("ts")));
            for (int i = 0; i < rest.size() && out.length() < 10; i++) out.put(rest.get(i));
            sp.edit().putString("items", out.toString()).apply();
            if (md != null) saveArt(md, pkg, t);
            if (!noMeta && state == PlaybackState.STATE_PLAYING) capture(pkg, t);
        } catch (Throwable ignored) { }
    }

    /** Keep a thumbnail of what was watched (poster/still from the session metadata) for the "continue watching" row. */
    static String artKey(String pkg, String title) { return Integer.toHexString((pkg + "|" + title).hashCode()) + ".jpg"; }

    // ---- Watch Next memory: apps such as HBO Max drop a title from the system list once it is finished, and with it the only
    // source of its poster, description and link. So keep a copy while it is still there.

    /** One row of the system Watch Next list. */
    static JSONObject wnItem(android.database.Cursor c) throws org.json.JSONException {
        long ts = c.getLong(c.getColumnIndex("last_engagement_time_utc_millis"));
        String art = col(c, "thumbnail_uri"), desc = col(c, "long_description");
        return new JSONObject().put("pkg", col(c, "package_name")).put("title", col(c, "title")).put("ep", col(c, "episode_title"))
                .put("type", c.getInt(c.getColumnIndex("watch_next_type")))
                .put("pos", c.getLong(c.getColumnIndex("last_playback_position_millis")))
                .put("dur", c.getLong(c.getColumnIndex("duration_millis")))
                .put("ts", ts > 0 ? ts : 1).put("wn", true)
                .put("art", art != null ? art : col(c, "poster_art_uri"))
                .put("intent", col(c, "intent_uri"))
                .put("desc", desc != null ? desc : col(c, "short_description"))
                .put("season", col(c, "season_display_number")).put("epno", col(c, "episode_display_number"))
                .put("year", col(c, "release_date")).put("genre", col(c, "genre")).put("rating", col(c, "content_rating"));
    }

    private static String col(android.database.Cursor c, String n) {
        int i = c.getColumnIndex(n);
        String v = i < 0 || c.isNull(i) ? null : c.getString(i);
        return v == null || v.isEmpty() ? null : v;
    }

    /** Does a player session title mean this Watch Next entry? Players give the film's or the episode's name. */
    static boolean sameTitle(String session, JSONObject w) {
        String t = w.optString("title"), ep = w.optString("ep");
        return session.startsWith(t) || t.startsWith(session) || (!ep.isEmpty() && ep.equalsIgnoreCase(session));
    }

    static synchronized void remember(android.content.Context ctx, List<JSONObject> items) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences("wnseen", MODE_PRIVATE);
            JSONArray old = new JSONArray(sp.getString("items", "[]"));
            java.util.Map<String, JSONObject> all = new java.util.LinkedHashMap<>();
            for (int i = 0; i < old.length(); i++) all.put(seenKey(old.getJSONObject(i)), old.getJSONObject(i));
            for (JSONObject o : items) all.put(seenKey(o), o);
            List<JSONObject> l = new ArrayList<>(all.values());
            java.util.Collections.sort(l, (a, b) -> Long.compare(b.optLong("ts"), a.optLong("ts")));
            sp.edit().putString("items", new JSONArray(l.subList(0, Math.min(80, l.size()))).toString()).apply();
        } catch (Throwable ignored) { }
    }

    private static String seenKey(JSONObject o) { return o.optString("pkg") + "|" + o.optString("title") + "|" + o.optString("ep"); }

    private String captured;
    private boolean capturing;

    /** While something plays, copy its Watch Next entry and poster (retried with every progress save until the app publishes it). */
    private void capture(final String pkg, final String title) {
        if (capturing || (pkg + "|" + title).equals(captured)) return;
        capturing = true;
        new Thread(() -> {
            boolean ok = false;
            try (android.database.Cursor c = getContentResolver().query(android.media.tv.TvContract.WatchNextPrograms.CONTENT_URI, null, null, null, null)) {
                while (c != null && !ok && c.moveToNext()) {
                    if (!pkg.equals(col(c, "package_name")) || col(c, "title") == null) continue;
                    JSONObject o = wnItem(c);
                    if (!sameTitle(title, o)) continue;
                    remember(this, java.util.Collections.singletonList(o));
                    ok = poster(this, o);
                    android.util.Log.i("TVWatch", "captured " + o.optString("title") + " poster=" + ok);
                }
            } catch (Throwable e) { android.util.Log.w("TVWatch", "capture " + e); }
            final boolean done = ok;
            h.post(() -> { capturing = false; if (done) captured = pkg + "|" + title; });
        }).start();
    }

    /** Downloads an entry's poster into the watchart cache (640x360, centre-cropped) unless it is there already. */
    static boolean poster(android.content.Context ctx, JSONObject o) {
        String art = o.optString("art");
        java.io.File dir = new java.io.File(ctx.getFilesDir(), "watchart"); dir.mkdirs();
        java.io.File af = new java.io.File(dir, artKey(o.optString("pkg"), o.optString("title")));
        if (af.length() > 0) return true;
        if (art.isEmpty()) return false;
        java.io.File tmp = new java.io.File(dir, af.getName() + "." + Thread.currentThread().getId());
        try {
            art = art.replace("%7BresolutionXY%7D", "640x360").replace("{resolutionXY}", "640x360");
            java.net.HttpURLConnection hc = (java.net.HttpURLConnection) new java.net.URL(art).openConnection();
            hc.setConnectTimeout(8000); hc.setReadTimeout(12000); hc.setRequestProperty("User-Agent", "Mozilla/5.0");
            android.graphics.Bitmap bm;
            try (java.io.InputStream in = hc.getInputStream()) { bm = android.graphics.BitmapFactory.decodeStream(in); }
            if (bm == null) return false;
            android.graphics.Bitmap card = android.graphics.Bitmap.createBitmap(640, 360, android.graphics.Bitmap.Config.ARGB_8888);
            float sc = Math.max(640f / bm.getWidth(), 360f / bm.getHeight()), w = bm.getWidth() * sc, hh = bm.getHeight() * sc;
            new android.graphics.Canvas(card).drawBitmap(bm, null, new android.graphics.RectF((640 - w) / 2, (360 - hh) / 2, (640 + w) / 2, (360 + hh) / 2),
                    new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
            try (java.io.FileOutputStream fo = new java.io.FileOutputStream(tmp)) { card.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, fo); }
            return tmp.renameTo(af);
        } catch (Throwable e) { tmp.delete(); android.util.Log.w("TVWatch", "poster " + o.optString("title") + ": " + e); return false; }
    }

    private void saveArt(MediaMetadata md, String pkg, String title) {
        final java.io.File dir = new java.io.File(getFilesDir(), "watchart");
        final java.io.File out = new java.io.File(dir, artKey(pkg, title));
        if (out.exists()) return;
        android.graphics.Bitmap bm = null;
        for (String k : new String[]{MediaMetadata.METADATA_KEY_ART, MediaMetadata.METADATA_KEY_ALBUM_ART, MediaMetadata.METADATA_KEY_DISPLAY_ICON}) {
            try { bm = md.getBitmap(k); } catch (Throwable ignored) { }
            if (bm != null) break;
        }
        String uri = null;
        if (bm == null) for (String k : new String[]{MediaMetadata.METADATA_KEY_ART_URI, MediaMetadata.METADATA_KEY_ALBUM_ART_URI, MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI}) {
            uri = md.getString(k);
            if (uri != null) break;
        }
        final android.graphics.Bitmap fbm = bm;
        final String furi = uri;
        if (fbm == null && furi == null) return;
        new Thread(() -> {
            try {
                dir.mkdirs();
                android.graphics.Bitmap b = fbm;
                if (b == null) {
                    if (furi.startsWith("http")) {
                        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(furi).openConnection();
                        c.setConnectTimeout(8000); c.setReadTimeout(10000);
                        try (java.io.InputStream in = c.getInputStream()) { b = android.graphics.BitmapFactory.decodeStream(in); }
                    } else {
                        try (java.io.InputStream in = getContentResolver().openInputStream(android.net.Uri.parse(furi))) { b = android.graphics.BitmapFactory.decodeStream(in); }
                    }
                }
                if (b == null) return;
                float sc = Math.min(1f, 640f / b.getWidth());
                android.graphics.Bitmap s2 = android.graphics.Bitmap.createScaledBitmap(b, Math.max(1, (int) (b.getWidth() * sc)), Math.max(1, (int) (b.getHeight() * sc)), true);
                try (java.io.FileOutputStream fo = new java.io.FileOutputStream(out)) { s2.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, fo); }
            } catch (Throwable ignored) { }
        }).start();
    }
}
