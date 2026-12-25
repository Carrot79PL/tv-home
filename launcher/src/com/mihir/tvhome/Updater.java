package com.mihir.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** The update screen: what is being installed and which step it is at.
 *  The work is done by a shell script started through the TV's own adbd. It outlives the launcher, which Android kills when it
 *  replaces it; the script writes its steps to update.log and the new launcher picks the screen up from there. */
final class Updater extends FrameLayout {
    static final String K_FROM = "updfrom", K_TO = "updto", K_AGAIN = "updagain";
    /** True while an update runs: nothing may be cleaned up or put to sleep meanwhile. */
    static volatile boolean active;

    private static final int CHECK = 1, COPY = 2, INSTALL = 3, TUNE = 4, READY = 5;
    private static final String[] STEPS = {"Pobranie nowej wersji", "Sprawdzenie pliku i podpisu", "Kopiowanie do systemu", "Instalowanie", "Przyspieszanie po instalacji"};
    private static final int WAIT = 0, RUN = 1, DONE = 2, FAIL = 3;
    private static final int GREEN = 0xFF5BD98A, RED = 0xFFFF7A70;

    private final Sheet.Skin skin;
    private final String from, to;
    private final boolean again; // the installed version once more, from its own file
    private final Runnable onClose;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Mark[] marks = new Mark[STEPS.length];
    private final TextView[] names = new TextView[STEPS.length], notes = new TextView[STEPS.length];
    private final List<Mark> partMarks = new ArrayList<>();
    private final LinearLayout parts;
    private final TextView title, foot;
    private final Bar bar;
    private int step = -1;
    private long stepSince;
    private boolean ended, failed, gone;

