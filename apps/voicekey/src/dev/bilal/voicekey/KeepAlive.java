package dev.bilal.voicekey;

import android.content.Intent;
import android.service.wallpaper.WallpaperService;

/**
 * Keep-alive for Autochips quick boot. At switch-off, QuickBootManager kills third-party apps except
 * those that offer a WallpaperService (its WallpaperSetterFilter queries every package with one and
 * marks it allowAlive). Declaring this service is enough; it never needs to be the active wallpaper.
 * If someone does pick it, it draws plain black and also starts the key service.
 */
public class KeepAlive extends WallpaperService {
    @Override public Engine onCreateEngine() {
        try { startForegroundService(new Intent(this, KeyService.class)); } catch (Exception e) { }
        return new BlackEngine(this);
    }
}
