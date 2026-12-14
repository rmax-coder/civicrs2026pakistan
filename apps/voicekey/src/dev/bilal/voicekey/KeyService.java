package dev.bilal.voicekey;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.util.Log;
import android.view.KeyEvent;

/**
 * Asks the head unit's car service (com.bw.car) to deliver the steering-wheel voice key to this app,
 * the same way the vendor voice app registers for it, and opens the camera when it is pressed.
 * Talks to the service's binder interfaces directly (bw.car.ICar, bw.car.input.ICarInput).
 */
public class KeyService extends Service implements ServiceConnection {
    static final String TAG = "VoiceKey";
    static final int KEYCODE_CAR_VR = 1050;
    static final int KEYCODE_CAR_MODE = 1043;   // steering-wheel Source button
    static final int PRIORITY_HIGH = 3;
    static final String ICAR = "bw.car.ICar", IINPUT = "bw.car.input.ICarInput", ILISTENER = "bw.car.input.ICarInputListener";

    private final Handler h = new Handler(Looper.getMainLooper());
    private Listener listener;

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("vk", "Voice key", NotificationManager.IMPORTANCE_MIN));
        startForeground(7, new Notification.Builder(this, "vk").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Voice key opens camera").build());
        listener = new Listener(this);
        bind();
        restoreHelpers();
        Log.e(TAG, "usb: " + UsbMode.state(this));
        diag("service start");
        registerReceiver(new Attach(this), new android.content.IntentFilter(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED));
        watchSoon("boot", 60000);
    }

    /** The firmware's shutdown force-stop clears our accessibility setting and stops the CarPlay watcher. */
    void restoreHelpers() {
        try {
            String me = getPackageName() + "/" + FrontTap.class.getName();
            android.content.ContentResolver cr = getContentResolver();
            String cur = android.provider.Settings.Secure.getString(cr, "enabled_accessibility_services");
            if (cur == null || !cur.contains(me)) {
                android.provider.Settings.Secure.putString(cr, "enabled_accessibility_services", cur == null || cur.isEmpty() ? me : cur + ":" + me);
                android.provider.Settings.Secure.putInt(cr, "accessibility_enabled", 1);
                Log.e(TAG, "front-tap helper re-enabled");
            }
        } catch (Exception e) { Log.e(TAG, "cannot re-enable helper (grant WRITE_SECURE_SETTINGS)", e); }
        // Wake the CarPlay watcher late. If it runs before the system has started the CarPlay service
        // itself, the service comes up on demand in a state that never starts a session.
        h.postDelayed(new WakeCarPlay(this), CARPLAY_WAKE_DELAY_MS);
    }

    static final long CARPLAY_WAKE_DELAY_MS = 45000;

    void wakeCarPlay() {
        try {   // explicit broadcast reaches a stopped app; its boot receiver starts the CarPlay watcher
            sendBroadcast(new Intent("dev.bilal.voicekey.WAKE").setComponent(new ComponentName("app.carplayscreen", "app.carplayscreen.Watcher$Boot"))
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES | Intent.FLAG_RECEIVER_FOREGROUND));
            Log.e(TAG, "carplay watcher woken");
        } catch (Exception e) { Log.e(TAG, "carplay wake failed", e); }
    }

    void bind() {
        Intent i = new Intent(ICAR).setComponent(new ComponentName("com.bw.car", "com.bw.car.CarService"));
        boolean ok = bindService(i, this, Context.BIND_AUTO_CREATE);
        Log.e(TAG, "bind car service -> " + ok);
    }

    volatile IBinder carBinder;

    @Override public void onServiceConnected(ComponentName n, IBinder car) {
        carBinder = car;
        try {
            Parcel d = Parcel.obtain(), r = Parcel.obtain();
            d.writeInterfaceToken(ICAR); d.writeString("car_input");
            car.transact(2, d, r, 0); r.readException();          // ICar.getCarService
            IBinder input = r.readStrongBinder();
            d.recycle(); r.recycle();
            if (input == null) { Log.e(TAG, "no car_input service"); return; }
            d = Parcel.obtain(); r = Parcel.obtain();
            d.writeInterfaceToken(IINPUT);
            d.writeStrongBinder(listener);
            d.writeIntArray(new int[]{KEYCODE_CAR_VR, KEYCODE_CAR_MODE});
            d.writeIntArray(new int[]{PRIORITY_HIGH, PRIORITY_HIGH});
            input.transact(2, d, r, 0); r.readException();         // ICarInput.registerInputListener
            d.recycle(); r.recycle();
            Log.e(TAG, "registered for voice key and source key");
        } catch (Exception e) { Log.e(TAG, "register failed", e); }
    }

    @Override public void onServiceDisconnected(ComponentName n) { Log.e(TAG, "car service gone"); }

    static final long MULTI_PRESS_GAP_MS = 350;
    volatile int presses;
    private Fire fire;

    static final long LONG_PRESS_MS = 600;
    private Hold hold;
    volatile boolean held, isDown;

    // ---- Screen on/off through ICarSetting (numbers read from this firmware's bw.car client library) ----
    static final int TRANSACTION_SET_SCREEN_ON = 14;   // ICarSetting.setScreenOn(boolean)
    static final int TRANSACTION_IS_SCREEN_ON = 43;    // ICarSetting.isScreenOn()
    /** Screen state read at key-down: the firmware wakes the screen on any key a few ms later. */
    volatile boolean screenWasOn = true;

    IBinder carSetting() throws android.os.RemoteException {
        IBinder car = carBinder;
        if (car == null) return null;
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(ICAR); d.writeString("car_setting");
            car.transact(2, d, r, 0); r.readException();
            return r.readStrongBinder();
        } finally { d.recycle(); r.recycle(); }
    }

    boolean isScreenOn() {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            IBinder s = carSetting();
            if (s == null) return true;
            d.writeInterfaceToken(ISETTING);
            s.transact(TRANSACTION_IS_SCREEN_ON, d, r, 0); r.readException();
            return r.readInt() != 0;
        } catch (Exception e) { Log.e(TAG, "isScreenOn failed", e); return true; }
        finally { d.recycle(); r.recycle(); }
    }

    void setScreenOn(boolean on) {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            IBinder s = carSetting();
            if (s == null) { Log.e(TAG, "no car_setting service"); return; }
            d.writeInterfaceToken(ISETTING);
            d.writeInt(on ? 1 : 0);
            s.transact(TRANSACTION_SET_SCREEN_ON, d, r, 0); r.readException();
            Log.e(TAG, "screen -> " + (on ? "on" : "off"));
        } catch (Exception e) { Log.e(TAG, "setScreenOn failed", e); }
        finally { d.recycle(); r.recycle(); }
    }

    /** Single press: screen off if it was on when the key went down, otherwise back on. */
    void toggleScreen() {
        FrontTap.armedUntil = 0;
        setScreenOn(!screenWasOn);
    }

    void down() {
        if (isDown) return;                      // ignore key repeats
        screenWasOn = isScreenOn();
        isDown = true; held = false;
        if (hold == null) hold = new Hold(this);
        h.removeCallbacks(hold);
        h.postDelayed(hold, LONG_PRESS_MS);
    }

    void up() {
        isDown = false;
        if (hold != null) h.removeCallbacks(hold);
        if (held) { held = false; return; }      // the long press already fired
        press();
    }

    void onLongPress() {
        Log.e(TAG, "long press -> home");
        held = true; presses = 0; FrontTap.armedUntil = 0;
        if (fire != null) h.removeCallbacks(fire);
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) { Log.e(TAG, "home start failed", e); }
    }

    void press() {
        presses++;
        if (fire == null) fire = new Fire(this);
        h.removeCallbacks(fire);
        h.postDelayed(fire, MULTI_PRESS_GAP_MS);
    }

    void onDoublePress() {
        Log.e(TAG, "double press -> CarPlay");
        FrontTap.armedUntil = 0;
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(new ComponentName("app.carplayscreen", "app.carplayscreen.MainActivity"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) { Log.e(TAG, "carplay start failed", e); }
    }

    // CarPlay USB-mode repair was removed in 1.8: asking the vendor USB daemon to switch the port
    // (IUSBDService.switchToCarplay) crashed the kernel in usb_control_msg and rebooted the unit.
    // UsbMode now only reports state.

    static final String ISETTING = "bw.car.settings.ICarSetting";
    static final int TRANSACTION_REBOOT = 22;   // ICarSetting.reboot(int). 21 is factory reset: never change this number.
    // 0 = full unit restart (CarSettingManager.reboot), 1 = Android only (rebootOS). Use 0: after an Android-only
    // restart with CarPlay running, the phone is not detected until the cable is replugged; after a full one it is.
    static final int REBOOT_OS = 0;

    /**
     * Triple press: restart the unit through the vendor car service, the same call its own settings use.
     * This is the recovery for CarPlay when the USB port was not switched at boot: keep the phone plugged in.
     */
    volatile int rebootType = REBOOT_OS;

    void restartUnit(String why) {
        Log.e(TAG, "restart unit (" + why + "); " + UsbMode.state(this));
        diag("restart: " + why);
        FrontTap.armedUntil = 0;
        toast("Restarting head unit\u2026");
        try {
            IBinder car = carBinder;
            if (car == null) { Log.e(TAG, "car service not connected"); return; }
            Parcel d = Parcel.obtain(), r = Parcel.obtain();
            d.writeInterfaceToken(ICAR); d.writeString("car_setting");
            car.transact(2, d, r, 0); r.readException();
            IBinder setting = r.readStrongBinder();
            d.recycle(); r.recycle();
            if (setting == null) { Log.e(TAG, "no car_setting service"); return; }
            d = Parcel.obtain(); r = Parcel.obtain();
            d.writeInterfaceToken(ISETTING);
            d.writeInt(rebootType);
            setting.transact(TRANSACTION_REBOOT, d, r, 0); r.readException();
            d.recycle(); r.recycle();
            Log.e(TAG, "reboot requested");
        } catch (Exception e) { Log.e(TAG, "reboot failed", e); }
    }

    void toast(String t) { try { android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_LONG).show(); } catch (Exception e) { } }

    /** One line per event in a file adb can read: /sdcard/Android/data/dev.bilal.voicekey/files/carplay-diag.txt */
    void diag(String what) {
        try {
            java.io.File f = new java.io.File(getExternalFilesDir(null), "carplay-diag.txt");
            if (f.length() > 200000) f.delete();
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            w.write(new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(new java.util.Date())
                + " up=" + android.os.SystemClock.elapsedRealtime() / 1000 + "s " + what + " | " + UsbMode.state(this) + " " + CarPlay.describe() + "\n");
            w.close();
        } catch (Exception e) { }
    }

    // ---- CarPlay watchdog -----------------------------------------------------------------------
    // "Stuck" = an iPhone is attached as an ordinary USB device but the port never went into carplay mode.
    // A restart with the phone left plugged in has recovered that state every time. If CarPlay is already
    // up, a restart makes things worse (the phone must then be replugged), so we never restart in that case.
    static final long AUTO_RESTART_LOCKOUT_MS = 10 * 60 * 1000;
    private Watch watch;
    volatile int watchStep;

    boolean stuck() { return UsbMode.iphoneInHostMode(this) && !UsbMode.switched(); }

    void watchSoon(String why, long delayMs) {
        if (watch == null) watch = new Watch(this);
        watchStep = 0;
        h.removeCallbacks(watch);
        h.postDelayed(watch, delayMs);
        Log.e(TAG, "carplay watchdog armed (" + why + ")");
    }

    /** Off for firmware without the CarPlay service (e.g. V1.28 / Android 11): there the port never switches,
     *  so every iPhone plug-in would look "stuck" and the watchdog would restart the unit for nothing. */
    static final boolean CARPLAY_WATCHDOG = false;

    void watchStep() {
        if (!CARPLAY_WATCHDOG) return;
        if (!stuck()) { if (watchStep > 0) diag("recovered at step " + watchStep); return; }
        watchStep++;
        diag("stuck, step " + watchStep);
        Log.e(TAG, "carplay stuck, step " + watchStep + "; " + UsbMode.state(this) + " " + CarPlay.describe());
        if (watchStep == 1) {                       // give the firmware time, and use its own switch first
            if (!CarPlay.isEnabled()) Log.e(TAG, "CarplayManager.enable() -> " + CarPlay.enable());
            h.postDelayed(watch, 20000);
        } else if (watchStep == 2) {
            android.content.SharedPreferences p = getSharedPreferences("vk", 0);
            long now = System.currentTimeMillis(), last = p.getLong("autoRestart", 0);
            if (now - last < AUTO_RESTART_LOCKOUT_MS && now >= last) {
                toast("CarPlay did not connect. Triple-press the voice button to restart.");
                diag("stuck, auto restart locked out");
            } else {
                p.edit().putLong("autoRestart", now).commit();
                toast("CarPlay did not connect. Restarting to fix it…");
                h.postDelayed(new Restart(this, "auto: carplay stuck"), 2500);
            }
        }
    }

    /** Triple press: do the right thing for the state we are in. */
    void onTriplePress() {
        Log.e(TAG, "triple press; " + UsbMode.state(this));
        diag("triple press");
        if (UsbMode.switched()) { toast("CarPlay link is up. Opening CarPlay."); onDoublePress(); }
        else if (!CARPLAY_WATCHDOG) toast("CarPlay is not available on this firmware. Press 4 times to restart.");
        else if (UsbMode.iphoneInHostMode(this)) restartUnit("triple press: carplay stuck");
        else toast("No iPhone detected. Unplug and replug the cable. Press 4 times to restart anyway.");
    }

    void onVoiceKey() {
        Log.e(TAG, "voice key -> front camera");
        FrontTap.arm();
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(new ComponentName("com.bw.adas", "com.bw.adas.reverse.CameraActivity"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) { Log.e(TAG, "camera start failed", e); }
    }

    /** Four presses: the camera app on its default view, the reverse camera (FrontTap stays disarmed). */
    void onBackCamera() {
        Log.e(TAG, "four presses -> back camera");
        FrontTap.armedUntil = 0;
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(new ComponentName("com.bw.adas", "com.bw.adas.reverse.CameraActivity"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) { Log.e(TAG, "camera start failed", e); }
    }

    @Override public int onStartCommand(Intent i, int f, int id) {
        // debug: am broadcast -n dev.bilal.voicekey/.UsbMode --ei reboot 0|1
        if (i != null && i.hasExtra("reboot")) { rebootType = i.getIntExtra("reboot", REBOOT_OS) == 1 ? 1 : 0; restartUnit("debug type " + rebootType); rebootType = REBOOT_OS; }
        return START_STICKY;
    }
    @Override public IBinder onBind(Intent i) { return null; }

    /** bw.car.input.ICarInputListener: transaction 2 = onKeyEvent(KeyEvent). */
    static class Listener extends Binder {
        final KeyService s;
        Listener(KeyService s) { this.s = s; attachInterface(null, ILISTENER); }
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws android.os.RemoteException {
            if (code == 2) {
                data.enforceInterface(ILISTENER);
                KeyEvent ev = data.readInt() != 0 ? KeyEvent.CREATOR.createFromParcel(data) : null;
                if (reply != null) reply.writeNoException();
                Log.e(TAG, "key " + ev);
                if (ev != null && ev.getKeyCode() == KEYCODE_CAR_VR) {
                    if (ev.getAction() == KeyEvent.ACTION_DOWN) s.down(); else if (ev.getAction() == KeyEvent.ACTION_UP) s.up();
                } else if (ev != null && ev.getKeyCode() == KEYCODE_CAR_MODE && ev.getAction() == KeyEvent.ACTION_UP) {
                    s.h.post(new OpenApp(s, "com.google.android.apps.youtube.music"));
                }
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    }
    /** Counts presses; fires once no further press arrives within the gap. */
    static class Fire implements Runnable {
        final KeyService s; Fire(KeyService s) { this.s = s; }
        public void run() { int n = s.presses; s.presses = 0; if (n >= 4) s.onBackCamera(); else if (n == 3) new OpenApp(s, "com.google.android.apps.maps").run(); else if (n == 2) s.onVoiceKey(); else s.toggleScreen(); }
    }
    /** Fires while the key is still held down. */
    static class Hold implements Runnable {
        final KeyService s; Hold(KeyService s) { this.s = s; }
        public void run() { if (s.isDown) s.onLongPress(); }
    }
    /** Source button: open an app by package name (its launcher activity). */
    static class OpenApp implements Runnable {
        final KeyService s; final String pkg; OpenApp(KeyService s, String pkg) { this.s = s; this.pkg = pkg; }
        public void run() {
            Log.e(TAG, "open -> " + pkg);
            try {
                Intent i = s.getPackageManager().getLaunchIntentForPackage(pkg);
                if (i == null) { s.toast("App not installed: " + pkg); return; }
                s.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e) { Log.e(TAG, "open " + pkg + " failed", e); }
        }
    }
    static class WakeCarPlay implements Runnable {
        final KeyService s; WakeCarPlay(KeyService s) { this.s = s; }
        public void run() { s.wakeCarPlay(); }
    }
    static class Watch implements Runnable {
        final KeyService s; Watch(KeyService s) { this.s = s; }
        public void run() { s.watchStep(); }
    }
    static class Restart implements Runnable {
        final KeyService s; final String why; Restart(KeyService s, String why) { this.s = s; this.why = why; }
        public void run() { if (s.stuck()) s.restartUnit(why); }
    }
    /** An iPhone showing up as an ordinary USB device: check in a while whether CarPlay took the port. */
    static class Attach extends android.content.BroadcastReceiver {
        final KeyService s; Attach(KeyService s) { this.s = s; }
        @Override public void onReceive(android.content.Context c, Intent i) {
            android.hardware.usb.UsbDevice d = i.getParcelableExtra(android.hardware.usb.UsbManager.EXTRA_DEVICE);
            if (d != null && d.getVendorId() == UsbMode.APPLE_VENDOR) { s.diag("iphone attached in host mode"); s.watchSoon("attach", 25000); }
        }
    }
}
