package pk.civicplay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Gets the app started again when the car comes on, in case the firmware killed it while the car was
 * off. Starting is all it takes: App starts the dua's watch, which sees the sleep and plays the dua.
 */
public class DuaWake extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        Dua.watch(c);
    }
}
