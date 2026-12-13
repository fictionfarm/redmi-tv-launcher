package com.gathin.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Receives nothing. {@link ServiceRepair} switches it on and off: the package change makes Android's accessibility
 * manager read the installed services again after a boot that left it with none.
 */
public class RescanNudge extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
    }
}
