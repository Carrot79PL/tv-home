package com.mihir.tvhome;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** Ready-made pictures for the look of the home screen: everything here is computed once, never per frame. */
final class Looks {
    private Looks() { }

    /** What the UI needs to know about a wallpaper: a small copy, the dim blurred version shown behind the rows,
     *  the glass of menus and how bright the photo is under the clock. */
    static final class WallInfo { Bitmap small, dim, glass; float headLuma; }

    static WallInfo inspect(Bitmap small) {
        WallInfo w = new WallInfo();
        w.small = small;
        w.headLuma = luma(small, 0.02f, 0.04f, 0.32f, 0.36f);
        w.dim = backdrop(small, 0.13f, 1f, 0);
        w.glass = backdrop(small, 0.15f, 1.5f, 18);
        return w;
    }

    /** Brightness 0..1 of the brighter half of a region (fractions of the picture). */
    static float luma(Bitmap b, float l, float t, float r, float bt) {
        int n = 24;
        Bitmap s = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        new Canvas(s).drawBitmap(b, new Rect((int) (l * b.getWidth()), (int) (t * b.getHeight()), (int) (r * b.getWidth()), (int) (bt * b.getHeight())),
                new Rect(0, 0, n, n), new Paint(Paint.FILTER_BITMAP_FLAG));
        int[] px = new int[n * n];
        s.getPixels(px, 0, n, 0, 0, n, n);
        s.recycle();
        float[] v = new float[px.length];
        for (int i = 0; i < px.length; i++) v[i] = (0.299f * Color.red(px[i]) + 0.587f * Color.green(px[i]) + 0.114f * Color.blue(px[i])) / 255f;
        java.util.Arrays.sort(v);
        float sum = 0; int k = 0;
        for (int i = px.length / 2; i < px.length; i++, k++) sum += v[i];
        return sum / k;
    }

    /** The photo blurred and darkened to an even, quiet level, whatever its own brightness (sat: colour strength,
     *  lift: added light). Opaque. */
    static Bitmap backdrop(Bitmap photo, float level, float sat, float lift) {
        int w = 384, h = 216;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        float s = Math.max(w / (float) photo.getWidth(), h / (float) photo.getHeight()), pw = photo.getWidth() * s, ph = photo.getHeight() * s;
        c.drawBitmap(photo, null, new RectF((w - pw) / 2, (h - ph) / 2, (w + pw) / 2, (h + ph) / 2), new Paint(Paint.FILTER_BITMAP_FLAG));
        int[] a = new int[w * h], t = new int[w * h];
        b.getPixels(a, 0, w, 0, 0, w, h);
        for (int i = 0; i < 3; i++) { box(a, t, w, h, 9, true); box(t, a, w, h, 9, false); }
        double sum = 0;
        for (int p : a) sum += 0.299 * ((p >> 16) & 255) + 0.587 * ((p >> 8) & 255) + 0.114 * (p & 255);
        float avg = (float) (sum / a.length / 255), f = Math.min(0.45f, level / Math.max(0.05f, avg));
        java.util.Random rnd = new java.util.Random(1);
        for (int i = 0; i < a.length; i++) { // the tiny noise hides steps in the dark gradients
            int p = a[i]; float n = rnd.nextFloat() - 0.5f;
            float r = ((p >> 16) & 255) * f, g = ((p >> 8) & 255) * f, bl = (p & 255) * f, y = 0.299f * r + 0.587f * g + 0.114f * bl;
            a[i] = 0xFF000000 | ch(y + (r - y) * sat + lift + n) << 16 | ch(y + (g - y) * sat + lift + n) << 8 | ch(y + (bl - y) * sat + lift + 2 + n);
        }
        b.setPixels(a, 0, w, 0, 0, w, h);
        b.setHasAlpha(false);
        return b;
    }

    private static int ch(float v) { return Math.max(0, Math.min(255, Math.round(v))); }

