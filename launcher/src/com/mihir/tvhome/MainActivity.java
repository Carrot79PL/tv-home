package com.mihir.tvhome;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.animation.ObjectAnimator;
import android.view.animation.LinearInterpolator;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Apple TV style home screen: clock top-left, pills top-right, the focused dock app's name over an
 * ambient glow, a dock of pinned apps, and every other app in a grid that scrolls up on Down.
 * Plain framework views only (no AndroidX), no network, no background work.
 */
public class MainActivity extends Activity implements Looks.Lit {

    // Dock, hidden apps, Live TV and grid width come from res/values/config.xml.
    private String[] dockApps;
    private List<String> dockList;
    private final Set<String> hidden = new HashSet<>();
    private String liveTvPkg, inputPickerPkg;
    private int cols;

    static final class App {
        String sub, row;
        float progress = -1f;
        String group = "Narzędzia";
        String pkg, label;
        ComponentName component;
        String artKey; // cache key of the picture; decoded only while the tile is on (or near) the screen
        java.util.function.Supplier<Drawable> artSrc; // runs on the art threads
        Intent intent; // set for non-app tiles (TV inputs) and Watch Next deep links
        String wnTitle; // Watch Next title (for hiding)
        String desc, meta, title0; // description panel (hero tile)
        String sub2; // short second line under a tile (sub is the long version)
        boolean hero;
        boolean isBanner;
        int color;
    }

    private final Map<String, Integer> colorCache = new java.util.concurrent.ConcurrentHashMap<>();
    private final List<View> dockCards = new ArrayList<>();
    private final List<View> gridCards = new ArrayList<>();
    private final List<List<View>> gridRows = new ArrayList<>();
    static final String[] GROUPS = {"Streaming", "Gry", "Narzędzia"};
    static final int[] OLD_ACCENTS = {0xFFFFFFFF, 0xFF0A84FF, 0xFF30D158, 0xFFFF375F, 0xFFFF9F0A, 0xFFBF5AF2};
    static final int[] ACCENTS = {0xFFFFFFFF, 0xFFFF453A, 0xFFFF9F0A, 0xFFFFD60A, 0xFFD2B48C, 0xFF30D158, 0xFF63E6BE,
            0xFF64D2FF, 0xFF0A84FF, 0xFF5E5CE6, 0xFFBF5AF2, 0xFFFF375F};
    static final String[] CLOCK_NAMES = {"Cienki", "Lekki", "Duży cienki", "Pogrubiony", "Dwukolorowy", "Pionowy", "Analogowy", "Słowny"};
    static final String[] CITIES = {"Wyłączona", "Warszawa", "Kraków", "Gdańsk", "Wrocław", "Poznań", "Łódź", "Katowice", "Szczecin", "Lublin", "Świecie"};
    static final double[][] CITY_XY = {{0, 0}, {52.23, 21.01}, {50.06, 19.94}, {54.35, 18.65}, {51.11, 17.04}, {52.41, 16.93}, {51.76, 19.46}, {50.26, 19.02}, {53.43, 14.55}, {51.25, 22.57}, {53.41, 18.44}};
    private int cityIdx = 10;
    /** User-typed city (index CITIES.length), geocoded with Open-Meteo. */
    private String customCity = "";
    private double customLat, customLon;
    private boolean hasCustomCity() { return !customCity.isEmpty(); }
    private String cityName(int i) { return i < CITIES.length ? CITIES[i] : customCity; }
    private double cityLat(int i) { return i < CITIES.length ? CITY_XY[i][0] : customLat; }
    private double cityLon(int i) { return i < CITIES.length ? CITY_XY[i][1] : customLon; }
    private String[] cityNames() {
        if (!hasCustomCity()) return CITIES;
        String[] a = Arrays.copyOf(CITIES, CITIES.length + 1); a[CITIES.length] = customCity; return a;
    }
    private final java.util.Set<String> userHidden = new java.util.HashSet<>();
    private String weatherText;
    private long weatherAt;
    private TextView weatherChip, nowChip;
    private String nowPkg;
    private int accentColor = 0xFFFFFFFF, clockStyle, wallPick = -1;
    private int wallMode; // 0 = zdjęcia, 2 = z internetu
    private boolean showSecs = true;
    private final Map<String, String> groupOverride = new HashMap<>();
    private int accent() { return accentColor; }
    private boolean plainAccent() { return accentColor == 0xFFFFFFFF; }
    private int switchOn() { return plainAccent() ? 0xFF34C759 : accent(); }
    /** Fill of a focused element: the accent (white by default). */
    private int focusFill() { return withAlpha(accent(), 0.98f); }
    /** Text/icon colour on top of focusFill(): dark on light accents, white on saturated ones. */
    private int focusInk() { return Color.luminance(accent()) > 0.45f ? 0xFF1C1C1E : 0xFFFFFFFF; }
    /** Soft accent for small labels; white accent keeps the old grey look. */
    private int accentSoft(int greyArgb) { return plainAccent() ? greyArgb : withAlpha(accent(), 0.92f); }
    private final List<View> pills = new ArrayList<>();

    private HomeScrollView scroll;
    private LinearLayout content, dockRow;
    private Looks.DockGlow dockGlow;
    private Looks.Light light; // null on the Sony: its edges keep the still reflection only
    @Override public Looks.Light light() { return light; }
    private final Runnable dockDark = this::dockDark;
    private void dockDark() {
        View f = menuAnchor != null ? menuAnchor : getCurrentFocus(); // with its menu open the icon stays lit
        if (!dockCards.contains(f)) dockGlow.hide(200);
    }
    private FrameLayout hero;
    private LinearLayout grid;
    private View glow;
    private WallSurface wall;
    private View tint;
    private ValueAnimator tintAnim, scrollAnim;
    private int tintColor = 0;
    private int lastDockIdx = -1;
    private View gridShade;
    private String[] wallpapers = new String[0];
    private int wallIndex = -1;
    private long wallChangedAt;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable rotateWallpaper = this::nextWallpaper;
    static final long WALLPAPER_INTERVAL_MS = 3 * 60 * 1000L;
    private View capsuleView;
    private String clockBase = "";
    private final Runnable secTick = new Runnable() {
        @Override public void run() {
            Calendar n = Calendar.getInstance();
            renderClock(n.get(Calendar.SECOND));
            handler.postDelayed(this, 1000 - n.get(Calendar.MILLISECOND) + 5);
        }
    };
    private IconDrawable wifiIcon;
    private TextView greeting, clock, ampm, date, title, wifiPill, appsLabel;
    private int glowColor = 0xFF3A3A3A;
    private ValueAnimator glowAnim;
    private int lastFocusedId = View.NO_ID;
    private String lastFocusedKey; // survives rebuilds (view ids don't)
    private final Map<View, String> cardKeys = new HashMap<>();
    private boolean firstShow = true;
    private static boolean introShown;
    private boolean introActive, resumedNow;
    private FrameLayout introLayer;
    private FrameLayout rootFrame;
    private int packageSeq;

