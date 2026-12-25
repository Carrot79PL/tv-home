package com.mihir.tvhome;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.FocusFinder;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** The one glass panel behind every menu: app menu, inputs, Control Center with its pages, questions and the weather.
 *  Built when opened, dropped when closed. Keys work from the first frame; animations never hold them back. */
final class Sheet extends FrameLayout implements Looks.Lit {
    /** What a panel takes from the screen it lies on. */
    interface Skin {
        int fill();
        int ink();
        Bitmap glass();
        TextView text(float sp, String family, int color);
    }

    static final int ROW = 46, GAP = 2, RADIUS = 24, EDGE = 16;
    private static final android.animation.TimeInterpolator GLIDE = new android.view.animation.PathInterpolator(0.2f, 0.8f, 0.2f, 1f);
    private static final int SIDE = 1, CENTER = 2, ANCHOR = 3;

    final Skin skin;
    private final Looks.Light light = MainActivity.SONY ? null : new Looks.Light(getResources().getDisplayMetrics().density);
    @Override public Looks.Light light() { return light; }
    final long born = SystemClock.uptimeMillis();
    private final View scrim;
    private final LinearLayout box;
    private final TextView head;
    private final FrameLayout pages;
    private final List<Page> stack = new ArrayList<>();
    private int mode;
    private boolean below, closed;
    /** The OK press that opened the panel (a long press) is still held: it must not press the first row. */
    boolean heldOk;
    /** A panel without rows: OK closes it too. */
    boolean okCloses;
    private Runnable onClose;

    private static final class Page { String title; MenuList list; Glide view; View last; }

