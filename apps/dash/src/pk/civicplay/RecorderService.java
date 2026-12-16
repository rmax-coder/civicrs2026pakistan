package pk.civicplay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Records the microphone to an .m4a file while it runs, as a foreground service so it keeps going
 * when other apps are on top. Started and stopped from the clock (triple-tap). Main process.
 *
 * Hey Claude also uses the microphone, and only one app can hold it, so recording stops the voice
 * service first and hands the microphone back when it ends.
 */
public class RecorderService extends Service {
    static volatile boolean recording;
    static volatile long startedAt;
    static volatile File current;

    private final Object lock = new Object();
    private MediaRecorder rec;

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        startForeground(44, note());   // within the first few seconds, as Android requires
        new Thread(new Runnable() { @Override public void run() { begin(); } }, "recorder").start();
        return START_NOT_STICKY;       // never restart itself and record unasked
    }

    private void begin() {
        synchronized (lock) {
            if (recording) return;
            // Free the microphone: the voice service listens on it continuously.
            try { stopService(new Intent(this, VoiceService.class)); } catch (Throwable ignored) { }
            try { Thread.sleep(300); } catch (InterruptedException ignored) { }
            File dir = new File(getExternalFilesDir(null), "recordings");
            dir.mkdirs();
            File out = new File(dir, "REC_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".m4a");
            try {
                MediaRecorder r = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
                r.setAudioSource(MediaRecorder.AudioSource.MIC);
                r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                r.setAudioEncodingBitRate(128000);
                r.setAudioSamplingRate(44100);
                r.setOutputFile(out.getAbsolutePath());
                r.prepare();
                r.start();
                rec = r; current = out; startedAt = SystemClock.elapsedRealtime(); recording = true;
                Log.i(Ui.TAG, "recording -> " + out.getName());
            } catch (Throwable t) {
                Log.e(Ui.TAG, "record start: " + t);
                recording = false; current = null;
                try { if (out.exists() && out.length() == 0) out.delete(); } catch (Throwable ignored) { }
                stopSelf();
            }
        }
    }

    private Notification note() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("rec", "Recording", NotificationManager.IMPORTANCE_LOW));
        return new Notification.Builder(this, "rec")
            .setSmallIcon(android.R.drawable.presence_audio_online)
            .setContentTitle("CivicPlay is recording").build();
    }

    @Override public void onDestroy() {
        synchronized (lock) {
            File f = current;
            if (rec != null) {
                try { rec.stop(); }
                catch (Throwable t) { if (f != null) { try { f.delete(); } catch (Throwable ignored) { } f = null; } }
                try { rec.release(); } catch (Throwable ignored) { }
                rec = null;
            }
            recording = false; current = null;
            if (f != null && f.length() > 0) Log.i(Ui.TAG, "recording saved " + f.getName() + " (" + f.length() + " bytes)");
        }
        // Hand the microphone back to Hey Claude.
        try { VoiceService.sync(getApplicationContext()); } catch (Throwable ignored) { }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