    static File apk(Context c) { return new File(c.getExternalFilesDir(null), "update.apk"); }
    private static File log(Context c) { return new File(c.getExternalFilesDir(null), "update.log"); }
    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("home", Context.MODE_PRIVATE); }

    /** After a restart: is there an update to go on showing? Clears what an interrupted one left behind. */
    static boolean pending(Context c, String mine) {
        String to = prefs(c).getString(K_TO, "");
        if (to.isEmpty()) return false;
        File l = log(c);
        if (l.exists() && System.currentTimeMillis() - l.lastModified() < 180_000) return true;
        forget(c);
        return false;
    }

    private static void forget(Context c) {
        prefs(c).edit().remove(K_FROM).remove(K_TO).remove(K_AGAIN).commit();
        log(c).delete();
    }

    Updater(Context c, Sheet.Skin skin, String from, String to, boolean again, Runnable onClose) {
        super(c);
        this.skin = skin; this.from = from; this.to = to; this.again = again; this.onClose = onClose;
        setBackgroundColor(0xB3000000);
        setClickable(true);
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(30), dp(24), dp(30), dp(22));
        box.setBackground(new Sheet.Glass(box, skin.glass(), dp(Sheet.RADIUS)));
        Looks.Rim.on(box, dp(Sheet.RADIUS));
        box.setClipToOutline(true);
        box.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(Sheet.RADIUS)); }
        });
        title = skin.text(24, "sans-serif-light", Color.WHITE);
        title.setText(heading());
        box.addView(title);
        TextView ver = skin.text(14, "sans-serif", 0xB3FFFFFF);
        ver.setText(again ? "TV Home " + to + "  ·  ustawienia i dock zostają" : "TV Home " + from + "  →  " + to);
        ver.setPadding(0, dp(3), 0, 0);
        box.addView(ver);
        bar = new Bar(c);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, dp(6));
        bl.topMargin = dp(16); bl.bottomMargin = dp(18);
        box.addView(bar, bl);

        LinearLayout cols = new LinearLayout(c);
        LinearLayout left = column(c, "PRZEBIEG");
        for (int i = 0; i < STEPS.length; i++) {
            marks[i] = new Mark(c);
            names[i] = skin.text(15, "sans-serif", 0x80FFFFFF);
            notes[i] = skin.text(12, "sans-serif", 0x99FFFFFF);
            names[i].setText(i == 0 && again ? "Przygotowanie pliku" : STEPS[i]);
            left.addView(row(c, marks[i], names[i], notes[i]));
        }
        cols.addView(left, new LinearLayout.LayoutParams(0, -2, 1.08f));
        parts = column(c, "SKŁADNIKI");
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(0, -2, 1f);
        rl.leftMargin = dp(34);
        cols.addView(parts, rl);
        box.addView(cols);

        foot = skin.text(13, "sans-serif-medium", 0xCCFFFFFF);
        foot.setText("Nie odłączaj telewizora od prądu. Jeśli go teraz wyłączysz pilotem, sam się włączy i dokończy instalację.");
        foot.setPadding(0, dp(16), 0, 0);
        box.addView(foot);
        addView(box, new LayoutParams(dp(720), -2, Gravity.CENTER));
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private LinearLayout column(Context c, String head) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        TextView t = skin.text(11, "sans-serif-medium", 0x99FFFFFF);
        t.setLetterSpacing(0.16f);
        t.setText(head);
        t.setPadding(0, 0, 0, dp(6));
        l.addView(t);
        return l;
    }

    private LinearLayout row(Context c, Mark m, TextView name, TextView note) {
        LinearLayout r = new LinearLayout(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(dp(18), dp(18));
        ml.rightMargin = dp(12);
        r.addView(m, ml);
        name.setSingleLine(true);
        r.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
        note.setSingleLine(true);
        r.addView(note);
        r.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(33)));
        return r;
    }

    // ---- the run

    private String heading() { return again ? "Ponowna instalacja" : "Aktualizacja launchera"; }
    private File file() { return again ? new File(getContext().getApplicationInfo().sourceDir) : apk(getContext()); }

    void begin() {
        active = true;
        failed = ended = false;
        title.setText(heading());
        prefs(getContext()).edit().putString(K_FROM, from).putString(K_TO, to).putBoolean(K_AGAIN, again).commit();
        log(getContext()).delete();
        File f = file();
        notes[0].setText(mb(f.length()));
        go(CHECK);
        new Thread(() -> {
            try {
                final LinkedHashMap<String, long[]> p = compare(getContext().getApplicationInfo().sourceDir, f.getPath());
                h.post(() -> showParts(p, false));
                String bad = verify(getContext(), f);
                if (bad != null) { h.post(() -> fail(bad)); return; }
                SystemClock.sleep(500);
                h.post(() -> { notes[CHECK].setText("podpis zgodny"); go(COPY); h.postDelayed(poll, 300); });
                AdbSelf.shell(getContext().getFilesDir(), script(f, log(getContext())), m -> h.post(() -> notes[COPY].setText("czeka na zgodę")));
                h.postDelayed(() -> { if (!ended && step == COPY && log(getContext()).length() == 0) fail("Instalacja nie ruszyła. Zostaje dotychczasowa wersja."); }, 6000);
            } catch (Throwable t) {
                android.util.Log.w("TVUpdate", "install failed", t);
                h.post(() -> { if (step <= COPY) fail("Telewizor nie przyjął polecenia. Sprawdź, czy w opcjach programisty jest włączone debugowanie."); });
            }
        }, "Updater").start();
    }

    /** The new launcher (or a restarted old one) goes on where the previous screen ended. */
    void resume(String mine) {
        active = true;
        File f = file();
        if (f.exists()) notes[0].setText(mb(f.length()));
        notes[CHECK].setText("podpis zgodny");
        final boolean fresh = mine.equals(to) && (!again || read(getContext()).contains("ok"));
        go(fresh ? TUNE : INSTALL);
        new Thread(() -> {
            try {
                final LinkedHashMap<String, long[]> p = compare(null, getContext().getApplicationInfo().sourceDir);
                h.post(() -> showParts(p, fresh));
            } catch (Throwable ignored) { }
        }).start();
        h.post(poll);
    }

    /** Runs as the shell user, detached from this process. While it works, a TV switched off is woken up again. */
    private static String script(File apk, File log) {
        return "setsid nohup sh -c '"
                + "A=\"" + apk.getPath() + "\"; L=\"" + log.getPath() + "\"; T=/data/local/tmp/tvhome-update.apk; "
                + "say() { echo \"$1\" >> \"$L\"; }; say copy; touch $T.on; "
                + "( i=0; while [ -f $T.on ] && [ $i -lt 150 ]; do dumpsys power | grep -q mWakefulness=Awake || input keyevent 224; i=$((i+1)); sleep 1; done ) & "
                + "if cat \"$A\" > $T; then say install; R=$(pm install --user 0 -r -g $T 2>&1); else R=\"copy failed\"; fi; rm -f $T; "
                + "case \"$R\" in *Success*) say ok; am start -n com.mihir.tvhome/.MainActivity; cmd package compile -m speed -f com.mihir.tvhome; say done;; "
                + "*) say \"fail $(echo \"$R\" | tr \"\\n\" \" \" | cut -c1-300)\";; esac; rm -f $T.on"
                + "' >/dev/null 2>&1 </dev/null & sleep 1"; // adbd kills what has not detached yet when the shell ends
    }

    private static String read(Context c) {
        try { return new String(java.nio.file.Files.readAllBytes(log(c).toPath()), StandardCharsets.UTF_8); } catch (Exception e) { return ""; }
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (ended || gone) return;
            String s = read(getContext());
            int at = s.indexOf("fail ");
            if (at >= 0) { fail(explain(s.substring(at + 5).trim())); return; }
            if (s.contains("done")) { ready(); return; }
            if (s.contains("ok")) go(TUNE); else if (s.contains("install")) go(INSTALL);
            long inStep = SystemClock.uptimeMillis() - stepSince;
            if (step == TUNE && inStep > 60_000) { ready(); return; } // installed; only the tuning did not report back
            if (inStep > 120_000) { fail("Telewizor nie odpowiada od 2 minut. Zostaje dotychczasowa wersja."); return; }
            h.postDelayed(this, 350);
        }
    };

    private void go(int s) {
        if (s <= step && !failed) return;
        step = s;
        stepSince = SystemClock.uptimeMillis();
        for (int i = 0; i < STEPS.length; i++) {
            marks[i].set(i < s ? DONE : i == s ? RUN : WAIT);
            names[i].setTextColor(i <= s ? Color.WHITE : 0x80FFFFFF);
        }
        if (s > INSTALL) for (Mark m : partMarks) m.set(DONE);
        else if (s == INSTALL) for (Mark m : partMarks) m.set(RUN);
        bar.to(s / (float) STEPS.length);
    }

    private void ready() {
        if (ended) return;
        go(READY);
        ended = true; active = false;
        forget(getContext());
        if (!again) apk(getContext()).delete();
        title.setText(again ? "Gotowe. Wersja " + to + " jest zainstalowana od nowa" : "Gotowe. Masz wersję " + to);
        foot.setText("OK zamyka to okno");
        h.postDelayed(this::close, 12_000);
    }

    private void fail(String why) {
        if (ended) return;
        ended = failed = true; active = false;
        int at = Math.max(0, Math.min(step, STEPS.length - 1));
        marks[at].set(FAIL);
        for (Mark m : partMarks) m.set(WAIT);
        forget(getContext());
        title.setText(again ? "Ponowna instalacja się nie udała" : "Aktualizacja się nie udała");
        foot.setText(why + "\nOK: spróbuj ponownie   ·   WSTECZ: zamknij");
        bar.fail();
    }

    private void close() {
        if (gone) return;
        gone = true;
        h.removeCallbacksAndMessages(null);
        onClose.run();
    }

    /** Every key ends here while the screen is up. */
    boolean key(KeyEvent e) {
        if (!ended || e.getAction() != KeyEvent.ACTION_UP) return true;
        int k = e.getKeyCode();
        boolean ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER;
        if (ok && failed && file().exists()) {
            foot.setText("Nie odłączaj telewizora od prądu.");
            bar.reset(); step = -1;
            begin();
        } else if (ok || k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) close();
        return true;
    }

    boolean running() { return !ended; }

    // ---- what is in the file

    private static String verify(Context c, File f) {
        PackageManager pm = c.getPackageManager();
        PackageInfo n = pm.getPackageArchiveInfo(f.getPath(), PackageManager.GET_SIGNATURES);
        if (n == null) { if (f.equals(apk(c))) f.delete(); return "Pobrany plik był uszkodzony i został usunięty. Sprawdź aktualizacje jeszcze raz."; }
        if (!c.getPackageName().equals(n.packageName)) return "To nie jest plik tego launchera.";
        try {
            PackageInfo o = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES);
            if (n.versionCode < o.versionCode) return "Pobrana wersja jest starsza od zainstalowanej.";
            if (n.signatures != null && n.signatures.length > 0 && !java.util.Arrays.equals(n.signatures, o.signatures))
                return "Plik ma inny podpis niż ten launcher, więc nie został zainstalowany.";
        } catch (PackageManager.NameNotFoundException ignored) { }
        return null;
    }

    private static String partOf(String n) {
        if (n.endsWith(".dex")) return "Program";
        if (n.startsWith("assets/wallpapers")) return "Tapety";
        if (n.startsWith("assets/fonts")) return "Czcionki";
        if (n.equals("AndroidManifest.xml")) return "Uprawnienia i usługi";
        if (n.startsWith("META-INF")) return null; // the signature, already shown as a step
        return "Ikony i grafika";
    }

    /** Parts of the new file: {bytes, files, 1 if anything in it differs from the old file}. */
    private static LinkedHashMap<String, long[]> compare(String oldApk, String newApk) throws java.io.IOException {
        LinkedHashMap<String, long[]> r = new LinkedHashMap<>();
        for (String k : new String[]{"Program", "Ikony i grafika", "Czcionki", "Tapety", "Uprawnienia i usługi"}) r.put(k, new long[3]);
        Map<String, Long> was = new java.util.HashMap<>();
        if (oldApk != null) try (ZipFile z = new ZipFile(oldApk)) {
            for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) { ZipEntry x = e.nextElement(); was.put(x.getName(), x.getCrc()); }
        }
        try (ZipFile z = new ZipFile(newApk)) {
            for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) {
                ZipEntry x = e.nextElement();
                String k = x.isDirectory() ? null : partOf(x.getName());
                if (k == null) continue;
                long[] v = r.get(k);
                v[0] += x.getSize(); v[1]++;
                Long crc = was.get(x.getName());
                if (oldApk != null && (crc == null || crc != x.getCrc())) v[2] = 1;
            }
        }
        return r;
    }

    private void showParts(LinkedHashMap<String, long[]> p, boolean installed) {
        while (parts.getChildCount() > 1) parts.removeViewAt(1);
        partMarks.clear();
        SharedPreferences sp = prefs(getContext());
        StringBuilder changed = new StringBuilder();
        String known = sp.getString("updparts", "");
        boolean first = step < TUNE && !installed && active && log(getContext()).length() == 0;
        for (Map.Entry<String, long[]> e : p.entrySet()) {
            long[] v = e.getValue();
            if (v[1] == 0) continue;
            boolean ch = again || (first ? v[2] == 1 : known.contains(e.getKey()));
            if (ch) changed.append(e.getKey()).append(';');
            Mark m = new Mark(getContext());
            m.set(installed || step > INSTALL ? DONE : step == INSTALL ? RUN : WAIT);
            partMarks.add(m);
            TextView n = skin.text(15, "sans-serif", ch ? Color.WHITE : 0xA6FFFFFF), t = skin.text(12, "sans-serif", ch ? GREEN : 0x80FFFFFF);
            n.setText(e.getKey());
            t.setText((again ? "od nowa  ·  " : ch ? "nowe  ·  " : "bez zmian  ·  ") + mb(v[0]));
            parts.addView(row(getContext(), m, n, t));
        }
        if (first) sp.edit().putString("updparts", changed.toString()).commit();
    }

    private static String mb(long b) {
        return b >= 1_000_000 ? String.format(new Locale("pl"), "%.1f MB", b / 1e6) : Math.max(1, b / 1000) + " kB";
    }

    private static String explain(String r) {
        android.util.Log.w("TVUpdate", "pm: " + r);
        if (r.contains("INSUFFICIENT_STORAGE") || r.contains("No space") || r.contains("copy failed")) return "Za mało wolnego miejsca w pamięci telewizora.";
        if (r.contains("UPDATE_INCOMPATIBLE") || r.contains("SIGNATURE")) return "Plik ma inny podpis niż zainstalowany launcher.";
        if (r.contains("VERSION_DOWNGRADE")) return "Zainstalowana wersja jest nowsza od pobranej.";
        return "System odmówił instalacji: " + (r.length() > 110 ? r.substring(0, 110) + "…" : r);
    }

    // ---- drawing

    /** Empty ring, turning arc, green tick or red cross. */
    private static final class Mark extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final Path path = new Path();
        private int s = WAIT;
        Mark(Context c) { super(c); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND); }
        void set(int state) { if (s != state) { s = state; invalidate(); } }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), t = w / 10f;
            r.set(t, t, w - t, w - t);
            p.setStrokeWidth(t);
            p.setStyle(Paint.Style.STROKE);
            if (s == WAIT || s == RUN) { p.setColor(0x40FFFFFF); c.drawOval(r, p); }
            if (s == RUN) {
                p.setColor(Color.WHITE);
                c.drawArc(r, (SystemClock.uptimeMillis() % 1100) * 360f / 1100f, 90, false, p);
                postInvalidateDelayed(MainActivity.SONY ? 50 : 16);
            }
            if (s == DONE || s == FAIL) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(s == DONE ? GREEN : RED);
                c.drawOval(r, p);
                p.setStyle(Paint.Style.STROKE);
                p.setColor(0xFF10241A);
                p.setStrokeWidth(t * 1.1f);
                path.reset();
                if (s == DONE) { path.moveTo(w * .31f, w * .52f); path.lineTo(w * .45f, w * .65f); path.lineTo(w * .70f, w * .37f); }
                else { path.moveTo(w * .36f, w * .36f); path.lineTo(w * .64f, w * .64f); path.moveTo(w * .64f, w * .36f); path.lineTo(w * .36f, w * .64f); }
                c.drawPath(path, p);
            }
        }
    }

    private static final class Bar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float shown;
        private int color = Color.WHITE;
        private android.animation.ValueAnimator a;
        Bar(Context c) { super(c); }
        void to(float v) {
            if (a != null) a.cancel();
            if (v >= 1f) color = GREEN;
            a = android.animation.ValueAnimator.ofFloat(shown, v).setDuration(500);
            a.addUpdateListener(x -> { shown = (float) x.getAnimatedValue(); invalidate(); });
            a.start();
        }
        void fail() { color = RED; invalidate(); }
        void reset() { color = Color.WHITE; shown = 0; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float h = getHeight(), w = getWidth();
            p.setColor(0x33FFFFFF); c.drawRoundRect(0, 0, w, h, h / 2, h / 2, p);
            if (shown > 0) { p.setColor(color); c.drawRoundRect(0, 0, Math.max(h, w * shown), h, h / 2, h / 2, p); }
        }
    }
}
