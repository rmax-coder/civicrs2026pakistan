package pk.civicplay;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

/**
 * The car's ignition (ACC) as the head unit's car service sees it, read four times a second.
 *
 * A short stop (car off for a few seconds) never reaches Android: the screen backlight goes dark but
 * there is no screen-off, no sleep and no broadcast. The car service still knows, through two vehicle
 * properties: the unit's own ACC wire (SYSTEM_LOCAL_ACC_STATUS, 1 = on) and the car's CAN bus
 * (SYSTEM_CAN_ACC_STATUS, non-zero = on, about 2 s quicker when switching on). The car counts as on
 * when either says so, and off when both do. Changes go to Dua on the main thread.
 *
 * bw.car.ICar transaction 2 is getCarService(name); "property" is bw.car.hardware.property.ICarProperty,
 * whose transaction 4 is getProperty(propId, areaId) returning a CarPropertyValue (or null).
 */
final class CarAcc implements ServiceConnection {
    static final String ICAR = "bw.car.ICar", IPROPERTY = "bw.car.hardware.property.ICarProperty";
    static final int LOCAL_ACC = 0x21400047, CAN_ACC = 0x21400054;
    static final long POLL_MS = 250;

    private static CarAcc I;
    private final Context app;
    private final Handler bg;
    private volatile IBinder property;
    private boolean bound;
    private int last = -1;          // -1 not known yet, 0 off, 1 on
    private int failures;

    private CarAcc(Context c) {
        app = c.getApplicationContext();
        HandlerThread t = new HandlerThread("car-acc");
        t.start();
        bg = new Handler(t.getLooper());
    }

    static void start(Context c) {
        if (I == null) I = new CarAcc(c);
        I.bind();
    }

    private void bind() {
        if (bound) return;
        try {
            Intent i = new Intent(ICAR).setComponent(new ComponentName("com.bw.car", "com.bw.car.CarService"));
            bound = app.bindService(i, this, Context.BIND_AUTO_CREATE);
            if (!bound) App.MAIN.postDelayed(new Runnable() { @Override public void run() { bind(); } }, 5000);
        } catch (Throwable t) { Log.e(Ui.TAG, "car acc bind: " + t); }
    }

    @Override public void onServiceConnected(ComponentName n, final IBinder car) {
        bg.post(new Runnable() {
            @Override public void run() {
                try {
                    Parcel d = Parcel.obtain(), r = Parcel.obtain();
                    d.writeInterfaceToken(ICAR); d.writeString("property");
                    car.transact(2, d, r, 0); r.readException();          // ICar.getCarService("property")
                    property = r.readStrongBinder();
                    d.recycle(); r.recycle();
                    Log.e(Ui.TAG, "car acc: " + (property != null ? "reading the ignition" : "no property service"));
                    bg.removeCallbacks(poll);
                    if (property != null) bg.post(poll);
                } catch (Throwable t) { Log.e(Ui.TAG, "car acc connect: " + t); }
            }
        });
    }

    @Override public void onServiceDisconnected(ComponentName n) {
        Log.e(Ui.TAG, "car acc: car service gone");
        property = null;
        bound = false;
        try { app.unbindService(this); } catch (Throwable ignored) { }
        App.MAIN.postDelayed(new Runnable() { @Override public void run() { bind(); } }, 3000);
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            IBinder p = property;
            if (p == null) return;
            int local = read(p, LOCAL_ACC), can = read(p, CAN_ACC);
            int now = local < 0 && can < 0 ? -1 : (local > 0 || can > 0) ? 1 : 0;
            if (now < 0) {
                if (++failures == 20) Log.e(Ui.TAG, "car acc: the ignition cannot be read");
            } else {
                failures = 0;
                if (now != last) {
                    final boolean on = now == 1, first = last < 0;
                    last = now;
                    final String detail = "wire " + local + ", CAN " + can;
                    App.MAIN.post(new Runnable() { @Override public void run() { Dua.accChanged(on, first, detail); } });
                }
            }
            bg.postDelayed(this, POLL_MS);
        }
    };

    /** The property's int value, or -1 when it cannot be read. */
    private static int read(IBinder p, int prop) {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(IPROPERTY);
            d.writeInt(prop);
            d.writeInt(0);                                           // global area
            p.transact(4, d, r, 0);
            r.readException();
            if (r.readInt() == 0) return -1;                         // null value
            r.readInt(); r.readInt();                                // property id, area id
            int status = r.readInt();
            r.readLong();                                            // timestamp
            String cls = r.readString();
            if (cls == null || !cls.equals(Integer.class.getName())) return -1;
            Object v = r.readValue(CarAcc.class.getClassLoader());
            if (status != 0 || !(v instanceof Integer)) return -1;   // 0: available
            return (Integer) v;
        } catch (Throwable t) {
            return -1;
        } finally {
            d.recycle();
            r.recycle();
        }
    }
}
