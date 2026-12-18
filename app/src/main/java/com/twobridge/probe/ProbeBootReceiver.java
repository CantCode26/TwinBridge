package com.twobridge.probe;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Best-effort restart after reboot or an in-place app update. */
public final class ProbeBootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        if (!ProbeGuardService.preferences(context)
                .getBoolean(ProbeGuardService.KEY_USER_STOPPED, false)) {
            ProbeGuardService.start(context);
        }
    }
}