    private final BroadcastReceiver tick = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { updateClock(); updateWifi(); }
    };
    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            // Philips' own org.droidtv.gel flips one of its components every minute: that must not rebuild 80 tiles each time.
            if (Intent.ACTION_PACKAGE_CHANGED.equals(i.getAction()) && appSig != null && appSig.equals(appSignature())) return;
            rebuildLater();
        }
    };

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        dockApps = getResources().getStringArray(R.array.dock_apps);
        String saved = getSharedPreferences("home", MODE_PRIVATE).getString("dock", null);
        android.content.SharedPreferences hp = getSharedPreferences("home", MODE_PRIVATE);
        accentColor = hp.contains("accentc") ? hp.getInt("accentc", 0xFFFFFFFF)
                : OLD_ACCENTS[Math.max(0, Math.min(OLD_ACCENTS.length - 1, hp.getInt("accent", 0)))];
        clockStyle = Math.max(0, Math.min(CLOCK_NAMES.length - 1, hp.getInt("clock", 0)));
        showSecs = hp.getBoolean("secs", true);
        wallPick = hp.getInt("wallpick", -1);
        wallMode = hp.getInt("wallmode", 0); if (wallMode == 1) wallMode = 0;
        String uh = hp.getString("hiddenapps", "");
        if (!uh.isEmpty()) userHidden.addAll(Arrays.asList(uh.split(",")));
        customCity = hp.getString("ccity", "");
        customLat = Double.longBitsToDouble(hp.getLong("ccity_lat", 0)); customLon = Double.longBitsToDouble(hp.getLong("ccity_lon", 0));
        cityIdx = Math.max(0, Math.min(CITIES.length - (hasCustomCity() ? 0 : 1), hp.getInt("city", 10)));
        for (String kv : hp.getString("groups", "").split(";")) { int e = kv.indexOf('='); if (e > 0) groupOverride.put(kv.substring(0, e), kv.substring(e + 1)); }
        dockList = new ArrayList<>(saved != null ? (saved.isEmpty() ? new ArrayList<String>() : Arrays.asList(saved.split(","))) : Arrays.asList(dockApps));
        hidden.addAll(Arrays.asList(getResources().getStringArray(R.array.hidden_apps)));
        hidden.add(getPackageName());
        liveTvPkg = SONY ? "com.sony.dtv.tvx" : getString(R.string.live_tv_package);
        inputPickerPkg = SONY ? "com.sony.dtv.tvx" : getString(R.string.input_picker_package);
        cols = getResources().getInteger(R.integer.columns);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        setContentView(buildUi());
        applyClockStyle();
        ensureMenuService();
        if ("com.mihir.tvhome.TOGGLE_CC".equals(getIntent().getAction())) handler.postDelayed(this::toggleControl, 400);
        final boolean updating = Updater.pending(this, myVersion());
        if (updating) introShown = true;
        if (!introShown) { introShown = true; playIntro(); }
        // Last known "Continue watching" and recommendations: the first frame is complete, the probe only refreshes it.
        android.content.SharedPreferences snap = getSharedPreferences("snap", MODE_PRIVATE);
        wnJson = snap.getString("wn", "[]"); recsJson = snap.getString("recs", "[]");
        buildApps();

        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pf.addDataScheme("package");
        registerReceiver(packages, pf);
        if (updating) showUpdater(hp().getString(Updater.K_TO, ""), true, hp().getBoolean(Updater.K_AGAIN, false)); else findDownloaded();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.postDelayed(this::autoCheckUpdate, 15000);
        AutoTrim.schedule(this);
        IntentFilter tf = new IntentFilter(Intent.ACTION_TIME_TICK);
        tf.addAction(Intent.ACTION_TIME_CHANGED);
        tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        tf.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        tf.addAction(WifiManager.RSSI_CHANGED_ACTION);
        tf.addAction(android.net.ConnectivityManager.CONNECTIVITY_ACTION); // cable plugged in / pulled out
        registerReceiver(tick, tf);
        updateClock();
        updateWifi();
        handler.removeCallbacks(secTick);
        handler.post(secTick);
        refreshWeather();
        nowStart();
        View last = lastFocusedId == View.NO_ID ? null : findViewById(lastFocusedId);
        if (last == null && !dockCards.isEmpty()) last = dockCards.get(0);
        if (last != null) last.requestFocus();
        // Catch installs/removals that happened while another app was in front.
        if (tilesReleased) { tilesReleased = false; afterRelease = true; buildApps(); afterRelease = false; }
        else if (getPackageManager().getChangedPackages(packageSeq) != null && !appSignature().equals(appSig)) buildApps();
        resumedNow = true;
        VoiceResults.front(true);
        kickIdle();
        if (wall != null) { gateUntilWallpaper(); if (!introActive) wall.setZooming(true); reloadWallpaper(); }
        handler.postDelayed(() -> { Thread t = new Thread(this::probeWatchNext); t.setPriority(Thread.MIN_PRIORITY); t.start(); }, introActive ? 3800 : 0);
        if (!getSharedPreferences("watch", MODE_PRIVATE).getString("items", "[]").equals(lastWatchJson)) { if (sheet == null) buildApps(); else rebuildWanted = true; }
        maybeBootLaunch();
        if (firstShow && !introActive) { firstShow = false; playEntrance(); }
        else if (!SONY && pausedAt > 0 && SystemClock.uptimeMillis() - pausedAt > 1500) {
            // Coming back from an app: the home screen settles in instead of popping.
            hero.setAlpha(0f); hero.setScaleX(1.04f); hero.setScaleY(1.04f);
            hero.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(420)
                    .setInterpolator(new DecelerateInterpolator(2f)).withLayer().start();
        }
        pausedAt = 0;
        // New photo on return if the current one has been up for the full interval.
        // (wallSrc, not wallIndex: internet photos have no index, so every single return used to decode a new 4K picture)
        if (wallSrc == null || SystemClock.elapsedRealtime() - wallChangedAt >= WALLPAPER_INTERVAL_MS) nextWallpaper();
        else scheduleWallpaper(WALLPAPER_INTERVAL_MS - (SystemClock.elapsedRealtime() - wallChangedAt));
    }

    private long pausedAt;

    @Override
    protected void onPause() {
        pausedAt = SystemClock.uptimeMillis();
        super.onPause();
        handler.removeCallbacks(rotateWallpaper);
        handler.removeCallbacks(secTick);
        nowStop();
        resumedNow = false;
        VoiceResults.front(false);
        if (wall != null) wall.setZooming(false);
        handler.removeCallbacks(goIdle);
        exitIdle(false);
        unregisterReceiver(tick);
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(packages);
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (updater != null) return;
        // Home pressed while already home: jump back to the first dock app.
        if ("com.mihir.tvhome.TOGGLE_CC".equals(intent.getAction())) { toggleControl(); return; }
        if (intent.hasExtra("wxsky")) { // test hook: preview sky variants
            dbgSky = intent.getIntExtra("wxsky", -1); dbgType = intent.getIntExtra("wxtype", -1); dbgWind = intent.getIntExtra("wxwind", 0) == 1; dbgShow = intent.getIntExtra("wxshow", 0) == 1;
            showForecast(); return;
        }
        if (intent.getBooleanExtra("tasks", false)) { openControl(); showTaskManager(); return; } // test hook
        if (intent.hasExtra("clock") || intent.hasExtra("accentc")) { // adb test hooks
            android.content.SharedPreferences.Editor ed = getSharedPreferences("home", MODE_PRIVATE).edit();
            if (intent.hasExtra("clock")) { clockStyle = Math.max(0, Math.min(CLOCK_NAMES.length - 1, intent.getIntExtra("clock", 0))); ed.putInt("clock", clockStyle); applyClockStyle(); }
            if (intent.hasExtra("accentc")) { accentColor = (int) Long.parseLong(intent.getStringExtra("accentc"), 16); ed.putInt("accentc", accentColor); applyAccent(); buildApps(); }
            ed.apply();
            if (intent.getBooleanExtra("pers", false)) { openControl(); showPersonalize(); }
            return;
        }
        if (intent.hasExtra("wallmode")) {
            wallMode = intent.getIntExtra("wallmode", 0); if (wallMode == 1) wallMode = 0; android.util.Log.i("TVNet", "wallmode=" + wallMode);
            getSharedPreferences("home", MODE_PRIVATE).edit().putInt("wallmode", wallMode).apply();
            if (wallMode == 2) fetchNetWalls(); wallIndex = -1; nextWallpaper();
            return;
        }
        closeSheet(true);
        lastFocusedKey = null; lastFocusedId = View.NO_ID;
        if (!dockCards.isEmpty()) dockCards.get(0).requestFocus();
        smoothScrollY(0);
    }

    @Override
    public void onBackPressed() {
        if (updater != null) return;
        if (sheet != null) { if (!sheet.pop()) closeSheet(true); return; }
        // Home has nowhere to go back to; Back from the grid returns to the dock.
        if (scroll.getScrollY() > 0 && !dockCards.isEmpty()) dockCards.get(0).requestFocus();
    }

    // ---------------------------------------------------------------- layout

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        rootFrame = root;
        if (!SONY) light = new Looks.Light(getResources().getDisplayMetrics().density);
        if (!SONY) root.getViewTreeObserver().addOnGlobalFocusChangeListener((was, now) -> {
            if (now == null) return;
            Looks.Lit owner = Looks.Light.origin(now, new int[2]);
            if (owner != null && owner.light() != null) owner.light().follow(now);
        });

        // Wallpaper: two stacked layers so a new photo can crossfade in over the old one.
        wall = new WallSurface();
        root.addView(wall, new FrameLayout.LayoutParams(-1, -1));
        if (wallMode == 2) fetchNetWalls();
        // Cinematic backdrop: soft colour field of the focused app, drifting slowly (Ken Burns).
        tint = new View(this);
        tint.setScaleX(1.2f);
        tint.setScaleY(1.2f);
        root.addView(tint, new FrameLayout.LayoutParams(-1, -1));
        tint.setVisibility(View.GONE); // ambient wash disabled
        // Scrim: darker at the top (clock, pills) and bottom (dock) so text stays readable.
        View scrim = new View(this);
        scrimView = scrim;
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x66000000, 0x00000000, 0x00000000, 0x33000000, 0x88000000}));
        root.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
        View vignette = new View(this);
        GradientDrawable vg = new GradientDrawable();
        vg.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        vg.setGradientRadius(getResources().getDisplayMetrics().widthPixels * 0.78f);
        vg.setGradientCenter(0.5f, 0.45f);
        vg.setColors(new int[]{0x00000000, 0x00000000, 0x00000000});
        vignette.setBackground(vg);
        root.addView(vignette, new FrameLayout.LayoutParams(-1, -1));
        vignette.setVisibility(View.GONE); // vignette disabled (original colours)
        gridShade = new View(this);
        gridShade.setBackgroundColor(0xF0101014); // replaced by the blurred photo (applyWallInfo)
        gridShade.setAlpha(0f);
        gridShade.forceHasOverlappingRendering(false); // one picture: fade it directly, without a full-screen off-screen buffer
        root.addView(gridShade, new FrameLayout.LayoutParams(-1, -1));
        try {
            wallpapers = getAssets().list("wallpapers");
        } catch (java.io.IOException ignored) { }

        glow = new View(this);
        root.addView(glow, new FrameLayout.LayoutParams(-1, -1));
        glow.setVisibility(View.GONE); // colour glow disabled
        setGlow(glowColor);

        scroll = new HomeScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setFillViewport(true);
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        // Gallery (idle) mode: after a while without input the UI fades away, leaving the picture, a clock and its title.
        LinearLayout il = new LinearLayout(this);
        il.setOrientation(LinearLayout.VERTICAL);
        il.setPadding(dp(48), 0, dp(48), dp(40));
        idleClock = new TextView(this);
        idleClock.setTextSize(44); idleClock.setTextColor(Color.WHITE);
        idleClock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        idleClock.setShadowLayer(dp(10), 0, 0, 0x80000000);
        idleCaption = new TextView(this);
        idleCaption.setTextSize(13); idleCaption.setTextColor(0xD9FFFFFF); idleCaption.setLetterSpacing(0.15f);
        idleCaption.setShadowLayer(dp(6), 0, 0, 0x99000000);
        idleDate = new TextView(this);
        idleDate.setTextSize(12); idleDate.setTextColor(0xE6FFFFFF); idleDate.setLetterSpacing(0.2f);
        idleDate.setShadowLayer(dp(6), 0, 0, 0x99000000);
        il.addView(idleClock); il.addView(idleDate); il.addView(idleCaption, llp(-2, -2, 0, dp(10), 0, 0));
        il.setAlpha(0f);
        idleLayer = il;
        root.addView(il, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START));
        scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> { onHomeScrolled(y); if (Math.abs(y - artScrollY) > dp(24)) updateArt(); });
        scroll.getViewTreeObserver().addOnGlobalLayoutListener(this::updateArt);

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        scroll.addView(content, new FrameLayout.LayoutParams(-1, -2));

        // Hero: exactly one screen tall, header on top, title + dock at the bottom.
        hero = new FrameLayout(this);
        hero.setClipChildren(false);
        int screenH = getResources().getDisplayMetrics().heightPixels;
        content.addView(hero, new LinearLayout.LayoutParams(-1, screenH));

        headerView = buildHeader();
        hero.addView(headerView, lp(-1, -2, Gravity.TOP, dp(48), dp(36), dp(48), 0));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setClipChildren(false);
        bottom.setClipToPadding(false);
        hero.addView(bottom, lp(-1, -2, Gravity.BOTTOM, dp(48), 0, dp(48), dp(30)));

        title = text(44, "sans-serif-light", Color.WHITE);
        title.setLetterSpacing(0.02f);
        title.setShadowLayer(dp(SONY ? 5 : 18), 0, 0, 0x66000000);
        title.setLayerType(View.LAYER_TYPE_HARDWARE, null); // blurred shadow rendered once per name, fades are just layer alpha
        title.setSingleLine(true);
        bottom.addView(title, new LinearLayout.LayoutParams(-2, -2));
        ((LinearLayout.LayoutParams) title.getLayoutParams()).setMargins(dp(8), 0, 0, dp(14));

        dockRow = new LinearLayout(this);
        dockRow.setOrientation(LinearLayout.HORIZONTAL);
        dockRow.setGravity(Gravity.CENTER);
        dockRow.setClipChildren(false);
        dockRow.setClipToPadding(false);
        dockRow.setPadding(dp(12), dp(22), dp(12), dp(22));
        GradientDrawable band = new GradientDrawable();
        band.setCornerRadius(dp(26));
        band.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
        band.setColors(new int[]{0x36FFFFFF, 0x14FFFFFF});
        band.setStroke(dp(1), 0x2EFFFFFF);
        dockGlow = new Looks.DockGlow(1.2f, dp(7) / 10f);
        dockRow.setBackground(new android.graphics.drawable.LayerDrawable(new Drawable[]{band, dockGlow}));
        Looks.Rim.on(dockRow, dp(26));
        bottom.addView(dockRow, new LinearLayout.LayoutParams(-1, -2));

        appsLabel = text(11, "sans-serif-medium", 0x99FFFFFF);
        appsLabel.setText("WSZYSTKIE APLIKACJE");
        appsLabel.setLetterSpacing(0.22f);
        content.addView(appsLabel, llp(-2, -2, dp(68), dp(8), 0, dp(18)));

        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        content.addView(grid, llp(-1, -2, dp(68), 0, dp(68), dp(72)));
        content.addView(buildFooter());
        return root;
    }

    private View buildHeader() {
        FrameLayout header = new FrameLayout(this);
        header.setClipChildren(false);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        greeting = text(10, "sans-serif-medium", 0xE6FFFFFF);
        greeting.setLetterSpacing(0.25f);
        greeting.setSingleLine(true);
        greeting.setPadding(0, 0, dp(16), 0);
        left.addView(greeting);

        LinearLayout clockRow = new LinearLayout(this);
        clockRow.setGravity(Gravity.BOTTOM);
        clock = text(60, "sans-serif-thin", Color.WHITE);
        clock.setIncludeFontPadding(false);
        clock.setFontFeatureSettings("tnum");
        clockRow.addView(clock);
        clockFace = new AnalogFace();
        clockFace.setVisibility(View.GONE);
        clockRow.addView(clockFace, new LinearLayout.LayoutParams(dp(112), dp(112)));
        ampm = text(12, "sans-serif-light", 0xCCFFFFFF);
        clockRow.addView(ampm, llp(-2, -2, dp(6), 0, 0, dp(8)));
        left.addView(clockRow, llp(-2, -2, 0, dp(2), 0, dp(2)));

        date = text(10, "sans-serif-medium", 0xE6FFFFFF);
        date.setSingleLine(true);
        date.setPadding(0, 0, dp(16), 0); // letterSpacing is not counted in the measured width
        date.setLetterSpacing(0.22f);
        left.addView(date);
        LinearLayout chips = new LinearLayout(this);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        weatherChip = chip();
        weatherChip.setFocusable(true);
        weatherChip.setClickable(true);
        weatherChip.setId(View.generateViewId());
        weatherChip.setOnClickListener(v -> showForecast());
        weatherChip.setOnFocusChangeListener((v, has) -> {
            if (v == menuAnchor) return;
            GradientDrawable g = (GradientDrawable) weatherChip.getBackground();
            g.setColor(has ? focusFill() : chipFill);
            weatherChip.setTextColor(has ? focusInk() : 0xF2FFFFFF);
            if (weatherIcon != null) weatherIcon.onLight(has && focusInk() != 0xFFFFFFFF);
            weatherChip.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f).setDuration(180).start();
            if (has && !swapping) { lastFocusedId = v.getId(); lastFocusedKey = null; smoothScrollY(0); }
        });
        nowChip = chip();
        nowChip.setFocusable(true);
        nowChip.setClickable(true);
        nowChip.setOnClickListener(v -> { if (nowPkg != null) { Intent li = getPackageManager().getLaunchIntentForPackage(nowPkg); if (li != null) launch(li); } });
        chips.addView(weatherChip, llp(-2, -2, 0, 0, dp(8), 0));
        // Focus zoom grows to the right/down from the left edge, so the chip is never cut by the screen margin.
        chips.setClipChildren(false); chips.setClipToPadding(false);
        left.setClipChildren(false); left.setClipToPadding(false);
        weatherChip.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { v.setPivotX(0); v.setPivotY(v.getHeight() / 2f); });
        nowChip.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { v.setPivotX(0); v.setPivotY(v.getHeight() / 2f); });
        chips.addView(nowChip);
        left.addView(chips, llp(-2, -2, 0, dp(12), 0, 0));
        for (TextView t : new TextView[]{greeting, clock, ampm, date}) {
            t.setShadowLayer(dp(SONY ? 4 : 10), 0, dp(1), 0xB3000000);
            if (SONY) t.setLayerType(View.LAYER_TYPE_HARDWARE, null); // blurred text is re-rendered only when it changes
        }
        header.addView(left, new FrameLayout.LayoutParams(dp(420), -2, Gravity.START | Gravity.TOP));

        LinearLayout right = new LinearLayout(this);
        right.setGravity(Gravity.CENTER_VERTICAL);
        right.setClipChildren(false);
        TextView inputs = pill("Wejścia", 0);
        inputs.setOnClickListener(v -> showInputs(v));
        wifiPill = pill("Wi-Fi", 16);
        wifiIcon = lastIcon;
        wifiPill.setOnClickListener(v -> launch(new Intent(Settings.ACTION_WIFI_SETTINGS)));
        TextView settings = pill("Ustawienia", 2);
        settings.setOnClickListener(v -> launch(new Intent(Settings.ACTION_SETTINGS)));
        TextView oled = pill("Ekran OLED", 1);
        oled.setOnClickListener(v -> {
            Intent i = new Intent();
            i.setClassName("com.android.tv.settings", "com.tpv.tv.settings.screen.ScreenActivity");
            try { launch(i); } catch (Exception e) { launch(new Intent(Settings.ACTION_SETTINGS)); }
        });
        GradientDrawable capsule = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x40FFFFFF, 0x1AFFFFFF});
        capsule.setCornerRadius(dp(30));
        capsule.setStroke(dp(1), 0x40FFFFFF);
        right.setBackground(capsule);
        Looks.Rim.on(right, dp(30));
        right.setPadding(dp(6), dp(6), dp(6), dp(6));
        right.setClipChildren(false); right.setClipToPadding(false);
        capsuleView = right;
        right.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { v.setPivotX(v.getWidth()); v.setPivotY(0); });
        right.setScaleX(0.78f); right.setScaleY(0.78f); right.setAlpha(0.7f);
        boolean first = true;
        TextView center = pill("Centrum sterowania", 10);
        center.setOnClickListener(v -> toggleControl());
        for (TextView p : new TextView[]{inputs, center, wifiPill}) { // OLED + Settings live in the Control Center
            right.addView(p, llp(-2, dp(48), first ? 0 : dp(6), 0, 0, 0));
            first = false;
            pills.add(p);
        }
        header.addView(right, new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.TOP));
        return header;
    }

    /** Hand-drawn line icons: 0 inputs, 1 OLED screen, 2 settings gear, 3 wifi. */
    static class IconDrawable extends Drawable {
        private final int type;
        int level = 4;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        IconDrawable(int type, float stroke) {
            this.type = type;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(stroke);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setColor(0xE6FFFFFF);
        }
        void setColor(int c) { paint.setColor(c); invalidateSelf(); }
        void setSig(int l) { level = l; invalidateSelf(); }
        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            float u = Math.min(b.width(), b.height()) / 24f * 0.56f;
            c.save();
            c.translate(b.left + b.height() / 2f - 12 * u, b.centerY() - 12 * u);
            c.scale(u, u);
            paint.setStrokeWidth(1.5f);
            Path p = new Path();
            switch (type) {
                case 0: // arrow.right.to.line
                    p.moveTo(3.5f, 12); p.lineTo(16, 12);
                    p.moveTo(11.5f, 7f); p.lineTo(16.5f, 12); p.lineTo(11.5f, 17f);
                    p.moveTo(20.5f, 6); p.lineTo(20.5f, 18);
                    c.drawPath(p, paint); break;
                case 1: // display + sparkle
                    c.drawRoundRect(new RectF(2.5f, 3.8f, 21.5f, 16.8f), 3.4f, 3.4f, paint);
                    p.moveTo(8.5f, 20.6f); p.lineTo(15.5f, 20.6f);
                    p.moveTo(12, 16.8f); p.lineTo(12, 20.6f);
                    c.drawPath(p, paint);
                    Path sp = new Path();
                    sp.moveTo(12, 6.4f);
                    sp.cubicTo(12.3f, 8.6f, 12.9f, 9.2f, 15.2f, 10.3f);
                    sp.cubicTo(12.9f, 11.4f, 12.3f, 12f, 12, 14.2f);
                    sp.cubicTo(11.7f, 12f, 11.1f, 11.4f, 8.8f, 10.3f);
                    sp.cubicTo(11.1f, 9.2f, 11.7f, 8.6f, 12, 6.4f);
                    paint.setStyle(Paint.Style.FILL);
                    c.drawPath(sp, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    break;
                case 2: { // gearshape: smooth rounded teeth
                    int teeth = 8;
                    float ro = 10.2f, ri = 7.6f;
                    for (int i = 0; i < teeth; i++) {
                        double base = Math.PI * 2 * i / teeth;
                        double w = Math.PI / teeth;
                        double[] ang = {base - w * 0.95, base - w * 0.42, base + w * 0.42, base + w * 0.95};
                        float[] rad = {ri, ro, ro, ri};
                        for (int k = 0; k < 4; k++) {
                            float x = 12 + (float) Math.cos(ang[k]) * rad[k], y = 12 + (float) Math.sin(ang[k]) * rad[k];
                            if (i == 0 && k == 0) p.moveTo(x, y); else p.lineTo(x, y);
                        }
                    }
                    p.close();
                    paint.setPathEffect(new android.graphics.CornerPathEffect(1.1f));
                    c.drawPath(p, paint);
                    paint.setPathEffect(null);
                    c.drawCircle(12, 12, 3.4f, paint); break; }
                case 4: { // picture: frame, mountain, sun
                    c.drawRoundRect(new RectF(3, 4, 21, 20), 3f, 3f, paint);
                    p.moveTo(3, 16); p.lineTo(8.5f, 11); p.lineTo(13, 15); p.lineTo(16, 12.5f); p.lineTo(21, 17);
                    c.drawPath(p, paint);
                    c.drawCircle(16.5f, 8.2f, 1.5f, paint); break; }
                case 5: { // speaker with waves
                    p.moveTo(4, 9.5f); p.lineTo(8, 9.5f); p.lineTo(12.5f, 5.5f); p.lineTo(12.5f, 18.5f); p.lineTo(8, 14.5f); p.lineTo(4, 14.5f); p.close();
                    c.drawPath(p, paint);
                    c.drawArc(new RectF(10, 8, 19, 16), -50, 100, false, paint);
                    c.drawArc(new RectF(8, 4.5f, 22, 19.5f), -50, 100, false, paint); break; }
                case 6: { // ambilight: screen with glow rays
                    c.drawRoundRect(new RectF(6, 7, 18, 17), 2.2f, 2.2f, paint);
                    p.moveTo(12, 2.5f); p.lineTo(12, 4.5f);
                    p.moveTo(4.5f, 4.5f); p.lineTo(6, 6f);
                    p.moveTo(19.5f, 4.5f); p.lineTo(18, 6f);
                    p.moveTo(2.5f, 12); p.lineTo(4.5f, 12);
                    p.moveTo(21.5f, 12); p.lineTo(19.5f, 12);
                    p.moveTo(4.5f, 19.5f); p.lineTo(6, 18f);
                    p.moveTo(19.5f, 19.5f); p.lineTo(18, 18f);
                    p.moveTo(12, 21.5f); p.lineTo(12, 19.5f);
                    c.drawPath(p, paint); break; }
                case 7: { // sleep timer: crescent moon
                    p.moveTo(17.5f, 15.5f);
                    p.cubicTo(11.5f, 17.5f, 5.5f, 12.5f, 7.5f, 5.5f);
                    p.cubicTo(3.5f, 7f, 2.5f, 13.5f, 6.5f, 17.5f);
                    p.cubicTo(10f, 21f, 16f, 20f, 19.5f, 15.2f);
                    p.cubicTo(18.8f, 15.5f, 18.2f, 15.6f, 17.5f, 15.5f);
                    c.drawPath(p, paint); break; }
                case 8: { // picture format: corner brackets
                    p.moveTo(3.5f, 9); p.lineTo(3.5f, 4.5f); p.lineTo(8, 4.5f);
                    p.moveTo(16, 4.5f); p.lineTo(20.5f, 4.5f); p.lineTo(20.5f, 9);
                    p.moveTo(20.5f, 15); p.lineTo(20.5f, 19.5f); p.lineTo(16, 19.5f);
                    p.moveTo(8, 19.5f); p.lineTo(3.5f, 19.5f); p.lineTo(3.5f, 15);
                    c.drawPath(p, paint);
                    c.drawRoundRect(new RectF(8, 9, 16, 15), 1.2f, 1.2f, paint); break; }
                case 11: // play
                    p.moveTo(8, 5.5f); p.lineTo(19, 12); p.lineTo(8, 18.5f); p.close();
                    paint.setPathEffect(new android.graphics.CornerPathEffect(1.6f));
                    c.drawPath(p, paint); paint.setPathEffect(null); break;
                case 12: case 13: { // pin / pin.slash
                    c.save(); c.rotate(40, 12, 12);
                    p.moveTo(9.5f, 3.5f); p.lineTo(14.5f, 3.5f); p.lineTo(14, 9f);
                    p.lineTo(17f, 12.5f); p.lineTo(7f, 12.5f); p.lineTo(10f, 9f); p.close();
                    p.moveTo(12, 12.5f); p.lineTo(12, 20.5f);
                    paint.setPathEffect(new android.graphics.CornerPathEffect(0.8f));
                    c.drawPath(p, paint); paint.setPathEffect(null);
                    c.restore();
                    if (type == 13) c.drawLine(4, 4, 20, 20, paint);
                    break; }
                case 14: // arrow left
                    p.moveTo(20, 12); p.lineTo(4.5f, 12); p.moveTo(10, 6.5f); p.lineTo(4.5f, 12); p.lineTo(10, 17.5f);
                    c.drawPath(p, paint); break;
                case 16: { // wifi with real signal level (1..4), or an RJ45 socket on a cable
                    if (level == SIG_CABLE) {
                        p.moveTo(4.5f, 5.5f); p.lineTo(19.5f, 5.5f); p.lineTo(19.5f, 15.5f); p.lineTo(16, 15.5f); p.lineTo(16, 18.5f);
                        p.lineTo(8, 18.5f); p.lineTo(8, 15.5f); p.lineTo(4.5f, 15.5f); p.close();
                        for (int i = 0; i < 4; i++) { p.moveTo(8.1f + i * 2.6f, 5.5f); p.lineTo(8.1f + i * 2.6f, 9f); }
                        c.drawPath(p, paint); break;
                    }
                    int base = paint.getColor();
                    float[] rr = {5f, 9f, 13f};
                    for (int i = 0; i < 3; i++) {
                        paint.setColor(level >= i + 2 ? base : (base & 0x00FFFFFF) | 0x4D000000);
                        c.drawArc(new RectF(12 - rr[i], 19 - rr[i], 12 + rr[i], 19 + rr[i]), 227, 86, false, paint);
                    }
                    paint.setColor(base);
                    paint.setStyle(Paint.Style.FILL);
                    c.drawCircle(12, 19, 1.7f, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    break;
                }
                case 17: { // star
                    for (int i = 0; i < 10; i++) {
                        double a = Math.toRadians(-90 + i * 36); float r = i % 2 == 0 ? 8.5f : 3.8f;
                        float x = 12 + (float) Math.cos(a) * r, y = 12.8f + (float) Math.sin(a) * r;
                        if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
                    }
                    p.close(); paint.setPathEffect(new android.graphics.CornerPathEffect(1f));
                    c.drawPath(p, paint); paint.setPathEffect(null); break; }
                case 18: { // eye.slash
                    p.moveTo(3, 12); p.quadTo(12, 3.5f, 21, 12); p.quadTo(12, 20.5f, 3, 12);
                    c.drawPath(p, paint); c.drawCircle(12, 12, 3, paint); c.drawLine(4.5f, 4.5f, 19.5f, 19.5f, paint); break; }
                case 19: // info.circle
                    c.drawCircle(12, 12, 8.5f, paint); c.drawLine(12, 11, 12, 16.5f, paint);
                    paint.setStyle(Paint.Style.FILL); c.drawCircle(12, 7.8f, 1.2f, paint); paint.setStyle(Paint.Style.STROKE); break;
                case 20: // trash
                    p.moveTo(4.5f, 6.5f); p.lineTo(19.5f, 6.5f); p.moveTo(9.5f, 6.5f); p.lineTo(10, 4); p.lineTo(14, 4); p.lineTo(14.5f, 6.5f);
                    p.moveTo(6.5f, 6.5f); p.lineTo(7.5f, 20); p.lineTo(16.5f, 20); p.lineTo(17.5f, 6.5f);
                    p.moveTo(10.3f, 10); p.lineTo(10.5f, 16.5f); p.moveTo(13.7f, 10); p.lineTo(13.5f, 16.5f);
                    c.drawPath(p, paint); break;
                case 22: // memorychip
                    c.drawRoundRect(new RectF(6, 6, 18, 18), 2.6f, 2.6f, paint);
                    c.drawRoundRect(new RectF(9.5f, 9.5f, 14.5f, 14.5f), 1.2f, 1.2f, paint);
                    for (int i = 0; i < 3; i++) {
                        float q = 9 + i * 3;
                        p.moveTo(q, 6); p.lineTo(q, 3); p.moveTo(q, 18); p.lineTo(q, 21);
                        p.moveTo(6, q); p.lineTo(3, q); p.moveTo(18, q); p.lineTo(21, q);
                    }
                    c.drawPath(p, paint); break;
                case 21: // xmark
                    c.drawLine(6, 6, 18, 18, paint); c.drawLine(18, 6, 6, 18, paint); break;
                case 15: // arrow right
                    p.moveTo(4, 12); p.lineTo(19.5f, 12); p.moveTo(14, 6.5f); p.lineTo(19.5f, 12); p.lineTo(14, 17.5f);
                    c.drawPath(p, paint); break;
                case 10: { // sliders
                    p.moveTo(4, 7); p.lineTo(20, 7);
                    p.moveTo(4, 12); p.lineTo(20, 12);
                    p.moveTo(4, 17); p.lineTo(20, 17);
                    c.drawPath(p, paint);
                    paint.setStyle(Paint.Style.FILL);
                    c.drawCircle(15, 7, 2.4f, paint); c.drawCircle(8, 12, 2.4f, paint); c.drawCircle(13, 17, 2.4f, paint);
                    paint.setStyle(Paint.Style.STROKE); break; }
                case 23: // cloud
                    p.addArc(new RectF(3, 11, 11, 19), 90, 150); p.arcTo(new RectF(6.5f, 5, 16.5f, 15), 200, 130); p.arcTo(new RectF(13, 9.5f, 22, 19), 280, 170);
                    p.close(); c.drawPath(p, paint); break;
                case 24: // map pin
                    p.moveTo(12, 21.5f); p.cubicTo(7, 16, 5, 13, 5, 9.5f); p.arcTo(new RectF(5, 2.5f, 19, 16.5f), 180, 180); p.cubicTo(19, 13, 17, 16, 12, 21.5f);
                    c.drawPath(p, paint); c.drawCircle(12, 9.5f, 2.4f, paint); break;
                case 25: // clock
                    c.drawCircle(12, 12, 9, paint);
                    p.moveTo(12, 6.8f); p.lineTo(12, 12); p.lineTo(15.6f, 14); c.drawPath(p, paint); break;
                case 26: // drop of colour
                    p.moveTo(12, 2.5f); p.cubicTo(16, 7.5f, 18.5f, 11, 18.5f, 14.5f); p.arcTo(new RectF(5.5f, 8, 18.5f, 21), 0, 180); p.cubicTo(5.5f, 11, 8, 7.5f, 12, 2.5f);
                    c.drawPath(p, paint); break;
                case 27: // power
                    c.drawArc(new RectF(4, 4.5f, 20, 20.5f), -55, 290, false, paint); c.drawLine(12, 2.5f, 12, 11, paint); break;
                case 28: // pencil
                    p.moveTo(4, 20); p.lineTo(5, 15.5f); p.lineTo(16, 4.5f); p.lineTo(19.5f, 8); p.lineTo(8.5f, 19); p.close(); p.moveTo(13.5f, 7); p.lineTo(17, 10.5f);
                    c.drawPath(p, paint); break;
                case 29: // download
                    p.moveTo(12, 3.5f); p.lineTo(12, 15); p.moveTo(7, 10.5f); p.lineTo(12, 15.5f); p.lineTo(17, 10.5f); p.moveTo(4.5f, 20); p.lineTo(19.5f, 20);
                    c.drawPath(p, paint); break;
                default: // wifi
                    for (int i = 0; i < 3; i++) {
                        float r = 4 + i * 4.5f;
                        c.drawArc(new RectF(12 - r, 19 - r, 12 + r, 19 + r), 225, 90, false, paint);
                    }
                    c.drawCircle(12, 19, 0.6f, paint);
            }
            c.restore();
        }
        @Override public void setAlpha(int a) { paint.setAlpha(a); }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { paint.setColorFilter(f); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    private TextView chip() {
        TextView t = text(12, "sans-serif-medium", 0xF2FFFFFF);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setMaxWidth(dp(250));
        t.setPadding(dp(14), dp(6), dp(14), dp(6));
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(30));
        g.setColor(0x33FFFFFF);
        g.setStroke(dp(1), 0x40FFFFFF);
        t.setBackground(g);
        Looks.Rim.on(t, dp(30));
        t.setVisibility(View.GONE);
        return t;
    }

    /** Weather as last fetched. The pill and the panel share it, so the panel opens complete. */
    private static final class Wx {
        int city, temp, feels, wind, humidity, code, isDay, zone;
        long at;
        String sunrise, sunset;
        final List<String[]> hours = new ArrayList<>(); // time, type, temperature
        final List<int[]> days = new ArrayList<>(); // type, low, high, chance of rain
        final List<String> names = new ArrayList<>();
        String clock(String pattern) {
            SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.US);
            f.setTimeZone(new java.util.SimpleTimeZone(zone * 1000, "city"));
            return f.format(new java.util.Date());
        }
    }
    private Wx wx;
    /** Set while the open panel still waits for (newer) data; gets null when there is no connection. */
    private java.util.function.Consumer<Wx> wxShown;

    private Wx loadWeather(int ci) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("https://api.open-meteo.com/v1/forecast?latitude=" + cityLat(ci) + "&longitude=" + cityLon(ci)
                + "&current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m,relative_humidity_2m,is_day&hourly=temperature_2m,weather_code,is_day&forecast_hours=26&daily=sunrise,sunset,weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max&timezone=auto&forecast_days=7").openConnection();
        c.setConnectTimeout(8000); c.setReadTimeout(8000);
        StringBuilder sb = new StringBuilder(); String ln;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(c.getInputStream(), "UTF-8"))) { while ((ln = r.readLine()) != null) sb.append(ln); }
        org.json.JSONObject o = new org.json.JSONObject(sb.toString()), cur = o.getJSONObject("current"), d = o.getJSONObject("daily"), h = o.getJSONObject("hourly");
        Wx w = new Wx();
        w.city = ci; w.at = SystemClock.elapsedRealtime(); w.zone = o.optInt("utc_offset_seconds");
        w.temp = (int) Math.round(cur.getDouble("temperature_2m")); w.feels = (int) Math.round(cur.getDouble("apparent_temperature"));
        w.wind = (int) Math.round(cur.getDouble("wind_speed_10m")); w.humidity = (int) Math.round(cur.getDouble("relative_humidity_2m"));
        w.code = cur.getInt("weather_code"); w.isDay = cur.optInt("is_day", 1);
        w.sunrise = d.getJSONArray("sunrise").getString(0).substring(11); w.sunset = d.getJSONArray("sunset").getString(0).substring(11);
        org.json.JSONArray ht = h.getJSONArray("time"), hc = h.getJSONArray("weather_code"), hd = h.getJSONArray("is_day"), hv = h.getJSONArray("temperature_2m");
        for (int i = 0; i < ht.length(); i++) if (!hv.isNull(i))
            w.hours.add(new String[]{ht.getString(i), String.valueOf(wxNight(wxType(hc.getInt(i)), hd.optInt(i, 1))), Math.round(hv.getDouble(i)) + "°"});
        org.json.JSONArray t = d.getJSONArray("time"), dc = d.getJSONArray("weather_code"), mx = d.getJSONArray("temperature_2m_max"),
                mn = d.getJSONArray("temperature_2m_min"), pr = d.getJSONArray("precipitation_probability_max");
        SimpleDateFormat in = new SimpleDateFormat("yyyy-MM-dd", Locale.US), out = new SimpleDateFormat("EEEE d.MM", Locale.getDefault());
        for (int i = 0; i < t.length(); i++) {
            String day = i == 0 ? "Dziś" : i == 1 ? "Jutro" : out.format(in.parse(t.getString(i)));
            w.names.add(day.substring(0, 1).toUpperCase(Locale.getDefault()) + day.substring(1));
            w.days.add(new int[]{wxType(dc.getInt(i)), (int) Math.round(mn.getDouble(i)), (int) Math.round(mx.getDouble(i)), pr.optInt(i, 0)});
        }
        return w;
    }

    private void refreshWeather() {
        if (cityIdx == 0) { weatherChip.setVisibility(View.GONE); return; }
        if (weatherText != null) weatherChip.setVisibility(View.VISIBLE);
        if (weatherText != null && SystemClock.elapsedRealtime() - weatherAt < 30 * 60 * 1000) return;
        final int ci = cityIdx;
        final String place = cityName(ci);
        weatherAt = SystemClock.elapsedRealtime();
        new Thread(() -> {
            Wx got = null;
            try { got = loadWeather(ci); } catch (Throwable t) { android.util.Log.i("TVHome", "weather " + t); }
            final Wx w = got;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                java.util.function.Consumer<Wx> panel = wxShown;
                if (w == null) { weatherAt = 0; if (panel != null) panel.accept(null); return; }
                if (ci != cityIdx || !place.equals(cityName(ci))) return; // another city was picked meanwhile
                wx = w;
                weatherText = w.temp + "°  " + weatherWord(w.code, w.isDay) + "  ·  " + place;
                weatherChip.setText(weatherText);
                weatherIcon = new WxPic(wxNight(wxType(w.code), w.isDay));
                weatherIcon.setBounds(0, 0, dp(20), dp(20));
                weatherChip.setCompoundDrawablePadding(dp(6));
                weatherChip.setCompoundDrawables(weatherIcon, null, null, null);
                weatherIcon.onLight(weatherChip.isFocused() && focusInk() != 0xFFFFFFFF);
                weatherChip.setVisibility(View.VISIBLE);
                if (panel != null) panel.accept(w);
            });
        }).start();
    }
    private WxPic weatherIcon;

    private int dbgSky = -1, dbgType = -1; private boolean dbgWind, dbgShow;

    private void showForecast() {
        if (cityIdx == 0) return;
        final FrameLayout holder = new FrameLayout(this);
        final boolean known = wx != null && wx.city == cityIdx && SystemClock.elapsedRealtime() - wx.at < 3 * 3600_000L;
        if (known) holder.addView(forecastCard(wx));
        else {
            TextView t = text(15, "sans-serif", 0xCCFFFFFF);
            t.setText("Pobieranie prognozy…");
            t.setGravity(Gravity.CENTER);
            holder.addView(t, new FrameLayout.LayoutParams(-1, dp(480)));
        }
        Sheet s = new Sheet(this, skin).center(560).content(holder);
        s.okCloses = true;
        openSheet(s, weatherChip, "weather");
        wxShown = w -> {
            if (sheet != s) return;
            wxShown = null;
            if (w == null) {
                if (!known && holder.getChildAt(0) instanceof TextView) ((TextView) holder.getChildAt(0)).setText("Brak połączenia z internetem.");
                return;
            }
            holder.removeAllViews();
            holder.addView(forecastCard(w));
            s.mark("weather data", s.born);
        };
        if (!known && wx != null) weatherText = null; // older than three hours: ask again
        refreshWeather();
    }

    /** Now on top, then the next hours, then seven days on one temperature scale. */
    private View forecastCard(Wx w) {
        int type = wxNight(wxType(w.code), w.isDay), sky = w.isDay == 0 ? 1 : 0;
        boolean windy = w.wind >= 30, showers = w.code >= 80 && w.code <= 82;
        String now = w.clock("HH:mm"), hour = w.clock("yyyy-MM-dd'T'HH:00");
        for (String t : new String[]{w.sunrise, w.sunset}) if (Math.abs(minutes(now) - minutes(t)) <= 40) sky = 2;
        if (dbgType >= 0) { type = dbgType; windy = dbgWind; showers = dbgShow; }
        if (dbgSky >= 0) sky = dbgSky;
        dbgSky = dbgType = -1; // a previewed sky must not stick to the real forecast

        FrameLayout all = new FrameLayout(this);
        all.setBackground(new SkyPic(type, sky, showers));
        // Everything that moves stays in the empty top right corner, clear of the text.
        FxView fx = new FxView();
        fx.type = type; fx.sky = sky; fx.windy = windy; fx.showers = showers;
        all.addView(fx, new FrameLayout.LayoutParams(dp(250), dp(108), Gravity.TOP | Gravity.END));
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(16), dp(18), dp(16));
        all.addView(card, new FrameLayout.LayoutParams(-1, -2));

        TextView place = text(15, "sans-serif-medium", 0xE6FFFFFF);
        place.setText(cityName(w.city));
        card.addView(place, llp(-2, -2, dp(12), 0, 0, 0));
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView big = text(56, "sans-serif-light", Color.WHITE);
        big.setText(w.temp + "°"); big.setIncludeFontPadding(false);
        top.addView(big, llp(-2, -2, dp(10), 0, 0, 0));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView word = text(17, "sans-serif-medium", Color.WHITE);
        word.setText(weatherWord(w.code, w.isDay)); word.setSingleLine(true);
        col.addView(word);
        TextView feels = text(13, "sans-serif", 0xD9FFFFFF);
        int[] today = w.days.get(0);
        feels.setText("Odczuwalna " + w.feels + "°  ·  " + today[1] + "° do " + today[2] + "°"); feels.setSingleLine(true);
        col.addView(feels, llp(-2, -2, 0, dp(2), 0, 0));
        top.addView(col, llp(-2, -2, dp(14), 0, 0, 0));
        card.addView(top, llp(-1, -2, 0, dp(2), 0, dp(4)));
        TextView more = text(12, "sans-serif", 0xBFFFFFFF);
        more.setText("Wiatr " + w.wind + " km/h   ·   Wilgotność " + w.humidity + "%   ·   Wschód " + w.sunrise.replaceFirst("^0", "") + "   ·   Zachód " + w.sunset.replaceFirst("^0", ""));
        more.setSingleLine(true);
        card.addView(more, llp(-2, -2, dp(12), 0, 0, dp(10)));

        LinearLayout strip = section();
        strip.setOrientation(LinearLayout.HORIZONTAL);
        int from = 0;
        while (from + 1 < w.hours.size() && w.hours.get(from + 1)[0].compareTo(hour) <= 0) from++; // the data may be older than this hour
        for (int k = 0; k < 8 && from + 2 * k < w.hours.size(); k++) {
            String[] h = w.hours.get(from + 2 * k);
            LinearLayout hc = new LinearLayout(this);
            hc.setOrientation(LinearLayout.VERTICAL);
            hc.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView a = text(11, "sans-serif-medium", k == 0 ? Color.WHITE : 0xB3FFFFFF);
            a.setText(k == 0 ? "Teraz" : h[0].substring(11, 13).replaceFirst("^0", "") + ":00");
            TextView b = text(15, "sans-serif-medium", Color.WHITE); b.setText(h[2]);
            hc.addView(a, llp(-2, -2, 0, 0, 0, 0));
            hc.addView(new WxIcon(Integer.parseInt(h[1])), llp(dp(26), dp(26), 0, dp(2), 0, dp(2)));
            hc.addView(b, llp(-2, -2, 0, 0, 0, 0));
            strip.addView(hc, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        card.addView(strip, llp(-1, -2, 0, 0, 0, dp(8)));

        LinearLayout week = section();
        week.setOrientation(LinearLayout.VERTICAL);
        int g0 = 99, g1 = -99;
        for (int[] d : w.days) { g0 = Math.min(g0, d[1]); g1 = Math.max(g1, d[2]); }
        for (int i = 0; i < w.days.size(); i++) {
            int[] d = w.days.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), 0, dp(12), 0);
            TextView name = text(14, "sans-serif-medium", i == 0 ? Color.WHITE : 0xE6FFFFFF); name.setText(w.names.get(i)); name.setSingleLine(true);
            TextView lo = text(14, "sans-serif", 0xB3FFFFFF); lo.setText(d[1] + "°"); lo.setGravity(Gravity.END);
            TextView hi = text(14, "sans-serif-medium", Color.WHITE); hi.setText(d[2] + "°"); hi.setGravity(Gravity.END);
            TextView rain = text(12, "sans-serif-medium", d[3] >= 50 ? 0xFF9CCBFF : d[3] >= 20 ? 0xB3FFFFFF : 0x80FFFFFF); rain.setText(d[3] + "%"); rain.setGravity(Gravity.END);
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
            row.addView(rain, new LinearLayout.LayoutParams(dp(44), -2));
            row.addView(new WxIcon(d[0]), llp(dp(26), dp(26), dp(8), 0, dp(8), 0));
            row.addView(lo, new LinearLayout.LayoutParams(dp(36), -2));
            row.addView(new TempBar(d[1], d[2], g0, g1, i == 0 ? w.temp : Integer.MIN_VALUE), llp(dp(160), dp(18), dp(10), 0, dp(4), 0));
            row.addView(hi, new LinearLayout.LayoutParams(dp(34), -2));
            week.addView(row, new LinearLayout.LayoutParams(-1, dp(30)));
        }
        card.addView(week);
        return all;
    }

    private static int minutes(String hhmm) { return Integer.parseInt(hhmm.substring(0, 2)) * 60 + Integer.parseInt(hhmm.substring(3, 5)); }

    private LinearLayout section() {
        LinearLayout l = new LinearLayout(this);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(14)); g.setColor(0x14FFFFFF);
        l.setBackground(g);
        Looks.Rim.on(l, dp(14));
        l.setPadding(0, dp(7), 0, dp(7));
        return l;
    }

    /** One day on the scale of the whole week; the dot is the temperature now. */
    private class TempBar extends View {
        private final int lo, hi, g0, g1, now;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        TempBar(int lo, int hi, int g0, int g1, int now) { super(MainActivity.this); this.lo = lo; this.hi = hi; this.g0 = g0; this.g1 = g1; this.now = now; }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = dp(6), y = (getHeight() - h) / 2f, span = Math.max(1f, g1 - g0);
            p.setColor(0x26FFFFFF);
            c.drawRoundRect(new RectF(0, y, w, y + h), h / 2, h / 2, p);
            float x0 = Math.min(w - h, w * (lo - g0) / span), x1 = Math.max(x0 + h, w * (hi - g0) / span);
            p.setColor(Color.WHITE); // a translucent paint would dim the gradient
            p.setShader(new android.graphics.LinearGradient(x0, 0, x1, 0, tempColor(lo), tempColor(hi), Shader.TileMode.CLAMP));
            c.drawRoundRect(new RectF(x0, y, x1, y + h), h / 2, h / 2, p);
            p.setShader(null);
            if (now == Integer.MIN_VALUE) return;
            float nx = Math.max(x0 + h / 2, Math.min(x1 - h / 2, w * (now - g0) / span));
            p.setColor(0x99000000); c.drawCircle(nx, y + h / 2, h * 1.05f, p);
            p.setColor(Color.WHITE); c.drawCircle(nx, y + h / 2, h * 0.7f, p);
        }
    }

    private static int tempColor(int t) {
        int[] ts = {-15, 0, 10, 20, 30};
        int[] cs = {0xFF3D8BFF, 0xFF2FD3E8, 0xFF5FE08A, 0xFFFFD43B, 0xFFFF7A2F};
        if (t <= ts[0]) return cs[0];
        if (t >= ts[4]) return cs[4];
        int i = 0;
        while (t > ts[i + 1]) i++;
        return (int) new ArgbEvaluator().evaluate((t - ts[i]) / (float) (ts[i + 1] - ts[i]), cs[i], cs[i + 1]);
    }

    /** 0 sun, 1 partly cloudy, 2 cloud, 3 fog, 4 rain, 5 snow, 6 storm */
    private int wxType(int code) {
        return code == 0 ? 0 : code <= 2 ? 1 : code == 3 ? 2 : code <= 48 ? 3 : code <= 67 ? 4 : code <= 77 ? 5 : code <= 82 ? 4 : code <= 86 ? 5 : 6;
    }

    private static void wxCloud(Canvas c, Paint p, float cx, float cy, float w, int color) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        Path cp = new Path();
        cp.addCircle(cx - 0.22f * w, cy + 0.05f * w, 0.17f * w, Path.Direction.CW);
        cp.addCircle(cx + 0.02f * w, cy - 0.06f * w, 0.23f * w, Path.Direction.CW);
        cp.addCircle(cx + 0.24f * w, cy + 0.04f * w, 0.17f * w, Path.Direction.CW);
        cp.addRoundRect(new RectF(cx - 0.38f * w, cy + 0.02f * w, cx + 0.41f * w, cy + 0.22f * w), 0.1f * w, 0.1f * w, Path.Direction.CW);
        c.drawPath(cp, p);
    }

    /** Night variants: clear 10, partly cloudy 11. */
    private static int wxNight(int type, int isDay) { return isDay == 0 && type <= 1 ? type + 10 : type; }

    private static void wxMoon(Canvas c, Paint p, float cx, float cy, float r, float t, boolean stars) {
        p.setStyle(Paint.Style.FILL);
        if (stars) {
            p.setColor(Color.WHITE);
            float[][] st = {{-1.5f, -1.1f, .09f}, {1.4f, -1.3f, .07f}, {1.6f, .6f, .06f}, {-1.3f, 1.0f, .05f}};
            for (int i = 0; i < st.length; i++) {
                p.setAlpha(90 + (int) (165 * Math.abs(Math.sin(t * 1.3f + i * 1.7f))));
                c.drawCircle(cx + st[i][0] * r, cy + st[i][1] * r, st[i][2] * r * 2, p);
            }
            p.setAlpha(255);
        }
        Path m = new Path(), cut = new Path();
        m.addCircle(cx, cy, r, Path.Direction.CW);
        cut.addCircle(cx + r * 0.55f, cy - r * 0.35f, r * 0.85f, Path.Direction.CW);
        m.op(cut, Path.Op.DIFFERENCE);
        p.setColor(0xFFF1E6B8);
        c.drawPath(m, p);
    }

    private static void wxSun(Canvas c, Paint p, float cx, float cy, float r, float t, boolean rays) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFC83D);
        c.drawCircle(cx, cy, r, p);
        if (!rays) return;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(r * 0.28f);
        for (int i = 0; i < 8; i++) {
            double a = Math.toRadians(i * 45 + t * 25);
            float s0 = r * 1.4f, s1 = r * (1.75f + 0.12f * (float) Math.sin(t * 3 + i));
            c.drawLine(cx + (float) Math.cos(a) * s0, cy + (float) Math.sin(a) * s0, cx + (float) Math.cos(a) * s1, cy + (float) Math.sin(a) * s1, p);
        }
    }

    /** Weather icon. Still: fifteen of them redrawing 60x a second cost half a CPU core; the movement is in FxView. */
    private class WxIcon extends View {
        WxIcon(int type) { super(MainActivity.this); setBackground(new WxPic(type)); }
    }

    private static class WxPic extends Drawable {
        private final int type;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        WxPic(int type) { this.type = type; }
        /** Darker on the light fill of a focused pill, where a white cloud would vanish. */
        void onLight(boolean on) {
            p.setColorFilter(on ? new android.graphics.PorterDuffColorFilter(0xFF8E99AB, android.graphics.PorterDuff.Mode.MULTIPLY) : null);
            invalidateSelf();
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        @Override public void draw(Canvas c) {
            Rect b0 = getBounds();
            float s = Math.min(b0.width(), b0.height());
            float t = 2.2f;
            float cx = b0.exactCenterX(), cy = b0.exactCenterY();
            switch (type) {
                case 0: wxSun(c, p, cx, cy, s * 0.2f, t, true); break;
                case 10: wxMoon(c, p, cx, cy, s * 0.26f, t, true); break;
                case 11:
                    wxMoon(c, p, cx - s * 0.1f, cy - s * 0.12f, s * 0.2f, t, false);
                    wxCloud(c, p, cx + s * 0.04f + (float) Math.sin(t * 1.2f) * s * 0.03f, cy + s * 0.1f, s * 0.78f, 0xFFE4E8EF);
                    break;
                case 1:
                    wxSun(c, p, cx - s * 0.12f, cy - s * 0.12f, s * 0.15f, t, true);
                    wxCloud(c, p, cx + s * 0.04f + (float) Math.sin(t * 1.2f) * s * 0.03f, cy + s * 0.1f, s * 0.78f, 0xFFF2F4F8);
                    break;
                case 2:
                    wxCloud(c, p, cx - s * 0.08f + (float) Math.sin(t * 0.9f) * s * 0.05f, cy - s * 0.08f, s * 0.6f, 0x99D5DAE3);
                    wxCloud(c, p, cx + s * 0.04f - (float) Math.sin(t * 0.9f) * s * 0.04f, cy + s * 0.08f, s * 0.8f, 0xFFF2F4F8);
                    break;
                case 3:
                    p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeWidth(s * 0.07f);
                    for (int i = 0; i < 4; i++) {
                        p.setColor(0xFFDDE3EC); p.setAlpha(120 + (int) (100 * Math.abs(Math.sin(t * 1.4f + i))));
                        float o = (float) Math.sin(t * 1.1f + i * 1.3f) * s * 0.08f;
                        c.drawLine(cx - s * 0.32f + o, cy - s * 0.24f + i * s * 0.16f, cx + s * 0.32f + o, cy - s * 0.24f + i * s * 0.16f, p);
                    }
                    break;
                default: {
                    wxCloud(c, p, cx, cy - s * 0.12f, s * 0.8f, type == 6 ? 0xFF8E96A6 : 0xFFE4E8EF);
                    if (type == 6) {
                        boolean on = (t % 1.6f) < 0.35f;
                        p.setStyle(Paint.Style.FILL); p.setColor(on ? 0xFFFFE066 : 0xFFFFC83D);
                        Path b = new Path();
                        b.moveTo(cx + s * 0.04f, cy + s * 0.02f); b.lineTo(cx - s * 0.1f, cy + s * 0.22f); b.lineTo(cx, cy + s * 0.22f);
                        b.lineTo(cx - s * 0.06f, cy + s * 0.42f); b.lineTo(cx + s * 0.12f, cy + s * 0.16f); b.lineTo(cx + s * 0.02f, cy + s * 0.16f); b.close();
                        c.drawPath(b, p);
                    } else for (int i = 0; i < 3; i++) {
                        float f = ((t * (type == 5 ? 0.5f : 1.1f) + i * 0.33f) % 1f);
                        float x = cx - s * 0.2f + i * s * 0.2f + (type == 5 ? (float) Math.sin(t * 2 + i) * s * 0.04f : 0);
                        float y = cy + s * 0.14f + f * s * 0.3f;
                        p.setAlpha((int) (255 * (1f - f)));
                        if (type == 5) { p.setStyle(Paint.Style.FILL); p.setColor(Color.WHITE); p.setAlpha((int) (255 * (1f - f))); c.drawCircle(x, y, s * 0.04f, p); }
                        else { p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeWidth(s * 0.05f); p.setColor(0xFF6FB6FF); p.setAlpha((int) (255 * (1f - f))); c.drawLine(x, y, x - s * 0.05f, y + s * 0.1f, p); }
                    }
                }
            }
        }
    }

    /** Still sky behind the whole weather card: colours for the weather and time of day, plus the glow of the sun or moon. */
    private class SkyPic extends Drawable {
        private final int type, sky; private final boolean showers;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Shader back, glow;
        SkyPic(int t, int s, boolean sh) { type = t; sky = s; showers = sh; }
        @Override protected void onBoundsChange(Rect b) { back = null; }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        /** Apple-Weather-like sky: [base type][day, night, dusk] -> top, bottom. */
        private int[] skyColors() {
            int b = type >= 10 ? type - 10 : type, m = type >= 10 && sky != 2 ? 1 : Math.max(0, sky);
            int[][][] P = {
                {{0xFF2A64C8, 0xFF4F93D6}, {0xFF0A1230, 0xFF24345E}, {0xFF2B3A6B, 0xFFE88A5A}},
                {{0xFF3A6AA8, 0xFF6491BD}, {0xFF111A33, 0xFF2D3A57}, {0xFF34406B, 0xFFD08A66}},
                {{0xFF52657B, 0xFF7A8B9E}, {0xFF1B2029, 0xFF363E4C}, {0xFF3B3F55, 0xFFA97C6E}},
                {{0xFF66737F, 0xFF8792A0}, {0xFF1E232B, 0xFF3C434E}, {0xFF55596A, 0xFFAA8E82}},
                {{0xFF3D4B5C, 0xFF63748A}, {0xFF141A24, 0xFF2C3645}, {0xFF333A4C, 0xFF7A6A6E}},
                {{0xFF627891, 0xFF8FA2B7}, {0xFF26303F, 0xFF4A5568}, {0xFF5D6880, 0xFFB39C9C}},
                {{0xFF2A2F3D, 0xFF4B5263}, {0xFF0F1117, 0xFF262A35}, {0xFF2A2C3A, 0xFF5E4E55}}};
            return P[Math.min(6, Math.max(0, b))][m];
        }
        @Override public void draw(Canvas c) {
            float w = getBounds().width(), h = getBounds().height();
            if (sky < 0 || h < 2) return;
            if (back == null) {
                int[] sc = skyColors(); // quieter than a real sky: white text has to stay easy to read down to the last day
                back = new android.graphics.LinearGradient(0, 0, 0, h, darken(sc[0], sky == 1 ? 1f : 0.8f) & 0xD9FFFFFF, darken(sc[1], sky == 1 ? 0.85f : 0.62f) & 0xD9FFFFFF, Shader.TileMode.CLAMP);
                int g = type >= 10 ? 0x406A8CFF : type <= 1 ? (sky == 2 ? 0x80FF8A3D : 0x66FFC24A) : showers && sky != 1 ? 0x40FFD27A : 0;
                glow = g == 0 ? null : new android.graphics.RadialGradient(w - dp(66), dp(48), dp(230), g, g & 0x00FFFFFF, Shader.TileMode.CLAMP);
            }
            p.setShader(back); c.drawRect(0, 0, w, h, p);
            if (glow != null) { p.setShader(glow); c.drawRect(0, 0, w, h, p); }
        }
    }

    /** The moving part of the weather card (sun, clouds, rain, snow, fog, lightning): a small scene in the free corner beside
     *  the temperature. It fades out towards its edges, redraws at most 18 times a second and stops with the screen. */
    private class FxView extends View implements Runnable {
        int type = 2, sky = -1; boolean windy, showers;
        private Bitmap moon;
        private final float[][] drops = new float[3][4 * 24]; // rain, sorted by brightness: three draw calls instead of thirty
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF d = new RectF();
        private final float[] rx = new float[48], ry = new float[48], rs = new float[48];
        private final Bitmap cloud = Bitmap.createBitmap(200, 120, Bitmap.Config.ALPHA_8); // drawn once, then only moved and tinted
        FxView() {
            super(MainActivity.this);
            java.util.Random r = new java.util.Random(7);
            for (int i = 0; i < rx.length; i++) { rx[i] = r.nextFloat(); ry[i] = r.nextFloat(); rs[i] = 0.6f + r.nextFloat(); }
            wxCloud(new Canvas(cloud), new Paint(Paint.ANTI_ALIAS_FLAG), 100, 64, 200, Color.WHITE);
        }
        private long since;
        private boolean still;
        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); since = SystemClock.uptimeMillis(); removeCallbacks(this); postDelayed(this, 260); }
        /** Moves for eight seconds after opening, then the picture stands still and costs nothing. */
        @Override public void run() {
            if (!isAttachedToWindow()) return;
            if (SystemClock.uptimeMillis() - since > 8000) { still = true; return; }
            boolean fast = windy || type >= 4 && type <= 6;
            if (resumedNow) invalidate();
            postDelayed(this, !resumedNow ? 700 : fast ? 55 : 83); // each frame costs the TV ~0.7 % of a core; short streaks of rain look fluid at 18 fps, clouds at 12
        }
        private void drawCloud(Canvas c, float cx, float cy, float w, int color, float alpha) {
            if (alpha <= 0.01f) return;
            p.setStyle(Paint.Style.FILL); p.setColor(withAlpha(color, alpha));
            d.set(cx - w / 2, cy - w * 0.32f, cx + w / 2, cy + w * 0.28f);
            c.drawBitmap(cloud, null, d, p);
        }
        /** 0 at the left edge and at the bottom, 1 where the scene is. */
        private float edge(float x, float y) {
            float w = getWidth(), h = getHeight();
            return Math.max(0f, Math.min(1f, (x - w * 0.12f) / (w * 0.35f))) * Math.max(0f, Math.min(1f, (h - y) / (h * 0.45f)));
        }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), t = (SystemClock.uptimeMillis() % 100000) / 1000f;
            float sx = w - dp(66), sy = dp(48);
            if (sky < 0) return; // forecast not here yet
            if (type >= 10) {
                p.setStyle(Paint.Style.FILL); p.setColor(Color.WHITE);
                for (int i = 0; i < 22; i++) {
                    float x = rx[i] * w, y = ry[i] * h;
                    p.setAlpha((int) (edge(x, y) * (60 + 150 * Math.abs(Math.sin(t * 0.8f * rs[i] + i)))));
                    c.drawCircle(x, y, dp(1.1f) * rs[i], p);
                }
                p.setAlpha(255);
                if (moon == null) {
                    int q = dp(50);
                    moon = Bitmap.createBitmap(q, q, Bitmap.Config.ARGB_8888);
                    wxMoon(new Canvas(moon), new Paint(Paint.ANTI_ALIAS_FLAG), q / 2f, q / 2f, dp(23), 0, false);
                }
                c.drawBitmap(moon, sx - moon.getWidth() / 2f, sy - moon.getHeight() / 2f, null);
            } else if (type <= 1 || showers && sky != 1) wxSun(c, p, sx, sy, dp(type <= 1 ? 21 : 17), t, true);
            if (type == 1 || type == 2 || type == 11 || type >= 4 && type <= 6 || windy || showers) {
                int col = type == 6 ? 0xFF1B1F29 : type == 4 ? 0xFFC9D3E0 : 0xFFF2F5FA, k = type == 1 || type == 11 ? 1 : 3;
                for (int i = 0; i < k; i++) {
                    float home = k == 1 ? w - dp(92) : w * (0.88f - 0.21f * i), x = home + (float) Math.sin(t * (windy ? 0.7f : 0.16f) + i * 2.1f) * dp(windy ? 16 : 9);
                    drawCloud(c, x, dp(k == 1 ? 64 : 40 + 8 * (i % 2)), dp(k == 1 ? 84 : 98 - 14 * i), col, type == 6 ? 0.75f - 0.12f * i : 0.62f - 0.14f * i);
                }
            }
            if (windy) {
                p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeWidth(dp(1.5f));
                for (int i = 0; i < 6; i++) {
                    float x = ((rx[i + 10] + t * 0.35f * rs[i]) % 1.2f - 0.1f) * w, y = h * (0.12f + 0.75f * ry[i + 10]) + (float) Math.sin(t * 2 + i) * dp(4);
                    p.setColor(withAlpha(Color.WHITE, 0.4f * edge(x, y)));
                    c.drawLine(x, y, x + dp(46) * rs[i], y, p);
                }
            }
            if (type == 4 || type == 6) {
                p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeWidth(dp(1.3f));
                int nd = showers ? 14 : 24; float top = dp(44);
                int[] used = new int[3];
                for (int i = 0; i < nd; i++) {
                    float f = (ry[i] + t * 1.5f * rs[i]) % 1f, y = top + f * (h - top), x = w * (0.34f + 0.64f * rx[i]) - f * dp(windy ? 26 : 9);
                    float e = edge(x, y);
                    if (e < 0.08f) continue;
                    int g = e > 0.7f ? 2 : e > 0.35f ? 1 : 0, k = used[g];
                    drops[g][k] = x; drops[g][k + 1] = y; drops[g][k + 2] = x - dp(windy ? 6 : 2.5f); drops[g][k + 3] = y + dp(9);
                    used[g] = k + 4;
                }
                for (int g = 0; g < 3; g++) if (used[g] > 0) { p.setColor(withAlpha(0xFFA9D0FF, 0.2f + 0.26f * g)); c.drawLines(drops[g], 0, used[g], p); }
            }
            if (type == 5) {
                p.setStyle(Paint.Style.FILL);
                for (int i = 0; i < 32; i++) {
                    float f = (ry[i] + t * (windy ? 0.3f : 0.14f) * rs[i]) % 1f, y = dp(30) + f * (h - dp(30));
                    float x = w * (0.32f + 0.66f * rx[i]) + (float) Math.sin(t * 0.9f + i) * dp(7) + (windy ? f * dp(24) : 0);
                    p.setColor(withAlpha(Color.WHITE, 0.9f * edge(x, y)));
                    c.drawCircle(x, y, dp(1.1f) + dp(0.9f) * rs[i], p);
                }
            }
            if (type == 3) {
                p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeWidth(dp(9));
                for (int i = 0; i < 4; i++) {
                    float x = w * 0.5f + (float) Math.sin(t * 0.25f + i * 1.7f) * dp(16);
                    p.setColor(withAlpha(Color.WHITE, 0.20f + 0.06f * (float) Math.sin(t + i)));
                    c.drawLine(x + dp(14) * (i % 2), dp(24) + i * dp(19), w - dp(30) - dp(18) * ((i + 1) % 2), dp(24) + i * dp(19), p);
                }
            }
            if (type == 6 && !still && t % 5.5f < 0.3f) {
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(dp(2.5f)); p.setColor(withAlpha(0xFFFFF0A8, 1f - (t % 5.5f) / 0.3f));
                float x = w - dp(110);
                c.drawLine(x, dp(46), x - dp(9), dp(66), p); c.drawLine(x - dp(9), dp(66), x + dp(3), dp(66), p); c.drawLine(x + dp(3), dp(66), x - dp(8), dp(90), p);
            }
        }
    }

    private static String weatherWord(int code, int isDay) {
        return code == 0 ? (isDay == 0 ? "Bezchmurnie" : "Słonecznie") : code <= 2 ? "Częściowo pochmurno" : code == 3 ? "Pochmurno" : code <= 48 ? "Mgła"
                : code <= 67 ? "Deszcz" : code <= 77 ? "Śnieg" : code <= 82 ? "Przelotny deszcz" : code <= 86 ? "Śnieg" : "Burza";
    }

    /** "Now playing" chip: the system reports session/track changes, nothing is polled. */
    private final List<android.media.session.MediaController> nowCtl = new ArrayList<>();
    private final android.media.session.MediaController.Callback nowCb = new android.media.session.MediaController.Callback() {
        @Override public void onPlaybackStateChanged(android.media.session.PlaybackState st) { nowSoon(); }
        @Override public void onMetadataChanged(android.media.MediaMetadata m) { nowSoon(); }
        @Override public void onSessionDestroyed() { nowSoon(); }
    };
    private final android.media.session.MediaSessionManager.OnActiveSessionsChangedListener nowSessions = this::watchSessions;
    private final Runnable nowTask = this::updateNow;
    private boolean nowOn;
    private void nowSoon() { handler.removeCallbacks(nowTask); handler.postDelayed(nowTask, 150); }

    private void watchSessions(List<android.media.session.MediaController> l) {
        for (android.media.session.MediaController m : nowCtl) m.unregisterCallback(nowCb);
        nowCtl.clear();
        if (l != null) for (android.media.session.MediaController m : l) { m.registerCallback(nowCb, handler); nowCtl.add(m); }
        nowSoon();
    }

    private void nowStart() {
        if (nowOn) return;
        try {
            android.media.session.MediaSessionManager m = (android.media.session.MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            ComponentName me = new ComponentName(this, NowService.class);
            m.addOnActiveSessionsChangedListener(nowSessions, me, handler);
            nowOn = true;
            watchSessions(m.getActiveSessions(me));
        } catch (SecurityException e) { updateNow(); } // no notification access: the chip stays hidden
    }

    private void nowStop() {
        handler.removeCallbacks(nowTask);
        if (!nowOn) return;
        nowOn = false;
        ((android.media.session.MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE)).removeOnActiveSessionsChangedListener(nowSessions);
        for (android.media.session.MediaController m : nowCtl) m.unregisterCallback(nowCb);
        nowCtl.clear();
    }

    private void updateNow() {
        String text = null; String pkg = null;
        try {
            android.media.session.MediaSessionManager m = (android.media.session.MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            for (android.media.session.MediaController mc : m.getActiveSessions(new ComponentName(this, NowService.class))) {
                android.media.session.PlaybackState st = mc.getPlaybackState();
                android.media.MediaMetadata md = mc.getMetadata();
                if (st == null || md == null || st.getState() != android.media.session.PlaybackState.STATE_PLAYING) continue;
                CharSequence t = md.getText(android.media.MediaMetadata.METADATA_KEY_TITLE);
                CharSequence a = md.getText(android.media.MediaMetadata.METADATA_KEY_ARTIST);
                if (t == null) continue;
                text = "♪  " + t + (a != null ? "  ·  " + a : "");
                pkg = mc.getPackageName();
                break;
            }
        } catch (SecurityException ignored) { }
        nowPkg = pkg;
        if (text == null) { nowChip.setVisibility(View.GONE); }
        else { nowChip.setText(text); nowChip.setVisibility(View.VISIBLE); }
    }

    private IconDrawable lastIcon;

    private TextView pill(String label, int iconType) {
        TextView p = text(11, "sans-serif-medium", 0xE6FFFFFF);
        final IconDrawable icon = new IconDrawable(iconType, 0);
        lastIcon = icon;
        p.setForeground(icon);
        p.setContentDescription(label);
        p.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        p.setTextSize(15);
        p.setMinWidth(dp(48));
        p.setSingleLine(true);
        p.setFocusable(true);
        p.setId(View.generateViewId());
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(24));
        bg.setColor(0x00FFFFFF);
        p.setBackground(bg);
        p.setOnFocusChangeListener((v, has) -> {
            if (v == menuAnchor) return;
            final int b0 = has ? 0x00FFFFFF : focusFill(), b1 = has ? focusFill() : 0x00FFFFFF;
            final int i0 = has ? 0xF2FFFFFF : focusInk(), i1 = has ? focusInk() : 0xF2FFFFFF;
            android.animation.ValueAnimator ca = android.animation.ValueAnimator.ofFloat(0f, 1f);
            ca.setDuration(has ? 160 : 240);
            final android.animation.ArgbEvaluator aev = new android.animation.ArgbEvaluator();
            ca.addUpdateListener(an -> {
                float f = (float) an.getAnimatedValue();
                bg.setColor((int) aev.evaluate(f, b0, b1));
                icon.setColor((int) aev.evaluate(f, i0, i1));
            });
            ca.start();
            if (capsuleView != null) {
                android.transition.ChangeBounds cb = new android.transition.ChangeBounds();
                cb.setDuration(260);
                android.transition.TransitionManager.beginDelayedTransition((ViewGroup) capsuleView, cb);
            }
            p.setText(has ? String.valueOf(p.getContentDescription()) : "");
            p.setTextColor(0xFF1C1C1E);
            p.setPadding(has ? dp(50) : 0, 0, has ? dp(20) : 0, 0);
            p.post(() -> {
                boolean any = false;
                for (View q : pills) any |= q.hasFocus();
                capsuleView.animate().scaleX(any ? 1f : 0.78f).scaleY(any ? 1f : 0.78f)
                        .alpha(any ? 1f : 0.7f).setDuration(280)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();
            });
            if (has && !swapping) { lastFocusedId = v.getId(); smoothScrollY(0); fadeGlow(1f); reset3d(dockCards); }
        });
        return p;
    }

    // ---------------------------------------------------------------- apps


    /** Banners/icons survive rebuilds (they used to be re-decoded each time, leaving native garbage until a GC). */
    private final android.util.LruCache<String, Drawable> artCache = new android.util.LruCache<String, Drawable>(12 << 20) {
        @Override protected int sizeOf(String k, Drawable d) {
            if (d instanceof android.graphics.drawable.BitmapDrawable && ((android.graphics.drawable.BitmapDrawable) d).getBitmap() != null)
                return ((android.graphics.drawable.BitmapDrawable) d).getBitmap().getAllocationByteCount();
            return Math.max(1, d.getIntrinsicWidth()) * Math.max(1, d.getIntrinsicHeight()) * 4;
        }
    };

    /** One tile's picture. "want" is flipped as the tile nears/leaves the screen, so queued decodes can be skipped. */
    private static final class ArtSlot {
        App app; ImageView img; View card; GradientDrawable bg;
        volatile boolean want; boolean bound;
    }
    private final List<ArtSlot> artSlots = new ArrayList<>();
    private int artScrollY;
    private final java.util.concurrent.ExecutorService artPool = java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(() -> { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND + 5); r.run(); }, "art");
        t.setDaemon(true); return t;
    });

    /** Bind pictures of tiles on screen (first) and up to half a screen away; drop those more than a screen away. */
    private void updateArt() {
        if (scroll == null || tilesReleased) return;
        artScrollY = scroll.getScrollY();
        int h = scroll.getHeight(), w = scroll.getWidth();
        if (h == 0) return;
        Rect r = new Rect();
        List<ArtSlot> near = new ArrayList<>();
        for (ArtSlot s : artSlots) {
            if (!s.card.isLaidOut() || s.card.getWidth() == 0) continue;
            r.set(0, 0, s.card.getWidth(), s.card.getHeight());
            try { scroll.offsetDescendantRectToMyCoords(s.card, r); } catch (IllegalArgumentException e) { continue; }
            int dy = Math.max(artScrollY - r.bottom, r.top - artScrollY - h), dx = Math.max(-r.right, r.left - w);
            if (dy <= 0 && dx <= 0) loadArt(s);
            else if (dy < h / 2 && dx < w / 3) near.add(s);
            else if (dy > h * 3 / 4 || dx > w / 2) {
                s.want = false;
                if (s.bound) { s.bound = false; s.img.animate().cancel(); s.img.setImageDrawable(null); }
            }
        }
        for (ArtSlot s : near) loadArt(s);
        handler.removeCallbacks(artTrim); handler.postDelayed(artTrim, SONY ? 6000 : 2500);
    }

    /** At rest keep only the pictures that are on or near the screen (plus a little for the way back). */
    private final Runnable artTrim = new Runnable() {
        @Override public void run() {
            if (tilesReleased) return;
            int keep = SONY ? 6 << 20 : 2 << 20; // decoding is slow on the Sony, so it may hold more
            java.util.Set<String> on = new java.util.HashSet<>();
            for (ArtSlot s : artSlots) if (s.bound && s.app.artKey != null && on.add(s.app.artKey)) {
                Drawable d = artCache.get(s.app.artKey); // "get" also marks it as recently used
                if (d instanceof android.graphics.drawable.BitmapDrawable) keep += ((android.graphics.drawable.BitmapDrawable) d).getBitmap().getAllocationByteCount();
            }
            if (artCache.size() > keep) { artCache.trimToSize(keep); handler.removeCallbacks(gcTask); handler.postDelayed(gcTask, 500); }
        }
    };

    private final Runnable artStat = () -> {
        int n = 0; for (ArtSlot s : artSlots) if (s.bound) n++;
        android.util.Log.i("TVArt", "loaded " + n + "/" + artSlots.size() + " tiles, cache " + (artCache.size() >> 20) + " MB");
    };

    private void loadArt(ArtSlot s) {
        if (s.bound || s.want || s.app.artSrc == null) return;
        Drawable hit = artCache.get(s.app.artKey);
        if (hit != null) { bindArt(s, hit, false); return; }
        s.want = true;
        artPool.execute(() -> {
            if (!s.want) return;
            Drawable d = artOf(s.app);
            handler.post(() -> { if (s.want && d != null) bindArt(s, d, true); });
        });
    }

    /** Decoded picture, from the cache if possible (art threads only). */
    private Drawable artOf(App a) {
        Drawable d = a.artKey == null ? null : artCache.get(a.artKey);
        if (d != null || a.artSrc == null) return d;
        try { d = a.artSrc.get(); } catch (Throwable e) { android.util.Log.w("TVArt", a.artKey + " " + e); }
        if (d != null && !tilesReleased) artCache.put(a.artKey, d);
        return d;
    }

    private void bindArt(ArtSlot s, Drawable d, boolean fade) {
        s.want = false; s.bound = true;
        Drawable.ConstantState cs = d.getConstantState(); // own instance per view: dock and "recent" tiles share a picture
        s.img.setImageDrawable(cs != null ? cs.newDrawable(getResources()) : d);
        Integer col = colorCache.get(s.app.pkg);
        if (col != null && s.app.color != col) {
            s.app.color = col;
            if (!s.app.isBanner) s.bg.setColor(darken(col, 0.45f));
        }
        s.img.animate().cancel();
        if (fade) { s.img.setAlpha(0f); s.img.animate().alpha(1f).setDuration(160).start(); } else s.img.setAlpha(1f);
    }

    /** Widest a normal tile gets on screen (focused, 1.2x), so pictures are never decoded larger than shown. */
    private int tileArtW() { return Math.round(getResources().getDisplayMetrics().widthPixels * 0.19f); }

    /** Poster file at tile size (the big tile: ~640 px), 2 bytes per pixel. */
    private Drawable fileArt(String path, boolean big) {
        BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        int w = big ? 640 : tileArtW(), n = 1;
        while (o.outWidth / (n * 2) >= w) n *= 2;
        int dw = o.outWidth / n;
        o = new BitmapFactory.Options(); o.inSampleSize = n; o.inPreferredConfig = Bitmap.Config.RGB_565;
        if (!big && dw > w) { o.inScaled = true; o.inDensity = dw; o.inTargetDensity = w; }
        Bitmap b = BitmapFactory.decodeFile(path, o);
        if (b == null) return null;
        b.setDensity(Bitmap.DENSITY_NONE);
        return new android.graphics.drawable.BitmapDrawable(getResources(), b);
    }

    private Drawable appArt(PackageManager pm, ResolveInfo ri) {
        ActivityInfo ai = ri.activityInfo;
        Drawable banner = ai.loadBanner(pm);
        if (banner == null) banner = ai.applicationInfo.loadBanner(pm);
        if (banner instanceof android.graphics.drawable.BitmapDrawable) { // oversized banners (e.g. 1281x720 = 3.7 MB) are shown at ~640 px anyway
            Bitmap bb = ((android.graphics.drawable.BitmapDrawable) banner).getBitmap();
            int tw = tileArtW();
            if (bb != null && bb.getWidth() > tw * 1.1f) {
                while (bb.getWidth() >= tw * 2) bb = Bitmap.createScaledBitmap(bb, bb.getWidth() / 2, Math.max(1, bb.getHeight() / 2), true); // halving keeps it sharp
                banner = new android.graphics.drawable.BitmapDrawable(getResources(), Bitmap.createScaledBitmap(bb, tw, Math.max(1, Math.round(bb.getHeight() * tw / (float) bb.getWidth())), true));
            }
        }
        Drawable d = banner != null ? banner : ri.loadIcon(pm);
        sampleColor(ai.packageName, d);
        return d;
    }
    private final Runnable gcTask = () -> Runtime.getRuntime().gc();

    private String appSig;
    /** What the tiles depend on: every launchable activity and where its package is installed (a new path after each update). */
    private String appSignature() {
        PackageManager pm = getPackageManager();
        StringBuilder b = new StringBuilder();
        for (ResolveInfo ri : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0)) {
            b.append(ri.activityInfo.packageName).append('/').append(ri.activityInfo.name).append('@').append(ri.activityInfo.applicationInfo.sourceDir).append(';');
        }
        return b.toString();
    }

    private void buildApps() {
        if (tilesReleased) return; // hidden: onResume rebuilds; callbacks (Watch Next, media sessions) must not refill RAM
        final long t0 = SystemClock.elapsedRealtime();
        handler.removeCallbacks(gcTask); handler.postDelayed(gcTask, 3000); // free the previous build's bitmaps promptly
        PackageManager pm = getPackageManager();
        appSig = appSignature();
        android.content.pm.ChangedPackages changed = pm.getChangedPackages(packageSeq);
        if (changed != null) { packageSeq = changed.getSequenceNumber();
            for (String n : changed.getPackageNames()) { artCache.remove("a:" + n); colorCache.remove(n); } }
        for (ArtSlot x : artSlots) x.want = false; // skip decodes queued for the old views
        artSlots.clear();
        Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        Map<String, App> byPkg = new HashMap<>();
        for (ResolveInfo ri : pm.queryIntentActivities(q, 0)) {
            ActivityInfo ai = ri.activityInfo;
            if (hidden.contains(ai.packageName) || userHidden.contains(ai.packageName) || byPkg.containsKey(ai.packageName)) continue;
            App a = new App();
            a.pkg = ai.packageName;
            a.label = String.valueOf(ri.loadLabel(pm));
            String cn = hp().getString("name_" + ai.packageName, null);
            if (cn != null && !cn.isEmpty()) a.label = cn;
            a.component = new ComponentName(ai.packageName, ai.name);
            a.isBanner = ai.getBannerResource() != 0;
            a.artKey = "a:" + a.pkg;
            a.artSrc = () -> appArt(pm, ri);
            a.color = colorOf(a.pkg);
            a.group = groupOf(ai, a);
            byPkg.put(a.pkg, a);
        }

        List<App> dock = new ArrayList<>();
        for (String p : dockList) if (byPkg.containsKey(p)) dock.add(byPkg.remove(p));
        List<App> rest = new ArrayList<>(byPkg.values());
        Collections.sort(rest, (x, y) -> x.label.compareToIgnoreCase(y.label));

        final int keepY = scroll.getScrollY();
        final View had = getCurrentFocus();
        final boolean inGrid = had != null && gridCards.contains(had);
        final boolean elsewhere = !afterRelease && had != null && had != scroll && !inGrid && !dockCards.contains(had); // top bar, panels: leave the focus alone
        rebuilding = true; // focus moves caused by swapping the tiles must not scroll the screen
        swapping = true;
        dockRow.removeAllViews();
        grid.removeAllViews();
        dockCards.clear();
        gridCards.clear();
        cardKeys.clear();
        swapping = false;

        for (int i = 0; i < dock.size(); i++) {
            View tile = tile(dock.get(i), true);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1f);
            p.setMargins(i == 0 ? 0 : dp(4), 0, i == dock.size() - 1 ? 0 : dp(4), 0);
            dockRow.addView(tile, p);
        }

        gridRows.clear();
        List<App> recent = recentApps(pm, dock, rest);
        List<App> watch = watchApps(dock, rest);
        List<String> names = new ArrayList<>(Arrays.asList(GROUPS));
        java.util.Set<String> favs = new java.util.HashSet<>(Arrays.asList(hp().getString("favs", "").split(",")));
        boolean anyFav = false;
        for (App x : rest) if (favs.contains(x.pkg)) { x.group = "Ulubione"; anyFav = true; }
        if (anyFav) names.add(0, "Ulubione");
        List<List<App>> recRows = new ArrayList<>();
        List<String> recNames = new ArrayList<>();
        try {
            org.json.JSONArray rr = new org.json.JSONArray(recsJson);
            Map<String, App> allApps = new HashMap<>();
            for (App x : dock) allApps.put(x.pkg, x);
            for (App x : rest) allApps.put(x.pkg, x);
            for (int i = 0; i < rr.length(); i++) {
                org.json.JSONObject r = rr.getJSONObject(i);
                App owner = allApps.get(r.getString("pkg"));
                if (owner == null || !dockList.contains(owner.pkg)) continue; // only apps pinned to the dock
                List<App> items = new ArrayList<>();
                org.json.JSONArray it = r.getJSONArray("items");
                for (int k = 0; k < it.length(); k++) {
                    org.json.JSONObject p = it.getJSONObject(k);
                    java.io.File pf = new java.io.File(p.getString("f"));
                    if (pf.length() == 0) continue;
                    App c = new App();
                    c.pkg = owner.pkg; c.color = owner.color; c.group = owner.group; c.row = "rec";
                    String ep = p.optString("ep", "");
                    c.label = p.getString("t") + (ep.isEmpty() || ep.equals("null") ? "" : " · " + ep);
                    c.title0 = p.getString("t"); if (!ep.isEmpty() && !ep.equals("null")) c.sub2 = ep;
                    c.artKey = "f:" + pf.getPath() + pf.lastModified(); c.artSrc = () -> fileArt(pf.getPath(), false); c.isBanner = true;
                    try { c.intent = Intent.parseUri(p.getString("i"), Intent.URI_INTENT_SCHEME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); } catch (Exception e) { continue; }
                    items.add(c);
                }
                if (items.size() >= 3) { recRows.add(items); recNames.add(owner.label + "  ·  " + r.getString("name")); }
            }
        } catch (Throwable e) { android.util.Log.w("TVRecs", "build " + e); }
        List<App> sources = inputApps();
        if (!sources.isEmpty()) names.add(0, "Źródła");
        for (int i = recNames.size() - 1; i >= 0; i--) names.add(0, "\u0002" + i);
        if (!recent.isEmpty()) names.add(0, "Ostatnio używane");
        if (!watch.isEmpty()) names.add(0, "Kontynuuj oglądanie");
        for (String gname : names) {
            List<App> part = new ArrayList<>();
            if (gname.equals("Ostatnio używane")) part = recent;
            else if (gname.equals("Kontynuuj oglądanie")) part = watch;
            else if (gname.equals("Źródła")) part = sources;
            else if (gname.startsWith("\u0002")) part = recRows.get(Integer.parseInt(gname.substring(1)));
            else for (App x : rest) if (x.group.equals(gname)) part.add(x);
            if (part.isEmpty()) continue;
            TextView sl = text(12, "sans-serif-medium", withAlpha(accent(), 0.85f));
            sl.setText((gname.startsWith("\u0002") ? recNames.get(Integer.parseInt(gname.substring(1))) : gname).toUpperCase(Locale.getDefault()));
            sl.setLetterSpacing(0.2f);
            grid.addView(sl, llp(-2, -2, dp(4), dp(2), 0, dp(14)));
            if (gname.equals("Kontynuuj oglądanie") && cols >= 4) {
                // Hero: the last watched title as a big tile with its description beside it (Netflix-style),
                // the rest as small tiles below.
                App h0 = part.get(0);
                LinearLayout hero2 = new LinearLayout(this);
                hero2.setClipChildren(false); hero2.setClipToPadding(false);
                hero2.setGravity(Gravity.CENTER_VERTICAL);
                grid.addView(hero2, llp(-1, -2, 0, 0, 0, dp(26)));
                h0.hero = true;
                hero2.addView(tile(h0, false), new LinearLayout.LayoutParams(0, -2, cols * 0.52f));
                List<View> hr = new ArrayList<>(); hr.add(gridCards.get(gridCards.size() - 1)); gridRows.add(hr);
                LinearLayout info = new LinearLayout(this);
                info.setOrientation(LinearLayout.VERTICAL);
                info.setPadding(dp(40), 0, dp(10), dp(18));
                App owner = null;
                for (App x : dock) if (x.pkg.equals(h0.pkg)) owner = x;
                for (App x : rest) if (x.pkg.equals(h0.pkg)) owner = x;
                TextView src = text(11, "sans-serif-medium", withAlpha(accent(), 0.9f));
                src.setLetterSpacing(0.2f);
                src.setText(((owner != null ? owner.label : "") + "  ·  ostatnio oglądane").toUpperCase(Locale.getDefault()));
                info.addView(src, llp(-2, -2, 0, 0, 0, dp(8)));
                TextView tt = text(30, "sans-serif-medium", Color.WHITE);
                tt.setText(h0.title0 != null ? h0.title0 : h0.label); tt.setMaxLines(2); tt.setEllipsize(android.text.TextUtils.TruncateAt.END);
                tt.setShadowLayer(dp(8), 0, 0, 0x99000000);
                info.addView(tt, llp(-1, -2, 0, 0, 0, dp(6)));
                if (h0.meta != null && !h0.meta.isEmpty()) {
                    TextView mt = text(14, "sans-serif-medium", 0xDDFFFFFF); mt.setText(h0.meta); mt.setSingleLine(true);
                    mt.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    info.addView(mt, llp(-1, -2, 0, 0, 0, dp(10)));
                }
                if (h0.desc != null) {
                    TextView ds = text(14, "sans-serif", 0xC8FFFFFF); ds.setText(h0.desc); ds.setMaxLines(4);
                    ds.setEllipsize(android.text.TextUtils.TruncateAt.END); ds.setLineSpacing(dp(3), 1f);
                    ds.setShadowLayer(dp(6), 0, 0, 0x99000000);
                    info.addView(ds, llp(-1, -2, 0, 0, 0, dp(12)));
                }
                if (h0.sub != null) {
                    TextView pg = text(13, "sans-serif-medium", 0xB3FFFFFF); pg.setText("▶  OK, aby wznowić\n" + h0.sub); pg.setMaxLines(2); pg.setLineSpacing(dp(3), 1f); pg.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    info.addView(pg, llp(-1, -2, 0, 0, 0, 0));
                }
                hero2.addView(info, new LinearLayout.LayoutParams(0, -2, cols * 0.48f));
                if (part.size() > 1) {
                    android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
                    hs.setHorizontalScrollBarEnabled(false);
                    hs.setClipChildren(false); hs.setClipToPadding(false);
                    hs.setPadding(dp(4), dp(18), dp(60), dp(26));
                    hs.setSmoothScrollingEnabled(true);
                    hs.setOnScrollChangeListener((v, x, y, ox, oy) -> updateArt());
                    LinearLayout strip = new LinearLayout(this);
                    strip.setClipChildren(false); strip.setClipToPadding(false);
                    hs.addView(strip);
                    int tw = (getResources().getDisplayMetrics().widthPixels - dp(136) - (cols - 1) * dp(20)) / cols;
                    List<View> sr = new ArrayList<>();
                    for (int k = 1; k < part.size(); k++) {
                        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(tw, -2);
                        p.setMargins(k == 1 ? 0 : dp(20), 0, 0, 0);
                        strip.addView(tile(part.get(k), false), p);
                        sr.add(gridCards.get(gridCards.size() - 1));
                    }
                    grid.addView(hs, llp(-1, -2, -dp(4), -dp(18), -dp(60), 0));
                    gridRows.add(sr);
                }
                continue;
            }
            final int cc = (gname.equals("Źródła") || Arrays.asList(GROUPS).contains(gname) || gname.equals("Ulubione")) ? 6 : cols;
            LinearLayout row = null;
            List<View> cur = null;
            for (int i = 0; i < part.size(); i++) {
                if (i % cc == 0) {
                    row = new LinearLayout(this);
                    row.setClipChildren(false);
                    row.setClipToPadding(false);
                    grid.addView(row, llp(-1, -2, 0, 0, 0, dp(26)));
                    cur = new ArrayList<>();
                    gridRows.add(cur);
                }
                View tile = tile(part.get(i), false);
                cur.add(gridCards.get(gridCards.size() - 1));
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1f);
                p.setMargins(i % cc == 0 ? 0 : dp(10), 0, i % cc == cc - 1 ? 0 : dp(10), 0);
                row.addView(tile, p);
            }
            for (int i = part.size() % cc; i != 0 && i < cc; i++) {
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, 1, 1f);
                p.setMargins(dp(10), 0, i == cc - 1 ? 0 : dp(10), 0);
                row.addView(new View(this), p);
            }
        }
        appsLabel.setVisibility(rest.isEmpty() ? View.GONE : View.VISIBLE);
        wireFocus();

        if (!dock.isEmpty()) { title.setText(dock.get(0).label); setGlow(dock.get(0).color); }
        View last = null;
        if (lastFocusedId != View.NO_ID && lastFocusedKey != null) {
            View at = lastRow < gridRows.size() && lastCol < gridRows.get(lastRow).size() ? gridRows.get(lastRow).get(lastCol) : null;
            if (at != null && lastFocusedKey.equals(cardKeys.get(at))) last = at; // same title twice in a row: stay on the right one
            else for (Map.Entry<View, String> e : cardKeys.entrySet()) if (lastFocusedKey.equals(e.getValue())) { last = e.getKey(); break; }
            if (last == null && inGrid && !gridRows.isEmpty()) { // that title is gone from the list: stay in place instead of jumping to the dock
                List<View> row = gridRows.get(Math.min(lastRow, gridRows.size() - 1));
                last = row.get(Math.min(lastCol, row.size() - 1));
            }
        }
        if (last == null && lastFocusedId != View.NO_ID && (lastFocusedKey == null || !lastFocusedKey.startsWith("g|"))) last = findViewById(lastFocusedId);
        if (elsewhere && had.isAttachedToWindow()) {
            lastFocusedId = pills.contains(had) || last == null ? had.getId() : last.getId();
            had.requestFocus();
            last = null;
        } else if (last != null) { last.requestFocus(); lastFocusedId = last.getId(); }
        else if (!dockCards.isEmpty()) dockCards.get(0).requestFocus();
        rebuilding = false;
        final View now = last;
        if (now != null && gridCards.contains(now)) {
            // The new tiles have no position until they are laid out: put the scroll back right before the first draw.
            if (scrollAnim != null) scrollAnim.cancel();
            scroll.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    scroll.getViewTreeObserver().removeOnPreDrawListener(this);
                    if (!now.isAttachedToWindow() || !now.isLaidOut()) return true;
                    if (inGrid) scroll.scrollTo(0, keepY);
                    if (now.isFocused()) scrollToRow((View) now.getParent());
                    return true;
                }
            });
        }
        android.util.Log.i("TVHome", "buildApps " + (SystemClock.elapsedRealtime() - t0) + " ms, tiles=" + (dockCards.size() + gridCards.size()));
        handler.removeCallbacks(artStat); handler.postDelayed(artStat, 4000);
    }

    /** HDMI and other passthrough inputs as tiles (Projectivy-style input shortcuts). */
    private List<App> inputApps() {
        List<App> out = new ArrayList<>();
        try {
            TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
            if (tim == null) return out;
            List<TvInputInfo> ins = new ArrayList<>();
            for (TvInputInfo t : tim.getTvInputList()) if (t.isPassthroughInput() && !t.isHidden(this)) ins.add(t);
            Collections.sort(ins, (x, y) -> inputLabel(x).compareToIgnoreCase(inputLabel(y)));
            int[][] pal = {{0xFF1E3C72, 0xFF2A5298}, {0xFF42275A, 0xFF734B6D}, {0xFF134E5E, 0xFF71B280}, {0xFF833AB4, 0xFFFD1D1D}, {0xFF232526, 0xFF414345}};
            for (int i = 0; i < ins.size(); i++) {
                TvInputInfo t = ins.get(i);
                App a = new App();
                a.pkg = ""; a.label = inputLabel(t); a.row = "input"; a.group = "Źródła";
                a.intent = new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(t.getId())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                int[] cs = pal[i % pal.length];
                a.color = cs[1];
                a.artKey = "i:" + a.label; a.isBanner = true;
                a.artSrc = () -> {
                Bitmap bm = Bitmap.createBitmap(640, 360, Bitmap.Config.RGB_565);
                Canvas c = new Canvas(bm);
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setShader(new android.graphics.LinearGradient(0, 0, 640, 360, cs[0], cs[1], Shader.TileMode.CLAMP));
                c.drawRect(0, 0, 640, 360, p); p.setShader(null);
                // HDMI plug glyph
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(10); p.setColor(0xE6FFFFFF); p.setStrokeJoin(Paint.Join.ROUND);
                Path g = new Path();
                g.moveTo(250, 110); g.lineTo(390, 110); g.lineTo(390, 140); g.lineTo(370, 165); g.lineTo(270, 165); g.lineTo(250, 140); g.close();
                c.drawPath(g, p);
                p.setStrokeWidth(6); for (int k = 0; k < 4; k++) c.drawLine(285 + k * 23, 128, 285 + k * 23, 140, p);
                p.setStyle(Paint.Style.FILL); p.setTextAlign(Paint.Align.CENTER);
                p.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                float ts = 56; p.setTextSize(ts);
                while (p.measureText(a.label) > 560 && ts > 30) { ts -= 2; p.setTextSize(ts); }
                c.drawText(a.label, 320, 255, p);
                return new android.graphics.drawable.BitmapDrawable(getResources(), bm);
                };
                out.add(a);
            }
        } catch (Throwable e) { android.util.Log.w("TVHome", "inputs", e); }
        return out;
    }

    /** Apps opened lately (from usage stats), newest first, with how long ago. Needs the GET_USAGE_STATS appop. */
    private List<App> recentApps(PackageManager pm, List<App> dock, List<App> rest) {
        List<App> out = new ArrayList<>();
        try {
            android.app.usage.UsageStatsManager um = (android.app.usage.UsageStatsManager) getSystemService(USAGE_STATS_SERVICE);
            long now = System.currentTimeMillis();
            List<android.app.usage.UsageStats> st = um.queryUsageStats(android.app.usage.UsageStatsManager.INTERVAL_DAILY, now - 14L * 86400000L, now);
            if (st == null) return out;
            Collections.sort(st, (x, y) -> Long.compare(y.getLastTimeUsed(), x.getLastTimeUsed()));
            Map<String, App> all = new HashMap<>();
            for (App a : dock) all.put(a.pkg, a);
            for (App a : rest) all.put(a.pkg, a);
            for (android.app.usage.UsageStats u : st) {
                App a = all.get(u.getPackageName());
                if (a == null || a.pkg.startsWith("com.android.") || a.pkg.contains("matrixrain") || u.getLastTimeUsed() <= 0 || u.getTotalTimeInForeground() < 20000) continue;
                boolean dup = false;
                for (App o : out) if (o.pkg.equals(a.pkg)) dup = true;
                if (dup) continue;
                App c = new App();
                c.pkg = a.pkg; c.label = a.label; c.component = a.component; c.artKey = a.artKey; c.artSrc = a.artSrc; c.isBanner = a.isBanner; c.color = a.color; c.group = a.group;
                if (u.getLastTimeUsed() <= hp().getLong("rhide_" + a.pkg, 0)) continue;
                c.row = "recent";
                long m = (now - u.getLastTimeUsed()) / 60000;
                c.sub = m < 2 ? "teraz" : m < 60 ? m + " min temu" : m < 1440 ? (m / 60) + " godz. temu" : (m / 1440) + " dn. temu";
                out.add(c);
                if (out.size() == cols) break;
            }
        } catch (Throwable ignored) { }
        return out;
    }


    private String lastWatchJson = "";

    /** Recently watched films/episodes (saved by NowService from media sessions) with how much was seen. */
    private List<App> watchApps(List<App> dock, List<App> rest) {
        List<App> out = new ArrayList<>();
        try {
            lastWatchJson = getSharedPreferences("watch", MODE_PRIVATE).getString("items", "[]");
            List<org.json.JSONObject> merged = new ArrayList<>();
            org.json.JSONArray a1 = new org.json.JSONArray(lastWatchJson), a2 = new org.json.JSONArray(wnJson);
            java.util.Set<String> lists = new java.util.HashSet<>(), hide = hp().getStringSet("wnhide", new java.util.HashSet<>());
            org.json.JSONArray seen = new org.json.JSONArray(getSharedPreferences("wnseen", MODE_PRIVATE).getString("items", "[]"));
            for (int i = 0; i < a2.length(); i++) { merged.add(a2.getJSONObject(i)); lists.add(a2.getJSONObject(i).optString("pkg")); }
            for (int i = 0; i < a1.length(); i++) {
                org.json.JSONObject o = a1.getJSONObject(i); boolean dup = false;
                if (o.optString("title").equals("\u0001")) { // title-less session (Netflix): credit its newest Watch Next entry
                    org.json.JSONObject bestW = null;
                    for (org.json.JSONObject w : merged) if (w.optString("pkg").equals(o.optString("pkg")) && (bestW == null || w.optLong("ts") > bestW.optLong("ts"))) bestW = w;
                    if (bestW != null) { if (o.optLong("ts") > bestW.optLong("ts")) bestW.put("ts", o.optLong("ts")); continue; }
                }
                for (org.json.JSONObject w : merged) if (w.optString("pkg").equals(o.optString("pkg")) && NowService.sameTitle(o.optString("title"), w)) {
                    dup = true; if (o.optLong("ts") > w.optLong("ts")) { w.put("ts", o.optLong("ts")); if (o.optLong("dur") > 0) { w.put("pos", o.optLong("pos")); w.put("dur", o.optLong("dur")); } }
                }
                if (dup) continue;
                // Not on the app's own list (any more). Almost through and the app does keep a list: it was finished, nothing to continue.
                if (o.optLong("dur") > 0 && o.optLong("pos") > o.optLong("dur") * 0.9 && lists.contains(o.optString("pkg"))) continue;
                for (int k = 0; k < seen.length(); k++) { // otherwise use the poster, description and link kept from when it was listed
                    org.json.JSONObject w = seen.getJSONObject(k);
                    if (!w.optString("pkg").equals(o.optString("pkg")) || !NowService.sameTitle(o.optString("title"), w)) continue;
                    o = new org.json.JSONObject(w.toString()).put("type", 0).put("pos", o.optLong("pos")).put("dur", o.optLong("dur")).put("ts", o.optLong("ts"));
                    break;
                }
                if (hide.contains(o.optString("pkg") + "|" + o.optString("title"))) continue;
                for (org.json.JSONObject w : merged) if (w.optString("pkg").equals(o.optString("pkg")) && w.optString("title").equals(o.optString("title"))) dup = true; // an earlier episode of a listed series
                if (!dup) merged.add(o);
            }
            Collections.sort(merged, (x, y) -> Long.compare(y.optLong("ts"), x.optLong("ts")));
            org.json.JSONArray arr = new org.json.JSONArray(merged);
            Map<String, App> all = new HashMap<>();
            for (App a : dock) all.put(a.pkg, a);
            for (App a : rest) all.put(a.pkg, a);
            for (int i = 0; i < arr.length() && out.size() < 16; i++) try { // one bad entry must not drop the whole row
                org.json.JSONObject o = arr.getJSONObject(i);
                App a = all.get(o.getString("pkg"));
                long dur = o.getLong("dur"), pos = o.getLong("pos");
                if (a == null || (dur > 0 && pos >= dur * 0.95)) continue;
                if (dur <= 0) { // title-less session (Netflix): app tile + where you stopped
                    App c = new App();
                    c.pkg = a.pkg; c.component = a.component; c.artKey = a.artKey; c.artSrc = a.artSrc; c.isBanner = a.isBanner; c.color = a.color; c.group = a.group;
                    String tt = o.getString("title");
                    c.label = tt.equals("\u0001") ? a.label : tt; c.row = "watch";
                    long ps = pos / 1000, ago = (System.currentTimeMillis() - o.optLong("ts")) / 60000;
                    c.sub = "przerwano w " + (ps >= 3600 ? (ps / 3600) + ":" + String.format(Locale.ROOT, "%02d", (ps / 60) % 60) : String.valueOf(ps / 60))
                            + ":" + String.format(Locale.ROOT, "%02d", ps % 60)
                            + (ago < 60 ? " · " + Math.max(1, ago) + " min temu" : ago < 1440 ? " · " + (ago / 60) + " godz. temu" : " · " + (ago / 1440) + " dn. temu");
                    c.sub2 = c.sub.replace("przerwano w ", "");
                    out.add(c);
                    continue;
                }
                App c = new App();
                c.pkg = a.pkg; c.component = a.component; c.artKey = a.artKey; c.artSrc = a.artSrc; c.isBanner = a.isBanner; c.color = a.color; c.group = a.group;
                c.label = o.getString("title"); c.row = "watch";
                String ep = o.optString("ep", null);
                if (o.optBoolean("wn")) {
                    String iu = o.optString("intent", null);
                    if (iu != null && !iu.isEmpty() && !iu.equals("null")) try { c.intent = Intent.parseUri(iu, Intent.URI_INTENT_SCHEME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); } catch (Exception ignored) { }
                    c.wnTitle = c.label;
                }
                java.io.File af = new java.io.File(new java.io.File(getFilesDir(), "watchart"), NowService.artKey(a.pkg, c.label));
                final String wt = c.label;
                final boolean poster = af.length() > 0, big = out.isEmpty(); // the first one is the big tile
                c.artKey = poster ? (big ? "F:" : "f:") + af.getPath() + af.lastModified() : "t:" + a.pkg + "|" + wt;
                c.isBanner = true;
                c.artSrc = () -> {
                    Drawable d = poster ? fileArt(af.getPath(), big) : null;
                    if (d != null) return d;
                    Bitmap tb = titleCard(a, wt, artOf(a));
                    return tb == null ? null : new android.graphics.drawable.BitmapDrawable(getResources(), tb);
                };
                c.sub = pos < 60000 ? "rozpoczęte · " + hm(dur / 60000) : "obejrzano " + hm(pos / 60000) + " z " + hm(dur / 60000);
                c.progress = pos / (float) dur;
                if (dur == 100000) c.sub = pos < 1000 ? "rozpoczęte" : "obejrzano " + Math.round(pos / 1000f) + "%"; // Canal+ reports progress as 0..100000
                c.title0 = c.label;
                String dsc = o.optString("desc", ""), mt = "";
                if (!dsc.isEmpty() && !dsc.equals("null")) c.desc = dsc;
                String sn = o.optString("season", ""), en = o.optString("epno", "");
                if (!sn.isEmpty() && !sn.equals("null")) mt += "Sezon " + sn;
                if (!en.isEmpty() && !en.equals("null")) mt += (mt.isEmpty() ? "" : " · ") + "Odcinek " + en;
                if (ep != null && !ep.isEmpty() && !ep.equals("null") && !ep.startsWith("Odcinek")) mt += (mt.isEmpty() ? "" : " · ") + ep;
                else if (mt.isEmpty() && ep != null && !ep.equals("null")) mt = ep;
                String yr = o.optString("year", ""); if (yr.length() >= 4 && !yr.equals("null")) mt += (mt.isEmpty() ? "" : " · ") + yr.substring(0, 4);
                String gn = o.optString("genre", ""); if (!gn.isEmpty() && !gn.equals("null")) mt += (mt.isEmpty() ? "" : " · ") + gn.replace(",", ", ");
                String rt = o.optString("rating", ""); if (!rt.isEmpty() && !rt.equals("null")) mt += (mt.isEmpty() ? "" : " · ") + rt.replaceAll(".*/", "").replaceAll("^[A-Z]{2}_(MV_|TV_)?", "").replaceAll("^(\\d+)$", "$1+");
                c.meta = mt;
                if (ep != null && !ep.isEmpty() && !ep.equals("null")) c.label = c.label + " · " + ep;
                if (o.optInt("type") == 1) { c.sub = "następny odcinek"; c.progress = -1f; }
                boolean hasS = !sn.isEmpty() && !sn.equals("null"), hasE = !en.isEmpty() && !en.equals("null");
                c.sub2 = (hasS && hasE ? "S" + sn + " O" + en + "  ·  " : "")
                        + (o.optInt("type") == 1 ? "następny" : dur == 100000 ? c.sub.replace("obejrzano ", "") : pos < 60000 ? "rozpoczęte" : hms(pos / 60000) + " z " + hms(dur / 60000));
                out.add(c);
            } catch (Exception e) { android.util.Log.w("TVWatch", "skipped item " + i, e); }
        } catch (Throwable e) { android.util.Log.w("TVWatch", "watchApps", e); }
        android.util.Log.i("TVWatch", "items=" + lastWatchJson.length() + " shown=" + out.size());
        return out;
    }

    /** Fallback thumbnail when the app gives no artwork: the app's own banner, blurred and dimmed, with the title on it. */
    private Bitmap titleCard(App a, String title, Drawable art) {
        try {
            int w = 640, h = 360;
            Bitmap small = Bitmap.createBitmap(6, 4, Bitmap.Config.ARGB_8888);
            Canvas sc = new Canvas(small);
            sc.drawColor(a.color | 0xFF000000);
            if (art != null) { android.graphics.drawable.Drawable d = art.getConstantState() != null ? art.getConstantState().newDrawable().mutate() : art; d.setBounds(0, 0, 6, 4); d.draw(sc); }
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
            Canvas c = new Canvas(out);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(small, null, new RectF(-40, -40, w + 40, h + 40), p);
            c.drawColor(0x8C000000);
            Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
            tp.setColor(Color.WHITE);
            tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            tp.setTextAlign(Paint.Align.CENTER);
            float size = 64;
            tp.setTextSize(size);
            while (tp.measureText(title) > w - 80 && size > 34) { size -= 2; tp.setTextSize(size); }
            String t = title;
            while (tp.measureText(t) > w - 80 && t.length() > 4) t = t.substring(0, t.length() - 2);
            if (!t.equals(title)) t = t.trim() + "…";
            c.drawText(t, w / 2f, h / 2f + size * 0.35f, tp);
            Paint lp = new Paint(Paint.ANTI_ALIAS_FLAG);
            lp.setColor(0xB3FFFFFF); lp.setTextSize(24); lp.setLetterSpacing(0.2f); lp.setTextAlign(Paint.Align.CENTER);
            c.drawText(a.label.toUpperCase(Locale.getDefault()), w / 2f, h - 40, lp);
            return out;
        } catch (Throwable e) { return null; }
    }

    private static String hms(long min) { return min >= 60 ? (min / 60) + ":" + String.format(Locale.ROOT, "%02d", min % 60) : min + " min"; }
    private static String hm(long min) { return min >= 60 ? (min / 60) + " godz. " + (min % 60) + " min" : min + " min"; }

    private String groupOf(ActivityInfo ai, App a) {
        String o = groupOverride.get(a.pkg);
        if (o != null) return o;
        ApplicationInfo info = ai.applicationInfo;
        if ((info.flags & ApplicationInfo.FLAG_IS_GAME) != 0 || info.category == ApplicationInfo.CATEGORY_GAME) return "Gry";
        String k = (a.pkg + " " + a.label).toLowerCase(Locale.ROOT);
        if (info.category == ApplicationInfo.CATEGORY_VIDEO || info.category == ApplicationInfo.CATEGORY_AUDIO
                || info.category == ApplicationInfo.CATEGORY_SOCIAL || info.category == ApplicationInfo.CATEGORY_NEWS) return "Streaming";
        if (a.pkg.startsWith("com.android.") || a.pkg.startsWith("com.google.android.tv") || a.pkg.contains("matrixrain") || a.pkg.contains("aurora")) return "Narzędzia";
        for (String w : new String[]{"netflix", "youtube", "disney", "hbo", "prime", "spotify", "tvp", "canal", "plex", "vod", "player", "twitch", "tidal", "music", "video", "cda", "polsat", "tubi", "apple"})
            if (k.contains(w)) return "Streaming";
        String lb = a.label.toLowerCase(Locale.ROOT);
        if (lb.endsWith(" tv") || lb.endsWith("tv") && lb.length() > 3) return "Streaming";
        return "Narzędzia";
    }

    private void saveGroups() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : groupOverride.entrySet()) sb.append(sb.length() > 0 ? ";" : "").append(e.getKey()).append('=').append(e.getValue());
        getSharedPreferences("home", MODE_PRIVATE).edit().putString("groups", sb.toString()).apply();
    }

    /** A 16:9 card with the app's banner; the name shows under it while focused. */
    private View tile(App app, boolean inDock) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setClipToPadding(false);

        FrameLayout card = new AspectFrame(this);
        card.setId(View.generateViewId());
        card.setFocusable(true);
        card.setClickable(true);
        card.setTag(app);
        card.setClipToOutline(true);
        card.setElevation(0); // shadows only on the focused card (see outline alpha) - ten soft shadows per frame cost the TV GPU ~1/3 of its budget
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            card.setOutlineSpotShadowColor(withAlpha(app.color, 0.45f));
            card.setOutlineAmbientShadowColor(withAlpha(app.color, 0.25f));
        }
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(14));
                o.setAlpha(0f); // no elevation shadow: the coloured glow (Looks.Glow) does that job for a fraction of the GPU time
            }
        });
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(app.isBanner ? 0xFF1C1C1E : darken(app.color, 0.45f));
        card.setBackground(bg);
        Looks.Rim.on(card, dp(14));

        ImageView img = new ImageView(this);
        ArtSlot slot = new ArtSlot();
        slot.app = app; slot.img = img; slot.card = card; slot.bg = bg;
        artSlots.add(slot);
        Drawable ready = app.artKey == null ? null : artCache.get(app.artKey);
        if (ready != null) bindArt(slot, ready, false); // rebuild: no flicker; updateArt() drops it if it's off screen
        if (app.isBanner) {
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            card.addView(img, new FrameLayout.LayoutParams(-1, -1));
        } else {
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            card.addView(img, new FrameLayout.LayoutParams(-1, -1));
            img.setPadding(dp(22), dp(14), dp(22), dp(14));
        }

        // Focus ring and sheen, drawn above the art.
        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(dp(14));
        ring.setStroke(dp(2), plainAccent() ? 0xE6FFFFFF : withAlpha(accent(), 0.95f));
        ring.setOrientation(GradientDrawable.Orientation.TL_BR);
        ring.setColors(new int[]{0x26FFFFFF, 0x00FFFFFF, 0x00FFFFFF});
        View shine = new View(this);
        shine.setBackground(ring);
        shine.setAlpha(0f);
        shine.forceHasOverlappingRendering(false);
        card.addView(shine, new FrameLayout.LayoutParams(-1, -1));
        View sweep = new View(this);
        sweep.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x00FFFFFF, 0x66FFFFFF, 0x00FFFFFF}));
        sweep.setAlpha(0f);
        card.addView(sweep, new FrameLayout.LayoutParams(dp(70), -1));

        if (app.progress >= 0f) {
            final float frac = Math.max(0.02f, Math.min(1f, app.progress));
            View bar = new View(this) {
                private final Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
                @Override protected void onDraw(Canvas c) {
                    float h = getHeight(), w = getWidth();
                    bp.setColor(0x66FFFFFF);
                    c.drawRoundRect(new RectF(0, 0, w, h), h / 2, h / 2, bp);
                    bp.setColor(0xFFFFFFFF);
                    c.drawRoundRect(new RectF(0, 0, w * frac, h), h / 2, h / 2, bp);
                }
            };
            FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(-1, dp(4), Gravity.BOTTOM);
            bl.setMargins(dp(12), 0, dp(12), dp(10));
            card.addView(bar, bl);
        }
        box.addView(card, new LinearLayout.LayoutParams(-1, -2));
        // Sony: a resting tile (rounded clip, art, label) is one ready-made texture instead of being redrawn every frame.
        final Runnable restTile = () -> { if (!card.isFocused()) box.setLayerType(View.LAYER_TYPE_HARDWARE, null); };
        if (SONY) restTile.run();

        // Caption: the title on one line, progress or time on its own line below; both end with "…" when too long.
        LinearLayout label = new LinearLayout(this);
        label.setOrientation(LinearLayout.VERTICAL);
        label.setAlpha(0.72f);
        label.forceHasOverlappingRendering(false); // two lines of text never overlap: without this every caption gets its own off-screen buffer
        if (!inDock && !app.hero) { // the big tile has its description beside it
            String second = app.sub2 != null ? app.sub2 : app.sub;
            TextView l1 = text(11, "sans-serif-medium", Color.WHITE);
            l1.setText(app.title0 != null ? app.title0 : app.label);
            TextView l2 = second == null || second.isEmpty() ? null : text(10, "sans-serif", 0xC8FFFFFF);
            if (l2 != null) l2.setText(second);
            for (TextView l : new TextView[]{l1, l2}) if (l != null) {
                l.setSingleLine(true); l.setEllipsize(android.text.TextUtils.TruncateAt.END); l.setGravity(Gravity.CENTER);
                label.addView(l, llp(-1, -2, 0, l == l1 ? 0 : dp(1), 0, 0));
            }
            box.addView(label, llp(-1, -2, 0, dp(10), 0, 0));
        }
        final float big = focusScale(app);
        final Looks.Glow glowRing = inDock ? null : new Looks.Glow(card, big, dp(9) / 10f, () -> app.color); // the dock has one light of its own

        cardKeys.put(card, (inDock ? "d|" : "g|") + app.row + "|" + app.pkg + "|" + app.label);
        card.setLongClickable(true);
        card.setOnLongClickListener(v -> { showAppMenu(app, v); return true; });
        card.setOnClickListener(v -> {
            if (app.intent != null) { launchFrom(app.intent, v); return; }
            final Intent li = new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                    .setComponent(app.component)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            // Press feedback: a quick "push in", then the app grows out of the tile.
            final float s0 = v.getScaleX();
            v.animate().cancel();
            v.animate().scaleX(s0 * 0.92f).scaleY(s0 * 0.92f).setDuration(90).setInterpolator(new DecelerateInterpolator())
                    .withEndAction(() -> {
                        launchFrom(li, v);
                        v.animate().scaleX(s0).scaleY(s0).setDuration(220).setInterpolator(new android.view.animation.OvershootInterpolator(2f)).start();
                    }).start();
        });
        card.setOnFocusChangeListener((v, has) -> {
            if (v == menuAnchor) return;
            float s = has ? big : 1f;
            if (inDock) {
                handler.removeCallbacks(dockDark);
                if (has) dockGlow.moveTo(v, app.color, SONY ? 160 : 460); else handler.post(dockDark);
            } else {
                if (has && box.getBackground() == null) box.setBackground(glowRing);
                glowRing.show(has, SONY ? 140 : has ? 260 : 200);
            }
            v.invalidateOutline();
            if (SONY) { handler.removeCallbacks(restTile); if (has) box.setLayerType(View.LAYER_TYPE_NONE, null); else handler.postDelayed(restTile, 220); }
            // Raise the whole tile (and its grid row) above its neighbours so the scaled card is never overlapped.
            if (has) box.setTranslationZ(dp(40));
            else android.animation.ObjectAnimator.ofFloat(box, View.TRANSLATION_Z, 0f).setDuration(260).start();
            if (box.getParent() instanceof View) {
                View rowV = (View) box.getParent();
                if (rowV != dockRow) {
                    if (has) rowV.setTranslationZ(dp(40));
                    else android.animation.ObjectAnimator.ofFloat(rowV, View.TRANSLATION_Z, 0f).setDuration(260).start();
                }
            }
            (SONY ? v.animate().withLayer() : v.animate()).scaleX(s).scaleY(s).translationZ(has && !SONY ? dp(14) : 0)
                    .setInterpolator(has && !SONY ? new OvershootInterpolator(1.8f) : new DecelerateInterpolator())
                    .setDuration(SONY ? 150 : has ? 320 : 200).start();
            shine.animate().alpha(has ? 1f : 0f).setDuration(SONY ? 160 : has ? 220 : 320).start();
            if (has && !SONY) {
                sweep.animate().cancel();
                sweep.setTranslationX(-dp(90));
                sweep.setAlpha(1f);
                sweep.animate().translationX(v.getWidth() + dp(20)).setDuration(700)
                        .setInterpolator(new DecelerateInterpolator(1.5f))
                        .withEndAction(() -> sweep.setAlpha(0f)).start();
            }
            label.animate().alpha(has ? 1f : 0.72f).translationY(has ? card.getHeight() * (big - 1f) / 2f : 0).setDuration(SONY ? 150 : 240).start();
            if (!has) return;
            if (swapping) return; // the system parks the focus somewhere while tiles are being removed: not the user's choice
            lastFocusedId = v.getId();
            lastFocusedKey = cardKeys.get(v);
            if (!rebuilding && !inDock) for (int i = 0; i < gridRows.size(); i++) { int c = gridRows.get(i).indexOf(v); if (c >= 0) { lastRow = i; lastCol = c; break; } }
            if (inDock) {
                int di = dockCards.indexOf(v);
                showBackdrop(app, di, dockCards.size());
                if (!SONY && lastDockIdx >= 0 && di != lastDockIdx) v.setRotationY(-(di - lastDockIdx) * 24f);
                lastDockIdx = di;
                apply3d(dockCards, di, dockCards.size());
                                title.setText(app.label);
                title.animate().alpha(1f).setDuration(200).start();
                animateGlow(app.color);
                fadeGlow(1f);
                smoothScrollY(0);
            } else {
                reset3d(dockCards);
                apply3d(gridCards, gridCards.indexOf(v), cols);
                fadeGlow(0.35f);
                title.animate().alpha(0f).setDuration(200).start();
                if (!SONY && !rebuilding && scroll.getScrollY() == 0) cascade();
                scrollToRow(box);
            }
        });

        (inDock ? dockCards : gridCards).add(card);
        return box;
    }

    /** How much the focused tile grows. It grows into the gaps; the neighbours never move. */
    private static float focusScale(App a) { return a.hero ? 1.03f : 1.2f; }

    /** Explicit D-pad targets: one row per press, ends of rows and of the top bar don't wrap. */
    private void wireFocus() {
        int d = dockCards.size(), g = gridCards.size();
        for (int i = 0; i < pills.size(); i++) {
            View p = pills.get(i);
            p.setNextFocusLeftId(i == 0 ? p.getId() : pills.get(i - 1).getId());
            p.setNextFocusRightId(i == pills.size() - 1 ? p.getId() : pills.get(i + 1).getId());
            p.setNextFocusUpId(p.getId());
            p.setNextFocusDownId(d > 0 ? dockCards.get(Math.min(d - 1, d / 2)).getId() : p.getId());
        }
        int topId = pills.get(0).getId();
        for (int i = 0; i < d; i++) {
            View c = dockCards.get(i);
            c.setNextFocusUpId(topId);
            c.setNextFocusLeftId(i == 0 ? c.getId() : dockCards.get(i - 1).getId());
            c.setNextFocusRightId(i == d - 1 ? c.getId() : dockCards.get(i + 1).getId());
            c.setNextFocusDownId(g > 0 ? gridRows.get(0).get(Math.min(i, gridRows.get(0).size() - 1)).getId() : c.getId());
        }
        java.util.Set<View> seenUp = new java.util.HashSet<>();
        for (int r = 0; r < gridRows.size(); r++) {
            List<View> cur = gridRows.get(r);
            for (int col = 0; col < cur.size(); col++) {
                View c = cur.get(col);
                if (!seenUp.add(c)) { // spans two rows (hero tile): keep its first "up", update down/right
                    if (r < gridRows.size() - 1) { List<View> nx = gridRows.get(r + 1); c.setNextFocusDownId(nx.get(Math.min(col, nx.size() - 1)).getId()); }
                    continue;
                }
                if (r == 0) c.setNextFocusUpId(d > 0 ? dockCards.get(Math.min(col, d - 1)).getId() : topId);
                else { List<View> pr = gridRows.get(r - 1); c.setNextFocusUpId(pr.get(Math.min(col, pr.size() - 1)).getId()); }
                if (r < gridRows.size() - 1) { List<View> nx = gridRows.get(r + 1); c.setNextFocusDownId(nx.get(Math.min(col, nx.size() - 1)).getId()); }
                else c.setNextFocusDownId(c.getId());
                c.setNextFocusLeftId(col == 0 ? c.getId() : cur.get(col - 1).getId());
                c.setNextFocusRightId(col == cur.size() - 1 ? c.getId() : cur.get(col + 1).getId());
            }
        }
    }

    private TextView footStorage, footTv, footVer, updBtn, rebootBtn;
    private View footInfo, footLogo, footActions;
    private boolean rebootShown;
    static final String UPDATE_REPO = "Carrot79PL/tv-home";

    /** "Down" on the last app row: logo (and info) glide up, the action pills rise in beneath them. */
    private boolean revealRebootBtn() {
        if (footActions == null || rebootShown) return false;
        View f = getCurrentFocus();
        if (f == null) return false;
        View row = f;
        while (row.getParent() instanceof View && row.getParent() != grid) row = (View) row.getParent();
        if (row.getParent() != grid || grid.indexOfChild(row) != grid.getChildCount() - 1) return false;
        rebootShown = true;
        android.view.animation.PathInterpolator ease = new android.view.animation.PathInterpolator(0.22f, 0.61f, 0.36f, 1f);
        footLogo.animate().translationY(-dp(26)).setDuration(420).setInterpolator(ease).start();
        footInfo.animate().translationY(-dp(26)).setDuration(420).setInterpolator(ease).start();
        footActions.setVisibility(View.VISIBLE);
        footActions.animate().alpha(1f).translationY(0).setStartDelay(90).setDuration(380).setInterpolator(ease).start();
        updBtn.setFocusable(true); rebootBtn.setFocusable(true);
        updBtn.requestFocus();
        smoothScrollY(Math.max(0, content.getHeight() - scroll.getHeight()));
        return true;
    }

    private void hideRebootBtn() {
        if (footActions == null || !rebootShown) return;
        View f = getCurrentFocus();
        if (f == updBtn || f == rebootBtn) return;
        rebootShown = false;
        updBtn.setFocusable(false); rebootBtn.setFocusable(false);
        android.view.animation.PathInterpolator ease = new android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f);
        footActions.animate().alpha(0f).translationY(dp(14)).setStartDelay(0).setDuration(220).setInterpolator(ease)
                .withEndAction(() -> { if (!rebootShown) footActions.setVisibility(View.INVISIBLE); }).start();
        footLogo.animate().translationY(0).setDuration(360).setInterpolator(ease).start();
        footInfo.animate().translationY(0).setDuration(360).setInterpolator(ease).start();
    }

    private TextView footPill(String label, Runnable action) {
        final TextView b = text(13, "sans-serif-medium", 0xF2FFFFFF);
        b.setText(label);
        b.setSingleLine(true);
        b.setPadding(dp(18), dp(9), dp(18), dp(9));
        b.setFocusable(false); b.setClickable(true);
        b.setId(View.generateViewId());
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(20)); bg.setColor(0x1FFFFFFF); bg.setStroke(dp(1), 0x2EFFFFFF);
        b.setBackground(bg);
        Looks.Rim.on(b, dp(20));
        b.setOnFocusChangeListener((v, has) -> {
            if (v == menuAnchor) return;
            bg.setColor(has ? focusFill() : 0x1FFFFFFF);
            bg.setStroke(dp(1), has ? 0x00FFFFFF : 0x2EFFFFFF);
            b.setTextColor(has ? focusInk() : 0xF2FFFFFF);
            b.animate().scaleX(has ? 1.05f : 1f).scaleY(has ? 1.05f : 1f).setDuration(160).start();
            if (!has) handler.post(this::hideRebootBtn);
        });
        b.setOnClickListener(v -> action.run());
        return b;
    }

    /** Full-width black footer under all apps: storage, TV model, launcher version and the author's logo.
     *  One more "down" reveals: Sprawdź aktualizacje · Uruchom ponownie TV. */
    private View buildFooter() {
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(Color.BLACK);
        f.setClipChildren(false);
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.HORIZONTAL);
        footStorage = footItem(info, "PAMIĘĆ");
        footTv = footItem(info, "TELEWIZOR");
        footVer = footItem(info, "LAUNCHER");
        footInfo = info;
        f.addView(info, lp(-2, -2, Gravity.CENTER_VERTICAL | Gravity.START, dp(68), 0, 0, 0));
        android.widget.ImageView logo = new android.widget.ImageView(this);
        try (java.io.InputStream in = getAssets().open("logo_tm.png")) { logo.setImageBitmap(BitmapFactory.decodeStream(in)); } catch (Exception ignored) { }
        logo.setAdjustViewBounds(true);
        logo.setAlpha(0.9f);
        footLogo = logo;
        f.addView(logo, lp(-2, dp(58), Gravity.CENTER_VERTICAL | Gravity.END, 0, 0, dp(68), 0));
        LinearLayout acts = new LinearLayout(this);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        updBtn = footPill("Aktualizacje", this::showLauncherUpdate);
        rebootBtn = footPill("Uruchom ponownie TV", this::confirmReboot);
        acts.addView(updBtn);
        acts.addView(rebootBtn, llp(-2, -2, dp(12), 0, 0, 0));
        updBtn.setNextFocusLeftId(updBtn.getId()); rebootBtn.setNextFocusRightId(rebootBtn.getId());
        updBtn.setNextFocusDownId(updBtn.getId()); rebootBtn.setNextFocusDownId(rebootBtn.getId());
        acts.setAlpha(0f); acts.setTranslationY(dp(14)); acts.setVisibility(View.INVISIBLE);
        footActions = acts;
        f.addView(acts, lp(-2, -2, Gravity.BOTTOM | Gravity.END, 0, 0, dp(68), dp(20)));
        f.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(150)));
        updateFooter();
        return f;
    }

    // ---------------------------------------------------------------- self-update from GitHub releases

    private String updVersion, updUrl;
    private boolean updBusy;

    private static int cmpVer(String a, String b) {
        String[] x = a.replaceAll("[^0-9.]", "").split("\\."), y = b.replaceAll("[^0-9.]", "").split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length && !x[i].isEmpty() ? Integer.parseInt(x[i]) : 0, q = i < y.length && !y[i].isEmpty() ? Integer.parseInt(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }

    private String myVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return "0"; }
    }

    private java.io.File updFile() { return new java.io.File(getExternalFilesDir(null), "update.apk"); }

    /** Background: once per 12 h look at the latest release and pre-download a newer APK. */
    private void autoCheckUpdate() {
        android.content.SharedPreferences hp = hp();
        if (updBusy || System.currentTimeMillis() - hp.getLong("updcheck", 0) < 12 * 3600_000L) return;
        hp.edit().putLong("updcheck", System.currentTimeMillis()).apply();
        fetchRelease(false);
    }

    private void checkUpdate() {
        if (updBusy) return;
        updBtn.setText("Sprawdzanie…");
        fetchRelease(true);
    }

    private void fetchRelease(final boolean interactive) {
        updBusy = true;
        new Thread(() -> {
            String msg = null;
            try {
                org.json.JSONObject r = new org.json.JSONObject(netGet("https://api.github.com/repos/" + UPDATE_REPO + "/releases/latest"));
                String tag = r.getString("tag_name");
                hp().edit().putString("updnotes", r.optString("body")).putString("updnotesv", tag.replaceFirst("^v", "")).putLong("updcheck", System.currentTimeMillis()).apply();
                String url = null;
                org.json.JSONArray as = r.getJSONArray("assets");
                for (int i = 0; i < as.length(); i++) {
                    String u = as.getJSONObject(i).getString("browser_download_url");
                    if (u.endsWith(".apk")) url = u;
                }
                if (url == null || cmpVer(tag, myVersion()) <= 0) msg = "Masz najnowszą wersję (" + myVersion() + ")";
                else {
                    updVersion = tag.replaceFirst("^v", ""); updUrl = url;
                    if (!hp().getString("upddone", "").equals(updVersion) || !updFile().exists()) download(url, interactive);
                    hp().edit().putString("upddone", updVersion).apply();
                }
            } catch (java.io.FileNotFoundException e) {
                msg = "Brak wydań w repozytorium " + UPDATE_REPO;
            } catch (Throwable t) {
                android.util.Log.w("TVUpdate", "check failed", t);
                msg = "Nie udało się sprawdzić aktualizacji";
                hp().edit().remove("upddone").apply();
            }
            final String m = msg;
            updBusy = false;
            runOnUiThread(() -> {
                updBtn.setText(updVersion != null && m == null ? "Zainstaluj " + updVersion : "Aktualizacje");
                updateFooter();
                if (!interactive) return;
                if (m != null) android.widget.Toast.makeText(this, m, android.widget.Toast.LENGTH_LONG).show();
                else showLauncherUpdate();
            });
        }).start();
    }

    private void download(String url, boolean interactive) throws java.io.IOException {
        java.io.File out = updFile(), tmp = new java.io.File(out.getPath() + ".part");
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(30000);
        long total = c.getContentLengthLong(), got = 0; int lastPct = -1;
        try (java.io.InputStream in = c.getInputStream(); java.io.FileOutputStream fo = new java.io.FileOutputStream(tmp)) {
            byte[] buf = new byte[65536]; int k;
            while ((k = in.read(buf)) > 0) {
                fo.write(buf, 0, k); got += k;
                final int pct = total > 0 ? (int) (got * 100 / total) : -1;
                if (interactive && pct != lastPct && pct % 5 == 0) { lastPct = pct; runOnUiThread(() -> updBtn.setText("Pobieranie… " + pct + "%")); }
            }
        }
        if (!tmp.renameTo(out)) throw new java.io.IOException("rename");
    }

    /** Everything about the launcher's own version in one panel. */
    private void showLauncherUpdate() {
        final String mine = myVersion();
        boolean ready = updVersion != null && !updBusy && updFile().exists() && cmpVer(updVersion, mine) > 0;
        List<View> rows = new ArrayList<>();
        if (ready) rows.add(menuRow("Zainstaluj " + updVersion, 29, this::installUpdate));
        else {
            long at = hp().getLong("updcheck", 0);
            Sheet.Row c = menuRow("Sprawdź aktualizacje", 29, this::checkUpdate);
            if (updBusy) c.value("trwa…");
            else if (at > 0) c.value(new SimpleDateFormat(android.text.format.DateUtils.isToday(at) ? "'dziś' H:mm" : "d.MM", new Locale("pl")).format(new java.util.Date(at)));
            rows.add(c);
        }
        if (!hp().getString("updnotes", "").trim().isEmpty())
            rows.add(new Sheet.Row(this, skin, "Co nowego w " + hp().getString("updnotesv", ""), 19).run(() -> { closeSheet(false); showNotes(); }));
        rows.add(menuRow("Zainstaluj ponownie " + mine, 27, () -> showUpdater(mine, false, true)));
        rows.add(ccToggle("Aktualizuj automatycznie", 25, new boolean[]{hp().getBoolean("updauto", false)}, on ->
                hp().edit().putBoolean("updauto", on).apply()));
        Sheet s = new Sheet(this, skin).center(440).message(ready
                ? "Nowa wersja jest pobrana. Instalacja trwa do pół minuty, a ustawienia i dock zostają."
                : "Ponowna instalacja naprawia uszkodzony launcher. Automatyczna rusza, gdy telewizor przez 10 minut stoi bezczynnie na ekranie głównym.");
        s.push("TV Home " + mine, rows);
        openSheet(s, null, "launcher update");
    }

    private void showNotes() {
        StringBuilder b = new StringBuilder();
        for (String line : hp().getString("updnotes", "").split("\r?\n")) {
            String l = line.trim().replace("**", "").replace("`", "");
            if (l.isEmpty()) continue;
            if (!l.startsWith("- ")) break; // the list of changes; what follows is for people installing by hand
            if (b.length() + l.length() > 760) { b.append("\n…"); break; }
            if (b.length() > 0) b.append('\n');
            b.append("•  ").append(l.substring(2));
        }
        Sheet s = new Sheet(this, skin).center(560).message(b.length() == 0 ? "To wydanie nie ma opisu zmian." : b.toString());
        s.push("Co nowego w " + hp().getString("updnotesv", ""), Arrays.asList(menuRow("Wróć", 21, this::showLauncherUpdate)));
        openSheet(s, null, "notes");
    }

    /** Idle for ten minutes on the home screen: nobody is watching, so a downloaded update may go in. */
    private final Runnable autoInstall = () -> {
        if (!this.idle || !this.resumedNow || updBusy || updVersion == null || !updFile().exists() || !hp().getBoolean("updauto", false)) return;
        exitIdle(true);
        installUpdate();
    };

    private Updater updater;

    /** Silent install through the TV's own adbd (same one-time permission as the reboot button), shown step by step. */
    private void installUpdate() { showUpdater(updVersion, false, false); }

    private void showUpdater(String to, boolean goOn, boolean again) {
        if (updater != null) return;
        closeSheet(false);
        String mine = myVersion();
        updater = new Updater(this, skin, goOn ? hp().getString(Updater.K_FROM, mine) : mine, to, again, this::closeUpdater);
        rootFrame.addView(updater, new FrameLayout.LayoutParams(-1, -1));
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (goOn) updater.resume(mine);
        else {
            updater.setAlpha(0f);
            updater.animate().alpha(1f).setDuration(200).start();
            updater.begin();
        }
    }

    private void closeUpdater() {
        final Updater u = updater;
        if (u == null) return;
        updater = null;
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        u.animate().alpha(0f).setDuration(180).withEndAction(() -> rootFrame.removeView(u)).start();
        findDownloaded();
        kickIdle();
    }

    /** An update downloaded before a restart is offered again without the network; one already installed is removed. */
    private void findDownloaded() {
        new Thread(() -> {
            java.io.File f = updFile();
            android.content.pm.PackageInfo n = f.exists() ? getPackageManager().getPackageArchiveInfo(f.getPath(), 0) : null;
            final String v = n != null && getPackageName().equals(n.packageName) && cmpVer(n.versionName, myVersion()) > 0 ? n.versionName : null;
            if (v == null && f.exists() && !updBusy) f.delete();
            runOnUiThread(() -> {
                if (updBusy || updBtn == null) return;
                updVersion = v;
                if (v != null) hp().edit().putString("upddone", v).apply();
                updBtn.setText(v != null ? "Zainstaluj " + v : "Aktualizacje");
                updateFooter();
            });
        }).start();
    }

    private void confirmReboot() {
        ask("Uruchomić telewizor ponownie?", "Telewizor zostanie natychmiast zrestartowany (twardy restart). Otwarte aplikacje zostaną zamknięte.",
                menuRow("Anuluj", 21, () -> { }), menuRow("Uruchom ponownie", 27, this::doReboot));
    }

    /** Reboot through the TV's own adbd (one-time "allow debugging" prompt); fallback: the system power menu. */
    private void doReboot() {
        android.widget.Toast.makeText(this, "Restartuję telewizor…", android.widget.Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                AdbSelf.shell(getFilesDir(), "reboot", m -> runOnUiThread(() ->
                        android.widget.Toast.makeText(this, m, android.widget.Toast.LENGTH_LONG).show()));
            } catch (Throwable t) {
                android.util.Log.w("TVReboot", "adb failed", t);
                runOnUiThread(() -> {
                    MenuService ms = MenuService.inst;
                    if (ms != null && ms.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)) {
                        android.widget.Toast.makeText(this, "Wybierz „Uruchom ponownie” w menu zasilania", android.widget.Toast.LENGTH_LONG).show();
                    } else {
                        android.widget.Toast.makeText(this, "Nie udało się zrestartować (włącz debugowanie sieciowe)", android.widget.Toast.LENGTH_LONG).show();
                    }
                });
            }
        }).start();
    }

    private TextView footItem(LinearLayout parent, String head) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView h = text(10, "sans-serif-medium", accentSoft(0x80FFFFFF));
        h.setText(head); h.setLetterSpacing(0.22f);
        col.addView(h);
        TextView v = text(13, "sans-serif", 0xD9FFFFFF);
        col.addView(v, llp(-2, -2, 0, dp(6), 0, 0));
        parent.addView(col, llp(-2, -2, 0, 0, dp(56), 0));
        return v;
    }

    private static String gb(long b) { return String.format(new Locale("pl"), "%.1f GB", b / 1e9); }

    private void updateFooter() {
        if (footStorage == null) return;
        try {
            android.os.StatFs st = new android.os.StatFs(android.os.Environment.getDataDirectory().getPath());
            String mem = gb(st.getAvailableBytes()) + " wolne z " + gb(st.getTotalBytes());
            java.io.File usb = storeDir("netwalls");
            if (onUsb(usb)) { android.os.StatFs su = new android.os.StatFs(usb.getPath()); mem += "\nPendrive: " + gb(su.getAvailableBytes()) + " wolne z " + gb(su.getTotalBytes()); }
            long[] ram = tmMem();
            footStorage.setText(mem + "\nRAM: " + tmGb(ram[0]) + " GB wolne z " + tmGb(ram[1]) + " GB");
        } catch (Throwable t) { footStorage.setText("—"); }
        String brand = android.os.Build.MANUFACTURER == null ? "" : android.os.Build.MANUFACTURER;
        brand = brand.isEmpty() ? "" : Character.toUpperCase(brand.charAt(0)) + brand.substring(1) + " ";
        footTv.setText(brand + android.os.Build.MODEL + "\nAndroid " + android.os.Build.VERSION.RELEASE);
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            String v = "TV Home " + pi.versionName + " (" + pi.versionCode + ")\n" + (updVersion != null && cmpVer(updVersion, pi.versionName) > 0
                    ? "dostępna wersja " + updVersion
                    : "zbudowano " + new SimpleDateFormat("d.MM.yyyy", Locale.getDefault()).format(new java.util.Date(pi.lastUpdateTime)));
            footVer.setText(v);
        } catch (Exception e) { footVer.setText("TV Home"); }
    }

    private boolean rebuilding, swapping, afterRelease;
    private int lastRow, lastCol;

    /** Home -> rows: the tiles come up one after another, following the scroll. They start below the screen, so nothing blinks. */
    private void cascade() {
        int line = 0, limit = scroll.getHeight();
        for (int i = 0; i < grid.getChildCount() && grid.getChildAt(i).getTop() < limit; i++) {
            View row = grid.getChildAt(i);
            if (row instanceof android.widget.HorizontalScrollView) row = ((ViewGroup) row).getChildAt(0);
            if (!(row instanceof ViewGroup)) { rise(row, line * 90L); continue; } // a heading comes with its row
            ViewGroup g = (ViewGroup) row;
            for (int k = 0; k < g.getChildCount() && k < 7; k++) rise(g.getChildAt(k), line * 90L + k * 60L);
            line++;
        }
    }
    private void rise(View v, long delay) {
        v.animate().cancel();
        v.forceHasOverlappingRendering(false); // fading through an off-screen buffer would cut off the ring of the enlarged tile
        v.setAlpha(0f);
        v.setTranslationY(dp(70));
        v.animate().translationY(0f).setStartDelay(delay).setDuration(560)
                .setInterpolator(new android.view.animation.PathInterpolator(0.16f, 0.84f, 0.3f, 1f)).start();
        // brightness on a gentler curve than the movement, otherwise the tiles light up almost at once
        android.animation.ObjectAnimator f = android.animation.ObjectAnimator.ofFloat(v, View.ALPHA, 0f, 1f);
        f.setAutoCancel(true); f.setStartDelay(delay); f.setDuration(620);
        f.setInterpolator(new android.view.animation.PathInterpolator(0.35f, 0f, 0.35f, 1f));
        f.start();
    }

    private void scrollToRow(View tileBox) {
        if (rebuilding) return;
        if (tileBox.getParent() instanceof View && ((View) tileBox.getParent()).getParent() instanceof android.widget.HorizontalScrollView) {
            final android.widget.HorizontalScrollView hs = (android.widget.HorizontalScrollView) ((View) tileBox.getParent()).getParent();
            final int x = Math.max(0, tileBox.getLeft() - tileBox.getWidth() - dp(20));
            hs.post(() -> hs.smoothScrollTo(x, 0));
        }
        View row = (View) tileBox.getParent();
        while (row.getParent() instanceof View && row.getParent() != grid) row = (View) row.getParent();
        final int at = grid.indexOfChild(row), last = grid.getChildCount() - 1;
        if (at < 0) return;
        if (at == last) updateFooter();
        // The last stop shows the footer; a little space above it makes that stop fall on a whole row as well.
        int pad = grid.getPaddingBottom(), end = content.getHeight() - pad - scroll.getHeight();
        int want = Math.max(0, Math.max(rowStop(last, end), end) - end);
        if (want != pad) {
            grid.setPadding(0, 0, 0, want);
            handler.post(() -> { if (tileBox.isAttachedToWindow() && tileBox.hasFocus()) scrollToRow(tileBox); });
            return;
        }
        smoothScrollY(Math.max(0, Math.min(at == last ? end + pad : rowStop(at, 0), end + pad)));
    }

    /** Scroll position for a row: always the clean top of a section or row, never the middle of a tile. The row above stays
     *  visible when both fit on the screen (for the first row that is the dock). */
    private int rowStop(int at, int min) {
        View row = grid.getChildAt(at);
        int bottom = grid.getTop() + row.getBottom(), screenH = scroll.getHeight(), own = blockTop(at), prev = at - 1;
        while (prev >= 0 && grid.getChildAt(prev) instanceof TextView) prev--;
        int above = prev >= 0 ? blockTop(prev) : hero.getTop() + ((View) dockRow.getParent()).getTop() + dockRow.getTop() - dp(22);
        return above >= min && bottom + dp(prev >= 0 ? 44 : 4) - above <= screenH ? above : own;
    }

    private int blockTop(int i) {
        View v = grid.getChildAt(i);
        if (i > 0 && grid.getChildAt(i - 1) instanceof TextView) return grid.getTop() + grid.getChildAt(i - 1).getTop() - dp(24);
        return grid.getTop() + v.getTop() + (v instanceof android.widget.HorizontalScrollView ? v.getPaddingTop() : 0) - dp(20);
    }

    // ---------------------------------------------------------------- inputs

    // ---- the open panel

    private Sheet sheet;
    /** The tile or pill the open panel came from: it keeps its focused look and gets the cursor back. */
    private View menuAnchor;
    private boolean rebuildWanted;

    private final Sheet.Skin skin = new Sheet.Skin() {
        @Override public int fill() { return focusFill(); }
        @Override public int ink() { return focusInk(); }
        @Override public Bitmap glass() { return wall == null ? null : wall.glass(); }
        @Override public TextView text(float sp, String family, int color) { return MainActivity.this.text(sp, family, color); }
    };

    private void openSheet(Sheet s, View from, String what) {
        closeSheet(false);
        View f = getCurrentFocus();
        menuAnchor = f != null && f != scroll ? f : null;
        sheet = s;
        s.open(rootFrame, from != null ? from : menuAnchor, what, () -> sheetClosed(s));
        scroll.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
    }

    private void closeSheet(boolean animate) { if (sheet != null) sheet.close(animate); }

    private void sheetClosed(Sheet s) {
        if (sheet != s) return;
        sheet = null;
        if (wall != null) wall.setZooming(resumedNow);
        ccSeg = null; ccVolText = null; ccVolIcon = null; wxShown = null;
        tmPage = tmRam = tmAll = null; tmProcs.clear();
        scroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        View a = menuAnchor;
        if (a != null && a.isAttachedToWindow()) a.requestFocus();
        menuAnchor = null;
        if (a == null || !a.hasFocus()) {
            if (a != null && a.getOnFocusChangeListener() != null) a.getOnFocusChangeListener().onFocusChange(a, false);
            View last = lastFocusedId == View.NO_ID ? null : findViewById(lastFocusedId);
            if (last == null && !dockCards.isEmpty()) last = dockCards.get(0);
            if (last != null) last.requestFocus();
        }
        if (rebuildWanted) { rebuildWanted = false; rebuildLater(); }
    }

    /** A row that closes the panel and acts at once. */
    private Sheet.Row menuRow(String label, int icon, Runnable action) {
        return new Sheet.Row(this, skin, label, icon).run(() -> { closeSheet(true); action.run(); });
    }

    /** Question in the middle of the screen; the first answer has the cursor, so the safe one goes first. */
    private void ask(String title, String message, Sheet.Row... answers) {
        Sheet s = new Sheet(this, skin).center(420).message(message);
        s.push(title, Arrays.asList(answers));
        openSheet(s, null, "question");
    }

    private void showInputs(View anchor) {
        List<Sheet.Row> rows = inputRows();
        Sheet s = new Sheet(this, skin).anchored(260, true);
        s.push("Wejścia", rows);
        openSheet(s, anchor, "inputs");
    }

    private List<Sheet.Row> inputRows() {
        List<Sheet.Row> rows = new ArrayList<>();
        TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        List<TvInputInfo> inputs = new ArrayList<>();
        if (tim != null) for (TvInputInfo t : tim.getTvInputList()) {
            if (t.isPassthroughInput() && !t.isHidden(this)) inputs.add(t);
        }
        Collections.sort(inputs, (x, y) -> inputLabel(x).compareToIgnoreCase(inputLabel(y)));
        for (TvInputInfo t : inputs) {
            rows.add(menuRow(inputLabel(t), 0, () -> {
                Intent i = new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(t.getId()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (!launch(i)) openPackage(inputPickerPkg);
            }));
        }
        if (isInstalled(liveTvPkg)) rows.add(menuRow("Telewizja", 11, () -> openPackage(liveTvPkg)));
        if (inputs.isEmpty() && isInstalled(inputPickerPkg)) rows.add(menuRow("Wszystkie źródła…", 0, () -> openPackage(inputPickerPkg)));
        if (rows.isEmpty()) rows.add(menuRow("Ustawienia", 2, () -> launch(new Intent(Settings.ACTION_SETTINGS))));
        return rows;
    }

    private String inputLabel(TvInputInfo t) {
        CharSequence c = t.loadCustomLabel(this);
        if (c == null || c.length() == 0) c = t.loadLabel(this);
        return String.valueOf(c);
    }

    private void saveDock() {
        getSharedPreferences("home", MODE_PRIVATE).edit().putString("dock", android.text.TextUtils.join(",", dockList)).apply();
    }

    /** Applies a dock change and glides every tile from its old position to its new one. */
    private void changeDock(Runnable change, String pkg) {
        final java.util.Map<String, Integer> old = new HashMap<>();
        for (View c : dockCards) old.put(((App) c.getTag()).pkg, ((View) c.getParent()).getLeft());
        change.run();
        saveDock();
        buildApps();
        new Thread(this::probeWatchNext).start(); // pull recommendations for a newly pinned app right away
        focusPkg(pkg);
        dockRow.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                dockRow.getViewTreeObserver().removeOnPreDrawListener(this);
                for (View c : dockCards) {
                    View box = (View) c.getParent();
                    Integer o = old.get(((App) c.getTag()).pkg);
                    if (o != null) {
                        int d = o - box.getLeft();
                        if (d != 0) {
                            box.setTranslationX(d);
                            box.animate().translationX(0f).setDuration(420)
                                    .setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0.9f, 0.25f, 1f)).start();
                        }
                    } else {
                        box.setAlpha(0f); box.setScaleX(0.7f); box.setScaleY(0.7f);
                        box.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(380)
                                .setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0.9f, 0.25f, 1f)).start();
                    }
                }
                return true;
            }
        });
    }

    private String grabPkg;

    private View dockCardOf(String pkg) {
        for (View c : dockCards) if (((App) c.getTag()).pkg.equals(pkg)) return c;
        return null;
    }

    private void liftGrabbed() {
        View c = grabPkg == null ? null : dockCardOf(grabPkg);
        if (c == null) return;
        c.animate().translationY(-dp(18)).scaleX(1.3f).scaleY(1.3f).setDuration(260)
                .setInterpolator(new OvershootInterpolator(1.6f)).start();
        title.setText("‹  Przesuń pilotem, OK upuszcza  ›");
        title.setAlpha(1f);
    }

    private void startGrab(String pkg) {
        grabPkg = pkg;
        focusPkg(pkg);
        getWindow().getDecorView().postDelayed(this::liftGrabbed, 80);
    }

    private void moveGrabbed(int dir) {
        int di = -1;
        for (int i = 0; i < dockCards.size(); i++) if (((App) dockCards.get(i).getTag()).pkg.equals(grabPkg)) di = i;
        int ni = di + dir;
        if (di < 0 || ni < 0 || ni >= dockCards.size()) return;
        final String other = ((App) dockCards.get(ni).getTag()).pkg;
        final String me = grabPkg;
        changeDock(() -> Collections.swap(dockList, dockList.indexOf(me), dockList.indexOf(other)), me);
        getWindow().getDecorView().postDelayed(this::liftGrabbed, 80);
    }

    private void dropGrabbed() {
        View c = dockCardOf(grabPkg);
        grabPkg = null;
        if (c == null) return;
        c.animate().translationY(0).scaleX(1.2f).scaleY(1.2f).setDuration(380)
                .setInterpolator(new OvershootInterpolator(2.2f)).start();
        title.setText(((App) c.getTag()).label);
    }

    private void focusPkg(String pkg) {
        getWindow().getDecorView().post(() -> {
            List<View> all = new ArrayList<>(dockCards);
            all.addAll(gridCards);
            for (View c : all) if (c.getTag() instanceof App && ((App) c.getTag()).pkg.equals(pkg)) {
                if (dockCards.contains(c)) { c.setScaleX(1.2f); c.setScaleY(1.2f); c.setTranslationZ(dp(14)); }
                c.requestFocus(); return;
            }
        });
    }

    private void confirmUninstall(String pkg, boolean updatesOnly, Intent del) {
        String lb = appLabelOf(pkg);
        ask(updatesOnly ? "Odinstalować aktualizacje?" : "Odinstalować " + lb + "?",
                updatesOnly ? "Czy na pewno? " + lb + " wróci do wersji fabrycznej, a jej dane mogą zostać usunięte."
                        : "Czy na pewno? Aplikacja " + lb + " i jej dane zostaną usunięte z telewizora.",
                menuRow("Anuluj", 21, () -> { }), menuRow("Odinstaluj", 20, () -> launch(del)));
    }

    /** The two dialogs with a text field stay system dialogs (keyboard handling), in the colours of the panels. */
    private android.app.AlertDialog styled(android.app.AlertDialog d) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(Sheet.RADIUS)); g.setColor(0xFA26262B); g.setStroke(dp(1), 0x2EFFFFFF);
        if (d.getWindow() != null) d.getWindow().setBackgroundDrawable(new android.graphics.drawable.InsetDrawable(g, dp(16)));
        return d;
    }

    private android.content.SharedPreferences hp() { return getSharedPreferences("home", MODE_PRIVATE); }

    private void renameApp(App app) {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setText(app.label); et.setSingleLine(true); et.setSelectAllOnFocus(true);
        android.widget.FrameLayout box = new android.widget.FrameLayout(this);
        box.setPadding(dp(24), dp(8), dp(24), 0); box.addView(et);
        styled(new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Nazwa aplikacji").setView(box)
                .setPositiveButton("Zapisz", (d, w) -> {
                    hp().edit().putString("name_" + app.pkg, et.getText().toString().trim()).apply();
                    lastFocusedId = View.NO_ID; buildApps(); focusPkg(app.pkg);
                })
                .setNeutralButton("Przywróć", (d, w) -> {
                    hp().edit().remove("name_" + app.pkg).apply();
                    lastFocusedId = View.NO_ID; buildApps(); focusPkg(app.pkg);
                })
                .setNegativeButton("Anuluj", null).create()).show();
        et.requestFocus();
    }

    /** Projectivy-style "launch on boot": once per boot, shortly after the TV starts. */
    private void maybeBootLaunch() {
        String pkg = hp().getString("bootapp", "");
        if (pkg.isEmpty() || SystemClock.elapsedRealtime() > 4 * 60_000L) return;
        int bc = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        if (hp().getInt("bootdone", -2) == bc) return;
        hp().edit().putInt("bootdone", bc).apply();
        Intent li = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        if (li == null) li = getPackageManager().getLaunchIntentForPackage(pkg);
        if (li != null) { final Intent fl = li; handler.postDelayed(() -> launch(fl), 1500); }
    }

    private void rebuildKeep() { lastFocusedId = View.NO_ID; buildApps(); }

    /** Drops one title from the "Continue watching" list kept by NowService. */
    private void removeWatch(App app) {
        if (app.wnTitle != null) {
            java.util.Set<String> h = new java.util.HashSet<>(hp().getStringSet("wnhide", new java.util.HashSet<>()));
            h.add(app.pkg + "|" + app.wnTitle); hp().edit().putStringSet("wnhide", h).apply();
            new Thread(this::probeWatchNext).start();
        }
        try {
            android.content.SharedPreferences sp = getSharedPreferences("watch", MODE_PRIVATE);
            org.json.JSONArray arr = new org.json.JSONArray(sp.getString("items", "[]")), out = new org.json.JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.getJSONObject(i);
                if (!(o.optString("pkg").equals(app.pkg) && (o.optString("title").equals(app.label) || o.optString("title").equals("\u0001")))) out.put(o);
            }
            sp.edit().putString("items", out.toString()).apply();
        } catch (Throwable ignored) { }
        rebuildKeep();
    }

    /** Long-press OK on an app: Apple-TV-style glass menu to pin / unpin / reorder in the dock. */
    private String appLabelOf(String pkg) {
        try { return getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0)).toString(); }
        catch (Exception e) { return ""; }
    }

    private void showAppMenu(App app, View card) {
        final boolean pinned = dockList.contains(app.pkg);
        List<Sheet.Row> rows = new ArrayList<>();
        rows.add(menuRow("Otwórz", 11, () -> card.performClick()));
        if ("watch".equals(app.row)) rows.add(menuRow("Usuń z Kontynuuj oglądanie", 21, () -> removeWatch(app)));
        if ("recent".equals(app.row)) rows.add(menuRow("Usuń z Ostatnio używanych", 21, () -> {
            hp().edit().putLong("rhide_" + app.pkg, System.currentTimeMillis()).apply(); rebuildKeep(); }));
        if ("recent".equals(app.row)) { // always one of the launcher's own apps, so it can go to the dock from here too
            if (pinned) rows.add(menuRow("Odepnij z docka", 13, () -> changeDock(() -> dockList.remove(app.pkg), app.pkg)));
            else rows.add(menuRow("Przypnij do docka", 12, () -> changeDock(() -> dockList.add(app.pkg), app.pkg)));
        } else if (app.row != null) { /* other shortcut rows: no dock or group actions */ }
        else if (pinned) {
            rows.add(menuRow("Odepnij z docka", 13, () -> changeDock(() -> dockList.remove(app.pkg), app.pkg)));
            if (dockCards.size() > 1) rows.add(menuRow("Przenieś…", 15, () -> startGrab(app.pkg)));
        } else {
            rows.add(menuRow("Przypnij do docka", 12, () -> changeDock(() -> dockList.add(app.pkg), app.pkg)));
            final java.util.Set<String> favs = new java.util.LinkedHashSet<>(Arrays.asList(hp().getString("favs", "").split(",")));
            favs.remove("");
            final boolean fav = favs.contains(app.pkg);
            rows.add(menuRow(fav ? "Usuń z ulubionych" : "Dodaj do ulubionych", 17, () -> {
                if (fav) favs.remove(app.pkg); else favs.add(app.pkg);
                hp().edit().putString("favs", android.text.TextUtils.join(",", favs)).apply();
                lastFocusedId = View.NO_ID; buildApps(); focusPkg(app.pkg);
            }));
            if (app.row == null) for (String gname : GROUPS) if (!gname.equals(app.group) && !fav)
                rows.add(menuRow("Do grupy: " + gname, 15, () -> {
                    groupOverride.put(app.pkg, gname); saveGroups();
                    lastFocusedId = View.NO_ID; buildApps(); focusPkg(app.pkg);
                }));
        }
        if (!pinned && app.row == null) {
            rows.add(menuRow("Ukryj aplikację", 18, () -> {
                userHidden.add(app.pkg);
                hp().edit().putString("hiddenapps", android.text.TextUtils.join(",", userHidden)).apply();
                rebuildKeep();
            }));
        }
        if (app.row == null) {
            rows.add(menuRow("Zmień nazwę…", 28, () -> renameApp(app)));
            final boolean boot = app.pkg.equals(hp().getString("bootapp", ""));
            rows.add(menuRow(boot ? "Wyłącz autostart" : "Włącz autostart", 27, () -> {
                hp().edit().putString("bootapp", boot ? "" : app.pkg).apply();
                android.widget.Toast.makeText(this, boot ? "Wyłączono autostart" : app.label + " uruchomi się po włączeniu TV", android.widget.Toast.LENGTH_SHORT).show();
            }));
        }
        if (app.intent == null) rows.add(menuRow("Informacje o aplikacji", 19, () -> launch(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:" + app.pkg)))));
        // Uninstall wherever the package allows it — every row type (dock, grid, Kontynuuj, Ostatnio, polecane), not HDMI inputs.
        if (app.pkg != null && !app.pkg.isEmpty() && !"input".equals(app.row)) try {
            int fl = getPackageManager().getApplicationInfo(app.pkg, 0).flags;
            final Intent del = new Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:" + app.pkg));
            if ((fl & ApplicationInfo.FLAG_SYSTEM) == 0)
                rows.add(menuRow(app.row == null ? "Odinstaluj" : "Odinstaluj " + appLabelOf(app.pkg), 20,
                        () -> confirmUninstall(app.pkg, false, del)));
            else if ((fl & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0)  // preinstalled + updated: roll back to factory version
                rows.add(menuRow("Odinstaluj aktualizacje", 20, () -> confirmUninstall(app.pkg, true, del)));
        } catch (Exception ignored) { }
        Sheet s = new Sheet(this, skin).anchored(320, false);
        s.push(app.label, rows);
        s.heldOk = true;
        openSheet(s, card, "app menu");
    }

    // ---------------------------------------------------------------- control center

    private SegBar ccSeg;
    private TextView ccVolText;
    private IconDrawable ccVolIcon;

    /** The page opened over the first one, null when there is none. */
    private LinearLayout ccSub() { return sheet == null || sheet.depth() < 2 ? null : sheet.list(); }

    /** Sony BRAVIA (Android 9): its own settings screens instead of the Philips/TPV ones. */
    static final boolean SONY = "Sony".equalsIgnoreCase(android.os.Build.MANUFACTURER);

    /** cls: a Philips settings class, "package/class" for any other app, or "action:NAME". */
    private void ccGo(String cls) {
        closeSheet(true);
        Intent i = new Intent();
        int slash = cls.indexOf('/');
        if (cls.startsWith("action:")) i.setAction(cls.substring(7));
        else if (slash > 0) i.setClassName(cls.substring(0, slash), cls.substring(slash + 1));
        else i.setClassName("com.android.tv.settings", "com.tpv.tv.settings." + cls);
        try { launch(i); } catch (Exception e) { launch(new Intent(Settings.ACTION_SETTINGS)); }
    }

    private Sheet.Row ccTile(String label, int icon, Runnable action) {
        return new Sheet.Row(this, skin, label, icon).card().run(action);
    }

    /** First page of the Control Center; built on every opening (a few ms) and dropped with the panel. */
    private Sheet.MenuList controlPage() {
        Sheet.MenuList page = new Sheet.MenuList(this, skin);

        // Volume row: Left/Right changes the level, OK toggles mute.
        Sheet.Row vol = new Sheet.Row(this, skin, "", 5).card();
        vol.soft = true;
        vol.label.setVisibility(View.GONE);
        ccVolIcon = (IconDrawable) vol.iconView.getBackground();
        ccSeg = new SegBar();
        vol.addView(ccSeg, llp(0, dp(20), dp(10), 0, dp(12), 0));
        ((LinearLayout.LayoutParams) ccSeg.getLayoutParams()).weight = 1f;
        ccVolText = text(13, "sans-serif-medium", 0xF2FFFFFF);
        ccVolText.setGravity(Gravity.END);
        vol.addView(ccVolText, new LinearLayout.LayoutParams(dp(30), -2));
        vol.onInk = has -> { if (ccVolText != null) ccRefreshVolume(); };
        vol.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) { ccStep(-1); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { ccStep(1); return true; }
            return false;
        });
        vol.run(() -> {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            try { am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_TOGGLE_MUTE, 0); } catch (Exception ignored) { }
            ccRefreshVolume();
        });
        ccRefreshVolume();
        page.addView(vol, llp(-1, dp(50), 0, 0, 0, dp(8)));

        Object[][] tiles = {
            {"Źródła", 0}, {"Obraz", 4}, {"Dźwięk", 5}, {"Ambilight", 6},
            {"Ekran OLED", 1}, {"Przełączniki", 10}, {"System", 27}, {"Sieć", 3}};
        if (SONY) { tiles[3] = new Object[]{"Telewizja", 0}; tiles[4] = new Object[]{"Timery", 7}; }
        Runnable[] acts = {
            () -> showRows("Wejścia", inputRows()),
            () -> showSub("Obraz", 4, new String[][]{
                {"Ustawienia obrazu", "picture.PictureActivity"}, {"Styl obrazu", "picture.PictureStyleActivity"},
                {"Format obrazu", "pictureformat.PictureFormatActivity"}, {"Tryb wyświetlania", "pictureformat.ViewModeActivity"},
                {"Ekran OLED", "screen.ScreenActivity"}}),
            () -> showSub("Dźwięk", 5, new String[][]{
                {"Ustawienia dźwięku", "sound.SoundActivity"}, {"Styl dźwięku", "sound.SoundStyleActivity"},
                {"Dźwięk Mimi", "sound.MiMiSoundActivity"}, {"EasyLink", "sound.easylink2.EasyLink2Activity"},
                {"Wyjście audio", "audioout.AudioOutActivity"}, {"Głośniki", "audioout.SpeakersActivity"}}),
            () -> showSub("Ambilight", 6, new String[][]{
                {"Ambilight", "ambilight.AmbilightActivity"}, {"Styl Ambilight", "ambilight.AmbilightStyleActivity"},
                {"Zaawansowane", "ambilight.AmbilightAdvancedActivity"}, {"Kolor ściany", "ambilight.WallColourActivity"},
                {"Kolor osobisty", "ambilight.PersonalColourActivity"}, {"Ambisleep", "ambilight.ambisleep.AmbisleepActivity"},
                {"Ambilight Air", "ambilight.ambiair.AmbilightAirActivity"}}),
            () -> showSub("Ekran OLED", 1, new String[][]{
                {"Ustawienia ekranu", "screen.ScreenActivity"}, {"Format obrazu", "pictureformat.PictureFormatActivity"},
                {"Tryb wyświetlania", "pictureformat.ViewModeActivity"}, {"Obraz i dźwięk", "displayandsound.DisplayAndSoundActivity"}}),
            () -> showToggles(),
            () -> showSystem(new String[][]{
                {"Wyłącznik czasowy", "power.SleepTimerActivity"}, {"Tryb Eco", "eco.EcoActivity"},
                {"Kanały", "channels.ChannelsActivity"}}),
            this::showNetInfo};
        if (SONY) {
            acts[1] = () -> showSub("Obraz", 4, new String[][]{
                {"Ustawienia obrazu", "action:com.sony.dtv.base.picturesettings"}, {"Format ekranu", "action:com.sony.dtv.base.screensettings"}});
            acts[2] = () -> showSub("Dźwięk", 5, new String[][]{
                {"Ustawienia dźwięku", "action:com.sony.dtv.base.soundsettings"}, {"System audio", "action:com.sony.dtv.base.audiosystemsettings"},
                {"Dźwięki systemowe", "action:android.settings.SOUND_SETTINGS"}});
            acts[3] = () -> showSub("Telewizja", 0, new String[][]{
                {"Oglądaj TV", "com.sony.dtv.tvx/com.sony.dtv.tvx.MainActivity"}, {"Wybór wejścia", "action:com.android.tv.action.VIEW_INPUTS"},
                {"Program TV", "com.sony.dtv.tvxlauncher.programguide/com.sony.dtv.tvxlauncher.programguide.MainActivity"},
                {"Strojenie kanałów", "action:com.sony.dtv.tvsettings.intent.action.CHANNEL_SETUP"}});
            acts[4] = () -> ccGo("com.sony.dtv.timers/com.sony.dtv.activity.TimersMainActivity");
            acts[6] = () -> showSystem(new String[][]{
                {"Bluetooth", "com.android.tv.settings/com.sony.dtv.settings.networkaccessories.bluetooth.BluetoothActivity"},
                {"Nazwy wejść", "com.android.tv.settings/com.sony.dtv.settings.system.InputsActivity"}});
        }
        List<Sheet.Row> grid = new ArrayList<>();
        for (int i = 0; i < tiles.length; i++) grid.add(ccTile((String) tiles[i][0], (Integer) tiles[i][1], acts[i]));
        grid.add(ccTile("Wygląd", 10, this::showPersonalize));
        grid.add(ccTile("Aplikacje", 12, this::showAppManager));
        grid.add(ccTile("Menedżer zadań", 22, this::showTaskManager));
        grid.add(ccTile("Ustawienia", 2, () -> { closeSheet(true); launch(new Intent(Settings.ACTION_SETTINGS)); }));
        for (int r = 0; r < grid.size(); r += 2) {
            LinearLayout row = new LinearLayout(this);
            for (int k = 0; k < 2; k++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(52), 1f);
                lp.setMargins(k == 0 ? 0 : dp(4), 0, k == 0 ? dp(4) : 0, 0);
                row.addView(grid.get(r + k), lp);
            }
            page.addView(row, llp(-1, -2, 0, 0, 0, dp(8)));
        }
        return page;
    }

    private void showSub(String title, int icon, String[][] items) {
        List<View> rows = new ArrayList<>();
        for (String[] it : items) {
            final String cls = it[1];
            rows.add(ccRow(it[0], icon, () -> ccGo(cls)));
        }
        showRows(title, rows);
    }

    // ---- system information in the launcher's own panel (the system's screens cannot be restyled without root)

    /** The launcher's own information pages first, then links to the TV's settings screens. */
    private void showSystem(String[][] links) {
        List<View> rows = new ArrayList<>();
        rows.add(ccRow("Informacje o telewizorze", 19, this::showTvInfo));
        rows.add(ccRow("Aktualizacja systemu", 29, this::showUpdateInfo));
        rows.add(ccRow("Aktualizacja launchera", 29, () -> { closeSheet(false); showLauncherUpdate(); }));
        rows.add(ccRow("Pamięć i miejsce", 22, this::showStorageInfo));
        rows.add(ccRow("Sieć", 3, this::showNetInfo));
        for (String[] it : links) { final String cls = it[1]; rows.add(ccRow(it[0], 27, () -> ccGo(cls))); }
        showRows("System", rows);
    }

    private Sheet.Row infoRow(String label, int icon, String val) { return ccRow(label, icon, () -> { }).value(val); }

    private void showTvInfo() {
        List<View> rows = new ArrayList<>();
        Sheet.Row model = infoRow("Telewizor", 1, android.os.Build.MODEL), fw = infoRow("Oprogramowanie", 29, "…");
        rows.add(model);
        rows.add(infoRow("Android", 19, android.os.Build.VERSION.RELEASE));
        rows.add(fw);
        rows.add(infoRow("Zabezpieczenia", 19, patchDate()));
        rows.add(infoRow("Włączony od", 25, upFor()));
        rows.add(infoRow("Launcher", 10, ownVersion()));
        rows.add(ccRow("Więcej w ustawieniach…", 2, () -> ccGo(SONY
                ? "com.android.tv.settings/com.sony.dtv.settings.about.AboutActivity" : "action:android.settings.DEVICE_INFO_SETTINGS")));
        showRows("Informacje o telewizorze", rows);
        loadFirmware(model, fw);
    }

    private void showUpdateInfo() {
        List<View> rows = new ArrayList<>();
        Sheet.Row fw = infoRow("Zainstalowana wersja", 19, "…");
        rows.add(fw);
        rows.add(infoRow("Android", 19, android.os.Build.VERSION.RELEASE));
        rows.add(infoRow("Zabezpieczenia", 19, patchDate()));
        if (SONY) rows.add(ccRow("Sprawdź aktualizacje…", 29, () -> ccGo("action:com.sony.dtv.intent.action.SYSTEM_UPDATE_SETTINGS")));
        else {
            rows.add(ccRow("Sprawdź aktualizacje Google…", 29, () -> ccGo("action:android.settings.SYSTEM_UPDATE_SETTINGS")));
            rows.add(ccRow("Sprawdź aktualizacje Philips…", 29, () -> ccGo("systemupdate.SystemUpdateActivity")));
        }
        showRows("Aktualizacja systemu", rows);
        loadFirmware(null, fw);
    }

    private void showStorageInfo() {
        List<View> rows = new ArrayList<>();
        long[] m = tmMem();
        rows.add(ccRow("Wolna pamięć RAM", 22, this::showTaskManager).value(tmGb(m[0]) + " / " + tmGb(m[1]) + " GB"));
        try {
            android.os.StatFs st = new android.os.StatFs(android.os.Environment.getDataDirectory().getPath());
            rows.add(infoRow("Wolne miejsce", 29, gb(st.getAvailableBytes()) + " z " + gb(st.getTotalBytes())));
            java.io.File usb = storeDir("netwalls");
            if (onUsb(usb)) {
                android.os.StatFs su = new android.os.StatFs(usb.getPath());
                rows.add(infoRow("Pendrive", 29, gb(su.getAvailableBytes()) + " z " + gb(su.getTotalBytes())));
            }
        } catch (RuntimeException ignored) { }
        rows.add(ccRow("Aplikacje", 12, this::showAppManager));
        rows.add(ccRow("Więcej w ustawieniach…", 2, () -> ccGo("action:android.settings.INTERNAL_STORAGE_SETTINGS")));
        showRows("Pamięć i miejsce", rows);
    }

    private void showNetInfo() {
        List<View> rows = new ArrayList<>();
        String name = "Brak", ip = "—", gate = "—"; boolean wired = false, online = false;
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            android.net.Network n = cm.getActiveNetwork();
            android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            android.net.LinkProperties lp = cm.getLinkProperties(n);
            if (nc != null) {
                wired = nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET);
                online = nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                name = wired ? "Przewodowa" : "Wi-Fi";
            }
            if (lp != null) {
                for (android.net.LinkAddress a : lp.getLinkAddresses())
                    if (a.getAddress() instanceof java.net.Inet4Address) ip = a.getAddress().getHostAddress();
                for (android.net.RouteInfo r : lp.getRoutes())
                    if (r.isDefaultRoute() && r.getGateway() instanceof java.net.Inet4Address) gate = r.getGateway().getHostAddress();
            }
        } catch (RuntimeException ignored) { }
        String signal = null, speed = null;
        if (!wired) try {
            android.net.wifi.WifiInfo wi = ((WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE)).getConnectionInfo();
            if (wi != null && wi.getNetworkId() != -1) {
                String sid = wi.getSSID();
                if (sid != null && !sid.contains("unknown ssid")) name = sid.replace("\"", "");
                signal = Math.max(0, Math.min(100, 2 * (wi.getRssi() + 100))) + "%";
                if (wi.getLinkSpeed() > 0) speed = wi.getLinkSpeed() + " Mb/s";
            }
        } catch (RuntimeException ignored) { }
        rows.add(infoRow("Sieć", 3, name));
        rows.add(infoRow("Internet", 23, online ? "Działa" : "Brak połączenia"));
        if (signal != null) rows.add(infoRow("Siła sygnału", 3, signal));
        if (speed != null) rows.add(infoRow("Prędkość łącza", 3, speed));
        rows.add(infoRow("Adres IP", 19, ip));
        rows.add(infoRow("Router", 19, gate));
        rows.add(ccRow("Zmień sieć…", 2, () -> ccGo(SONY ? "action:android.settings.WIFI_SETTINGS" : "network.TpvNetworkActivity")));
        showRows("Sieć", rows);
    }

    /** Maker's model and firmware number: only the shell may read them, so they arrive a moment later. */
    private void loadFirmware(Sheet.Row model, Sheet.Row fw) {
        if (SONY) { fw.value(android.os.Build.VERSION.INCREMENTAL); return; }
        new Thread(() -> {
            String set = "", ver = "";
            try {
                String out = AdbSelf.exec(getFilesDir(), "m=$(getprop persist.odm.tpv.sys.ACR_ModName); [ -z \"$m\" ] && m=$(getprop persist.odm.tpv.sys.set_type); echo M=$m; echo V=$(getprop ro.odm.tpvision.product.swver)", m -> { }, 5_000);
                for (String l : out.split("\\r?\\n")) {
                    if (l.startsWith("M=")) set = l.substring(2).trim();
                    if (l.startsWith("V=")) ver = l.substring(2).trim();
                }
            } catch (Exception ignored) { }
            final String s = set, v = ver.isEmpty() ? android.os.Build.VERSION.INCREMENTAL : ver.substring(ver.indexOf('.') + 1);
            runOnUiThread(() -> { if (model != null && !s.isEmpty()) model.value("Philips " + s); fw.value(v); });
        }).start();
    }

    private static String patchDate() {
        try {
            return new SimpleDateFormat("d MMMM yyyy", new Locale("pl")).format(new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(android.os.Build.VERSION.SECURITY_PATCH));
        } catch (Exception e) { return android.os.Build.VERSION.SECURITY_PATCH; }
    }

    private static String upFor() {
        long min = android.os.SystemClock.elapsedRealtime() / 60000, h = min / 60, d = h / 24;
        return d > 0 ? d + " d " + h % 24 + " h" : h > 0 ? h + " h " + min % 60 + " min" : min + " min";
    }

    private String ownVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return "—"; }
    }

    private void showRows(String title, List<? extends View> rows) { if (sheet != null) sheet.push(title, rows); }

    /** macOS-style on/off pill. */
    private class SwitchView extends View {
        private float t;
        private final Paint tr = new Paint(Paint.ANTI_ALIAS_FLAG), kn = new Paint(Paint.ANTI_ALIAS_FLAG);
        SwitchView(boolean on) { super(MainActivity.this); t = on ? 1f : 0f; kn.setColor(Color.WHITE); kn.setShadowLayer(dp(2), 0, dp(1), 0x66000000); setLayerType(LAYER_TYPE_SOFTWARE, null); }
        void set(boolean on) {
            android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(t, on ? 1f : 0f);
            a.setDuration(220);
            a.addUpdateListener(v -> { t = (float) v.getAnimatedValue(); invalidate(); });
            a.start();
        }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            int on = switchOn();
            tr.setColor(android.graphics.Color.argb(255,
                    Math.round(120 + (Color.red(on) - 120) * t), Math.round(120 + (Color.green(on) - 120) * t), Math.round(128 + (Color.blue(on) - 128) * t)));
            c.drawRoundRect(new RectF(0, 0, w, h), h / 2, h / 2, tr);
            float r = h / 2 - dp(3);
            c.drawCircle(h / 2 + (w - h) * t, h / 2, r, kn);
        }
    }

    private View ccToggle(String label, int icon, boolean[] state, java.util.function.Consumer<Boolean> apply) {
        Sheet.Row t = new Sheet.Row(this, skin, label, icon);
        SwitchView sw = new SwitchView(state[0]);
        t.addView(sw, llp(dp(46), dp(26), dp(8), 0, 0, 0));
        return t.run(() -> {
            boolean n = !state[0];
            try { apply.accept(n); state[0] = n; sw.set(n); } catch (Throwable e) { android.widget.Toast.makeText(this, "Brak uprawnień do zmiany", android.widget.Toast.LENGTH_SHORT).show(); }
        });
    }

    /** Row with a value changed by ←/→ (OK goes on to the next one); the arrows show while the cursor is on it. */
    private Sheet.Row stepRow(String label, int icon, java.util.function.Supplier<String> val, java.util.function.IntConsumer step) {
        final Sheet.Row r = new Sheet.Row(this, skin, label, icon).value("");
        r.onInk = has -> r.value.setText(has ? "‹  " + val.get() + "  ›" : val.get());
        r.onInk.accept(false);
        r.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            int d = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
            if (d == 0) return false;
            if (ev.getRepeatCount() == 1) return true; // late phantom repeat from the remote
            step.accept(d); r.onInk.accept(true);
            return true;
        });
        return r;
    }

    private View ccPicker(String label, int icon, String[] names, int[] cur, java.util.function.IntConsumer apply) {
        final Sheet.Row r = stepRow(label, icon, () -> names[cur[0]], d -> { cur[0] = (cur[0] + d + names.length) % names.length; apply.accept(cur[0]); });
        return r.run(() -> { cur[0] = (cur[0] + 1) % names.length; apply.accept(cur[0]); r.onInk.accept(true); });
    }

    /** A row of real colour dots; ←/→ walks through them (live preview), the chosen one is ringed. */
    private View ccSwatches(String label, int icon, java.util.function.IntConsumer apply) {
        final Sheet.Row r = new Sheet.Row(this, skin, label, icon);
        int start = 0;
        for (int i = 0; i < ACCENTS.length; i++) if (ACCENTS[i] == accentColor) start = i;
        final int[] cur = {start};
        final long[] lastStep = {0};
        final View strip = new View(this) {
            final Paint dp0 = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c) {
                int n = ACCENTS.length;
                float step = getWidth() / (float) n, cy = getHeight() / 2f, rr = Math.min(step * 0.30f, dp(7));
                for (int i = 0; i < n; i++) {
                    float cx = step * (i + 0.5f);
                    boolean sel = i == cur[0];
                    dp0.setStyle(Paint.Style.FILL);
                    dp0.setColor(ACCENTS[i]);
                    c.drawCircle(cx, cy, sel ? rr * 1.25f : rr, dp0);
                    if (sel) {
                        dp0.setStyle(Paint.Style.STROKE);
                        dp0.setStrokeWidth(dp(2));
                        dp0.setColor(r.isFocused() ? focusInk() : 0xF2FFFFFF);
                        c.drawCircle(cx, cy, rr * 1.25f + dp(3), dp0);
                    } else if (ACCENTS[i] == 0xFFFFFFFF || ACCENTS[i] == 0xFFFFD60A) {
                        dp0.setStyle(Paint.Style.STROKE); dp0.setStrokeWidth(1f); dp0.setColor(0x40000000);
                        c.drawCircle(cx, cy, rr, dp0);
                    }
                }
            }
        };
        r.addView(strip, new LinearLayout.LayoutParams(0, -1, 1f));
        LinearLayout.LayoutParams ll = (LinearLayout.LayoutParams) r.label.getLayoutParams();
        ll.width = -2; ll.weight = 0; ll.rightMargin = dp(8);
        r.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            int d = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
            if (d == 0) return false;
            // Some remotes deliver a press twice (or start auto-repeat early): one step per 220 ms at most.
            long now = SystemClock.uptimeMillis();
            android.util.Log.i("TVAccent", "key " + code + " rep=" + ev.getRepeatCount() + " dt=" + (now - lastStep[0]) + " dev=" + ev.getDeviceId());
            // The Philips remote sends a late "repeat" (rep=1, ~2 s later) for a single press: ignore it; real holds give rep>=2.
            if (ev.getRepeatCount() == 1 || now - lastStep[0] < (ev.getRepeatCount() > 0 ? 320 : 220)) return true;
            lastStep[0] = now;
            cur[0] = (cur[0] + d + ACCENTS.length) % ACCENTS.length;
            apply.accept(ACCENTS[cur[0]]); strip.invalidate();
            return true;
        });
        r.setOnClickListener(v -> { cur[0] = (cur[0] + 1) % ACCENTS.length; apply.accept(ACCENTS[cur[0]]); strip.invalidate(); });
        return r;
    }

    /** Header pieces that are coloured once rather than on focus. */
    private void applyAccent() {
        if (greeting != null) greeting.setTextColor(accentSoft(0xB3FFFFFF));
        if (clockFace != null) clockFace.invalidate();
        updateClock();
        if (sheet != null) sheet.recolor();
    }

    /** Type any city; Open-Meteo geocoding turns it into coordinates for the weather chip and forecast. */
    private void askCity() {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setText(customCity); et.setSingleLine(true); et.setSelectAllOnFocus(true); et.setHint("np. Toruń, Berlin, Paryż");
        et.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        android.widget.FrameLayout box = new android.widget.FrameLayout(this);
        box.setPadding(dp(24), dp(8), dp(24), 0); box.addView(et);
        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Miasto do pogody").setView(box)
                .setPositiveButton("Szukaj", (d, w) -> geocodeCity(et.getText().toString().trim()))
                .setNegativeButton("Anuluj", null).create();
        et.setOnEditorActionListener((v, a, ev) -> { dlg.dismiss(); geocodeCity(et.getText().toString().trim()); return true; });
        styled(dlg).show();
        et.requestFocus();
    }

    private void geocodeCity(final String q) {
        if (q.isEmpty()) return;
        new Thread(() -> {
            String name = null; double la = 0, lo = 0; String err = "Nie znaleziono miasta „" + q + "”";
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("https://geocoding-api.open-meteo.com/v1/search?count=1&language=pl&format=json&name="
                        + java.net.URLEncoder.encode(q, "UTF-8")).openConnection();
                c.setConnectTimeout(8000); c.setReadTimeout(8000);
                StringBuilder sb = new StringBuilder();
                try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(c.getInputStream(), "UTF-8"))) {
                    String l; while ((l = br.readLine()) != null) sb.append(l);
                }
                org.json.JSONArray rs = new org.json.JSONObject(sb.toString()).optJSONArray("results");
                if (rs != null && rs.length() > 0) {
                    org.json.JSONObject r = rs.getJSONObject(0);
                    name = r.getString("name"); la = r.getDouble("latitude"); lo = r.getDouble("longitude");
                }
            } catch (Throwable t) { err = "Brak połączenia z wyszukiwarką miast"; }
            final String fn = name, fe = err; final double fla = la, flo = lo;
            runOnUiThread(() -> {
                if (fn == null) { android.widget.Toast.makeText(this, fe, android.widget.Toast.LENGTH_LONG).show(); return; }
                customCity = fn; customLat = fla; customLon = flo; cityIdx = CITIES.length;
                hp().edit().putString("ccity", fn).putLong("ccity_lat", Double.doubleToLongBits(fla))
                        .putLong("ccity_lon", Double.doubleToLongBits(flo)).putInt("city", cityIdx).apply();
                weatherText = null; wx = null; weatherAt = 0; refreshWeather();
                android.widget.Toast.makeText(this, "Pogoda dla: " + fn, android.widget.Toast.LENGTH_SHORT).show();
                if (ccSub() != null) { // the city row was just used: show the page again with the new name
                    sheet.pop(); showPersonalize();
                    LinearLayout l = ccSub();
                    l.getChildAt(l.getChildCount() - 1).requestFocus();
                }
                updateFooter();
            });
        }).start();
    }

    private void showAppManager() {
        PackageManager pm = getPackageManager();
        Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        Map<String, String> labels = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Map<String, String> byLabel = new HashMap<>();
        for (ResolveInfo ri : pm.queryIntentActivities(q, 0)) {
            String pkg = ri.activityInfo.packageName;
            if (hidden.contains(pkg) || pkg.equals(getPackageName())) continue;
            String lb = String.valueOf(ri.loadLabel(pm));
            labels.put(lb + "\u0000" + pkg, pkg);
        }
        final android.content.SharedPreferences hp = getSharedPreferences("home", MODE_PRIVATE);
        final List<View> rows = new ArrayList<>();
        final List<String> pkgs = new ArrayList<>();
        for (Map.Entry<String, String> en : labels.entrySet()) {
            final String pkg = en.getValue();
            String lb = en.getKey().substring(0, en.getKey().indexOf('\u0000'));
            pkgs.add(pkg);
            rows.add(ccToggle(lb, 12, new boolean[]{!userHidden.contains(pkg)}, on -> {
                if (on) userHidden.remove(pkg); else userHidden.add(pkg);
                hp.edit().putString("hiddenapps", android.text.TextUtils.join(",", userHidden)).apply();
                View fv = getCurrentFocus(); buildApps(); if (fv != null) fv.requestFocus();
            }));
        }
        showRows("Aplikacje na ekranie", rows);
        final Sheet s = sheet;
        new Thread(() -> { // reading the icons takes longer than opening the page
            for (int i = 0; i < pkgs.size() && !s.isClosed(); i++) try {
                final Drawable d = pm.getApplicationIcon(pkgs.get(i));
                final Sheet.Row r = (Sheet.Row) rows.get(i);
                runOnUiThread(() -> r.picture(d));
            } catch (Throwable ignored) { }
        }).start();
    }

    // ---------------------------------------------------------------- Task manager
    /** Packages never offered for stopping: the TV's own stack (tuner, inputs, Bluetooth, UI), Play services, casting, keyboard. */
    static final String[] TM_KEEP = KillGuard.NEVER_KILL;

    private static final class TmProc { String pkg, label; int kb; Drawable icon; }

    private LinearLayout tmPage, tmRam, tmAll;
    private float tmUsed;
    private boolean tmBusy;
    private final List<TmProc> tmProcs = new ArrayList<>();

    private boolean tmKillable(String pkg, PackageManager pm, java.util.Set<String> protect) {
        if (pkg.equals(getPackageName()) || protect.contains(pkg) || KillGuard.neverKill(pkg)) return false;
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            if ((ai.flags & ApplicationInfo.FLAG_PERSISTENT) != 0) return false;
            boolean user = (ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0;
            return user || pm.getLeanbackLaunchIntentForPackage(pkg) != null || pm.getLaunchIntentForPackage(pkg) != null;
        } catch (PackageManager.NameNotFoundException e) { return false; }
    }

    /** Keyboard and accessibility services stay running (stopping them breaks input). */
    private java.util.Set<String> tmProtected() {
        java.util.Set<String> s = new java.util.HashSet<>();
        String[] keys = {Settings.Secure.DEFAULT_INPUT_METHOD, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES};
        for (String k : keys) {
            String v = Settings.Secure.getString(getContentResolver(), k);
            if (v == null) continue;
            for (String part : v.split(":")) { int sl = part.indexOf('/'); if (sl > 0) s.add(part.substring(0, sl)); }
        }
        return s;
    }

    private long[] tmMem() {
        android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return new long[]{mi.availMem, mi.totalMem};
    }

    private static String tmGb(long bytes) { return String.format(new java.util.Locale("pl"), "%.1f", bytes / 1073741824.0); }
    private static String tmMb(long kb) { return Math.max(0, Math.round(kb / 1024.0)) + " MB"; }

    private Sheet.Row tmRow(String label, int icon, Runnable action) {
        return new Sheet.Row(this, skin, label, icon).value("").run(action == null ? () -> { } : action);
    }

    private TextView tmVal(LinearLayout r) { return ((Sheet.Row) r).value; }

    private void showTaskManager() {
        List<View> rows = new ArrayList<>();
        final Sheet.Row ram = tmRow("Wolna pamięć", 22, this::tmLoad);
        tmRam = ram;
        final View bar = new View(this) {
            final Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c) {
                float w = getWidth(), h = getHeight();
                boolean on = ram.isFocused();
                bp.setColor(on ? withAlpha(focusInk(), 0.25f) : 0x40FFFFFF);
                c.drawRoundRect(new RectF(0, 0, w, h), h / 2, h / 2, bp);
                bp.setColor(on ? focusInk() : (plainAccent() ? 0xFFFFFFFF : accent()));
                c.drawRoundRect(new RectF(0, 0, Math.max(h, w * tmUsed), h), h / 2, h / 2, bp);
            }
        };
        tmRam.addView(bar, 2, llp(dp(48), dp(6), dp(8), 0, 0, 0));
        rows.add(tmRam);
        tmAll = tmRow("Zamknij wszystkie w tle", 21, this::tmKillAll);
        rows.add(tmAll);
        showRows("Menedżer zadań", rows);
        tmPage = ccSub();
        tmBusy = false; // work still running for an older page only reports back to that page
        tmProcs.clear();
        tmLoad();
        tmCheckCodec(tmPage);
    }

    /** After a low-memory restart of the video decoder HAL, DRM video (Netflix, Canal+, HBO Max) hangs until a reboot. */
    private void tmCheckCodec(final LinearLayout page) {
        new Thread(() -> {
            final long min = KillGuard.codecRestartedAfterBootMin(getFilesDir());
            if (min < 0) return;
            android.util.Log.w("KillGuard", "video decoder HAL restarted " + min + " min after boot");
            runOnUiThread(() -> {
                if (page == null || page != tmPage || ccSub() != page) return;
                LinearLayout r = tmRow("Dekoder wideo był restartowany – filmy mogą nie ruszyć", 19, this::doReboot);
                tmVal(r).setText("Uruchom ponownie TV");
                page.addView(r, 1, sheet.rowLp());
            });
        }).start();
    }

    private void tmShowRam() {
        if (tmRam == null) return;
        long[] m = tmMem();
        tmUsed = m[1] > 0 ? 1f - m[0] / (float) m[1] : 0f;
        tmVal(tmRam).setText(tmGb(m[0]) + " / " + tmGb(m[1]) + " GB");
        tmRam.getChildAt(2).invalidate();
    }

    /** Replaces everything below "Zamknij wszystkie" with the given rows. */
    private void tmSetList(List<View> rows) {
        LinearLayout sub = tmPage;
        if (sub == null || ccSub() != sub) return;
        final int from = sub.indexOfChild(tmAll) + 1;
        View f = getCurrentFocus();
        int at = f != null && f.getParent() == sub ? sub.indexOfChild(f) : -1;
        if (at >= from) tmAll.requestFocus();
        while (sub.getChildCount() > from) sub.removeViewAt(from);
        for (View r : rows) sub.addView(r, sheet.rowLp());
        if (at >= from && sub.getChildCount() > from) sub.getChildAt(Math.min(at, sub.getChildCount() - 1)).requestFocus();
    }

    private void tmStatus(String msg) {
        View r = ccRow(msg, 19, () -> { });
        tmSetList(java.util.Collections.singletonList(r));
    }

    private void tmLoad() {
        if (tmBusy) return;
        tmBusy = true;
        tmShowRam();
        if (tmProcs.isEmpty()) tmStatus("Wczytywanie procesów…");
        final LinearLayout page = tmPage;
        new Thread(() -> {
            List<TmProc> found = new ArrayList<>();
            String err = null;
            try {
                String out = AdbSelf.exec(getFilesDir(), "dumpsys meminfo -c", m -> runOnUiThread(() -> {
                        if (page == tmPage && ccSub() == page) tmStatus("Zezwól na debugowanie na ekranie TV");
                        else android.widget.Toast.makeText(this, m, android.widget.Toast.LENGTH_LONG).show(); }), 30_000);
                PackageManager pm = getPackageManager();
                java.util.Set<String> protect = tmProtected();
                protect.addAll(KillGuard.playing(this));
                Map<String, Integer> kb = new java.util.LinkedHashMap<>();
                for (String l : out.split("\n")) {
                    if (!l.startsWith("proc,")) continue;
                    String[] f = l.split(",");
                    if (f.length < 5) continue;
                    String cat = f[1];
                    if (cat.equals("native") || cat.equals("sys") || cat.equals("pers") || cat.equals("persvc")) continue;
                    String pkg = f[2];
                    int col = pkg.indexOf(':');
                    if (col > 0) pkg = pkg.substring(0, col);
                    int k;
                    try { k = Integer.parseInt(f[4].trim()); } catch (NumberFormatException e) { continue; }
                    if (!kb.containsKey(pkg) && !tmKillable(pkg, pm, protect)) { kb.put(pkg, -1); continue; }
                    Integer cur = kb.get(pkg);
                    if (cur != null && cur < 0) continue;
                    kb.put(pkg, (cur == null ? 0 : cur) + k);
                }
                for (Map.Entry<String, Integer> e : kb.entrySet()) {
                    if (e.getValue() < 0) continue;
                    TmProc p = new TmProc();
                    p.pkg = e.getKey(); p.kb = e.getValue();
                    try {
                        ApplicationInfo ai = pm.getApplicationInfo(p.pkg, 0);
                        p.label = String.valueOf(pm.getApplicationLabel(ai));
                        p.icon = pm.getApplicationIcon(ai);
                    } catch (Exception ex) { p.label = p.pkg; }
                    found.add(p);
                }
                found.sort((a, b) -> b.kb - a.kb);
            } catch (Throwable t) {
                android.util.Log.w("TVTasks", "scan failed", t);
                err = "Wymaga debugowania sieciowego (ADB)";
            }
            final String fe = err;
            runOnUiThread(() -> {
                if (page != tmPage) return;
                tmBusy = false;
                if (page == null || ccSub() != page) return;
                tmProcs.clear(); tmProcs.addAll(found);
                tmShowRam();
                if (fe != null) { tmStatus(fe); return; }
                tmRebuild();
            });
        }).start();
    }

    private void tmSum() {
        long sum = 0;
        for (TmProc p : tmProcs) sum += p.kb;
        tmVal(tmAll).setText(tmProcs.isEmpty() ? "" : "~" + tmMb(sum));
    }

    private void tmRebuild() {
        tmSum();
        if (tmProcs.isEmpty()) { tmStatus("Nic nie działa w tle"); return; }
        List<View> rows = new ArrayList<>();
        for (final TmProc p : tmProcs) {
            final LinearLayout r = tmRow(p.label, 12, null);
            r.setOnClickListener(v -> tmKill(p, r));
            if (p.icon != null) ((Sheet.Row) r).picture(p.icon);
            tmVal(r).setText(tmMb(p.kb));
            rows.add(r);
        }
        tmSetList(rows);
    }

    /** Stops packages through the TV's own adbd (am force-stop); without ADB falls back to killBackgroundProcesses. */
    private void tmStop(List<String> pkgs) {
        String cmd = KillGuard.stopCommand(this, pkgs);
        if (cmd.isEmpty()) return;
        try {
            AdbSelf.exec(getFilesDir(), cmd.toString(), m -> { }, 20_000);
        } catch (Throwable t) {
            android.util.Log.w("TVTasks", "force-stop via adb failed, using killBackgroundProcesses", t);
            android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            for (String p : pkgs) if (!KillGuard.neverKill(p)) try { am.killBackgroundProcesses(p); } catch (Throwable ignored) { }
        }
        try { Thread.sleep(900); } catch (InterruptedException ignored) { }
    }

    private void tmKill(final TmProc p, final LinearLayout row) {
        if (tmBusy) return;
        tmBusy = true;
        tmVal(row).setText("Zamykanie…");
        final LinearLayout page = tmPage;
        new Thread(() -> {
            long before = tmMem()[0];
            tmStop(java.util.Collections.singletonList(p.pkg));
            long freedKb = Math.max((tmMem()[0] - before) / 1024, p.kb);
            runOnUiThread(() -> {
                if (page != tmPage) return;
                tmBusy = false;
                if (page == null || ccSub() != page) return;
                tmProcs.remove(p);
                tmShowRam();
                android.widget.Toast.makeText(this, "Zamknięto: " + p.label + " · odzyskano " + tmMb(freedKb), android.widget.Toast.LENGTH_SHORT).show();
                int idx = page.indexOfChild(row);
                View next = idx + 1 < page.getChildCount() ? page.getChildAt(idx + 1) : page.getChildAt(idx - 1);
                if (row.hasFocus() && next != null) next.requestFocus();
                row.animate().alpha(0f).translationX(dp(40)).setDuration(200).withEndAction(() -> {
                    page.removeView(row);
                    if (tmProcs.isEmpty()) tmRebuild(); else tmSum();
                }).start();
            });
        }).start();
    }

    private void tmKillAll() {
        if (tmBusy) return;
        if (tmProcs.isEmpty()) { tmLoad(); return; }
        tmBusy = true;
        tmVal(tmAll).setText("Zamykanie…");
        final List<TmProc> all = new ArrayList<>(tmProcs);
        final LinearLayout page = tmPage;
        new Thread(() -> {
            long before = tmMem()[0], sum = 0;
            List<String> pkgs = new ArrayList<>();
            for (TmProc p : all) { pkgs.add(p.pkg); sum += p.kb; }
            tmStop(pkgs);
            final long freedKb = Math.max((tmMem()[0] - before) / 1024, sum);
            runOnUiThread(() -> {
                if (page != tmPage) return;
                tmBusy = false;
                if (page == null || ccSub() != page) return;
                tmProcs.clear();
                tmShowRam();
                tmVal(tmAll).setText("+" + tmMb(freedKb));
                android.widget.Toast.makeText(this, "Zamknięto " + all.size() + " aplik. · odzyskano " + tmMb(freedKb), android.widget.Toast.LENGTH_LONG).show();
                tmStatus("Nic nie działa w tle");
                new Handler(Looper.getMainLooper()).postDelayed(() -> { if (page != null && ccSub() == page && tmProcs.isEmpty()) tmLoad(); }, 2500);
            });
        }).start();
    }

    private void showPersonalize() {
        final android.content.SharedPreferences hp = getSharedPreferences("home", MODE_PRIVATE);
        List<View> rows = new ArrayList<>();
        String[] wn = new String[wallpapers.length + 1];
        wn[0] = "Auto (rotacja)";
        for (int i = 0; i < wallpapers.length; i++) wn[i + 1] = "Zdjęcie " + (i + 1);
        rows.add(ccPicker("Tapeta", 4, wn, new int[]{wallPick + 1}, i -> {
            wallPick = i - 1; hp.edit().putInt("wallpick", wallPick).apply();
            if (wallPick < 0) wallIndex = -1;
            nextWallpaper();
        }));
        rows.add(ccPicker("Źródło tapet", 4, new String[]{"Zdjęcia", "Z internetu"}, new int[]{wallMode == 2 ? 1 : 0}, i -> {
            wallMode = i == 1 ? 2 : 0; hp.edit().putInt("wallmode", wallMode).apply();
            if (wallMode == 2) fetchNetWalls(); wallIndex = -1; nextWallpaper();
        }));
        rows.add(ccPicker("Zegar", 25, CLOCK_NAMES, new int[]{clockStyle}, i -> { clockStyle = i; hp.edit().putInt("clock", i).apply(); applyClockStyle(); }));
        rows.add(ccToggle("Sekundy w zegarze", 25, new boolean[]{showSecs}, on -> {
            showSecs = on; hp.edit().putBoolean("secs", on).apply(); updateClock(); }));
        rows.add(ccSwatches("Akcent", 26, c -> {
            accentColor = c; hp.edit().putInt("accentc", c).apply();
            applyAccent();
            View fv = getCurrentFocus(); buildApps(); if (fv != null) fv.requestFocus(); }));
        rows.add(ccPicker("Pogoda", 23, cityNames(), new int[]{cityIdx}, i -> {
            cityIdx = i; hp.edit().putInt("city", i).apply(); weatherText = null; wx = null; weatherAt = 0; refreshWeather(); }));
        rows.add(ccRow("Wpisz własne miasto…", 24, this::askCity));
        showRows("Wygląd", rows);
    }

    private void showToggles() {
        final android.content.ContentResolver cr = getContentResolver();
        final android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        List<View> rows = new ArrayList<>();
        final Sheet.Row br = stepRow("Jasność", 4, () -> Math.round(Settings.System.getInt(cr, "screen_brightness", 255) * 100f / 255f) + "%", d -> {
            try {
                int cur = Settings.System.getInt(cr, "screen_brightness", 255);
                Settings.System.putInt(cr, "screen_brightness", Math.max(13, Math.min(255, cur + d * 26)));
            } catch (Throwable e) { android.widget.Toast.makeText(this, "Brak uprawnień do zmiany", android.widget.Toast.LENGTH_SHORT).show(); }
        });
        final Runnable brShow = () -> br.onInk.accept(br.isFocused());
        rows.add(br);
        final android.content.SharedPreferences cp = getSharedPreferences("home", MODE_PRIVATE);
        rows.add(ccToggle("Tryb kinowy (przyciemnienie)", 1, new boolean[]{cp.getBoolean("cinema", false)}, on -> {
            if (on) {
                cp.edit().putBoolean("cinema", true).putInt("cinema_prev", Settings.System.getInt(cr, "screen_brightness", 255)).apply();
                Settings.System.putInt(cr, "screen_brightness", 70);
            } else {
                cp.edit().putBoolean("cinema", false).apply();
                Settings.System.putInt(cr, "screen_brightness", cp.getInt("cinema_prev", 255));
            }
            brShow.run();
        }));
        rows.add(ccToggle("Wyciszenie", 5, new boolean[]{am.isStreamMute(android.media.AudioManager.STREAM_MUSIC)},
            on -> am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                    on ? android.media.AudioManager.ADJUST_MUTE : android.media.AudioManager.ADJUST_UNMUTE, 0)));
        rows.add(ccToggle("Wygaszacz ekranu", 7, new boolean[]{Settings.Secure.getInt(cr, "screensaver_enabled", 1) == 1},
            on -> { if (!Settings.Secure.putInt(cr, "screensaver_enabled", on ? 1 : 0)) throw new RuntimeException(); }));
        rows.add(ccToggle("Szybkie animacje", 2, new boolean[]{Settings.Global.getFloat(cr, "window_animation_scale", 1f) <= 0.5f},
            on -> { for (String k : new String[]{"window_animation_scale", "transition_animation_scale", "animator_duration_scale"})
                if (!Settings.Global.putFloat(cr, k, on ? 0.5f : 1f)) throw new RuntimeException(); }));
        rows.add(ccToggle("HDMI-CEC: budzenie TV", 0, new boolean[]{Settings.Global.getInt(cr, "hdmi_control_auto_wakeup_enabled", 1) == 1},
            on -> { if (!Settings.Global.putInt(cr, "hdmi_control_auto_wakeup_enabled", on ? 1 : 0)) throw new RuntimeException(); }));
        rows.add(ccToggle("HDMI-CEC: wyłączanie urządzeń", 0, new boolean[]{Settings.Global.getInt(cr, "hdmi_control_auto_device_off_enabled", 1) == 1},
            on -> { if (!Settings.Global.putInt(cr, "hdmi_control_auto_device_off_enabled", on ? 1 : 0)) throw new RuntimeException(); }));
        rows.add(ccToggle("Lokalizacja", 24, new boolean[]{Settings.Secure.getInt(cr, "location_mode", 0) != 0},
            on -> { if (!Settings.Secure.putInt(cr, "location_mode", on ? 3 : 0)) throw new RuntimeException(); }));
        rows.add(ccToggle("Zamykaj nieużywane w tle", 21, new boolean[]{AutoTrim.enabled(this)}, on -> {
            cp.edit().putBoolean(AutoTrim.K_ON, on).apply();
            AutoTrim.schedule(this);
        }));
        rows.add(ccPicker("Zamykaj po bezczynności", 25, AutoTrim.NAMES, new int[]{AutoTrim.minutesIndex(this)}, i ->
            cp.edit().putInt(AutoTrim.K_MIN, AutoTrim.MINUTES[i]).apply()));
        rows.add(ccToggle("Sprzątaj przy wyłączaniu TV", 21, new boolean[]{SleepTrim.enabled(this)}, on ->
            cp.edit().putBoolean(SleepTrim.K_ON, on).apply()));
        final String lastTrim = cp.getString(AutoTrim.K_LAST, null);
        final Sheet.Row trim = ccRow("Zamknij nieużywane teraz", 21, () -> {
            android.widget.Toast.makeText(this, "Sprawdzam aplikacje w tle…", android.widget.Toast.LENGTH_SHORT).show();
            new Thread(() -> { String r = AutoTrim.run(getApplicationContext());
                runOnUiThread(() -> android.widget.Toast.makeText(this, "Auto-zamykanie: " + r, android.widget.Toast.LENGTH_LONG).show()); }).start();
        });
        if (lastTrim != null) { trim.value(lastTrim); trim.value.setMaxWidth(dp(120)); trim.value.setEllipsize(android.text.TextUtils.TruncateAt.END); }
        rows.add(trim);
        if (!SONY) rows.add(ccRow("OLED: ochrona obrazu…", 1, () -> ccGo("screen.ScreenActivity")));
        showRows("Przełączniki", rows);
    }

    private Sheet.Row ccRow(String label, int icon, Runnable action) { return new Sheet.Row(this, skin, label, icon).run(action); }

    /** 16 rounded segments, macOS volume style; the fill glides to its new level. */
    private class SegBar extends View {
        private float level, shown;
        private android.animation.ValueAnimator anim;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.animation.ArgbEvaluator segEv = new android.animation.ArgbEvaluator();
        SegBar() { super(MainActivity.this); }
        void setLevel(float l, boolean animate) {
            level = l;
            if (anim != null) anim.cancel();
            if (!animate) { shown = l; invalidate(); return; }
            anim = android.animation.ValueAnimator.ofFloat(shown, l);
            anim.setDuration(180);
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(a -> { shown = (float) a.getAnimatedValue(); invalidate(); });
            anim.start();
        }
        @Override protected void onDraw(Canvas c) {
            int n = 16;
            float gap = dp(3), w = (getWidth() - gap * (n - 1)) / n, h = getHeight();
            for (int i = 0; i < n; i++) {
                float f = Math.max(0f, Math.min(1f, shown * n - i));
                p.setColor((int) segEv.evaluate(f, 0x46FFFFFF, plainAccent() ? 0xFFFFFFFF : accent()));
                float x = i * (w + gap);
                c.drawRoundRect(new RectF(x, 0, x + w, h), w / 2, w / 2, p);
            }
        }
    }

    private boolean ccVolFirst = true;

    private void ccRefreshVolume() {
        if (ccSeg == null || ccVolText == null) return;
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        int max = Math.max(1, am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC));
        int v = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
        boolean muted = am.isStreamMute(android.media.AudioManager.STREAM_MUSIC);
        ccVolText.setText(muted ? "—" : String.valueOf(Math.round(v * 100f / max)));
        ccSeg.setLevel(muted ? 0f : v / (float) max, !ccVolFirst);
        ccVolFirst = false;
        ccVolIcon.setColor(muted ? 0x88FFFFFF : 0xF2FFFFFF);
    }

    private void ccStep(int dir) {
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
        int v = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
        int step = Math.max(1, max / 25);
        try { am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Math.max(0, Math.min(max, v + dir * step)), 0); }
        catch (Exception ignored) { }
        ccRefreshVolume();
    }

    private boolean ccShown() { return sheet != null && ccSeg != null; }

    private void toggleControl() { if (ccShown()) closeSheet(true); else openControl(); }

    /** Opens the Control Center on its first page. */
    private void openControl() {
        if (ccShown()) { while (sheet.pop()) { } return; }
        closeSheet(false);
        ccVolFirst = true;
        Sheet s = new Sheet(this, skin).side(404);
        s.push("Centrum sterowania", controlPage());
        openSheet(s, null, "control center");
    }

    // ---------------------------------------------------------------- status

    private AnalogFace clockFace;
    private static final int[] CLOCK_SIZE = {52, 52, 72, 56, 56, 44, 52, 26};
    private static final int[] CLOCK_WGHT = {200, 300, 200, 650, 250, 300, 200, 300};

    private void applyClockStyle() {
        clock.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, CLOCK_SIZE[clockStyle]);
        clock.setFontVariationSettings("'wght' " + CLOCK_WGHT[clockStyle]);
        clock.setLineSpacing(0, clockStyle == 5 ? 0.82f : 1f);
        clock.setVisibility(clockStyle == 6 ? View.GONE : View.VISIBLE);
        clockFace.setVisibility(clockStyle == 6 ? View.VISIBLE : View.GONE);
        if (greeting != null) greeting.setTextColor(accentSoft(0xB3FFFFFF));
        updateClock();
    }

    private static final String[] PL_HOURS = {"zero", "pierwsza", "druga", "trzecia", "czwarta", "piąta", "szósta", "siódma",
            "ósma", "dziewiąta", "dziesiąta", "jedenasta", "dwunasta", "trzynasta", "czternasta", "piętnasta", "szesnasta",
            "siedemnasta", "osiemnasta", "dziewiętnasta", "dwudziesta", "dwudziesta pierwsza", "dwudziesta druga", "dwudziesta trzecia"};
    private static final String[] PL_UNITS = {"", "jeden", "dwa", "trzy", "cztery", "pięć", "sześć", "siedem", "osiem", "dziewięć"};
    private static final String[] PL_TEENS = {"dziesięć", "jedenaście", "dwanaście", "trzynaście", "czternaście", "piętnaście",
            "szesnaście", "siedemnaście", "osiemnaście", "dziewiętnaście"};
    private static final String[] PL_TENS = {"", "", "dwadzieścia", "trzydzieści", "czterdzieści", "pięćdziesiąt"};

    private static String plMinutes(int m) {
        if (m == 0) return "zero zero";
        if (m < 10) return "zero " + PL_UNITS[m];
        if (m < 20) return PL_TEENS[m - 10];
        return (PL_TENS[m / 10] + " " + PL_UNITS[m % 10]).trim();
    }

    private void renderClock(int sec) {
        int secCol = accentSoft(0x99FFFFFF);
        if (clockStyle == 6) { clockFace.invalidate(); return; }
        Calendar now = Calendar.getInstance();
        if (clockStyle == 5 || clockStyle == 7) {
            int h = now.get(Calendar.HOUR_OF_DAY), m = now.get(Calendar.MINUTE);
            String top = clockStyle == 5 ? String.format(Locale.US, "%02d", h) : PL_HOURS[h];
            String bot = clockStyle == 5 ? String.format(Locale.US, "%02d", m) : plMinutes(m);
            android.text.SpannableString sp = new android.text.SpannableString(top + "\n" + bot);
            sp.setSpan(new android.text.style.ForegroundColorSpan(plainAccent() ? 0xB3FFFFFF : accent()), top.length() + 1, sp.length(), 0);
            if (clockStyle == 7) sp.setSpan(new android.text.style.RelativeSizeSpan(0.8f), top.length() + 1, sp.length(), 0);
            clock.setText(sp);
            return;
        }
        String base = clockBase + (showSecs ? String.format(Locale.US, ":%02d", sec) : "");
        android.text.SpannableString sp = new android.text.SpannableString(base);
        int colon = clockBase.indexOf(':');
        if (clockStyle == 4 && colon >= 0)
            sp.setSpan(new android.text.style.ForegroundColorSpan(plainAccent() ? 0x8CFFFFFF : accent()), colon, clockBase.length(), 0);
        if (showSecs) {
            int from = clockBase.length();
            sp.setSpan(new android.text.style.RelativeSizeSpan(0.5f), from, sp.length(), 0);
            sp.setSpan(new android.text.style.ForegroundColorSpan(secCol), from, sp.length(), 0);
        }
        clock.setText(sp);
    }

    /** Analog dial: thin ticks, white hour/minute hands, accent second hand. */
    private class AnalogFace extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        AnalogFace() { super(MainActivity.this); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f, r = Math.min(w, h) / 2f - dp(2);
            p.setStyle(Paint.Style.FILL); p.setColor(0x38000000); c.drawCircle(cx, cy, r, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(dp(1)); p.setColor(0x59FFFFFF); c.drawCircle(cx, cy, r, p);
            p.setStrokeCap(Paint.Cap.ROUND);
            for (int i = 0; i < 12; i++) {
                double a = Math.PI * 2 * i / 12;
                float in = i % 3 == 0 ? r * 0.78f : r * 0.86f;
                p.setStrokeWidth(i % 3 == 0 ? dp(3) : dp(1.5f));
                p.setColor(i % 3 == 0 ? 0xF2FFFFFF : 0x99FFFFFF);
                c.drawLine(cx + (float) Math.sin(a) * in, cy - (float) Math.cos(a) * in,
                        cx + (float) Math.sin(a) * r * 0.93f, cy - (float) Math.cos(a) * r * 0.93f, p);
            }
            Calendar n = Calendar.getInstance();
            float s = n.get(Calendar.SECOND), m = n.get(Calendar.MINUTE) + s / 60f, hh = n.get(Calendar.HOUR) + m / 60f;
            hand(c, cx, cy, hh / 12f, r * 0.50f, dp(5), 0xFFFFFFFF);
            hand(c, cx, cy, m / 60f, r * 0.76f, dp(3.5f), 0xFFFFFFFF);
            int ac = plainAccent() ? 0xFFFF9F0A : accent();
            if (showSecs) hand(c, cx, cy, s / 60f, r * 0.86f, dp(1.5f), ac);
            p.setStyle(Paint.Style.FILL); p.setColor(ac); c.drawCircle(cx, cy, dp(4), p);
        }
        private void hand(Canvas c, float cx, float cy, float frac, float len, float wd, int col) {
            double a = Math.PI * 2 * frac;
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(wd); p.setColor(col);
            c.drawLine(cx - (float) Math.sin(a) * len * 0.12f, cy + (float) Math.cos(a) * len * 0.12f,
                    cx + (float) Math.sin(a) * len, cy - (float) Math.cos(a) * len, p);
        }
    }

    private View idleLayer, scrimView;
    private TextView idleClock, idleCaption, idleDate;
    private boolean idle;
    private String wallCaption = "";
    private static final long IDLE_MS = 90_000;
    private final Runnable goIdle = this::enterIdle;

    private void kickIdle() {
        handler.removeCallbacks(goIdle);
        if (resumedNow) handler.postDelayed(goIdle, IDLE_MS);
    }

    private void enterIdle() {
        if (idle || !resumedNow) return;
        if (updater != null || sheet != null || grabPkg != null || introActive || scroll.getScrollY() > 0) { kickIdle(); return; }
        idle = true;
        handler.removeCallbacks(autoInstall); handler.postDelayed(autoInstall, 10 * 60_000L);
        idleClock.setText(new SimpleDateFormat(android.text.format.DateFormat.is24HourFormat(this) ? "H:mm" : "h:mm", Locale.getDefault()).format(new java.util.Date()));
        idleCaption.setText(wallCaption.toUpperCase(Locale.getDefault()));
        String dl = date.getText().toString();
        if (weatherText != null && weatherChip.getVisibility() == View.VISIBLE) dl += "   ·   " + weatherText.toUpperCase(Locale.getDefault());
        idleDate.setText(dl);
        idleCaption.setVisibility(wallCaption.isEmpty() ? View.GONE : View.VISIBLE);
        scroll.animate().alpha(0f).setDuration(1600).start();
        scrimView.animate().alpha(0.35f).setDuration(1600).start();
        idleLayer.setTranslationY(dp(12));
        idleLayer.animate().alpha(1f).translationY(0).setStartDelay(900).setDuration(1200).start();
    }

    private void exitIdle(boolean animate) {
        if (!idle) return;
        idle = false;
        long d = animate ? 350 : 0;
        idleLayer.animate().cancel(); scroll.animate().cancel(); scrimView.animate().cancel();
        idleLayer.animate().alpha(0f).setStartDelay(0).setDuration(d).start();
        scroll.animate().alpha(1f).setDuration(d).start();
        scrimView.animate().alpha(1f).setDuration(d).start();
    }

    private static final String[] PHOTO_TITLES = {
            "Jezioro Titicaca · Peru", "Cyrk Gavarnie · Francja", "Valle de la Luna · Chile", "Isla del Pescado · Boliwia",
            "Grose Valley · Australia", "Mekong o świcie · Laos", "Płaskowyż Waterberg · Namibia", "Seongsan Ilchulbong · Korea Płd.",
            "Wodospady Khone Phapheng · Laos", "Monsanto o świcie · Portugalia", "Catedrales de Tara · Chile", "Gejzery El Tatio · Chile"};

    private static String prettyName(String file) {
        String b = file.replaceAll("_4k\\.jpg$", "").replaceAll("\\.jpg$", "");
        if (!b.contains("-")) return "";
        StringBuilder sb = new StringBuilder();
        for (String w : b.split("-")) {
            if (w.isEmpty() || w.matches(".*\\d.*")) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }

    private void updateClock() {
        if (idle && idleClock != null) idleClock.setText(new SimpleDateFormat(android.text.format.DateFormat.is24HourFormat(this) ? "H:mm" : "h:mm", Locale.getDefault()).format(new java.util.Date()));
        Calendar now = Calendar.getInstance();
        int h = now.get(Calendar.HOUR_OF_DAY);
        greeting.setText(h < 5 ? "DOBREJ NOCY" : h < 12 ? "DZIEŃ DOBRY" : h < 17 ? "MIŁEGO POPOŁUDNIA" : "DOBRY WIECZÓR");
        boolean is24 = android.text.format.DateFormat.is24HourFormat(this);
        clockBase = new SimpleDateFormat(is24 ? "H:mm" : "h:mm", Locale.getDefault()).format(now.getTime());
        renderClock(now.get(Calendar.SECOND));
        ampm.setText(is24 || clockStyle >= 5 ? "" : (h < 12 ? "AM" : "PM"));
        date.setText(new SimpleDateFormat("EEEE  d MMMM", Locale.getDefault()).format(now.getTime()).toUpperCase(Locale.getDefault()));
    }

    private static final int SIG_CABLE = 9;

    private void updateWifi() {
        String name = "Wi-Fi"; int level = 1; int pct = 0;
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null && wm.getConnectionInfo() != null) {
                android.net.wifi.WifiInfo wi = wm.getConnectionInfo();
                String sid = wi.getSSID();
                if (sid != null && !sid.contains("unknown ssid")) name = sid.replace("\"", "");
                if (wi.getNetworkId() == -1) { name = "Brak sieci"; level = 0; }
                else {
                    int rssi = wi.getRssi();
                    level = 1 + WifiManager.calculateSignalLevel(rssi, 4) ;
                    level = Math.min(4, level);
                    pct = Math.max(0, Math.min(100, 2 * (rssi + 100)));
                }
            }
        } catch (SecurityException ignored) { }
        try { // on a cable the Wi-Fi state says nothing: show the wired network instead
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            android.net.NetworkCapabilities nc = cm == null ? null : cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (nc != null && nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) { name = "Sieć przewodowa"; level = SIG_CABLE; }
        } catch (RuntimeException ignored) { }
        if (wifiIcon != null) wifiIcon.setSig(level);
        if (wifiPill != null) {
            wifiPill.setContentDescription(name);
            if (wifiPill.isFocused()) wifiPill.setText(name);
        }
    }

    // ---------------------------------------------------------------- glow

    private void setGlow(int color) {
        glowColor = color;
        GradientDrawable g = new GradientDrawable();
        g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        g.setGradientCenter(0.5f, 0.78f);
        g.setGradientRadius(getResources().getDisplayMetrics().widthPixels * 0.62f);
        g.setColors(new int[]{Color.TRANSPARENT, Color.TRANSPARENT, Color.TRANSPARENT});
        glow.setBackground(g);
    }

    private void animateGlow(int to) {
        glowColor = to;
        if (true) return; // glow is transparent now: animating it only re-rendered a full-screen gradient every frame
        if (glowAnim != null) glowAnim.cancel();
        glowAnim = ValueAnimator.ofObject(new ArgbEvaluator(), glowColor, to);
        glowAnim.setDuration(450);
        glowAnim.addUpdateListener(a -> setGlow((int) a.getAnimatedValue()));
        glowAnim.start();
    }

    private void fadeGlow(float alpha) {
        if (SONY) { glow.setVisibility(View.GONE); return; } // transparent anyway, but a full-screen blend per frame
        glow.animate().alpha(alpha < 1f ? 0.25f : 1f).setDuration(400).start();
    }

    // ---------------------------------------------------------------- wallpaper

    /** Only the focused card changes: it lifts and grows a little. All other cards stay exactly the same size. */
    private void apply3d(java.util.List<View> cards, int idx, int rowSize) {
        if (idx < 0 || rowSize <= 0) return;
        float cam = getResources().getDisplayMetrics().density * 6500f;
        for (int j = 0; j < cards.size(); j++) {
            View c = cards.get(j);
            c.setCameraDistance(cam);
            boolean on = j == idx;
            float sc = !on ? 1f : c.getTag() instanceof App && ((App) c.getTag()).hero ? 1.03f : 1.2f;
            if (!on && c.getScaleX() == 1f && c.getTranslationZ() == 0f && c.getRotationY() == 0f && c.getTranslationX() == 0f) continue;
            c.animate().rotationY(0f).scaleX(sc).scaleY(sc).translationZ(on && !SONY ? dp(30) : 0f).translationX(0f)
                    .setDuration(SONY ? 170 : 380).setInterpolator(SONY ? new DecelerateInterpolator() : new OvershootInterpolator(1.4f)).start();
        }
    }

    private void reset3d(java.util.List<View> cards) {
        for (View c : cards) {
            c.animate().rotationY(0f).translationX(0f).translationZ(0f).scaleX(1f).scaleY(1f)
                    .setDuration(SONY ? 150 : 300).setInterpolator(new DecelerateInterpolator()).start();
        }
    }

    /** One continuous ambient tint (colour eased between apps) plus a slow parallax shift of the photo. */
    private void showBackdrop(App app, int idx, int n) {
        // no ambient colour wash (and no full-screen tint animation): wallpapers keep their original colours
        float px = (idx - (n - 1) / 2f) * -dp(10);
        wall.animateTx(px);
    }

    /** Hero -> app grid: the photo drifts up slower than the content, and the dimming follows the scroll exactly. */
    private void onHomeScrolled(int y) {
        float screenH = getResources().getDisplayMetrics().heightPixels;
        float t = Math.max(0f, Math.min(1f, y / (screenH * 0.65f)));
        gridShade.setAlpha(t);
        if (t > 0f) shadeZoom(); else wall.drift();
        float ty = -y * 0.12f;
        wall.setTy(ty);
        tint.setTranslationY(ty);
    }

    /** The blurred photo keeps the size the sharp one stopped at, so one melts into the other without a jump. */
    private void shadeZoom() {
        float z = wall.zoomNow();
        if (gridShade.getScaleX() != z) { gridShade.animate().cancel(); gridShade.setScaleX(z); gridShade.setScaleY(z); }
    }

    private void smoothScrollY(int target) {
        if (rebuilding) return;
        int from = scroll.getScrollY();
        if (scrollAnim != null) scrollAnim.cancel();
        if (from == target) return;
        scrollAnim = ValueAnimator.ofInt(from, target);
        scrollAnim.setDuration(SONY ? 260 : Math.min(750, 420 + Math.abs(target - from) / 4));
        scrollAnim.setInterpolator(new android.view.animation.PathInterpolator(0.22f, 0.61f, 0.36f, 1f));
        scrollAnim.addUpdateListener(a -> scroll.scrollTo(0, (int) a.getAnimatedValue()));
        scrollAnim.start();
    }


    /** Decode the next photo off the main thread, then crossfade it in over the current one. */
    private volatile String wallSrc;
    private boolean waitWall;
    private final Runnable revealUi = () -> {
        if (!waitWall) return;
        waitWall = false;
        scroll.animate().alpha(1f).setDuration(260).start();
    };

    /** Keep the home UI hidden until the wallpaper is decoded, so it never appears over a black screen. */
    private void gateUntilWallpaper() {
        if (wall == null || wall.hasImage()) return;
        if (wall.lastSmall != null) { // back from an app: a small copy of the same photo stands in at once, the sharp one arrives over it
            android.graphics.drawable.BitmapDrawable d = new android.graphics.drawable.BitmapDrawable(getResources(), wall.lastSmall);
            d.setFilterBitmap(true);
            tint.animate().cancel();
            tint.setBackground(d);
            tint.setScaleX(SONY ? 1f : 1.05f * wall.zoomNow()); tint.setScaleY(tint.getScaleX());
            tint.setAlpha(1f);
            tint.setVisibility(View.VISIBLE);
            return;
        }
        waitWall = true;
        scroll.animate().cancel();
        scroll.setAlpha(0f);
        handler.removeCallbacks(revealUi);
        handler.postDelayed(revealUi, 8000); // safety net
    }

    private boolean pendingRebuild;
    /** Rebuild the tiles keeping focus — but never during the intro animation (it would stutter). */
    private void rebuildLater() { handler.removeCallbacks(rebuildTask); handler.postDelayed(rebuildTask, 250); } // merges back-to-back requests
    private final Runnable rebuildTask = this::rebuildNow;
    private void rebuildNow() {
        if (isDestroyed()) return;
        if (sheet != null) { rebuildWanted = true; return; }
        if (introActive) { pendingRebuild = true; return; }
        buildApps();
    }

    private void onWallpaperReady() {
        handler.removeCallbacks(revealUi); handler.postDelayed(revealUi, 120);
        if (tint.getVisibility() == View.VISIBLE) tint.animate().alpha(0f).setStartDelay(500).setDuration(350)
                .withEndAction(() -> { tint.setVisibility(View.GONE); tint.setBackground(null); }).start();
    }

    /** Another app is in front: drop the 4K bitmaps (~70 MB) so the system doesn't kill the launcher. */
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        android.util.Log.i("TVHome", "trim " + level + " resumed=" + resumedNow);
        int gate = SONY ? TRIM_MEMORY_MODERATE : TRIM_MEMORY_UI_HIDDEN; // Sony: small 1080p art, rebuilding it costs ~1 s per return
        if (level >= gate && !resumedNow) releaseTiles();
        if (level >= gate && !resumedNow && wall != null && wall.hasImage()) {
            wall.release();
            handler.postDelayed(() -> { Runtime.getRuntime().gc(); System.runFinalization(); Runtime.getRuntime().gc(); }, 300);
        }
    }

    /** Home screen hidden: drop every tile (banners, posters, cards — ~150-200 MB of bitmaps on this TV) so the
     *  player in front gets the RAM. onResume rebuilds them (the launcher process itself is kept alive by its
     *  accessibility/notification services, so the system can't reclaim this memory by killing it). */
    private volatile boolean tilesReleased;
    private void releaseTiles() {
        if (tilesReleased) return;
        tilesReleased = true;
        rebuilding = swapping = true;
        dockRow.removeAllViews();
        grid.removeAllViews();
        dockCards.clear();
        gridCards.clear();
        cardKeys.clear();
        gridRows.clear();
        rebuilding = swapping = false;
        for (ArtSlot s : artSlots) s.want = false;
        artSlots.clear();
        artCache.evictAll();
        handler.removeCallbacks(gcTask);
        handler.postDelayed(() -> { Runtime.getRuntime().gc(); System.runFinalization(); Runtime.getRuntime().gc(); }, 500);
        android.util.Log.i("TVHome", "tiles released");
    }

    @Override protected void onStop() {
        super.onStop();
        closeSheet(false); // something else covers the whole screen: the panel would only hold memory
        if (SONY) return; // kept for an instant return; onTrimMemory drops them when memory really runs short
        releaseTiles();
        if (wall != null && wall.hasImage()) {
            wall.release();
            handler.postDelayed(() -> { Runtime.getRuntime().gc(); System.runFinalization(); Runtime.getRuntime().gc(); }, 300);
        }
    }

    /** System "Watch Next" list (TvProvider) — HBO Max, Canal+, Disney+ and others write title, poster,
     *  progress and a deep link there. Readable with READ_TV_LISTINGS (granted once via adb). */
    private volatile String wnJson = "[]";
    private static String noLinks(String js) {
        try {
            org.json.JSONArray a = new org.json.JSONArray(js);
            for (int i = 0; i < a.length(); i++) a.getJSONObject(i).remove("intent");
            return a.toString();
        } catch (Exception e) { return js; }
    }

    /** Fresh deep links into the tiles already on screen. */
    private void patchLinks(org.json.JSONArray items) {
        Map<String, String> links = new HashMap<>();
        for (int i = 0; i < items.length(); i++) {
            org.json.JSONObject o = items.optJSONObject(i);
            if (o != null) links.put(o.optString("pkg") + "|" + o.optString("title"), o.optString("intent"));
        }
        for (View v : gridCards) {
            App a = (App) v.getTag();
            String l = a.wnTitle == null ? null : links.get(a.pkg + "|" + a.wnTitle);
            if (l != null && !l.isEmpty() && !l.equals("null")) try { a.intent = Intent.parseUri(l, Intent.URI_INTENT_SCHEME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); } catch (Exception ignored) { }
        }
    }

    private void probeWatchNext() {
        org.json.JSONArray out = new org.json.JSONArray();
        java.util.Map<String, Integer> per = new java.util.TreeMap<>();
        try (android.database.Cursor c = getContentResolver().query(TvContract.WatchNextPrograms.CONTENT_URI, null, null, null, null)) {
            if (c == null) return;
            java.util.Set<String> hide = hp().getStringSet("wnhide", new java.util.HashSet<>());
            while (c.moveToNext()) {
                String pkg = str(c, "package_name"), title = str(c, "title");
                if (pkg == null || title == null) continue;
                per.merge(pkg, 1, Integer::sum);
                int type = c.getInt(c.getColumnIndex("watch_next_type"));
                if (type > 1 || hide.contains(pkg + "|" + title)) continue; // 0 continue, 1 next episode
                org.json.JSONObject o = NowService.wnItem(c);
                out.put(o);
            }
        } catch (Throwable e) { android.util.Log.w("TVWatchNext", "query failed: " + e); return; }
        android.util.Log.i("TVWatchNext", "per package " + per + " usable=" + out.length());
        List<org.json.JSONObject> seen = new ArrayList<>();
        for (int i = 0; i < out.length(); i++) seen.add(out.optJSONObject(i));
        NowService.remember(this, seen);
        // posters → watchart cache
        for (org.json.JSONObject o : seen) NowService.poster(this, o);
        probeRecs();
        final String js = out.toString();
        if (!js.equals(wnJson)) {
            final boolean same = noLinks(js).equals(noLinks(wnJson));
            wnJson = js;
            getSharedPreferences("snap", MODE_PRIVATE).edit().putString("wn", js).apply();
            // Deep links per app in logcat (adb logcat -s TVWatchNext) — used to test playback of DRM apps from the shell.
            for (int i = 0; i < out.length(); i++) {
                org.json.JSONObject o = out.optJSONObject(i);
                if (o != null) android.util.Log.i("TVWatchNext", "item " + o.optString("pkg") + " | " + o.optString("intent"));
            }
            if (same) { runOnUiThread(() -> patchLinks(out)); return; } // Netflix re-signs its links all the time: no need to rebuild for that
            runOnUiThread(this::rebuildLater);
        }
    }

    /** Recommendation channels apps publish for the Google TV home (YouTube, Disney+, Prime, HBO, Apple TV…). */
    private volatile String recsJson = "[]";
    /** Same film, whatever the edition: "Avengers: Koniec gry – wersja rozszerzona" = "Avengers: Koniec gry". */
    private static String titleKey(String t) {
        String k = t.toLowerCase(Locale.ROOT)
                .replaceAll("\\s*[-–—:(\\[]\\s*(wersja (rozszerzona|reżyserska|kinowa|oryginalna)|extended (edition|cut|version)|director['’]s cut)\\s*[)\\]]?\\s*$", "")
                .replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        return k.isEmpty() ? t : k;
    }

    private void probeRecs() {
        org.json.JSONArray rows = new org.json.JSONArray();
        java.io.File dir = new java.io.File(getFilesDir(), "recs"); dir.mkdirs();
        java.util.Set<String> keep = new java.util.HashSet<>();
        try {
            java.util.Map<Long, String[]> chans = new java.util.LinkedHashMap<>();
            try (android.database.Cursor c = getContentResolver().query(TvContract.Channels.CONTENT_URI,
                    new String[]{"_id", "package_name", "display_name", "type"}, null, null, null)) {
                if (c != null) while (c.moveToNext()) if (TvContract.Channels.TYPE_PREVIEW.equals(c.getString(3))) chans.put(c.getLong(0), new String[]{c.getString(1), c.getString(2)});
            }
            java.util.Map<Long, List<String[]>> progs = new HashMap<>();
            java.util.Set<String> had = new java.util.HashSet<>(); // Disney+ lists the same title twice
            try (android.database.Cursor c = getContentResolver().query(TvContract.PreviewPrograms.CONTENT_URI,
                    new String[]{"channel_id", "title", "episode_title", "thumbnail_uri", "poster_art_uri", "intent_uri", "weight"}, null, null, "weight DESC")) {
                if (c != null) while (c.moveToNext()) {
                    if (c.getString(1) == null || c.getString(5) == null) continue;
                    List<String[]> l = progs.computeIfAbsent(c.getLong(0), k -> new ArrayList<>());
                    if (l.size() < 10 && had.add(c.getLong(0) + "|" + titleKey(c.getString(1)))) l.add(new String[]{c.getString(1), c.getString(2), firstNonNull(c.getString(3), c.getString(4)), c.getString(5)});
                }
            }
            // per app: the channel with the most programs (YouTube: prefer "Polecane")
            java.util.Map<String, Long> best = new java.util.LinkedHashMap<>();
            for (Map.Entry<Long, String[]> e : chans.entrySet()) {
                List<String[]> l = progs.get(e.getKey());
                if (l == null || l.size() < 3) continue;
                String pkg = e.getValue()[0];
                if (pkg.contains("mediatek") || pkg.contains("limelight") || !isInstalled(pkg) || !dockList.contains(pkg)) continue;
                Long cur = best.get(pkg);
                boolean pref = e.getValue()[1] != null && e.getValue()[1].toLowerCase(Locale.ROOT).contains("polecane");
                if (cur == null || pref || progs.get(cur).size() < l.size()) best.put(pkg, e.getKey());
            }
            for (Map.Entry<String, Long> b : best.entrySet()) {
                org.json.JSONArray items = new org.json.JSONArray();
                for (String[] pr : progs.get(b.getValue())) {
                    if (items.length() >= cols) break;
                    if (pr[2] == null) continue;
                    String key = Integer.toHexString(pr[2].hashCode()) + ".jpg";
                    java.io.File af = new java.io.File(dir, key);
                    if (!af.exists() && !fetchCard(pr[2], af, 480, 270)) continue;
                    keep.add(key);
                    items.put(new org.json.JSONObject().put("t", pr[0]).put("ep", pr[1]).put("f", af.getPath()).put("i", pr[3]));
                }
                android.util.Log.i("TVRecs", b.getKey() + " ch=" + chans.get(b.getValue())[1] + " progs=" + progs.get(b.getValue()).size() + " items=" + items.length());
                if (items.length() >= 3) rows.put(new org.json.JSONObject().put("pkg", b.getKey()).put("name", chans.get(b.getValue())[1]).put("items", items));
            }
        } catch (Throwable e) { android.util.Log.w("TVRecs", "recs " + e); return; }
        java.io.File[] old = dir.listFiles();
        if (old != null) for (java.io.File x : old) if (!keep.contains(x.getName())) x.delete();
        final String js = rows.toString();
        android.util.Log.i("TVRecs", "rows=" + rows.length());
        if (!js.equals(recsJson)) {
            recsJson = js;
            getSharedPreferences("snap", MODE_PRIVATE).edit().putString("recs", js).apply();
            runOnUiThread(this::rebuildLater);
        }
    }

    /** Download an image and save it centre-cropped to w×h JPEG. */
    private boolean fetchCard(String url, java.io.File out, int w, int h) {
        try {
            url = url.replace("%7BresolutionXY%7D", w + "x" + h).replace("{resolutionXY}", w + "x" + h);
            Bitmap bm;
            if (url.startsWith("http")) {
                java.net.HttpURLConnection hc = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                hc.setConnectTimeout(8000); hc.setReadTimeout(12000); hc.setRequestProperty("User-Agent", "Mozilla/5.0");
                try (java.io.InputStream in = hc.getInputStream()) { bm = BitmapFactory.decodeStream(in); }
            } else try (java.io.InputStream in = getContentResolver().openInputStream(android.net.Uri.parse(url))) { bm = BitmapFactory.decodeStream(in); }
            if (bm == null) return false;
            Bitmap card = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(card);
            float sc = Math.max(w / (float) bm.getWidth(), h / (float) bm.getHeight());
            float bw = bm.getWidth() * sc, bh = bm.getHeight() * sc;
            cv.drawBitmap(bm, null, new RectF((w - bw) / 2, (h - bh) / 2, (w + bw) / 2, (h + bh) / 2), new Paint(Paint.FILTER_BITMAP_FLAG));
            try (java.io.FileOutputStream fo = new java.io.FileOutputStream(out)) { card.compress(Bitmap.CompressFormat.JPEG, 88, fo); }
            return true;
        } catch (Throwable e) { return false; }
    }

    private static String str(android.database.Cursor c, String col) { int i = c.getColumnIndex(col); return i < 0 ? null : c.getString(i); }
    private static String firstNonNull(String a, String b) { return a != null ? a : b; }

    /** Decode a wallpaper straight into GPU memory (HARDWARE): no CPU-side 33 MB copy + texture duplicate.
     *  A small software copy (via JPEG down-sampling, ~2 MB) is kept for the frosted-glass blur. */
    private Bitmap decodeWall(String src) {
        BitmapFactory.Options big = new BitmapFactory.Options();
        big.inPreferredConfig = Bitmap.Config.HARDWARE;
        BitmapFactory.Options sm = new BitmapFactory.Options();
        sm.inSampleSize = 8; // only ever used blurred
        Bitmap bm = null, small = null;
        try {
            if (SONY) { // Full HD surface: a 4K photo is decoded at half size
                BitmapFactory.Options b = new BitmapFactory.Options();
                b.inJustDecodeBounds = true;
                if (src.startsWith("asset:")) try (java.io.InputStream in = getAssets().open(src.substring(6))) { BitmapFactory.decodeStream(in, null, b); }
                else BitmapFactory.decodeFile(src, b);
                if (b.outWidth >= 3000) big.inSampleSize = 2;
            }
            if (src.startsWith("asset:")) {
                String n = src.substring(6);
                try (java.io.InputStream in = getAssets().open(n)) { bm = BitmapFactory.decodeStream(in, null, big); }
                try (java.io.InputStream in = getAssets().open(n)) { small = BitmapFactory.decodeStream(in, null, sm); }
            } else {
                bm = BitmapFactory.decodeFile(src, big);
                small = BitmapFactory.decodeFile(src, sm);
            }
        } catch (Throwable ignored) { }
        if (bm != null && small != null) try { wall.infos.put(bm, Looks.inspect(small)); } catch (Throwable e) { android.util.Log.w("TVHome", "wall info " + e); }
        return bm;
    }

    private void reloadWallpaper() {
        final String src = wallSrc;
        if (src == null || wall == null || wall.hasImage()) return;
        if (wallBusy) return; // a decode is already queued/running and will show a photo
        requestWall(src, true);
    }

    // One 4K decode at a time, and only the newest request: resume used to start 2-3 parallel decodes (~180 MB peak).
    private final java.util.concurrent.ExecutorService wallExec = java.util.concurrent.Executors.newSingleThreadExecutor();
    private volatile String wantSrc;
    private volatile boolean wantReload, wallBusy;
    private final Runnable wallKick = () -> wallExec.execute(this::wallJob);

    private void requestWall(String src, boolean reload) {
        wantSrc = src; wantReload = reload; wallBusy = true;
        handler.removeCallbacks(wallKick);
        handler.postDelayed(wallKick, 80);
    }

    private void wallJob() {
        final String src = wantSrc; final boolean reload = wantReload;
        if (src == null) return;
        wantSrc = null;
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT);
        final Bitmap r = decodeWall(src);
        runOnUiThread(() -> {
            boolean stale = wantSrc != null || isDestroyed() || (reload && wall.hasImage());
            if (wantSrc == null) wallBusy = false;
            if (r == null) return;
            if (stale) { wall.infos.remove(r); r.recycle(); return; }
            if (reload) { wall.show(r, 250, true); onWallpaperReady(); } else showWallpaper(r);
        });
    }

    private void nextWallpaper() {
        handler.removeCallbacks(rotateWallpaper);
        if (wallMode == 2) {
            java.io.File[] fs = storeDir("netwalls").listFiles((d, nm) -> nm.endsWith("_4k.jpg"));
            if (fs != null && fs.length > 0) {
                java.io.File next;
                do next = fs[new java.util.Random().nextInt(fs.length)]; while (fs.length > 1 && next.getPath().equals(wallSrc)); // never the same photo twice in a row
                final java.io.File pick = next;
                wallSrc = pick.getPath();
                wallCaption = prettyName(pick.getName());
                wallChangedAt = SystemClock.elapsedRealtime();
                requestWall(pick.getPath(), false);
                scheduleWallpaper(WALLPAPER_INTERVAL_MS);
                return;
            }
        }
        if (wallpapers.length == 0) return;
        if (wallIndex < 0) wallIndex = getPreferences(MODE_PRIVATE).getInt("wallpaper", -1);
        wallIndex = wallPick >= 0 ? wallPick % wallpapers.length : (wallIndex + 1) % wallpapers.length;
        getPreferences(MODE_PRIVATE).edit().putInt("wallpaper", wallIndex).apply();
        wallChangedAt = SystemClock.elapsedRealtime();
        String name = "wallpapers/" + wallpapers[wallIndex];
        wallSrc = "asset:" + name;
        wallCaption = "";
        try { int no = Integer.parseInt(wallpapers[wallIndex].replace(".jpg", "")); if (no >= 1 && no <= PHOTO_TITLES.length) wallCaption = PHOTO_TITLES[no - 1]; } catch (NumberFormatException ignored) { }
        requestWall("asset:" + name, false);
        if (wallPick < 0) scheduleWallpaper(WALLPAPER_INTERVAL_MS);
    }

    /** Mode 2: pull a few random nature wallpapers from uhdpaper.com into filesDir/netwalls (max 16, refreshed every 6 h). */
    private boolean netFetching;
    private void fetchNetWalls() {
        final java.io.File dir = storeDir("netwalls");
        final int cap = onUsb(dir) ? 400 : 60;
        if (onUsb(dir)) { java.io.File[] old = new java.io.File(getFilesDir(), "netwalls").listFiles(); if (old != null) for (java.io.File x : old) x.delete(); }
        final android.content.SharedPreferences hp = getSharedPreferences("home", MODE_PRIVATE);
        java.io.File[] have = dir.listFiles();
        if (have != null) for (java.io.File x : have) if (!x.getName().endsWith("_4k.jpg")) x.delete();
        have = dir.listFiles();
        final int n = have == null ? 0 : have.length;
        if (netFetching || (n >= (onUsb(dir) ? 120 : 30) && System.currentTimeMillis() - hp.getLong("netfetch", 0) < 6 * 3600_000L)) return;
        netFetching = true;
        new Thread(() -> {
            try {
                dir.mkdirs();
                java.util.Random r = new java.util.Random(); android.util.Log.i("TVNet", "fetch start");
                StringBuilder lb = new StringBuilder();
                // The search ignores dates; it pages with start=N (about 340 results). Read four random pages of 20.
                List<Integer> starts = new ArrayList<>();
                for (int st = 0; st <= 320; st += 20) starts.add(st);
                java.util.Collections.shuffle(starts, r);
                for (int pg = 0; pg < 4; pg++) {
                    try { lb.append(netGet("https://www.uhdpaper.com/search?q=Nature&max-results=20&start=" + starts.get(pg) + "&by-date=true")); } catch (Throwable ignored4) { }
                }
                String list = lb.toString();
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("href='(https://www\\.uhdpaper\\.com/\\d{4}/\\d{2}/[^']+\\.html)").matcher(list);
                java.util.LinkedHashSet<String> posts = new java.util.LinkedHashSet<>();
                while (m.find()) if (!m.group(1).contains("anime")) posts.add(m.group(1));
                List<String> pl = new ArrayList<>(posts);
                java.util.Collections.shuffle(pl, r);
                int got = 0;
                for (String p : pl) {
                    if (got >= 24) break;
                    try {
                        java.util.regex.Matcher im = java.util.regex.Pattern.compile("https://img\\.uhdpaper\\.com/wallpaper/[^\"' )]*-pc-4k\\.jpg").matcher(netGet(p));
                        if (!im.find()) continue;
                        String u = im.group();
                        String slug = u.substring(u.lastIndexOf('/') + 1).replace("-pc-4k.jpg", "").replaceAll("[^a-z0-9-]", "-");
                        java.io.File out = new java.io.File(dir, slug + "_4k.jpg");
                        if (out.exists()) continue;
                        java.io.File tmp = new java.io.File(dir, "tmp.part");
                        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(u).openConnection();
                        c.setConnectTimeout(10000); c.setReadTimeout(20000);
                        c.setRequestProperty("User-Agent", "Mozilla/5.0"); c.setRequestProperty("Referer", "https://www.uhdpaper.com/");
                        try (java.io.InputStream in = c.getInputStream(); java.io.FileOutputStream fo = new java.io.FileOutputStream(tmp)) {
                            byte[] buf = new byte[65536]; int k;
                            while ((k = in.read(buf)) > 0) fo.write(buf, 0, k);
                        }
                        BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
                        BitmapFactory.decodeFile(tmp.getPath(), o);
                        if (tmp.length() > 100_000 && o.outWidth >= 3000 && o.outWidth > o.outHeight) { tmp.renameTo(out); got++; } else tmp.delete();
                    } catch (Throwable ignored) { }
                }
                java.io.File[] all = dir.listFiles();
                if (all != null && all.length > cap) {
                    java.util.Arrays.sort(all, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
                    for (int i = 0; i < all.length - cap; i++) all[i].delete();
                }
                android.util.Log.i("TVNet", "got=" + got); if (got > 0) hp.edit().putLong("netfetch", System.currentTimeMillis()).apply();
            } catch (Throwable ignored) { }
            netFetching = false;
            runOnUiThread(() -> { if (wallMode == 2 && !isDestroyed() && n == 0) nextWallpaper(); });
        }).start();
    }

    /** Folder for re-downloadable data: a USB stick plugged into the TV when there is one with room, else internal storage.
     *  App-specific dirs on removable volumes need no storage permission. */
    private java.io.File storeDir(String name) {
        try {
            java.io.File[] ext = getExternalFilesDirs(null);
            for (int i = 1; ext != null && i < ext.length; i++) {
                java.io.File f = ext[i];
                if (f == null || !android.os.Environment.isExternalStorageRemovable(f)) continue;
                if (!android.os.Environment.MEDIA_MOUNTED.equals(android.os.Environment.getExternalStorageState(f))) continue;
                java.io.File d = new java.io.File(f, name);
                if ((d.isDirectory() || d.mkdirs()) && f.getUsableSpace() > 300L * 1024 * 1024) return d;
            }
        } catch (Throwable ignored) { }
        return new java.io.File(getFilesDir(), name);
    }

    private boolean onUsb(java.io.File d) { return !d.getPath().startsWith(getFilesDir().getPath()); }

    private String netGet(String u) throws java.io.IOException {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(u).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0");
        try (java.io.InputStream in = c.getInputStream(); java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[65536]; int k;
            while ((k = in.read(buf)) > 0) bo.write(buf, 0, k);
            return bo.toString("UTF-8");
        }
    }

    private void showWallpaper(Bitmap bm) {
        if (bm == null || isDestroyed()) return;
        wall.show(bm, firstWallpaper ? 600 : 3000, false);
        onWallpaperReady();
        firstWallpaper = false;
    }

    /** Wallpaper on its own surface, so the photo is shown at the panel's native 4K even though the UI renders at 1080p.
     *  Android 13+: every photo is painted ONCE into its own layer; crossfade, parallax and the slow zoom are done
     *  by the system compositor: a single 4K buffer (35 MB) that is moved, never redrawn.
     *  Older systems (and the Sony, in Full HD) redraw a normal SurfaceView whenever something moves. */
    private class WallSurface extends android.view.SurfaceView implements android.view.SurfaceHolder.Callback {
        private final boolean layers = !SONY && android.os.Build.VERSION.SDK_INT >= 33;
        private static final int SW = 3840, SH = 2160, LW = 4032, LH = 2268; // the layer is 5 % larger than the screen: room for the parallax at 1:1 pixels
        private volatile Bitmap cur, prev;
        private volatile Looks.WallInfo info;
        private Bitmap lastGlass;
        private Bitmap lastSmall; // kept when the photo is dropped (0.5 MB)
        private volatile float fade = 1f, tx, ty;
        private boolean ready;
        // A new photo starts slightly enlarged and settles within a few seconds; then the picture stands still.
        private static final long SETTLE_MS = 7000;
        private static final float SETTLE_ZOOM = 0.06f;
        private volatile long curAt = SystemClock.uptimeMillis(), prevAt = curAt;
        private volatile boolean zooming;
        // The 4K wallpaper is drawn on its own thread so the UI thread (tile focus animations) never waits for it.
        private final android.os.HandlerThread rt = new android.os.HandlerThread("wallpaper", android.os.Process.THREAD_PRIORITY_DISPLAY);
        private final Handler rh;
        private final Object drawLock = new Object();
        private volatile boolean pending;
        { rt.start(); rh = new Handler(rt.getLooper()); }
        private final Runnable drawNow = () -> { pending = false; drawFrame(); };
        private final Runnable zoomTick = new Runnable() {
            @Override public void run() {
                if (!zooming) return;
                drawFrame();
                if (SystemClock.uptimeMillis() - curAt < SETTLE_MS) rh.postDelayed(this, 40);
            }
        };
        void setZooming(boolean on) {
            if (SONY) return; // slow GPU: a still photo, drawn only when it changes
            if (layers) { if (on) drift(); return; } // it stops by itself
            if (zooming == on) return;
            zooming = on;
            rh.removeCallbacks(zoomTick);
            if (on) rh.post(zoomTick);
        }
        private float zoomFor(long at) {
            if (SONY) return 1f;
            float p = 1f - Math.min(1f, (SystemClock.uptimeMillis() - at) / (float) SETTLE_MS);
            return 1f + SETTLE_ZOOM * p * p * p;
        }
        private ValueAnimator fadeAnim, txAnim;
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Matrix mx = new android.graphics.Matrix();

        WallSurface() {
            super(MainActivity.this);
            getHolder().addCallback(this);
            if (SONY) getHolder().setFixedSize(1920, 1080); // 2016 BRAVIA GPU: 4K buffers end in EGL_BAD_ALLOC
            else getHolder().setFixedSize(SW, SH);
        }

        @Override public void surfaceCreated(android.view.SurfaceHolder h) {
            ready = true;
            if (layers) {
                Bitmap b = held; held = null;
                if (b != null) addLayer(b, 250); else if (!hasImage() && resumedNow) reloadWallpaper();
                return;
            }
            redraw();
            if (resumedNow && !introActive) setZooming(true);
        }
        @Override public void surfaceChanged(android.view.SurfaceHolder h, int f, int w, int hh) { if (!layers) redraw(); }
        @Override public void surfaceDestroyed(android.view.SurfaceHolder h) {
            setZooming(false);
            synchronized (drawLock) { ready = false; }
            if (layers) release(); // the layers go with their parent
        }

        boolean hasImage() { return info != null; }

        final java.util.Map<Bitmap, Looks.WallInfo> infos = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

        // ---- layers (Android 13+), all on the UI thread except the painting itself
        private final class Layer { android.view.SurfaceControl sc; android.view.Surface sf; volatile boolean dead; float p; }
        private final List<Layer> stack = new ArrayList<>(); // oldest first
        private Bitmap held; // photo that arrived before the surface did
        private int order;

        // Slow zoom (Ken Burns): only on the bare home screen. Rows and menus bring it gently to a stop, coming back resumes it from there.
        private static final long ZOOM_MS = 3 * 60_000L + 3000; // as long as a photo stays, crossfade included
        private static final float ZOOM_MAX = 0.50f;
        // Sideways shift: same range at every zoom, so the first and last two steps along the dock leave the photo still.
        private static final float SIDE = (LW - SW) / 2f;
        private static final int ZOOM_STEP = 30; // ms between moves
        private float phase, speed; // phase 0..1 of the current photo; kept when the picture is dropped behind an app
        private boolean ticking;
        private long tickAt;
        private float zoomAt(float p) { return 1f + ZOOM_MAX * p; }
        /** Zoom of the photo on screen (1 on systems without layers). */
        float zoomNow() { return layers ? zoomAt(phase) : 1f; }
        private boolean driftWanted() { return resumedNow && !introActive && sheet == null && scroll != null && scroll.getScrollY() == 0; }
        private final android.view.Choreographer.FrameCallback driftTick = this::driftFrame;
        /** Start (or let run out) the zoom, whichever the screen calls for now. */
        void drift() {
            if (!layers || ticking || stack.isEmpty() || !driftWanted()) return;
            ticking = true; tickAt = 0;
            android.view.Choreographer.getInstance().postFrameCallback(driftTick);
        }
        private void driftFrame(long ns) {
            long now = ns / 1_000_000L;
            float dt = tickAt == 0 ? 0 : Math.min(100, now - tickAt);
            tickAt = now;
            boolean want = driftWanted();
            speed += ((want ? 1f : 0f) - speed) * Math.min(1f, dt / 350f);
            Layer top = stack.isEmpty() ? null : stack.get(stack.size() - 1);
            if (top == null || !resumedNow || (!want && speed < 0.03f) || (top.p >= 1f && stack.size() == 1)) { ticking = false; speed = 0f; return; }
            for (Layer l : stack) l.p = Math.min(1f, l.p + dt * speed / ZOOM_MS);
            phase = top.p;
            place();
            if (gridShade.getAlpha() > 0f) shadeZoom();
            android.view.Choreographer.getInstance().postFrameCallbackDelayed(driftTick, ZOOM_STEP - 10);
        }

        private void addLayer(Bitmap b, long dur) {
            final Layer l = new Layer();
            l.p = phase;
            l.sc = new android.view.SurfaceControl.Builder().setName("tvhome wallpaper").setParent(getSurfaceControl())
                    .setBufferSize(LW, LH).setFormat(android.graphics.PixelFormat.RGBX_8888).setOpaque(true).build();
            try (android.view.SurfaceControl.Transaction t = new android.view.SurfaceControl.Transaction()) {
                t.setLayer(l.sc, ++order).setAlpha(l.sc, 0f).setVisibility(l.sc, true).apply();
            }
            l.sf = new android.view.Surface(l.sc);
            stack.add(l);
            rh.post(() -> {
                Canvas c = null;
                try {
                    if (!l.dead) c = l.sf.lockHardwareCanvas();
                    if (c != null) {
                        float s = Math.max(LW / (float) b.getWidth(), LH / (float) b.getHeight());
                        android.graphics.Matrix m = new android.graphics.Matrix();
                        m.postScale(s, s);
                        m.postTranslate((LW - b.getWidth() * s) / 2f, (LH - b.getHeight() * s) / 2f);
                        c.drawColor(Color.BLACK);
                        c.drawBitmap(b, m, new Paint(Paint.FILTER_BITMAP_FLAG));
                    }
                } catch (Throwable e) { android.util.Log.w("TVHome", "wallpaper layer " + e);
                } finally { if (c != null) try { l.sf.unlockCanvasAndPost(c); } catch (Throwable ignored) { } }
                b.recycle(); // the picture now lives in the layer's buffer
                handler.post(() -> { if (!l.dead) fadeIn(l, dur); });
            });
        }

        private void fadeIn(final Layer l, long dur) {
            if (fadeAnim != null) fadeAnim.cancel();
            place();
            drift();
            fadeAnim = ValueAnimator.ofFloat(0f, 1f);
            fadeAnim.setDuration(dur);
            fadeAnim.addUpdateListener(a -> {
                if (l.dead) return;
                try (android.view.SurfaceControl.Transaction t = new android.view.SurfaceControl.Transaction()) { t.setAlpha(l.sc, (float) a.getAnimatedValue()).apply(); }
            });
            fadeAnim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator an) { while (!stack.isEmpty() && stack.get(0) != l && stack.contains(l)) kill(stack.remove(0));
                    android.util.Log.i("TVHome", "wallpaper layers=" + stack.size());
                    rh.postDelayed(l.sf::release, 300); // painted once and for all: the drawing side (GL context, spare buffers) can go
                    handler.removeCallbacks(gcTask); handler.postDelayed(gcTask, 800);
                }
            });
            fadeAnim.start();
        }

        /** Position and size of the layers: moved by the compositor, nothing is redrawn. */
        private void place() {
            if (stack.isEmpty()) return;
            float k = SW / (float) Math.max(1, getWidth());
            try (android.view.SurfaceControl.Transaction t = new android.view.SurfaceControl.Transaction()) {
                for (Layer l : stack) {
                    float z = zoomAt(l.p), mX = (LW * z - SW) / 2f, mY = (LH * z - SH) / 2f;
                    float x = -mX + Math.max(-SIDE, Math.min(SIDE, tx * k)), y = -mY + Math.max(-mY, Math.min(mY, ty * k));
                    if (l.p == 0f) { x = Math.round(x); y = Math.round(y); } // 1:1 pixels stay sharp
                    t.setScale(l.sc, z, z).setPosition(l.sc, x, y);
                }
                t.apply();
            }
        }

        private void kill(final Layer l) {
            l.dead = true;
            try (android.view.SurfaceControl.Transaction t = new android.view.SurfaceControl.Transaction()) { t.reparent(l.sc, null).apply(); } catch (Throwable ignored) { }
            rh.post(() -> { l.sf.release(); l.sc.release(); }); // after a painting that may still be running
        }

        // ---- plain SurfaceView (older systems)
        private void drop(Bitmap b) {
            if (b == null) return;
            infos.remove(b);
            if (b != cur && b != prev) b.recycle();
        }

        void release() {
            if (fadeAnim != null) fadeAnim.cancel();
            info = null;
            if (layers) {
                for (Layer l : stack) kill(l);
                stack.clear();
                if (held != null) { held.recycle(); held = null; }
                return;
            }
            synchronized (drawLock) {
                Bitmap c0 = cur, p0 = prev;
                cur = null; prev = null;
                drop(c0); drop(p0);
            }
        }

        /** @param same the photo that was there before an app was opened: its zoom goes on where it stopped */
        void show(Bitmap b, long dur, boolean same) {
            if (!same) phase = 0f;
            Looks.WallInfo wi = infos.remove(b);
            info = wi != null ? wi : new Looks.WallInfo();
            if (info.small != null) lastSmall = info.small;
            if (info.glass != null) lastGlass = info.glass;
            applyWallInfo(info);
            if (layers) {
                if (ready) addLayer(b, dur);
                else { if (held != null) held.recycle(); held = b; }
                return;
            }
            if (fadeAnim != null) fadeAnim.cancel();
            synchronized (drawLock) {
                Bitmap oldPrev = prev;
                prev = cur;
                cur = b;
                drop(oldPrev);
            }
            prevAt = curAt;
            curAt = SystemClock.uptimeMillis();
            fade = 0f;
            fadeAnim = ValueAnimator.ofFloat(0f, 1f);
            fadeAnim.setDuration(dur);
            fadeAnim.addUpdateListener(a -> { fade = (float) a.getAnimatedValue(); redraw(); });
            fadeAnim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator an) {
                    if (fade >= 1f) synchronized (drawLock) { Bitmap p0 = prev; prev = null; drop(p0); }
                }
            });
            fadeAnim.start();
            if (zooming) { rh.removeCallbacks(zoomTick); rh.post(zoomTick); }
        }

        void animateTx(float target) {
            if (SONY) return;
            if (txAnim != null) txAnim.cancel();
            txAnim = ValueAnimator.ofFloat(tx, target);
            txAnim.setDuration(900);
            txAnim.setInterpolator(new android.view.animation.PathInterpolator(0.25f, 0.1f, 0.25f, 1f));
            txAnim.addUpdateListener(a -> { tx = (float) a.getAnimatedValue(); if (layers) place(); else redraw(); });
            txAnim.start();
        }

        void setTy(float v) { if (SONY || Math.abs(v - ty) < 0.5f) return; ty = v; if (layers) place(); else redraw(); }

        private void drawBmp(Canvas c, Bitmap bm, int alpha, float k, long at) {
            if (bm == null || bm.isRecycled()) return;
            float W = c.getWidth(), H = c.getHeight();
            float s = Math.max(W / bm.getWidth(), H / bm.getHeight());
            mx.reset();
            mx.postScale(s, s);
            mx.postTranslate((W - bm.getWidth() * s) / 2f, (H - bm.getHeight() * s) / 2f);
            float z = SONY ? 1f : 1.05f * (layers ? 1f : zoomFor(at));
            mx.postScale(z, z, W / 2f, H / 2f);
            // never shift past the photo's edge (long grids used to scroll the wallpaper off-screen)
            float mxX = Math.max(0f, (bm.getWidth() * s * z - W) / 2f), mxY = Math.max(0f, (bm.getHeight() * s * z - H) / 2f);
            mx.postTranslate(Math.max(-mxX, Math.min(mxX, tx * k)), Math.max(-mxY, Math.min(mxY, ty * k)));
            paint.setAlpha(alpha);
            c.drawBitmap(bm, mx, paint);
        }

        /** Glass of the menus: ready with the wallpaper, so opening a menu costs no blurring. */
        Bitmap glass() { return lastGlass; }

        private void redraw() {
            if (zooming || pending) return; // the zoom loop draws every frame anyway
            pending = true;
            rh.post(drawNow);
        }

        private void drawFrame() {
            synchronized (drawLock) {
                if (!ready || !getHolder().getSurface().isValid()) return;
                Canvas c;
                try { c = getHolder().lockHardwareCanvas(); } catch (Exception e) { return; }
                if (c == null) return;
                try {
                    c.drawColor(Color.BLACK);
                    float k = c.getWidth() / (float) Math.max(1, getWidth());
                    Bitmap p = prev, q = cur;
                    drawBmp(c, p, 255, k, prevAt);
                    drawBmp(c, q, (int) (255 * fade), k, curAt);
                } catch (Throwable ignored) {
                } finally {
                    try { getHolder().unlockCanvasAndPost(c); } catch (Throwable ignored) { }
                }
            }
        }
    }

    /** Fit the UI to the new photo: the backdrop of the rows, and the shade under the clock only as strong as the photo needs. */
    private void applyWallInfo(Looks.WallInfo wi) {
        if (gridShade == null) return;
        if (wi.dim != null) {
            android.graphics.drawable.BitmapDrawable d = new android.graphics.drawable.BitmapDrawable(getResources(), wi.dim);
            d.setFilterBitmap(true);
            Drawable old = gridShade.getBackground();
            if (gridShade.getAlpha() > 0.02f && old != null) {
                if (old instanceof android.graphics.drawable.TransitionDrawable) old = ((android.graphics.drawable.TransitionDrawable) old).getDrawable(1);
                android.graphics.drawable.TransitionDrawable td = new android.graphics.drawable.TransitionDrawable(new Drawable[]{old, d});
                gridShade.setBackground(td);
                td.startTransition(900);
            } else gridShade.setBackground(d);
            if (gridShade.getAlpha() > 0f) gridShade.animate().scaleX(wall.zoomNow()).scaleY(wall.zoomNow()).setDuration(900).start();
        }
        float need = Math.max(0f, Math.min(1f, (wi.headLuma - 0.16f) / 0.5f));
        chipFill = need > 0.35f ? 0x73000000 : 0x33FFFFFF;
        for (TextView t : new TextView[]{weatherChip, nowChip}) if (!t.isFocused()) ((GradientDrawable) t.getBackground()).setColor(chipFill);
    }
    private View headerView;
    private int chipFill = 0x33FFFFFF;

    private boolean firstWallpaper = true;

    private void scheduleWallpaper(long delay) {
        handler.removeCallbacks(rotateWallpaper);
        handler.postDelayed(rotateWallpaper, Math.max(1000, delay));
    }

    /** Tile colour known from an earlier decode (kept across restarts); grey until the banner is first loaded. */
    private int colorOf(String pkg) {
        Integer c = colorCache.get(pkg);
        if (c == null) {
            android.content.SharedPreferences sp = getSharedPreferences("colors", MODE_PRIVATE);
            if (!sp.contains(pkg)) return 0xFF3A3A3A;
            c = sp.getInt(pkg, 0xFF3A3A3A);
            // not put in colorCache: sampleColor() must still re-check it once the banner is decoded (app updates)
        }
        return c;
    }

    /** Average the banner's vivid pixels, then push saturation so the glow reads as a colour. */
    private int sampleColor(String pkg, Drawable d) {
        Integer cached = colorCache.get(pkg);
        if (cached != null) return cached;
        int color = 0xFF3A3A3A;
        try {
            Bitmap bm = Bitmap.createBitmap(24, 14, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bm);
            d.setBounds(0, 0, 24, 14);
            d.draw(c);
            float[] hsv = new float[3];
            double r = 0, g = 0, b = 0, w = 0;
            for (int y = 0; y < 14; y++) for (int x = 0; x < 24; x++) {
                int p = bm.getPixel(x, y);
                if (Color.alpha(p) < 128) continue;
                Color.colorToHSV(p, hsv);
                double weight = 0.05 + hsv[1] * hsv[2];
                r += Color.red(p) * weight; g += Color.green(p) * weight; b += Color.blue(p) * weight; w += weight;
            }
            bm.recycle();
            if (w > 0) {
                Color.colorToHSV(Color.rgb((int) (r / w), (int) (g / w), (int) (b / w)), hsv);
                if (hsv[1] > 0.12f) { hsv[1] = Math.max(hsv[1], 0.75f); hsv[2] = 0.85f; }
                else { hsv[1] = 0f; hsv[2] = 0.45f; }
                color = Color.HSVToColor(hsv);
            }
        } catch (RuntimeException ignored) { }
        colorCache.put(pkg, color);
        getSharedPreferences("colors", MODE_PRIVATE).edit().putInt(pkg, color).apply();
        return color;
    }

    // ---------------------------------------------------------------- entrance

    /** Re-enables the MENU-key accessibility service (a force-stop switches it off). */
    private void ensureMenuService() {
        if (SONY) return; // the BRAVIA remote needs this key for its own Action Menu
        try {
            String me = getPackageName() + "/" + MenuService.class.getName();
            String cur = Settings.Secure.getString(getContentResolver(), "enabled_accessibility_services");
            if (cur == null || cur.equals("null")) cur = "";
            if (!cur.contains(me)) Settings.Secure.putString(getContentResolver(), "enabled_accessibility_services", cur.isEmpty() ? me : cur + ":" + me);
            Settings.Secure.putInt(getContentResolver(), "accessibility_enabled", 1);
        } catch (Throwable ignored) { }
    }

    private final BroadcastReceiver screenOn = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { if (resumedNow && !introActive) playIntro(); }
    };

    /** The owner's signature on black: drawn in left to right, held, then dissolved into the home screen. */
    private void playIntro() {
        if (introLayer != null) rootFrame.removeView(introLayer);
        introActive = true;
        introAt = SystemClock.uptimeMillis();
        if (wall != null) wall.setZooming(false); // the 4K wallpaper is hidden anyway: give the GPU to the logo
        introLayer = new FrameLayout(this);
        introLayer.setBackgroundColor(Color.BLACK);
        introLayer.setClickable(true);
        final ImageView logo = new ImageView(this);
        introLogo = logo;
        logo.setImageResource(R.drawable.logo_intro);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int w = dp(300);
        introLayer.addView(logo, new FrameLayout.LayoutParams(w, (int) (w * 698f / 1800f), Gravity.CENTER));
        rootFrame.addView(introLayer, new FrameLayout.LayoutParams(-1, -1));
        logo.setAlpha(0f);
        logo.setScaleX(1.06f); logo.setScaleY(1.06f);
        final int fw = w, fh = (int) (w * 698f / 1800f);
        android.animation.ValueAnimator wipe = android.animation.ValueAnimator.ofFloat(0f, 1f);
        wipe.setDuration(1500);
        wipe.setInterpolator(new android.view.animation.PathInterpolator(0.45f, 0f, 0.2f, 1f));
        wipe.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            logo.setClipBounds(new Rect(0, 0, Math.max(1, (int) (fw * f)), fh));
        });
        logo.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(1300)
                .setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0.9f, 0.25f, 1f)).start();
        wipe.start();
        handler.postDelayed(this::endIntro, 3000);
    }

    private ImageView introLogo;

    /** Black curtain with a soft circular opening of growing radius. */
    private class IrisView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float prog;
        IrisView() { super(MainActivity.this); }
        void setProgress(float v) { prog = v; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), R = (float) Math.hypot(w, h) / 2f + dp(160);
            float r = R * prog, f = dp(160);
            if (r <= 1f) { c.drawColor(Color.BLACK); return; }
            float a = Math.min(0.999f, r / (r + f));
            p.setShader(new android.graphics.RadialGradient(w / 2f, h / 2f, r + f,
                    new int[]{0x00000000, 0x00000000, 0xFF000000}, new float[]{0f, a, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
        }
    }

    private long introAt;

    private void endIntro() {
        if (!introActive) return;
        // Hold the logo until the wallpaper is in memory (max 8 s), so the home never opens onto black.
        if (wall != null && !wall.hasImage() && SystemClock.uptimeMillis() - introAt < 8000) {
            handler.postDelayed(this::endIntro, 150);
            return;
        }
        introActive = false;
        if (wall != null && resumedNow) wall.setZooming(true);
        final FrameLayout layer = introLayer;
        if (layer == null) return;
        // Iris: the logo recedes, then a soft-edged opening grows from the centre and reveals the home screen.
        final IrisView iris = new IrisView();
        layer.setBackground(null);
        layer.addView(iris, 0, new FrameLayout.LayoutParams(-1, -1));
        if (introLogo != null) introLogo.animate().alpha(0f).scaleX(0.86f).scaleY(0.86f).translationY(-dp(10))
                .setDuration(520).setInterpolator(new android.view.animation.AccelerateInterpolator(1.4f)).start();
        android.animation.ValueAnimator open = android.animation.ValueAnimator.ofFloat(0f, 1f);
        open.setStartDelay(260);
        open.setDuration(1100);
        open.setInterpolator(new android.view.animation.PathInterpolator(0.3f, 0f, 0.15f, 1f));
        open.addUpdateListener(a -> iris.setProgress((float) a.getAnimatedValue()));
        open.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationStart(android.animation.Animator an) {
                // the home screen settles in while the iris opens
                rootFrame.setScaleX(1.05f); rootFrame.setScaleY(1.05f);
                rootFrame.animate().scaleX(1f).scaleY(1f).setDuration(1300).setInterpolator(new DecelerateInterpolator(2f)).start();
            }
            @Override public void onAnimationEnd(android.animation.Animator an) {
                rootFrame.removeView(layer); if (introLayer == layer) introLayer = null; introLogo = null;
                if (pendingRebuild) { pendingRebuild = false; rebuildLater(); }
            }
        });
        open.start();
        if (firstShow && resumedNow) { firstShow = false; playEntrance(); }
    }

    private void playEntrance() {
        View header = headerView;
        header.setAlpha(0f);
        header.setTranslationY(-dp(12));
        header.animate().alpha(1f).translationY(0).setDuration(500).setStartDelay(80).start();
        title.setAlpha(0f);
        title.animate().alpha(1f).setDuration(500).setStartDelay(200).start();
        for (int i = 0; i < dockRow.getChildCount(); i++) {
            View t = dockRow.getChildAt(i);
            t.setAlpha(0f);
            t.setTranslationY(dp(24));
            t.animate().alpha(1f).translationY(0).setInterpolator(new DecelerateInterpolator(2f))
                    .setDuration(450).setStartDelay(160 + i * 60L).start();
        }
    }

    // ---------------------------------------------------------------- helpers

    /** Launch with the app window scaling up from the tile's bounds. */
    private boolean launchFrom(Intent i, View src) {
        try {
            android.os.Bundle o = android.app.ActivityOptions.makeScaleUpAnimation(src, 0, 0, src.getWidth(), src.getHeight()).toBundle();
            startActivity(i, o);
            return true;
        } catch (RuntimeException e) {
            return launch(i);
        }
    }

    private boolean launch(Intent i) {
        try {
            if (!i.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean isInstalled(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private void openPackage(String pkg) {
        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i != null) launch(i);
    }

    private Typeface inter;

    /** Text in Inter (open-source, closest match to San Francisco); the old family names still pick the weight. */
    private static final android.util.SparseArray<Typeface> interW = new android.util.SparseArray<>();
    private TextView text(float sp, String family, int color) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (inter == null) {
            try { inter = Typeface.createFromAsset(getAssets(), "fonts/InterVariable.ttf"); }
            catch (Exception e) { inter = Typeface.DEFAULT; }
        }
        int wght = family.contains("thin") ? 200 : family.contains("light") ? 300 : family.contains("medium") ? 500 : 400;
        Typeface tf = interW.get(wght); // instancing the variable font takes ~14 ms on this TV: do it once per weight
        if (tf == null) {
            try { tf = new Typeface.Builder(getAssets(), "fonts/InterVariable.ttf").setFontVariationSettings("'wght' " + wght).build(); }
            catch (Exception e) { }
            if (tf == null) tf = inter;
            interW.put(wght, tf);
        }
        t.setTypeface(tf);
        t.setTextColor(color);
        return t;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static FrameLayout.LayoutParams lp(int w, int h, int gravity, int l, int t, int r, int b) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h, gravity);
        p.setMargins(l, t, r, b);
        return p;
    }

    private static LinearLayout.LayoutParams llp(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(l, t, r, b);
        return p;
    }

    private static int withAlpha(int c, float a) {
        return Color.argb(Math.round(a * 255), Color.red(c), Color.green(c), Color.blue(c));
    }

    private static int darken(int c, float f) {
        return Color.rgb((int) (Color.red(c) * f), (int) (Color.green(c) * f), (int) (Color.blue(c) * f));
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (updater != null) return updater.key(e);
        if (idle) {
            int k = e.getKeyCode();
            if ((k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                // Gallery: left/right flips through the pictures without leaving the gallery.
                if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                    nextWallpaper();
                    idleCaption.animate().alpha(0f).setDuration(200).withEndAction(() -> {
                        idleCaption.setText(wallCaption.toUpperCase(Locale.getDefault()));
                        idleCaption.setVisibility(wallCaption.isEmpty() ? View.GONE : View.VISIBLE);
                        idleCaption.animate().alpha(1f).setDuration(600).start();
                    }).start();
                }
                kickIdle();
                return true;
            }
            if (e.getAction() == KeyEvent.ACTION_DOWN) exitIdle(true);
            kickIdle();
            return true;
        }
        kickIdle();
        if (sheet != null) {
            if (sheet.key(e)) return true;
            if (e.getKeyCode() == KeyEvent.KEYCODE_MENU) { if (e.getAction() == KeyEvent.ACTION_UP) toggleControl(); return true; }
            return super.dispatchKeyEvent(e);
        }
        if (grabPkg == null && e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
            int k = e.getKeyCode(), di = -1;
            if (k >= KeyEvent.KEYCODE_1 && k <= KeyEvent.KEYCODE_9) di = k - KeyEvent.KEYCODE_1;
            else if (k == KeyEvent.KEYCODE_0) di = 9;
            if (di >= 0 && di < dockCards.size()) { View c = dockCards.get(di); c.requestFocus(); c.performClick(); return true; }
        }
        if (getCurrentFocus() == weatherChip && e.getAction() == KeyEvent.ACTION_DOWN) {
            int k = e.getKeyCode();
            if (k == KeyEvent.KEYCODE_DPAD_DOWN && !dockCards.isEmpty()) { dockCards.get(0).requestFocus(); return true; }
            if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_LEFT) return true;
        }
        if (introActive) { if (e.getAction() == KeyEvent.ACTION_DOWN) endIntro(); return true; }
        if (grabPkg != null) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                int k = e.getKeyCode();
                if (k == KeyEvent.KEYCODE_DPAD_LEFT) moveGrabbed(-1);
                else if (k == KeyEvent.KEYCODE_DPAD_RIGHT) moveGrabbed(1);
                else dropGrabbed();
            }
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0
                && e.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN && revealRebootBtn()) return true;
        if (e.getAction() == KeyEvent.ACTION_DOWN
                && (e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT || e.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT)) {
            View f = getCurrentFocus();
            int idx = f == null ? -1 : pills.indexOf(f);
            if (idx >= 0) {
                int n = idx + (e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                if (n >= 0 && n < pills.size()) pills.get(n).requestFocus();
                else if (n < 0 && weatherChip.getVisibility() == View.VISIBLE) weatherChip.requestFocus();
                return true;
            }
            if (f == weatherChip) {
                if (e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT) pills.get(0).requestFocus();
                return true;
            }
        }
        // Menu key on the remote opens the Inputs dropdown.
        if (e.getKeyCode() == KeyEvent.KEYCODE_MENU && e.getAction() == KeyEvent.ACTION_UP) {
            toggleControl();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    /** 16:9 container. */
    static final class AspectFrame extends FrameLayout {
        AspectFrame(Context c) { super(c); }
        @Override protected void onMeasure(int w, int h) {
            int width = MeasureSpec.getSize(w);
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(width * 9 / 16, MeasureSpec.EXACTLY));
        }
    }

    /** ScrollView that never auto-scrolls to the focused child; the activity scrolls it by row. */
    static final class HomeScrollView extends android.widget.ScrollView {
        HomeScrollView(Context c) { super(c); }
        @Override protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect r) { return 0; }
    }
}