    Sheet(Context c, Skin skin) {
        super(c);
        this.skin = skin;
        scrim = new View(c);
        scrim.setBackgroundColor(0x66000000);
        scrim.setOnClickListener(v -> close(true));
        scrim.setFocusable(false);
        addView(scrim, new LayoutParams(-1, -1));
        box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(10), dp(12), dp(10), dp(10));
        box.setBackground(new Glass(box, skin.glass(), dp(RADIUS)));
        Looks.Rim.on(box, dp(RADIUS));
        box.setClipToOutline(true);
        box.setClickable(true);
        box.setFocusable(false);
        box.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(RADIUS)); }
        });
        if (!MainActivity.SONY) box.setElevation(dp(18));
        head = skin.text(16, "sans-serif-medium", Color.WHITE);
        head.setSingleLine(true);
        head.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(14), 0, dp(14), 0);
        head.setOnClickListener(v -> pop());
        head.setFocusable(false);
        box.addView(head, new LinearLayout.LayoutParams(-1, dp(34)));
        pages = new FrameLayout(c);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-1, -2);
        pl.topMargin = dp(6);
        box.addView(pages, pl);
        addView(box, new LayoutParams(-1, -2));
        setFocusable(true);
        setFocusableInTouchMode(true);
        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
        if (android.os.Build.VERSION.SDK_INT >= 26) setDefaultFocusHighlightEnabled(false);
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    // ---- where it lies

    /** Tall panel along the right edge. */
    Sheet side(int wDp) {
        mode = SIDE;
        LayoutParams p = new LayoutParams(dp(wDp), -1, Gravity.END);
        p.setMargins(0, dp(22), dp(22), dp(22));
        box.setLayoutParams(p);
        LinearLayout.LayoutParams pl = (LinearLayout.LayoutParams) pages.getLayoutParams();
        pl.height = 0; pl.weight = 1f;
        scrim.setBackgroundColor(0x40000000);
        return this;
    }

    Sheet center(int wDp) {
        mode = CENTER;
        LayoutParams p = new LayoutParams(dp(wDp), -2, Gravity.CENTER);
        p.setMargins(0, dp(EDGE), 0, dp(EDGE));
        box.setLayoutParams(p);
        return this;
    }

    /** Next to the element it was opened from: above or below it, or beside it when there is no room. */
    Sheet anchored(int wDp, boolean below) {
        mode = ANCHOR; this.below = below;
        box.setLayoutParams(new LayoutParams(dp(wDp), -2));
        return this;
    }

    /** Own content instead of a header and rows. */
    Sheet content(View v) {
        box.setPadding(0, 0, 0, 0);
        box.removeAllViews();
        box.addView(v, new LinearLayout.LayoutParams(-1, -2));
        return this;
    }

    /** A sentence between the header and the rows. */
    Sheet message(String s) {
        TextView t = skin.text(14, "sans-serif", 0xCCFFFFFF);
        t.setText(s);
        t.setLineSpacing(dp(3), 1f);
        t.setPadding(dp(14), dp(2), dp(14), dp(8));
        box.addView(t, 1, new LinearLayout.LayoutParams(-1, -2));
        head.setSingleLine(false);
        head.getLayoutParams().height = -2;
        head.setPadding(dp(14), dp(8), dp(14), dp(4));
        head.setTextSize(19);
        return this;
    }

    void open(ViewGroup root, View anchor, String what, Runnable onClose) {
        this.onClose = onClose;
        int sw = root.getWidth(), sh = root.getHeight();
        if (sw == 0) { sw = getResources().getDisplayMetrics().widthPixels; sh = getResources().getDisplayMetrics().heightPixels; }
        RectF a = null;
        if (anchor != null && anchor.getWidth() > 0 && anchor.isAttachedToWindow()) {
            int[] l = new int[2], r = new int[2];
            anchor.getLocationInWindow(l); root.getLocationInWindow(r);
            float w = anchor.getWidth() * anchor.getScaleX(), h = anchor.getHeight() * anchor.getScaleY();
            for (View p = anchor; p.getParent() instanceof View; ) { p = (View) p.getParent(); w *= p.getScaleX(); h *= p.getScaleY(); }
            a = new RectF(l[0] - r[0], l[1] - r[1], l[0] - r[0] + w, l[1] - r[1] + h);
        }
        LayoutParams lp = (LayoutParams) box.getLayoutParams();
        int edge = dp(EDGE), gap = dp(12);
        box.measure(MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY), mode == SIDE
                ? MeasureSpec.makeMeasureSpec(sh - lp.topMargin - lp.bottomMargin, MeasureSpec.EXACTLY) : MeasureSpec.makeMeasureSpec(sh - 2 * edge, MeasureSpec.AT_MOST));
        int bw = box.getMeasuredWidth(), bh = box.getMeasuredHeight();
        float x = (sw - bw) / 2f, y = (sh - bh) / 2f;
        if (mode == ANCHOR && a != null) {
            x = a.centerX() - bw / 2f;
            float up = a.top - gap - bh, down = a.bottom + gap;
            boolean upOk = up >= edge, downOk = down + bh <= sh - edge;
            if (upOk && !(below && downOk)) y = up;
            else if (downOk) y = down;
            else {
                y = a.centerY() - bh / 2f;
                x = a.right + gap + bw <= sw - edge ? a.right + gap : a.left - gap - bw >= edge ? a.left - gap - bw
                        : a.centerX() < sw / 2f ? sw - edge - bw : edge;
            }
            x = Math.max(edge, Math.min(sw - edge - bw, x));
            y = Math.max(edge, Math.min(sh - edge - bh, y));
        }
        if (mode == ANCHOR) { lp.leftMargin = Math.round(x); lp.topMargin = Math.round(y); lp.height = bh; box.setLayoutParams(lp); }
        root.addView(this, new LayoutParams(-1, -1));
        if (stack.isEmpty() || !top().list.requestFocus()) requestFocus();
        scrim.setAlpha(0f);
        scrim.animate().alpha(1f).setDuration(180).start();
        box.setAlpha(0f);
        if (mode == SIDE) box.setTranslationX(dp(56));
        else {
            box.setPivotX(a == null ? bw / 2f : Math.max(0, Math.min(bw, a.centerX() - x)));
            box.setPivotY(a == null ? bh / 2f : Math.max(0, Math.min(bh, a.centerY() - y)));
            if (!MainActivity.SONY) { box.setScaleX(0.92f); box.setScaleY(0.92f); }
        }
        box.animate().alpha(1f).translationX(0).scaleX(1f).scaleY(1f).setDuration(190).setInterpolator(GLIDE).withLayer().start();
        mark(what, born);
    }

    void mark(String what, long t0) {
        if (android.os.Build.VERSION.SDK_INT < 29 || !isAttachedToWindow()) return;
        getViewTreeObserver().registerFrameCommitCallback(() -> android.util.Log.i("TVMenu", what + " first frame " + (SystemClock.uptimeMillis() - t0) + " ms"));
        invalidate();
    }

    boolean isClosed() { return closed; }

    void close(boolean animate) {
        if (closed) return;
        closed = true;
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        if (onClose != null) onClose.run();
        final ViewGroup root = (ViewGroup) getParent();
        if (root == null) return;
        setFocusable(false);
        if (!animate) { root.removeView(this); return; }
        scrim.animate().alpha(0f).setDuration(140).start();
        box.animate().cancel();
        box.animate().alpha(0f).translationX(mode == SIDE ? dp(40) : 0).scaleX(mode == SIDE ? 1f : 0.96f).scaleY(mode == SIDE ? 1f : 0.96f)
                .setDuration(140).setInterpolator(new android.view.animation.AccelerateInterpolator()).withLayer()
                .withEndAction(() -> post(() -> root.removeView(this))).start();
    }

    // ---- pages

    private Page top() { return stack.get(stack.size() - 1); }
    int depth() { return stack.size(); }
    LinearLayout list() { return stack.isEmpty() ? null : top().list; }

    void push(String title, List<? extends View> rows) {
        MenuList l = new MenuList(getContext(), skin);
        for (View r : rows) l.addView(r, rowLp());
        push(title, l);
    }

    LinearLayout.LayoutParams rowLp() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(ROW));
        p.bottomMargin = dp(GAP);
        return p;
    }

    void push(String title, MenuList list) {
        final long t0 = SystemClock.uptimeMillis();
        final Page old = stack.isEmpty() ? null : top();
        if (old != null) old.last = old.list.findFocus();
        Page p = new Page();
        p.title = title; p.list = list;
        p.view = new Glide(getContext());
        p.view.addView(list, new FrameLayout.LayoutParams(-1, -2));
        list.scroller = p.view;
        pages.addView(p.view, new FrameLayout.LayoutParams(-1, mode == SIDE ? -1 : -2));
        stack.add(p);
        title();
        if (old == null) return;
        list.requestFocus();
        p.view.setTranslationX(dp(48)); p.view.setAlpha(0f);
        p.view.animate().translationX(0).alpha(1f).setDuration(200).setInterpolator(GLIDE).withLayer().start();
        old.view.animate().cancel();
        old.view.animate().translationX(-dp(48)).alpha(0f).setDuration(130).withLayer()
                .withEndAction(() -> { if (top() != old) old.view.setVisibility(View.INVISIBLE); }).start();
        mark("submenu", t0);
    }

    /** One level back; the cursor returns to the row it left from. False on the first page. */
    boolean pop() {
        if (stack.size() < 2) return false;
        final Page p = stack.remove(stack.size() - 1), t = top();
        t.view.animate().cancel();
        t.view.setVisibility(View.VISIBLE);
        t.view.setTranslationX(-dp(48)); t.view.setAlpha(0f);
        t.view.animate().translationX(0).alpha(1f).setDuration(200).setInterpolator(GLIDE).withLayer().start();
        if (t.last == null || !t.last.isAttachedToWindow() || !t.last.requestFocus()) t.list.requestFocus();
        title();
        p.view.setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        p.view.animate().cancel();
        p.view.animate().translationX(dp(48)).alpha(0f).setDuration(130).withLayer()
                .withEndAction(() -> post(() -> pages.removeView(p.view))).start();
        return true;
    }

    private void title() {
        String s = top().title;
        head.setText(stack.size() > 1 ? "‹  " + s : s);
        head.setVisibility(s == null || s.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** The accent colour changed while the panel is open. */
    void recolor() {
        if (stack.isEmpty()) return;
        top().list.invalidate();
        View f = findFocus();
        if (f instanceof Row) ((Row) f).paintInk();
    }

    /** Keys the panel handles itself; the rest go to the focused row. */
    boolean key(KeyEvent e) {
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN, first = down && e.getRepeatCount() == 0;
        if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (heldOk) { if (!down) heldOk = false; else if (first) { heldOk = false; return false; } return true; }
            if (okCloses) { if (first) close(true); return true; }
            return false;
        }
        if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) {
            if (first && !pop()) close(true);
            return true;
        }
        return false;
    }

    /** The cursor never leaves the open page. */
    @Override public View focusSearch(View focused, int dir) {
        if (stack.isEmpty()) return focused;
        View n = FocusFinder.getInstance().findNextFocus(top().view, focused, dir);
        return n == null ? focused : n;
    }

    /** Scrolls only by gliding the focused row to the middle. */
    static final class Glide extends android.widget.ScrollView {
        private ValueAnimator anim;
        Glide(Context c) {
            super(c);
            setVerticalScrollBarEnabled(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
            setFocusable(false);
            setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
        }
        @Override public boolean executeKeyEvent(KeyEvent e) { return false; }
        @Override protected int computeScrollDeltaToGetChildRectOnScreen(Rect r) { return 0; }
        @Override public boolean requestChildRectangleOnScreen(View child, Rect r, boolean immediate) { return false; }
        void show(Rect r, boolean animate) {
            if (getChildCount() == 0) return;
            int max = Math.max(0, getChildAt(0).getHeight() - getHeight()), to = Math.max(0, Math.min(max, r.centerY() - getHeight() / 2));
            if (anim != null) anim.cancel();
            if (to == getScrollY()) return;
            if (!animate) { scrollTo(0, to); return; }
            anim = ValueAnimator.ofInt(getScrollY(), to);
            anim.setDuration(180);
            anim.setInterpolator(GLIDE);
            anim.addUpdateListener(v -> scrollTo(0, (int) v.getAnimatedValue()));
            anim.start();
        }
    }

    /** Rows under one highlight, which glides from row to row. */
    static final class MenuList extends LinearLayout {
        private final Skin skin;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF cur = new RectF(), from = new RectF();
        private final Rect to = new Rect();
        private final android.animation.ArgbEvaluator mix = new android.animation.ArgbEvaluator();
        private float soft, soft0, soft1, radius;
        private View target;
        private ValueAnimator anim;
        Glide scroller;

        MenuList(Context c, Skin skin) {
            super(c);
            this.skin = skin;
            setOrientation(VERTICAL);
            setWillNotDraw(false);
            radius = 14 * getResources().getDisplayMetrics().density;
        }

        private boolean locate() {
            if (target == null || target.getWidth() == 0 || !isLaidOut()) return false;
            for (View v = target; v != this; v = (View) v.getParent()) if (!(v.getParent() instanceof View)) return false;
            to.set(0, 0, target.getWidth(), target.getHeight());
            offsetDescendantRectToMyCoords(target, to);
            return true;
        }

        @Override public void requestChildFocus(View child, View focused) {
            super.requestChildFocus(child, focused);
            boolean had = target != null;
            target = focused;
            soft1 = focused instanceof Row && ((Row) focused).soft ? 1f : 0f;
            if (!locate()) return; // the first layout puts it in place
            if (!had) { snap(); return; }
            from.set(cur); soft0 = soft;
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(140);
            anim.setInterpolator(GLIDE);
            anim.addUpdateListener(a -> {
                float t = (float) a.getAnimatedValue();
                cur.set(from.left + (to.left - from.left) * t, from.top + (to.top - from.top) * t,
                        from.right + (to.right - from.right) * t, from.bottom + (to.bottom - from.bottom) * t);
                soft = soft0 + (soft1 - soft0) * t;
                invalidate();
            });
            anim.start();
            if (scroller != null) scroller.show(to, true);
        }

        private void snap() {
            if (anim != null) anim.cancel();
            cur.set(to); soft = soft1;
            invalidate();
            if (scroller != null) scroller.show(to, false);
        }

        @Override protected void onLayout(boolean ch, int l, int t, int r, int b) {
            super.onLayout(ch, l, t, r, b);
            Rect was = new Rect(to);
            // isLaidOut() is still false during the very first layout
            if (target != null && target.getWidth() > 0 && !isLaidOut()) post(() -> { if (locate()) snap(); });
            if (target != null && target.getWidth() > 0) {
                View v = target;
                while (v != this && v.getParent() instanceof View) v = (View) v.getParent();
                if (v != this) return;
                to.set(0, 0, target.getWidth(), target.getHeight());
                offsetDescendantRectToMyCoords(target, to);
                if (!to.equals(was)) { if (anim != null) anim.cancel(); cur.set(to); soft = soft1; invalidate(); }
            }
        }

        @Override protected void onDraw(Canvas c) {
            if (cur.isEmpty() || target == null) return;
            p.setColor(soft <= 0f ? skin.fill() : (int) mix.evaluate(soft, skin.fill(), 0x4DFFFFFF));
            c.drawRoundRect(cur, radius, radius, p);
        }
    }

    /** One menu row (or a small card in a grid): icon, label and whatever is added behind them. */
    static final class Row extends LinearLayout {
        final TextView label;
        final View iconView;
        private final MainActivity.IconDrawable icon;
        private final Skin skin;
        TextView value;
        /** The highlight under this row stays pale (a slider keeps its own colours). */
        boolean soft;
        private boolean card, bright;
        /** Called when the row gets or loses the cursor, after its colours changed. */
        java.util.function.Consumer<Boolean> onInk;
        private final Runnable repaint = this::paintInk;

        Row(Context c, Skin skin, String text, int iconType) {
            super(c);
            this.skin = skin;
            float d = getResources().getDisplayMetrics().density;
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding((int) (10 * d), 0, (int) (14 * d), 0);
            setFocusable(true);
            setClickable(true);
            setId(View.generateViewId());
            if (android.os.Build.VERSION.SDK_INT >= 26) setDefaultFocusHighlightEnabled(false);
            icon = new MainActivity.IconDrawable(iconType, 0);
            iconView = new View(c);
            iconView.setBackground(icon);
            addView(iconView, new LayoutParams((int) (34 * d), (int) (34 * d)));
            label = skin.text(15, "sans-serif-medium", 0xF2FFFFFF);
            label.setText(text);
            label.setSingleLine(true);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LayoutParams lp = new LayoutParams(0, -2, 1f);
            lp.leftMargin = (int) (8 * d);
            addView(label, lp);
            paintInk();
        }

        /** Light card under a tile of a grid. */
        Row card() {
            card = true;
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(14 * getResources().getDisplayMetrics().density);
            g.setColor(0x1AFFFFFF);
            setBackground(g);
            Looks.Rim.on(this, 14 * getResources().getDisplayMetrics().density);
            return this;
        }

        /** Right-hand value in a quieter colour. */
        Row value(String s) {
            if (value == null) {
                value = skin.text(13, "sans-serif-medium", 0xA6FFFFFF);
                value.setSingleLine(true);
                LayoutParams lp = new LayoutParams(-2, -2);
                lp.leftMargin = Math.round(10 * getResources().getDisplayMetrics().density);
                addView(value, lp);
                paintInk();
            }
            value.setText(s);
            return this;
        }

        /** An app's own icon in place of the line icon. */
        void picture(Drawable d) {
            LayoutParams lp = (LayoutParams) iconView.getLayoutParams();
            float den = getResources().getDisplayMetrics().density;
            lp.width = lp.height = Math.round(26 * den);
            lp.leftMargin = lp.rightMargin = Math.round(4 * den);
            iconView.setBackground(d);
            iconView.setLayoutParams(lp);
        }

        Row run(Runnable r) { setOnClickListener(v -> r.run()); return this; }

        void paintInk() {
            boolean has = isFocused() && !soft;
            int ink = has ? skin.ink() : 0xF2FFFFFF;
            bright = isFocused();
            icon.setColor(ink);
            label.setTextColor(ink);
            if (value != null) value.setTextColor(has ? (skin.ink() & 0x00FFFFFF) | 0xBF000000 : 0xA6FFFFFF);
            if (card) ((GradientDrawable) getBackground()).setColor(isFocused() ? 0 : 0x1AFFFFFF);
            for (int i = 2; i < getChildCount(); i++) getChildAt(i).invalidate();
            if (onInk != null) onInk.accept(bright);
        }

        @Override protected void onFocusChanged(boolean gain, int dir, Rect prev) {
            super.onFocusChanged(gain, dir, prev);
            removeCallbacks(repaint);
            // the text turns dark when the gliding highlight is mostly under it
            if (isLaidOut() && isShown()) postDelayed(repaint, 32); else paintInk();
        }
    }

    /** Frosted glass: the ready-made blurred wallpaper, cut out where the panel lies. */
    static final class Glass extends Drawable {
        private final View owner;
        private final Bitmap bm;
        private final float r;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG), sheen = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF d = new RectF();
        private final android.graphics.Matrix m = new android.graphics.Matrix();

        Glass(View owner, Bitmap bm, float r) {
            this.owner = owner; this.bm = bm; this.r = r;
            fill.setColor(0xF5242429);
            if (bm != null) fill.setShader(new android.graphics.BitmapShader(bm, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            line.setStyle(Paint.Style.STROKE);
            line.setColor(0x2EFFFFFF);
            line.setStrokeWidth(owner.getResources().getDisplayMetrics().density);
        }
        @Override protected void onBoundsChange(Rect b) {
            sheen.setShader(new android.graphics.LinearGradient(0, b.top, 0, b.top + Math.min(b.height(), r * 6), 0x14FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        }
        @Override public void draw(Canvas c) {
            d.set(getBounds());
            if (bm != null) {
                View p = owner.getParent() instanceof View ? (View) owner.getParent() : owner;
                m.setScale(Math.max(1, p.getWidth()) / (float) bm.getWidth(), Math.max(1, p.getHeight()) / (float) bm.getHeight());
                m.postTranslate(-owner.getLeft(), -owner.getTop());
                fill.getShader().setLocalMatrix(m);
            }
            c.drawRoundRect(d, r, r, fill);
            c.drawRoundRect(d, r, r, sheen);
            float h = line.getStrokeWidth() / 2;
            d.inset(h, h);
            c.drawRoundRect(d, r - h, r - h, line);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }
}
