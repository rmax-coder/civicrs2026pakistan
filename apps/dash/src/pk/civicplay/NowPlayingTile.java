package pk.civicplay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;

/**
 * The song playing, as one big picture: the cover, or for songs with a video the video's thumbnail
 * (what YouTube Music gives as its artwork), filling the space, cropped to fit, with the song's name
 * along the bottom. No buttons. Tapping it opens the music app, where the video itself plays: no app
 * can show another app's video. Hidden when nothing is playing.
 */
final class NowPlayingTile extends View implements Media.Listener {
    private final Media media;
    private final Paint art = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG), shade = new Paint(), empty = Ui.fill(0x1FFFFFFF);
    private final TextPaint title;
    private final RectF box = new RectF();
    private final Rect src = new Rect();
    private final Path clip = new Path();
    private int shadeFor = -1;

    NowPlayingTile(Context c) {
        super(c);
        media = Media.get(c);
        title = Ui.text(Ui.bold, 19 * Ui.s, Ui.WHITE);
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); media.addListener(this); }
    @Override protected void onDetachedFromWindow() { media.removeListener(this); super.onDetachedFromWindow(); }
    @Override public void onMediaChanged() { invalidate(); }

    @Override protected void onDraw(Canvas c) {
        float s = Ui.s, w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0 || media.title == null) return;
        float r = 18 * s;
        box.set(10 * s, 0, w - 4 * s, h);
        clip.reset();
        clip.addRoundRect(box, r, r, Path.Direction.CW);
        c.save();
        c.clipPath(clip);
        Bitmap b = media.artwork;
        if (b != null && !b.isRecycled()) {
            // Fill the box, cropping the picture's edges (like a video player in "fill" mode).
            float bw = b.getWidth(), bh = b.getHeight(), k = Math.max(box.width() / bw, box.height() / bh);
            float cw = box.width() / k, ch = box.height() / k;
            src.set(Math.round((bw - cw) / 2), Math.round((bh - ch) / 2), Math.round((bw + cw) / 2), Math.round((bh + ch) / 2));
            c.drawBitmap(b, src, box, art);
        } else {
            c.drawRect(box, empty);
            Glyph.center(c, Glyph.NOTE, box.centerX(), box.centerY() - 14 * s, Math.min(box.width(), box.height()) * 0.35f, Ui.fill(0x66FFFFFF));
        }
        // A dark fade along the bottom so the name reads on any picture.
        int key = Math.round(h);
        if (key != shadeFor) {
            shadeFor = key;
            shade.setShader(new LinearGradient(0, h * 0.55f, 0, h, 0x00000000, 0xCC000000, Shader.TileMode.CLAMP));
        }
        c.drawRect(box.left, h * 0.55f, box.right, h, shade);
        c.restore();
        String t = media.title;
        c.drawText(Ui.fit(t, title, box.width() - 32 * s), box.left + 16 * s, h - 18 * s, title);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_UP && getContext() instanceof Launcher) {
            String pkg = media.pkg != null ? media.pkg : SourceButton.YT_MUSIC;
            ((Launcher) getContext()).openPackage(pkg);
        }
        return true;
    }
}
