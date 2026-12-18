package com.twobridge.probe;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;

/** Periodic one-shot watchdog that restarts the guard and rebinds a stale listener. */
public final class ProbeWatchdogReceiver extends BroadcastReceiver {
    private static final String ACTION_WATCHDOG = "com.twobridge.probe.action.WATCHDOG";
    private static final int REQUEST_CODE = 7200;
    private static final long INTERVAL_MS = 60_000L;

    static void schedule(Context context) {
        try {
            AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (alarmManager == null) {
                return;
            }
            PendingIntent operation = pendingIntent(context, PendingIntent.FLAG_UPDATE_CURRENT);
            if (Build.VERSION.SDK_INT >= 23) {
                alarmManager.setAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        SystemClock.elapsedRealtime() + INTERVAL_MS,
                        operation);
            } else {
                alarmManager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        SystemClock.elapsedRealtime() + INTERVAL_MS, operation);
            }
        } catch (Throwable ignored) {
            // Other recovery paths remain available when alarms are restricted.
        }
    }

    static void cancel(Context context) {
        try {
            AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (alarmManager == null) {
                return;
            }
            PendingIntent operation = pendingIntent(context, PendingIntent.FLAG_NO_CREATE);
            if (operation != null) {
                alarmManager.cancel(operation);
                operation.cancel();
            }
        } catch (Throwable ignored) {
            // No pending watchdog alarm to cancel.
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        boolean userStopped = ProbeGuardService.preferences(context)
                .getBoolean(ProbeGuardService.KEY_USER_STOPPED, false);
        if (userStopped) {
            return;
        }

        try {
            ProbeGuardService.start(context);
        } catch (Throwable ignored) {
            // A later alarm or system callback may be allowed to restart the guard.
        }
        ProbeNotificationListener.requestRebindIfStale(context, "定时看门狗");
        schedule(context);
    }

    private static PendingIntent pendingIntent(Context context, int baseFlags) {
        int flags = baseFlags;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        Intent intent = new Intent(context, ProbeWatchdogReceiver.class).setAction(ACTION_WATCHDOG);
        return PendingIntent.getBroadcast(context, REQUEST_CODE, intent, flags);
    }
}
