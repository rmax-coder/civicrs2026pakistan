package pk.civicplay;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;

/** Horizontal pages (Dashboard first, then app pages) with swipe, snap and page dots. */
final class Pager extends ViewGroup {
    interface Listener {
        void onPage(int page, float position);
        /** A swipe to the right on the first page (there is no page before it). */
        void onSwipePastStart();
    }

    private float pos;               // page position, 0 = Dashboard
    private int target;
    private ValueAnimator anim;
    private VelocityTracker vt;
    private boolean dragging;
    private float downX, downY, startPos, lastX;
    private final int slop, minFling;
    private final Paint dotOn = Ui.fill(Ui.WHITE);
    Listener listener;

    Pager(Context c) {
        super(c);
        ViewConfiguration vc = ViewConfiguration.get(c);
        slop = vc.getScaledTouchSlop();
        minFling = vc.getScaledMinimumFlingVelocity() * 4;
        setWillNotDraw(false);
        setClipChildren(true);
    }

    int page() { return target; }
    float position() { return pos; }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec), h = MeasureSpec.getSize(hSpec);
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
        }
        setMeasuredDimension(w, h);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l, h = b - t;
        for (int i = 0; i < getChildCount(); i++) getChildAt(i).layout(i * w, 0, (i + 1) * w, h);
        if (target > getChildCount() - 1) target = Math.max(0, getChildCount() - 1);
        if (anim == null || !anim.isRunning()) setPos(target);
        else applyScroll();
    }

    private void setPos(float p) {
        pos = p;
        applyScroll();
        if (listener != null) listener.onPage(Math.round(pos), pos);
    }

    private void applyScroll() {
        scrollTo(Math.round(pos * getWidth()), 0);
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            boolean visible = Math.abs(i - pos) < 0.999f;
            if (v instanceof Page) ((Page) v).setPageVisible(visible);
        }
        invalidate();
    }

    /** Pages that animate want to know when they are on screen. */
    interface Page { void setPageVisible(boolean visible); }

    void goTo(int page, boolean animate) {
        page = Math.max(0, Math.min(getChildCount() - 1, page));
        target = page;
        if (anim != null) anim.cancel();
        if (!animate || getWidth() == 0) { setPos(page); return; }
        float from = pos;
        long dur = (long) Math.min(520, 260 + 120 * Math.abs(page - from));
        anim = ValueAnimator.ofFloat(from, page);
        anim.setDuration(dur);
        anim.setInterpolator(new PathInterpolator(0.2f, 0.9f, 0.25f, 1f));
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) { setPos((Float) a.getAnimatedValue()); }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) { setPos(target); }
        });
        anim.start();
    }

    // ---- Touch -----------------------------------------------------------------------------------

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = e.getX(); downY = e.getY(); startPos = pos; dragging = false;
                if (anim != null && anim.isRunning() && Math.abs(pos - target) > 0.05f) {
                    anim.cancel(); startPos = pos; dragging = true;
                    track(e);
                    return true;
                }
                track(e);
                return false;
            case MotionEvent.ACTION_MOVE:
                track(e);
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.2f && getChildCount() > 1) {
                    dragging = true;
                    downX = e.getX();
                    startPos = pos;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
                return false;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                recycle();
                return false;
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        track(e);
        int w = Math.max(1, getWidth());
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = e.getX(); startPos = pos;
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (!dragging) {
                    if (Math.abs(e.getX() - downX) > slop) { dragging = true; downX = e.getX(); startPos = pos; }
                    else return true;
                }
                float p = startPos - (e.getX() - downX) / w;
                float maxP = getChildCount() - 1;
                if (p < 0) p = -rubber(-p);
                else if (p > maxP) p = maxP + rubber(p - maxP);
                if (anim != null) anim.cancel();
                setPos(p);
                lastX = e.getX();
                return true;
            }
            case MotionEvent.ACTION_UP: {
                float v = 0;
                if (vt != null) { vt.computeCurrentVelocity(1000); v = vt.getXVelocity(); }
                int to = Math.round(pos);
                if (dragging && Math.abs(v) > minFling) to = v < 0 ? (int) Math.floor(pos) + 1 : (int) Math.ceil(pos) - 1;
                to = Math.max(0, Math.min(getChildCount() - 1, to));
                if (dragging && Math.abs(to - startPos) > 1) to = Math.round(startPos) + (to > startPos ? 1 : -1);
                // Pulled right past the first page: hand it on (opens the song's player).
                boolean pastStart = dragging && Math.round(startPos) == 0 && (pos < -0.06f || v > minFling * 2);
                dragging = false;
                if (pastStart && listener != null) listener.onSwipePastStart();
                recycle();
                goTo(to, true);
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                recycle();
                goTo(Math.round(pos), true);
                return true;
        }
        return true;
    }

    private static float rubber(float over) { return 0.25f * (1 - 1 / (over * 2.5f + 1)); }

    private void track(MotionEvent e) {
        if (vt == null) vt = VelocityTracker.obtain();
        vt.addMovement(e);
    }

    private void recycle() {
        if (vt != null) { vt.recycle(); vt = null; }
    }

    // ---- Page dots -------------------------------------------------------------------------------

    @Override protected void dispatchDraw(Canvas c) {
        super.dispatchDraw(c);
        int n = getChildCount();
        if (n < 2) return;
        float s = Ui.s, d = 7.5f * s, gap = 9 * s;
        float total = n * d + (n - 1) * gap;
        float x0 = getScrollX() + getWidth() / 2f - total / 2f + d / 2f;
        float y = getHeight() - 15 * s;
        for (int i = 0; i < n; i++) {
            float k = Math.max(0, 1 - Math.abs(pos - i));
            dotOn.setAlpha(Math.round(89 + (255 - 89) * k));
            c.drawCircle(x0 + i * (d + gap), y, d / 2f, dotOn);
        }
    }
}
