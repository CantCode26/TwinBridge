package com.twobridge.probe;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

/**
 * Persistent foreground guard used only to test whether Honor keeps the app's
 * notification listener process alive after the task is removed from Recents.
 */
public final class ProbeGuardService extends Service {
    static final String KEY_USER_STOPPED = "guard_user_stopped";
    static final String KEY_RUNNING = "guard_running";
    static final String KEY_HEARTBEAT = "guard_heartbeat";
    static final String KEY_START_COUNT = "guard_start_count";
    static final String KEY_TASK_REMOVED_AT = "guard_task_removed_at";
    static final String KEY_RESTART_COUNT = "guard_restart_count";

    private static final String CHANNEL_ID = "probe_guard";
    private static final int NOTIFICATION_ID = 7100;
    private static final long HEARTBEAT_INTERVAL_MS = 15_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable heartbeat = new Runnable() {
        @Override
        public void run() {
            recordHeartbeat();
            ProbeNotificationListener.requestRebindIfStale(
                    ProbeGuardService.this, "守护服务心跳检查");
            handler.postDelayed(this, HEARTBEAT_INTERVAL_MS);
        }
    };

    static void start(Context context) {
        SharedPreferences preferences = preferences(context);
        preferences.edit().putBoolean(KEY_USER_STOPPED, false).apply();
        Intent intent = new Intent(context, ProbeGuardService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
        ProbeWatchdogReceiver.schedule(context);
    }

    static void stopByUser(Context context) {
        preferences(context).edit().putBoolean(KEY_USER_STOPPED, true).apply();
        cancelRestart(context);
        ProbeWatchdogReceiver.cancel(context);
        context.stopService(new Intent(context, ProbeGuardService.class));
    }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(ProbeNotificationListener.PREFS, Context.MODE_PRIVATE);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureForeground();

        SharedPreferences preferences = preferences(this);
        preferences.edit()
                .putBoolean(KEY_RUNNING, true)
                .putLong(KEY_HEARTBEAT, System.currentTimeMillis())
                .putInt(KEY_START_COUNT, preferences.getInt(KEY_START_COUNT, 0) + 1)
                .apply();
        handler.removeCallbacks(heartbeat);
        handler.postDelayed(heartbeat, HEARTBEAT_INTERVAL_MS);
        ProbeWatchdogReceiver.schedule(this);
        ProbeNotificationListener.requestRebindIfStale(this, "守护服务创建");
        SyncEngine.ensureStarted(this);
        DirectTransferEngine.ensureStarted(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ensureForeground();
        if (preferences(this).getBoolean(KEY_USER_STOPPED, false)) {
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        recordHeartbeat();
        ProbeWatchdogReceiver.schedule(this);
        ProbeNotificationListener.requestRebindIfStale(this, "守护服务启动");
        SyncEngine.ensureStarted(this);
        DirectTransferEngine.ensureStarted(this);
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        preferences(this).edit()
                .putLong(KEY_TASK_REMOVED_AT, System.currentTimeMillis())
                .apply();
        scheduleRestart(this, 1500L);
        ProbeWatchdogReceiver.schedule(this);
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(heartbeat);
        SharedPreferences preferences = preferences(this);
        preferences.edit()
                .putBoolean(KEY_RUNNING, false)
                .putLong(KEY_HEARTBEAT, 0L)
                .apply();
        if (!preferences.getBoolean(KEY_USER_STOPPED, false)) {
            scheduleRestart(this, 1500L);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void ensureForeground() {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }

        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "双桥后台同步",
                    NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("保持通知监听和加密同步连接在后台运行");
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
        }

        Intent openIntent = new Intent(this, ProbeActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            pendingFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, openIntent, pendingFlags);

        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        Notification notification = builder
                .setSmallIcon(android.R.drawable.stat_notify_more)
                .setContentTitle("双桥同步运行中")
                .setContentText("保持通知监听与加密同步连接；点此打开应用")
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setShowWhen(false)
                .build();

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void recordHeartbeat() {
        preferences(this).edit()
                .putBoolean(KEY_RUNNING, true)
                .putLong(KEY_HEARTBEAT, System.currentTimeMillis())
                .apply();
    }

    private static void scheduleRestart(Context context, long delayMs) {
        try {
            AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (alarmManager == null) {
                return;
            }
            Intent intent = new Intent(context, ProbeGuardService.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent operation = Build.VERSION.SDK_INT >= 26
                    ? PendingIntent.getForegroundService(context, 7100, intent, flags)
                    : PendingIntent.getService(context, 7100, intent, flags);
            alarmManager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + delayMs, operation);
            SharedPreferences preferences = preferences(context);
            preferences.edit()
                    .putInt(KEY_RESTART_COUNT, preferences.getInt(KEY_RESTART_COUNT, 0) + 1)
                    .apply();
        } catch (Throwable ignored) {
            // The probe remains useful even if an OEM blocks background alarms.
        }
    }

    private static void cancelRestart(Context context) {
        try {
            AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (alarmManager == null) {
                return;
            }
            Intent intent = new Intent(context, ProbeGuardService.class);
            int flags = PendingIntent.FLAG_NO_CREATE;
            if (Build.VERSION.SDK_INT >= 23) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent operation = Build.VERSION.SDK_INT >= 26
                    ? PendingIntent.getForegroundService(context, 7100, intent, flags)
                    : PendingIntent.getService(context, 7100, intent, flags);
            if (operation != null) {
                alarmManager.cancel(operation);
                operation.cancel();
            }
        } catch (Throwable ignored) {
            // No pending alarm to cancel.
        }
    }
}
