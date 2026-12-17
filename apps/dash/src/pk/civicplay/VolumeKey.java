package pk.civicplay;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.media.AudioManager;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;
import android.view.KeyEvent;

/**
 * Volume up: a tap raises the volume as before; holding it for 0.8 s switches the sound preset
 * (Premium, Balanced, Deep bass, Vocal clarity, Off, round again) and shows its name.
 *
 * Volume up reaches Android through the head unit's car service, which hands a key wholly to an app
 * registered for it (the same interface as the Source button, CarSource). So CivicPlay raises the
 * volume itself on the press, and when the press turns into a hold it puts that step back and
 * changes the preset instead. Each press is logged with where it came from, so a steering-wheel
 * press can be told apart from the screen's key. Settings key "volHold" 0 gives the key back to the
 * car service untouched.
 */
final class VolumeKey implements ServiceConnection {
    static final String ICAR = "bw.car.ICar", IINPUT = "bw.car.input.ICarInput", ILISTENER = "bw.car.input.ICarInputListener";
    static final long HOLD_MS = 800;
    /** The order a hold goes through, as AudioTuner.PRESETS indexes: Premium, Balanced, Deep bass, Vocal clarity, Off. */
    static final int[] ORDER = { 2, 1, 3, 4, 0 };

    private static VolumeKey I;
    private final Context app;
    private final Listener listener = new Listener();
    private boolean bound, held;
    private int before = -1;

    private VolumeKey(Context c) { app = c.getApplicationContext(); }

    static void start(Context c) {
        if (Cfg.p(c).getInt("volHold", 1) != 1) return;
        if (I == null) I = new VolumeKey(c);
        I.bind();
    }

    private void bind() {
        if (bound) return;
        try {
            Intent i = new Intent(ICAR).setComponent(new ComponentName("com.bw.car", "com.bw.car.CarService"));
            bound = app.bindService(i, this, Context.BIND_AUTO_CREATE);
        } catch (Throwable t) { Log.e(Ui.TAG, "volume key bind: " + t); }
    }

    @Override public void onServiceConnected(ComponentName n, IBinder car) {
        try {
            Parcel d = Parcel.obtain(), r = Parcel.obtain();
            d.writeInterfaceToken(ICAR); d.writeString("car_input");
            car.transact(2, d, r, 0); r.readException();                 // ICar.getCarService("car_input")
            IBinder input = r.readStrongBinder();
            d.recycle(); r.recycle();
            if (input == null) { Log.e(Ui.TAG, "volume key: no car_input"); return; }
            d = Parcel.obtain(); r = Parcel.obtain();
            d.writeInterfaceToken(IINPUT);
            d.writeStrongBinder(listener);
            d.writeIntArray(new int[]{KeyEvent.KEYCODE_VOLUME_UP});
            d.writeIntArray(new int[]{Cfg.sourcePriority(app)});
            input.transact(2, d, r, 0); r.readException();               // ICarInput.registerInputListener
            d.recycle(); r.recycle();
            Log.e(Ui.TAG, "volume key: hold volume up to change the sound");
        } catch (Throwable t) { Log.e(Ui.TAG, "volume key register: " + t); }
    }

    @Override public void onServiceDisconnected(ComponentName n) {
        bound = false;
        App.MAIN.postDelayed(new Runnable() { @Override public void run() { bind(); } }, 3000);
    }

    /** bw.car.input.ICarInputListener: transaction 2 is onKeyEvent(KeyEvent); reply 1 = handled. */
    final class Listener extends Binder {
        Listener() { attachInterface(null, ILISTENER); }

        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws android.os.RemoteException {
            if (code != 2) return super.onTransact(code, data, reply, flags);
            data.enforceInterface(ILISTENER);
            final KeyEvent ev = data.readInt() != 0 ? KeyEvent.CREATOR.createFromParcel(data) : null;
            boolean mine = ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP;
            if (mine) App.MAIN.post(new Runnable() { @Override public void run() { key(ev); } });
            if (reply != null) { reply.writeNoException(); reply.writeInt(mine ? 1 : 0); }
            return true;
        }
    }

    private final Runnable hold = new Runnable() {
        @Override public void run() {
            held = true;
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            try {   // the press raised the volume one step: a hold is for the sound, so put it back
                if (before >= 0 && am.getStreamVolume(AudioManager.STREAM_MUSIC) > before)
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, before, 0);
            } catch (Throwable ignored) { }
            int cur = Cfg.sound(app), next = ORDER[0];
            for (int i = 0; i < ORDER.length; i++) if (ORDER[i] == cur) { next = ORDER[(i + 1) % ORDER.length]; break; }
            Cfg.put(app, "sound", next);
            try { AudioTuner.apply(app); } catch (Throwable t) { Log.e(Ui.TAG, "volume key: sound " + t); }
            Log.e(Ui.TAG, "volume key: held, sound " + AudioTuner.name(next));
            SongToast.show(app, "Sound: " + AudioTuner.name(next), null, null);
        }
    };

    private void key(KeyEvent ev) {
        AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        if (ev.getAction() == KeyEvent.ACTION_DOWN) {
            if (ev.getRepeatCount() > 0) return;                     // a hold is the sound, not more volume
            Log.e(Ui.TAG, "volume key: press (device " + ev.getDeviceId() + ", source 0x" + Integer.toHexString(ev.getSource())
                + ", scan " + ev.getScanCode() + ", flags 0x" + Integer.toHexString(ev.getFlags()) + ")");
            held = false;
            try {
                before = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                am.adjustSuggestedStreamVolume(AudioManager.ADJUST_RAISE, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI);
            } catch (Throwable t) { Log.e(Ui.TAG, "volume key: raise " + t); }
            App.MAIN.removeCallbacks(hold);
            App.MAIN.postDelayed(hold, HOLD_MS);
        } else if (ev.getAction() == KeyEvent.ACTION_UP) {
            App.MAIN.removeCallbacks(hold);
            long pressed = ev.getEventTime() - ev.getDownTime();
            Log.e(Ui.TAG, "volume key: up after " + pressed + " ms" + (held ? " (sound changed)" : ""));
        }
    }
}
