package pk.civicplay;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;
import android.view.KeyEvent;

/**
 * The car's camera screen (com.bw.adas), from reverse gear or from Voice Key.
 *
 * 1. Music keeps playing. The camera app takes the audio for its parking-sensor beeps as it opens, and
 *    YouTube Music pauses. If it was playing just before the camera came up, it is played again, for
 *    as long as the camera is on screen (a double press of Source, which pauses, ends that).
 *
 * 2. Voice x2 (front camera) also works when the camera is already showing. Voice Key's front camera
 *    only works from a fresh camera screen: on an open one (after voice x4, the back camera) nothing
 *    happens. CivicPlay hears the voice button too, at the same priority as Voice Key (3), so Voice Key
 *    still gets every press, unchanged (the car calls every client of the top priority). On two presses
 *    with the camera up it does what works by hand: Home, then the camera again, fresh, which Voice
 *    Key's helper then switches to the front camera.
 *
 * Which app is on screen comes from the usage events SourceButton already reads every 50 ms.
 */
final class ReverseCamera implements ServiceConnection {
    static final String ADAS = "com.bw.adas";
    static final ComponentName CAMERA = new ComponentName(ADAS, "com.bw.adas.reverse.CameraActivity");
    static final String ICAR = "bw.car.ICar", IINPUT = "bw.car.input.ICarInput", ILISTENER = "bw.car.input.ICarInputListener";
    static final int KEYCODE_VOICE = 1050, VOICE_KEY_PRIORITY = 3;
    static final long GAP_MS = 350, LONG_PRESS_MS = 600, REOPEN_MS = 700;

    private static ReverseCamera I;
    private final Context app;
    private final Listener listener = new Listener();
    private boolean bound;

    private static Context ctx;

    // what is on screen, from the usage events (wall clock)
    private static volatile boolean cameraUp;
    private static volatile boolean keep;                 // keep the music playing while the camera is up
    private static long lastYtPlaying, lastSample, lastPlay;

    // voice-button presses (main thread)
    private int presses;
    private boolean isDown, held, cameraAtFirst;

    private ReverseCamera(Context c) { app = c.getApplicationContext(); ctx = app; }

    static void start(Context c) {
        if (I == null) I = new ReverseCamera(c);
        I.bind();
    }

    // ---- 1. Music ----------------------------------------------------------------------------

    /** From SourceButton's poll thread: an app came to the front. */
    static void foreground(String pkg, long ts) {
        if (ADAS.equals(pkg)) {
            if (!cameraUp) {
                cameraUp = true;
                keep = ts - lastYtPlaying < 2500;
                Log.e(Ui.TAG, "camera up" + (keep ? ": keeping the music playing" : ""));
                if (ctx != null) Dimmer.camera(ctx, true);
            }
        } else if (cameraUp) {
            cameraUp = false;
            keep = false;
            if (ctx != null) Dimmer.camera(ctx, false);
        }
    }

    /** From SourceButton's poll thread, every 50 ms. */
    static void tick(Context c) {
        long now = System.currentTimeMillis();
        if (now - lastSample < 200 && !(cameraUp && keep)) return;
        lastSample = now;
        MediaController m = Media.get(c).find(SourceButton.YT_MUSIC);
        if (m == null) return;
        PlaybackState s = m.getPlaybackState();
        boolean playing = s != null && Media.isPlaying(s.getState());
        if (playing) { lastYtPlaying = now; return; }
        if (cameraUp && keep && !Dua.playing() && now - lastPlay > 400) {
            lastPlay = now;
            Log.e(Ui.TAG, "camera up: music paused, playing again");
            try { m.getTransportControls().play(); } catch (Throwable t) { Log.e(Ui.TAG, "camera music: " + t); }
        }
    }

    /** A pause asked for by the driver (Source pressed twice): leave it paused. */
    static void userPaused() { keep = false; }

    // ---- 2. Voice x2 on an open camera -------------------------------------------------------

