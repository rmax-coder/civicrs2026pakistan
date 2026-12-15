package pk.civicplay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/** Dashboard card with the song that is playing, its artwork and the transport controls. */
final class NowPlayingCard extends View implements Media.Listener, Ticker.Tick {
    private final Media media;
    private final Paint fill = Ui.fill(Ui.CARD), edge = Ui.stroke(Ui.STROKE, 1.5f), shade = Ui.fill(0x8C000000),
        track = Ui.fill(0x33FFFFFF), bar = Ui.fill(Ui.WHITE), glyph = Ui.fill(Ui.WHITE), press = Ui.fill(0x33FFFFFF),
        artPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG), bgPaint = new Paint(Paint.FILTER_BITMAP_FLAG),
        placeholder = new Paint(Paint.ANTI_ALIAS_FLAG), eq = Ui.fill(Ui.PINK), pill = Ui.fill(Ui.BLUE);
    private TextPaint titleP, artistP, appP, timeP, pillP;
    private StaticLayout titleLayout;
    private String laidTitle;
    private int laidWidth;
    private final RectF r = new RectF(), artR = new RectF(), prevR = new RectF(), playR = new RectF(), nextR = new RectF(),
        infoR = new RectF();
    private int pressed;  // 0 none, 1 prev, 2 play, 3 next, 4 info
    private boolean running, logged;
    private long lastTick;
    private Bitmap shaderFor;

    NowPlayingCard(Context c) {
        super(c);
        media = Media.get(c);
        restyle();
    }

    void restyle() {
        float s = Ui.s;
        titleP = Ui.text(Ui.bold, 23 * s, Ui.WHITE);
        artistP = Ui.text(Ui.medium, 18.5f * s, Ui.TEXT2);
        appP = Ui.text(Ui.semibold, 13 * s, Ui.TEXT3);
        appP.setLetterSpacing(0.04f);
        timeP = Ui.text(Ui.medium, 13 * s, Ui.TEXT2);
        timeP.setFontFeatureSettings("tnum");
        pillP = Ui.text(Ui.semibold, 15 * s, Ui.WHITE);
        edge.setStrokeWidth(Math.max(1, 1.2f * s));
        laidTitle = null;
        invalidate();
    }

    void setRunning(boolean on) {
        if (on == running) return;
        running = on;
        if (on) { media.addListener(this); Ticker.I.add(this); media.attach(); }
        else { media.removeListener(this); Ticker.I.remove(this); }
        invalidate();
    }

    @Override public void onMediaChanged() { invalidate(); }

    @Override public void tick(long frameNanos) {
        if (!media.playing) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastTick >= 66) { lastTick = now; invalidate(); }
    }

    @Override protected void onDraw(Canvas c) {
        try { render(c); } catch (Throwable t) { if (!logged) { logged = true; android.util.Log.e(Ui.TAG, "now playing", t); } }
    }

    private void render(Canvas c) {
        final float s = Ui.s;
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        float rad = 20 * s;
        r.set(0, 0, w, h);

        boolean access = media.access();
        boolean has = media.title != null;
        Bitmap blur = has ? media.artBlur : null;
        if (blur != null) {
            if (shaderFor != blur) {
                shaderFor = blur;
                bgPaint.setShader(new BitmapShader(blur, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
                bgPaint.setAntiAlias(true);
            }
            Matrix m = new Matrix();
            float k = Math.max(w, h) / (float) blur.getWidth();
            m.setScale(k, k);
            m.postTranslate((w - blur.getWidth() * k) / 2f, (h - blur.getHeight() * k) / 2f);
            bgPaint.getShader().setLocalMatrix(m);
            c.drawRoundRect(r, rad, rad, bgPaint);
            c.drawRoundRect(r, rad, rad, shade);
        } else {
            c.drawRoundRect(r, rad, rad, fill);
        }
        c.drawRoundRect(r.left + 0.5f, r.top + 0.5f, r.right - 0.5f, r.bottom - 0.5f, rad, rad, edge);

        float pad = 20 * s;
        float A = Math.min(h * 0.43f, w * 0.36f);
        artR.set(pad, pad, pad + A, pad + A);
        float ar = 10 * s;
        Bitmap art = has ? media.artwork : null;
        if (art != null) {
            BitmapShader bs = new BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix m = new Matrix();
            float k = Math.max(A / art.getWidth(), A / art.getHeight());
            m.setScale(k, k);
            m.postTranslate(artR.left + (A - art.getWidth() * k) / 2f, artR.top + (A - art.getHeight() * k) / 2f);
            bs.setLocalMatrix(m);
            artPaint.setShader(bs);
            c.drawRoundRect(artR, ar, ar, artPaint);
        } else {
            placeholder.setShader(new LinearGradient(0, artR.top, 0, artR.bottom, 0xFF48484D, 0xFF2C2C30, Shader.TileMode.CLAMP));
            c.drawRoundRect(artR, ar, ar, placeholder);
            glyph.setColor(0x8CFFFFFF);
            Glyph.center(c, Glyph.NOTE, artR.centerX(), artR.centerY(), A * 0.46f, glyph);
        }

        float tx = artR.right + 18 * s, tw = w - pad - tx;
        infoR.set(0, 0, w, artR.bottom + 4 * s);

        // App name with a small level meter while playing.
        String app = media.appLabel;
        float y = artR.top + 2 * s;
        if (has && app != null) {
            float ah = 13 * s;
            float ex = tx;
            if (media.playing) {
                drawMeter(c, tx, y, ah);
                ex += ah * 1.25f;
            }
            String at = Ui.fit(app.toUpperCase(java.util.Locale.getDefault()), appP, tw - (ex - tx));
            c.drawText(at, ex, y + ah * 0.9f, appP);
            y += 24 * s;
        } else {
            y += 4 * s;
        }

        String title, artist;
        if (has) {
            title = media.title;
            artist = media.artist != null ? media.artist : (media.album != null ? media.album : "");
        } else if (!access) {
            title = "Now Playing";
            artist = "Allow access to show your songs here";
        } else {
            title = "Not Playing";
            String mp = Cfg.musicApp(getContext());
            String l = media.label(mp);
            artist = l != null ? "Tap to open " + l : "Play something on your phone or a music app";
        }
        if (titleLayout == null || !title.equals(laidTitle) || laidWidth != (int) tw) {
            laidTitle = title; laidWidth = (int) tw;
            titleLayout = StaticLayout.Builder.obtain(title, 0, title.length(), titleP, Math.max(1, (int) tw))
                .setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false)
                .setLineSpacing(0, 1.0f).setAlignment(Layout.Alignment.ALIGN_NORMAL).build();
        }
        c.save();
        c.translate(tx, y);
        titleLayout.draw(c);
        c.restore();
        y += titleLayout.getHeight() + 6 * s;
        String at = Ui.fit(artist, artistP, tw);
        c.drawText(at, tx, y - artistP.ascent(), artistP);

        if (!access && !has) {
            float ph = 38 * s, pw = pillP.measureText("Allow") + 40 * s;
            float py = Math.min(artR.bottom - ph, y + 34 * s);
            RectF pr = new RectF(tx, py, tx + pw, py + ph);
            c.drawRoundRect(pr, ph / 2, ph / 2, pill);
            Ui.drawCentered(c, "Allow", pr.centerX(), pr.centerY(), pillP, 0);
        }

        // Progress.
        float py = artR.bottom + 22 * s;
        boolean showProgress = has && media.duration > 0;
        float th = 5 * s;
        if (showProgress) {
            long pos = media.positionNow(), dur = media.duration;
            float frac = Ui.clamp(pos / (float) dur, 0, 1);
            c.drawRoundRect(pad, py, w - pad, py + th, th / 2, th / 2, track);
            c.drawRoundRect(pad, py, pad + (w - 2 * pad) * frac, py + th, th / 2, th / 2, bar);
            String el = time(pos), rem = "-" + time(Math.max(0, dur - pos));
            float ty = py + th + 6 * s - timeP.ascent();
            c.drawText(el, pad, ty, timeP);
            c.drawText(rem, w - pad - timeP.measureText(rem), ty, timeP);
        }

        // Controls.
        float top = showProgress ? py + th + 26 * s : artR.bottom + 8 * s;
        float cy = (top + h) / 2f;
        float big = Math.min(54 * s, (h - top) * 0.62f), small = big * 0.78f;
        float span = Math.min(w * 0.27f, 120 * s);
        playR.set(w / 2f - big, cy - big, w / 2f + big, cy + big);
        prevR.set(w / 2f - span - small, cy - small, w / 2f - span + small, cy + small);
        nextR.set(w / 2f + span - small, cy - small, w / 2f + span + small, cy + small);
        if (pressed == 1) c.drawOval(prevR, press);
        if (pressed == 2) c.drawOval(playR, press);
        if (pressed == 3) c.drawOval(nextR, press);
        int on = Ui.WHITE, off = 0x66FFFFFF;
        Glyph.soft(c, Glyph.PREV, prevR.centerX(), prevR.centerY(), small * 0.95f, has ? on : off);
        Glyph.soft(c, media.playing ? Glyph.PAUSE : Glyph.PLAY, playR.centerX() + (media.playing ? 0 : 2 * s), playR.centerY(), big * 0.9f, on);
        Glyph.soft(c, Glyph.NEXT, nextR.centerX(), nextR.centerY(), small * 0.95f, has ? on : off);
    }

    private void drawMeter(Canvas c, float x, float y, float h) {
        float t = SystemClock.uptimeMillis() / 1000f;
        float bw = h * 0.22f, gap = h * 0.14f;
        for (int i = 0; i < 3; i++) {
            float k = 0.35f + 0.65f * (0.5f + 0.5f * (float) Math.sin(t * (6.3f + i * 2.1f) + i * 1.7f));
            float bh = h * k;
            float bx = x + i * (bw + gap);
            c.drawRoundRect(bx, y + h - bh, bx + bw, y + h, bw / 2, bw / 2, eq);
        }
    }

    static String time(long ms) {
        long sec = ms / 1000;
        long hr = sec / 3600, min = (sec % 3600) / 60, sc = sec % 60;
        String ss = (sc < 10 ? "0" : "") + sc;
        if (hr > 0) return hr + ":" + (min < 10 ? "0" : "") + min + ":" + ss;
        return min + ":" + ss;
    }

    // ---- Touch -----------------------------------------------------------------------------------

    private float downX, downY;

    private int hit(float x, float y) {
        float slop = 10 * Ui.s;
        if (inside(prevR, x, y, slop)) return 1;
        if (inside(playR, x, y, slop)) return 2;
        if (inside(nextR, x, y, slop)) return 3;
        if (infoR.contains(x, y)) return 4;
        return 0;
    }

    private static boolean inside(RectF r, float x, float y, float slop) {
        return x >= r.left - slop && x <= r.right + slop && y >= r.top - slop && y <= r.bottom + slop;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX(); downY = e.getY();
                pressed = hit(downX, downY);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (pressed != 0 && Math.hypot(e.getX() - downX, e.getY() - downY) > ViewConfiguration.get(getContext()).getScaledTouchSlop() * 2) {
                    pressed = 0; invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP: {
                int p = pressed;
                pressed = 0;
                invalidate();
                act(p);
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                pressed = 0; invalidate();
                return true;
        }
        return super.onTouchEvent(e);
    }

    private void act(int p) {
        Launcher l = getContext() instanceof Launcher ? (Launcher) getContext() : null;
        switch (p) {
            // Without a session the buttons still work: they become media keys, like the steering wheel's.
            case 1: media.previous(); break;
            case 2: media.playPause(); break;
            case 3: media.next(); break;
            case 4:
                if (l == null) break;
                if (!media.access() && media.title == null) l.askNotificationAccess(); else l.openMedia();
                break;
        }
    }
}
