package dev.bilal.voicekey;

import android.graphics.Canvas;
import android.graphics.Color;
import android.service.wallpaper.WallpaperService;
import android.view.SurfaceHolder;

/** Top-level so d8 (build-tools 34) does not trip over an inner class of WallpaperService. */
public class BlackEngine extends WallpaperService.Engine {
    BlackEngine(WallpaperService s) { s.super(); }

    @Override public void onSurfaceRedrawNeeded(SurfaceHolder h) { draw(h); }
    @Override public void onVisibilityChanged(boolean v) { if (v) draw(getSurfaceHolder()); }

    void draw(SurfaceHolder h) {
        Canvas c = null;
        try { c = h.lockCanvas(); if (c != null) c.drawColor(Color.BLACK); }
        catch (Exception e) { }
        finally { if (c != null) try { h.unlockCanvasAndPost(c); } catch (Exception e) { } }
    }
}