    private void bind() {
        if (bound) return;
        try {
            Intent i = new Intent(ICAR).setComponent(new ComponentName("com.bw.car", "com.bw.car.CarService"));
            bound = app.bindService(i, this, Context.BIND_AUTO_CREATE);
        } catch (Throwable t) { Log.e(Ui.TAG, "camera voice bind: " + t); }
    }

    @Override public void onServiceConnected(ComponentName n, IBinder car) {
        try {
            Parcel d = Parcel.obtain(), r = Parcel.obtain();
            d.writeInterfaceToken(ICAR); d.writeString("car_input");
            car.transact(2, d, r, 0); r.readException();                 // ICar.getCarService("car_input")
            IBinder input = r.readStrongBinder();
            d.recycle(); r.recycle();
            if (input == null) return;
            d = Parcel.obtain(); r = Parcel.obtain();
            d.writeInterfaceToken(IINPUT);
            d.writeStrongBinder(listener);
            d.writeIntArray(new int[]{KEYCODE_VOICE});
            d.writeIntArray(new int[]{VOICE_KEY_PRIORITY});              // the same as Voice Key: both are called
            input.transact(2, d, r, 0); r.readException();               // ICarInput.registerInputListener
            d.recycle(); r.recycle();
            Log.e(Ui.TAG, "camera: listening to the voice button alongside Voice Key");
        } catch (Throwable t) { Log.e(Ui.TAG, "camera voice register: " + t); }
    }

    @Override public void onServiceDisconnected(ComponentName n) {
        bound = false;
        App.MAIN.postDelayed(new Runnable() { @Override public void run() { bind(); } }, 3000);
    }

    /** bw.car.input.ICarInputListener: transaction 2 is onKeyEvent(KeyEvent). Only listens. */
    final class Listener extends Binder {
        Listener() { attachInterface(null, ILISTENER); }

        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws android.os.RemoteException {
            if (code != 2) return super.onTransact(code, data, reply, flags);
            data.enforceInterface(ILISTENER);
            final KeyEvent ev = data.readInt() != 0 ? KeyEvent.CREATOR.createFromParcel(data) : null;
            if (ev != null && ev.getKeyCode() == KEYCODE_VOICE) {
                App.MAIN.post(new Runnable() { @Override public void run() { key(ev); } });
            }
            if (reply != null) { reply.writeNoException(); reply.writeInt(0); }
            return true;
        }
    }

    private final Runnable hold = new Runnable() {
        @Override public void run() { held = true; presses = 0; }        // Voice Key: long press = Home
    };

    private final Runnable fire = new Runnable() {
        @Override public void run() {
            int n = presses;
            presses = 0;
            if (n == 2 && cameraAtFirst) frontFromOpenCamera();
        }
    };

    private void key(KeyEvent ev) {
        if (ev.getAction() == KeyEvent.ACTION_DOWN) {
            if (isDown) return;                                       // key repeats
            isDown = true;
            held = false;
            if (presses == 0) cameraAtFirst = cameraUp;
            App.MAIN.removeCallbacks(fire);
            App.MAIN.removeCallbacks(hold);
            App.MAIN.postDelayed(hold, LONG_PRESS_MS);
        } else if (ev.getAction() == KeyEvent.ACTION_UP) {
            isDown = false;
            App.MAIN.removeCallbacks(hold);
            if (held) { held = false; return; }
            presses++;
            App.MAIN.removeCallbacks(fire);
            App.MAIN.postDelayed(fire, GAP_MS);
        }
    }

    private void frontFromOpenCamera() {
        Log.e(Ui.TAG, "camera: voice x2 on an open camera: Home, then the camera again for the front view");
        try {
            app.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) { Log.e(Ui.TAG, "camera home: " + t); }
        App.MAIN.postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    app.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        .setComponent(CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Throwable t) { Log.e(Ui.TAG, "camera reopen: " + t); }
            }
        }, REOPEN_MS);
    }
}
