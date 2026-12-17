package pk.civicplay;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.MediaPlayer;
import android.os.SystemClock;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Starts and stops microphone recording, lists the files, and plays one back for the settings list. */
final class Recorder {
    private Recorder() { }

    static boolean isRecording() { return RecorderService.recording; }

    static int seconds() {
        return RecorderService.recording ? (int) ((SystemClock.elapsedRealtime() - RecorderService.startedAt) / 1000) : 0;
    }

    /** Toggles recording. Returns true if it is now recording. */
    static boolean toggle(Context c) {
        if (RecorderService.recording) { stop(c); return false; }
        if (c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false;
        try { c.startForegroundService(new Intent(c, RecorderService.class)); } catch (Throwable ignored) { }
        return true;
    }

    static void stop(Context c) {
        try { c.stopService(new Intent(c, RecorderService.class)); } catch (Throwable ignored) { }
    }

    /** The recordings, newest first. */
    static List<File> all(Context c) {
        File dir = new File(c.getExternalFilesDir(null), "recordings");
        File[] fs = dir.listFiles();
        List<File> list = new ArrayList<>();
        if (fs != null) for (File f : fs) if (f.getName().endsWith(".m4a") && f.length() > 0) list.add(f);
        Collections.sort(list, new Comparator<File>() {
            @Override public int compare(File a, File b) { return Long.compare(b.lastModified(), a.lastModified()); }
        });
        return list;
    }

    // ---- Playback for the settings list ----------------------------------------------------------

    private static MediaPlayer player;
    private static String playingPath;

    static boolean isPlaying(File f) { return playingPath != null && playingPath.equals(f.getAbsolutePath()); }

    static void play(File f, final Runnable onDone) {
        stopPlayback();
        try {
            MediaPlayer p = new MediaPlayer();
            p.setDataSource(f.getAbsolutePath());
            p.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer mp) { stopPlayback(); if (onDone != null) onDone.run(); }
            });
            p.prepare();
            p.start();
            player = p; playingPath = f.getAbsolutePath();
        } catch (Throwable t) { stopPlayback(); }
    }

    static void stopPlayback() {
        if (player != null) { try { player.release(); } catch (Throwable ignored) { } player = null; }
        playingPath = null;
    }
}