    static void box(int[] src, int[] dst, int w, int h, int r, boolean horiz) {
        int lines = horiz ? h : w, len = horiz ? w : h, step = horiz ? 1 : w, lineStep = horiz ? w : 1, div = 2 * r + 1;
        for (int l = 0; l < lines; l++) {
            int base = l * lineStep, sa = 0, sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int p = src[base + Math.max(0, Math.min(len - 1, i)) * step];
                sa += p >>> 24; sr += (p >> 16) & 255; sg += (p >> 8) & 255; sb += p & 255;
            }
            for (int i = 0; i < len; i++) {
                dst[base + i * step] = (sa / div) << 24 | (sr / div) << 16 | (sg / div) << 8 | (sb / div);
                int add = src[base + Math.min(len - 1, i + r + 1) * step], sub = src[base + Math.max(0, i - r) * step];
                sa += (add >>> 24) - (sub >>> 24);
                sr += ((add >> 16) & 255) - ((sub >> 16) & 255);
                sg += ((add >> 8) & 255) - ((sub >> 8) & 255);
                sb += (add & 255) - (sub & 255);
            }
        }
    }

    /** Soft halo of a rounded tile. Its strength depends only on the distance from the tile's edge, so it follows the round corners
     *  evenly. One small picture (1/4 size) per tile size, shared by all tiles. */
    private static final class Halo {
        private static final int Q = 4;
        private static final android.util.LruCache<String, Bitmap> made = new android.util.LruCache<>(8);
        private static final Rect s = new Rect();
        private static final RectF d = new RectF();

        private static Bitmap of(int w, int h, int radius, int out) {
            String key = w + "x" + h + "r" + radius + "o" + out;
            Bitmap b = made.get(key);
            if (b != null) return b;
            int bw = (w + 2 * out) / Q, bh = (h + 2 * out) / Q;
            int[] m = new int[bw * bh];
            float sigma = out / 2.4f;
            for (int y = 0; y < bh; y++) for (int x = 0; x < bw; x++) {
                float qx = Math.abs((x + 0.5f) * (w + 2 * out) / bw - out - w / 2f) - w / 2f + radius, qy = Math.abs((y + 0.5f) * (h + 2 * out) / bh - out - h / 2f) - h / 2f + radius;
                float dist = (float) Math.hypot(Math.max(qx, 0), Math.max(qy, 0)) + Math.min(Math.max(qx, qy), 0) - radius;
                float a = 1f / (1f + (float) Math.exp(1.7f * dist / sigma)); // half at the edge, like a blur
                if (dist > 0) { float f = Math.max(0f, 1f - dist / out); a *= f * (2 - f); } // and exactly nothing at the rim of the picture
                m[y * bw + x] = Math.round(a * 255) << 24;
            }
            b = Bitmap.createBitmap(m, bw, bh, Bitmap.Config.ARGB_8888).extractAlpha();
            made.put(key, b);
            return b;
        }

        /** Around the rectangle l..r, t..b; wider than w = the light is on its way: the ends keep their shape, the middle stretches. */
        static void draw(Canvas c, float l, float t, float r, float b, float w, float radius, float out, Paint p) {
            Bitmap m = of(Math.round(w), Math.round(b - t), Math.round(radius), Math.round(out));
            int bw = m.getWidth(), bh = m.getHeight(), half = bw / 2;
            float wide = r - l - w;
            if (wide < 1f) { d.set(l - out, t - out, r + out, b + out); c.drawBitmap(m, null, d, p); return; }
            float cap = (w + 2 * out) * half / bw;
            s.set(0, 0, half, bh); d.set(l - out, t - out, l - out + cap, b + out); c.drawBitmap(m, s, d, p);
            s.set(half - 1, 0, half + 1, bh); d.set(l - out + cap, t - out, r + out - cap, b + out); c.drawBitmap(m, s, d, p);
            s.set(bw - half, 0, bw, bh); d.set(r + out - cap, t - out, r + out, b + out); c.drawBitmap(m, s, d, p);
        }
    }

    /** Glow around the focused tile, in the colour of its app. */
    static final class Glow extends Drawable {
        private final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final android.view.View card;
        private final java.util.function.IntSupplier color;
        private final float scale, unit;
        private float a;
        private android.animation.ValueAnimator anim;

        Glow(android.view.View card, float scale, float unit, java.util.function.IntSupplier color) {
            this.card = card; this.scale = scale; this.unit = unit; this.color = color;
        }

        static int lit(int color) {
            float[] hsv = new float[3];
            Color.colorToHSV(color, hsv);
            hsv[2] = Math.max(hsv[2], 0.85f); // dark brand colours still have to shine
            return Color.HSVToColor(hsv);
        }

        void show(boolean on, long dur) {
            if (anim != null) anim.cancel();
            anim = android.animation.ValueAnimator.ofFloat(a, on ? 1f : 0f);
            anim.setDuration(dur);
            anim.addUpdateListener(v -> { a = (float) v.getAnimatedValue(); invalidateSelf(); });
            anim.start();
        }

        @Override public void draw(Canvas c) {
            if (a <= 0.01f || card.getWidth() == 0) return;
            p.setColor(lit(color.getAsInt()));
            p.setAlpha(Math.round(a * 200));
            float w = card.getWidth() * scale, h = card.getHeight() * scale, cx = card.getLeft() + card.getWidth() / 2f, cy = card.getTop() + card.getHeight() / 2f;
            Halo.draw(c, cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, w, corner(card) * scale, 24 * unit, p);
        }
        static float corner(android.view.View card) { return 14 * card.getResources().getDisplayMetrics().density; }
        @Override public void setAlpha(int v) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** One light for the whole dock: it flows from icon to icon under the tiles (front edge first, tail catching up) and takes
     *  the next icon's colour on the way. Lives in the dock's background, so a step redraws nothing but the dock's glass. */
    static final class DockGlow extends Drawable {
        private final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final float scale, unit;
        private android.view.View card;
        private float a, a0, a1, t = 1f, l0, r0, l, r;
        private int c0, c1, col;
        private android.animation.ValueAnimator anim;

        DockGlow(float scale, float unit) { this.scale = scale; this.unit = unit; }

        void moveTo(android.view.View next, int color, long dur) {
            boolean jump = a < 0.05f || card == null; // coming from elsewhere: it lights up in place
            card = next;
            c1 = Glow.lit(color);
            c0 = jump ? c1 : col;
            l0 = jump ? Float.NaN : l; r0 = r;
            run(1f, dur);
        }
        void hide(long dur) { if (a1 == 0f) return; c0 = c1 = col; l0 = l; r0 = r; run(0f, dur); }

        private void run(float to, long dur) {
            if (anim != null) anim.cancel();
            a0 = a; a1 = to; t = 0f;
            anim = android.animation.ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(dur);
            anim.setInterpolator(null);
            anim.addUpdateListener(v -> { t = (float) v.getAnimatedValue(); invalidateSelf(); });
            anim.start();
        }
        private static float out(float t, int pow) { return 1f - (float) Math.pow(1f - t, pow); }
        private static int mix(int x, int y, float f) {
            return Color.rgb(Math.round(Color.red(x) + (Color.red(y) - Color.red(x)) * f), Math.round(Color.green(x) + (Color.green(y) - Color.green(x)) * f),
                    Math.round(Color.blue(x) + (Color.blue(y) - Color.blue(x)) * f));
        }

        @Override public void draw(Canvas c) {
            if (card == null || card.getWidth() == 0 || !(card.getParent() instanceof android.view.View)) return;
            // the target is read while drawing: right after a rebuild the tiles are not laid out yet
            android.view.View box = (android.view.View) card.getParent();
            float w = card.getWidth() * scale, h = card.getHeight() * scale;
            float cx = box.getLeft() + card.getLeft() + card.getWidth() / 2f, cy = box.getTop() + card.getTop() + card.getHeight() / 2f;
            float l1 = cx - w / 2, r1 = cx + w / 2;
            a = a0 + (a1 - a0) * out(t, 2);
            col = mix(c0, c1, out(t, 2));
            if (Float.isNaN(l0)) { l = l1; r = r1; }
            else {
                boolean right = l1 >= l0;
                float front = out(t, 4), tail = t * t * (3f - 2f * t);
                l = l0 + (l1 - l0) * (right ? tail : front);
                r = r0 + (r1 - r0) * (right ? front : tail);
            }
            if (a <= 0.01f) return;
            p.setColor(col);
            p.setAlpha(Math.round(a * 235));
            Halo.draw(c, l, cy - h / 2, r, cy + h / 2, w, Glow.corner(card) * scale, 24 * unit, p);
        }
        @Override public void setAlpha(int v) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** A screen or a panel with its own light. */
    interface Lit { Light light(); }

    /** The point the edges reflect. It follows the cursor; only edges within its reach are drawn again, and only while it moves. */
    static final class Light {
        private final float reach, lift;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final java.util.List<Rim> rims = new java.util.ArrayList<>();
        private float x = Float.NaN, y, vx, vy, tx, ty;
        private boolean running;
        private long last;
        private android.view.View target;
        private final android.view.Choreographer.FrameCallback step = this::step;

        Light(float density) {
            reach = 330 * density; lift = 7 * density;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.4f * density);
            int[] fall = new int[17]; // a smooth curve: with a few straight pieces the edges visibly changed pace while brightening
            for (int i = 0; i <= 16; i++) fall[i] = (int) Math.round(247 * Math.pow(0.5 + 0.5 * Math.cos(Math.PI * i / 16), 1.6)) << 24 | 0xFFFFFF;
            p.setShader(new android.graphics.RadialGradient(0, 0, reach, fall, null, android.graphics.Shader.TileMode.CLAMP));
        }

        void follow(android.view.View v) { target = v; v.post(() -> aim(v, 6)); }

        private void aim(android.view.View v, int tries) {
            if (v != target || !v.isAttachedToWindow()) return;
            if (v.getWidth() == 0) { if (tries > 0) v.postDelayed(() -> aim(v, tries - 1), 40); return; }
            int[] o = new int[2];
            origin(v, o);
            tx = o[0] + v.getWidth() / 2f; ty = o[1] - lift;
            if (Float.isNaN(x)) { move(tx, ty); return; }
            if (running || Math.abs(tx - x) < 1 && Math.abs(ty - y) < 1) return;
            running = true; last = 0;
            android.view.Choreographer.getInstance().postFrameCallback(step);
        }

        /** A spring without bounce: it starts softly, and a new target only bends its way (no restart at every key press). */
        private void step(long ns) {
            float dt = last == 0 ? 0.016f : Math.min(0.05f, (ns - last) / 1e9f), k = 8f;
            last = ns;
            float e = (float) Math.exp(-k * dt), dx = x - tx, dy = y - ty, ax = (vx + k * dx) * dt, ay = (vy + k * dy) * dt;
            vx = (vx - k * ax) * e; vy = (vy - k * ay) * e;
            float nx = tx + (dx + ax) * e, ny = ty + (dy + ay) * e;
            boolean there = Math.abs(nx - tx) < 0.5f && Math.abs(ny - ty) < 0.5f && Math.abs(vx) + Math.abs(vy) < 20;
            if (there) { nx = tx; ny = ty; vx = vy = 0; running = false; }
            move(nx, ny);
            if (!there) android.view.Choreographer.getInstance().postFrameCallback(step);
        }

        private void move(float nx, float ny) {
            float ox = x, oy = y;
            x = nx; y = ny;
            for (int i = rims.size() - 1; i >= 0; i--) {
                Rim r = rims.get(i);
                if (!r.host.isAttachedToWindow()) { rims.remove(i); r.in = null; } // joins again when it is drawn
                else if (r.near(nx, ny) || r.near(ox, oy)) r.invalidateSelf();
            }
        }

        /** Place in the layout of the whole screen; scrolling does not count, so a scroll needs no new drawing. Returns who owns the light. */
        static Lit origin(android.view.View v, int[] o) {
            o[0] = o[1] = 0;
            for (android.view.View n = v; ; n = (android.view.View) n.getParent()) {
                if (n instanceof Lit) return (Lit) n;
                o[0] += n.getLeft(); o[1] += n.getTop();
                if (!(n.getParent() instanceof android.view.View)) return v.getContext() instanceof Lit ? (Lit) v.getContext() : null; // (the window's own top view has another context)
            }
        }
    }

    /** Reflection on a rounded edge: a faint still one (light from the top left) and a strong one near the light. */
    static final class Rim extends Drawable {
        private final android.view.View host;
        private final float radius, w;
        private final Paint still = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF d = new RectF();
        private final int[] at = new int[2];
        private Light in;

        private Rim(android.view.View host, float radius, float density) {
            this.host = host; this.radius = radius; w = 1.4f * density;
            still.setStyle(Paint.Style.STROKE);
            still.setStrokeWidth(w);
        }
        static void on(android.view.View v, float radius) { v.setForeground(new Rim(v, radius, v.getResources().getDisplayMetrics().density)); }

        boolean near(float x, float y) {
            if (Float.isNaN(x)) return false;
            float dx = Math.max(0, Math.max(at[0] - x, x - at[0] - host.getWidth())), dy = Math.max(0, Math.max(at[1] - y, y - at[1] - host.getHeight()));
            return dx * dx + dy * dy < in.reach * in.reach;
        }
        @Override protected void onBoundsChange(Rect b) {
            float k = (b.width() + b.height()) / 4f, cx = b.exactCenterX(), cy = b.exactCenterY();
            still.setShader(new android.graphics.LinearGradient(cx - k, cy - k, cx + k, cy + k,
                    new int[]{0x5BFFFFFF, 0x18FFFFFF, 0x03FFFFFF, 0x08FFFFFF, 0x35FFFFFF}, new float[]{0f, 0.26f, 0.5f, 0.72f, 1f}, android.graphics.Shader.TileMode.CLAMP));
        }
        @Override public void draw(Canvas c) {
            if (getBounds().isEmpty()) return;
            d.set(getBounds());
            d.inset(w / 2, w / 2);
            float r = Math.min(radius, getBounds().height() / 2f) - w / 2;
            c.drawRoundRect(d, r, r, still);
            Lit owner = Light.origin(host, at);
            Light l = owner == null ? null : owner.light();
            if (l == null) return;
            if (in != l) { if (in != null) in.rims.remove(this); in = l; l.rims.add(this); }
            if (!near(l.x, l.y)) return;
            float dx = l.x - at[0], dy = l.y - at[1];
            c.save();
            c.translate(dx, dy);
            d.offset(-dx, -dy);
            c.drawRoundRect(d, r, r, l.p);
            c.restore();
        }
        @Override public void setAlpha(int v) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }
}
