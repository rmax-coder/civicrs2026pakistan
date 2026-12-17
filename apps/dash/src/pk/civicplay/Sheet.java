package pk.civicplay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** A centred action sheet over a dimmed screen, for app options and short questions. */
final class Sheet extends View {
    static final class Action {
        final String label; final int color; final Runnable run;
        Action(String label, int color, Runnable run) { this.label = label; this.color = color; this.run = run; }
    }

    private String title, subtitle;
    private Bitmap icon;
    private final List<Action> actions = new ArrayList<>();
    private final List<RectF> rows = new ArrayList<>();
    private final RectF panel = new RectF();
    private final Paint dim = Ui.fill(0x99000000), bg = Ui.fill(0xF52C2C2E), line = Ui.fill(0x26FFFFFF), press = Ui.fill(0x1FFFFFFF);
    private TextPaint titleP, subP, rowP;
    private int pressed = -1;

    Sheet(Context c) {
        super(c);
        setVisibility(GONE);
    }

    boolean showing() { return getVisibility() == VISIBLE; }

    void show(String title, String subtitle, Bitmap icon, List<Action> list) {
        this.title = title; this.subtitle = subtitle; this.icon = icon;
        actions.clear();
        actions.addAll(list);
        float s = Ui.s;
        titleP = Ui.text(Ui.bold, 21 * s, Ui.WHITE);
        subP = Ui.text(Ui.regular, 16 * s, Ui.TEXT2);
        rowP = Ui.text(Ui.semibold, 19 * s, Ui.BLUE);
        pressed = -1;
        animate().cancel();
        setVisibility(VISIBLE);
        setAlpha(0f);
        animate().alpha(1f).setDuration(160).start();
        invalidate();
    }

    void hide() {
        if (!showing()) return;
        animate().alpha(0f).setDuration(120).withEndAction(new Runnable() {
            @Override public void run() { setVisibility(GONE); }
        }).start();
    }

    @Override protected void onDraw(Canvas c) {
        float s = Ui.s;
        int w = getWidth(), h = getHeight();
        c.drawRect(0, 0, w, h, dim);
        float pw = Math.min(w - 40 * s, 470 * s);
        float rowH = 62 * s;
        float headH = 26 * s;
        StaticLayout sub = null;
        if (icon != null) headH += 72 * s + 12 * s;
        if (title != null) headH += 30 * s;
        if (subtitle != null) {
            sub = StaticLayout.Builder.obtain(subtitle, 0, subtitle.length(), subP, (int) (pw - 48 * s))
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build();
            headH += sub.getHeight() + 8 * s;
        }
        headH += 16 * s;
        float ph = Math.min(h - 30 * s, headH + rowH * actions.size());
        panel.set(w / 2f - pw / 2f, h / 2f - ph / 2f, w / 2f + pw / 2f, h / 2f + ph / 2f);
        c.drawRoundRect(panel, 22 * s, 22 * s, bg);
        float y = panel.top + 26 * s;
        if (icon != null) {
            float is = 72 * s;
            c.drawBitmap(icon, null, new RectF(w / 2f - is / 2f, y, w / 2f + is / 2f, y + is), null);
            y += is + 12 * s;
        }
        if (title != null) {
            Ui.drawCentered(c, title, w / 2f, y + 12 * s, titleP, pw - 40 * s);
            y += 30 * s;
        }
        if (sub != null) {
            c.save();
            c.translate(panel.left + 24 * s, y);
            sub.draw(c);
            c.restore();
        }
        rows.clear();
        float ry = panel.bottom - rowH * actions.size();
        for (int i = 0; i < actions.size(); i++) {
            RectF r = new RectF(panel.left, ry + i * rowH, panel.right, ry + (i + 1) * rowH);
            rows.add(r);
            c.drawRect(r.left, r.top, r.right, r.top + Math.max(1, s * 0.8f), line);
            if (pressed == i) {
                if (i == actions.size() - 1) {
                    c.save();
                    c.clipRect(r);
                    c.drawRoundRect(panel, 22 * s, 22 * s, press);
                    c.restore();
                } else c.drawRect(r, press);
            }
            Action a = actions.get(i);
            rowP.setColor(a.color);
            rowP.setTypeface(i == actions.size() - 1 ? Ui.bold : Ui.medium);
            Ui.drawCentered(c, a.label, r.centerX(), r.centerY(), rowP, pw - 30 * s);
        }
    }

    private int hit(float x, float y) {
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).contains(x, y)) return i;
        return -1;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = hit(e.getX(), e.getY());
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (pressed >= 0 && hit(e.getX(), e.getY()) != pressed) { pressed = -1; invalidate(); }
                return true;
            case MotionEvent.ACTION_UP: {
                int p = pressed;
                pressed = -1;
                if (p >= 0 && p < actions.size()) {
                    Runnable r = actions.get(p).run;
                    hide();
                    if (r != null) r.run();
                } else if (!panel.contains(e.getX(), e.getY())) {
                    hide();
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                pressed = -1; invalidate();
                return true;
        }
        return true;
    }
}
