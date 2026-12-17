package pk.civicplay;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.media.session.MediaController;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

/**
 * Takes the steering-wheel Source button over from the car's own software, so a press only ever
 * means YouTube Music: no Bluetooth/iPod/radio screen flashing up, no pause. CivicPlay registers for
 * the Source key with the head unit's car service (the same interface Voice Key uses) and tells it
 * the press was handled, so it goes no further. One press opens and plays YouTube Music; a second
 * within 350 ms pauses it. Only the Source key is touched; the voice button stays with Voice Key.
 *
 * Settings > Source button switches it off: presses then pass through untouched, as before.
 */
final class CarSource implements ServiceConnection {
    static final String ICAR = "bw.car.ICar", IINPUT = "bw.car.input.ICarInput", ILISTENER = "bw.car.input.ICarInputListener";
    static final int KEYCODE_CAR_MODE = 1043;   // the Source button
    static final int PRIORITY_HIGH = 3;
    static final long DOUBLE_MS = 350;

    private static CarSource I;
    private final Context app;
    private final Listener listener = new Listener();
    private long lastUpAt;
    private boolean bound;

    private CarSource(Context c) { app = c.getApplicationContext(); }

    static void start(Context c) {
        if (I == null) I = new CarSource(c);
        I.bind();
    }

    private void bind() {
        if (bound) return;
        try {
            Intent i = new Intent(ICAR).setComponent(new ComponentName("com.bw.car", "com.bw.car.CarService"));
            bound = app.bindService(i, this, Context.BIND_AUTO_CREATE);
            Log.e(Ui.TAG, "source takeover: bind car service -> " + bound);
        } catch (Throwable t) { Log.e(Ui.TAG, "source takeover bind: " + t); }
    }

    @Override public void onServiceConnected(ComponentName n, IBinder car) {
        try {
            Parcel d = Parcel.obtain(), r = Parcel.obtain();
            d.writeInterfaceToken(ICAR); d.writeString("car_input");
            car.transact(2, d, r, 0); r.readException();                 // ICar.getCarService("car_input")
            IBinder input = r.readStrongBinder();
            d.recycle(); r.recycle();
            if (input == null) { Log.e(Ui.TAG, "source takeover: no car_input"); return; }
            d = Parcel.obtain(); r = Parcel.obtain();
            d.writeInterfaceToken(IINPUT);
            d.writeStrongBinder(listener);
            d.writeIntArray(new int[]{KEYCODE_CAR_MODE});
            int prio = Cfg.sourcePriority(app);
            d.writeIntArray(new int[]{prio});
            input.transact(2, d, r, 0); r.readException();               // ICarInput.registerInputListener
            d.recycle(); r.recycle();
            Log.e(Ui.TAG, "source takeover: registered for the Source key at priority " + prio);
        } catch (Throwable t) { Log.e(Ui.TAG, "source takeover register: " + t); }
    }

    @Override public void onServiceDisconnected(ComponentName n) {
        Log.e(Ui.TAG, "source takeover: car service gone");
        bound = false;
        App.MAIN.postDelayed(new Runnable() { @Override public void run() { bind(); } }, 3000);
    }

    /** bw.car.input.ICarInputListener: transaction 2 is onKeyEvent(KeyEvent). */
    final class Listener extends Binder {
        Listener() { attachInterface(null, ILISTENER); }

        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws android.os.RemoteException {
            if (code != 2) return super.onTransact(code, data, reply, flags);
            data.enforceInterface(ILISTENER);
            KeyEvent ev = data.readInt() != 0 ? KeyEvent.CREATOR.createFromParcel(data) : null;
            boolean mine = ev != null && ev.getKeyCode() == KEYCODE_CAR_MODE && Cfg.sourceTakeover(app) == 1;
            if (mine && ev.getAction() == KeyEvent.ACTION_UP) {
                App.MAIN.post(new Runnable() { @Override public void run() { pressed(); } });
            }
            if (reply != null) { reply.writeNoException(); reply.writeInt(mine ? 1 : 0); }   // 1: handled, go no further
            return true;
        }
    }

    private void pressed() {
        long now = SystemClock.elapsedRealtime();
        boolean second = now - lastUpAt < DOUBLE_MS;
        lastUpAt = second ? 0 : now;
        MediaController m = Media.get(app).find(SourceButton.YT_MUSIC);
        if (second) {                                             // two presses: pause
            Log.e(Ui.TAG, "source takeover: double press, pause");
            ReverseCamera.userPaused();
            if (m != null) try { m.getTransportControls().pause(); } catch (Throwable ignored) { }
            return;
        }
        Log.e(Ui.TAG, "source takeover: press, YouTube Music");
        try {
            Intent i = app.getPackageManager().getLaunchIntentForPackage(SourceButton.YT_MUSIC);
            if (i != null) app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
        } catch (Throwable t) { Log.e(Ui.TAG, "source takeover open: " + t); }
        if (m != null) try { m.getTransportControls().play(); } catch (Throwable ignored) { }
    }
}
