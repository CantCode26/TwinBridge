package com.twobridge.probe;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.app.Person;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * Diagnostic listener. It keeps only the most recent third-party notification
 * in this app's private preferences for local display; nothing leaves the phone.
 */
public final class ProbeNotificationListener extends NotificationListenerService {
    static final String PREFS = "notification_listener_probe";
    static final String KEY_CONNECTED = "connected";
    static final String KEY_POSTED_COUNT = "posted_count";
    static final String KEY_REMOVED_COUNT = "removed_count";
    static final String KEY_LAST_ACTION = "last_action";
    static final String KEY_LAST_PACKAGE = "last_package";
    static final String KEY_LAST_TIME = "last_time";
    static final String KEY_CAPTURE_PACKAGE = "capture_package";
    static final String KEY_CAPTURE_LABEL = "capture_label";
    static final String KEY_CAPTURE_TIME = "capture_time";
    static final String KEY_CAPTURE_SOURCE_POST_TIME = "capture_source_post_time";
    static final String KEY_CAPTURE_SLOT = "capture_slot";
    static final String KEY_CAPTURE_KIND = "capture_kind";
    static final String KEY_CAPTURE_TITLE = "capture_title";
    static final String KEY_CAPTURE_BODY = "capture_body";
    static final String KEY_CAPTURE_DETAILS = "capture_details";
    static final String KEY_LISTENER_HEARTBEAT = "listener_heartbeat";
    static final String KEY_LISTENER_CONNECTED_AT = "listener_connected_at";
    static final String KEY_LISTENER_DISCONNECTED_AT = "listener_disconnected_at";
    static final String KEY_LISTENER_START_COUNT = "listener_start_count";
    static final String KEY_RECOVERED_COUNT = "recovered_count";
    static final String KEY_REBIND_REQUEST_COUNT = "rebind_request_count";
    static final String KEY_REBIND_REQUEST_AT = "rebind_request_at";
    static final String KEY_REBIND_REASON = "rebind_reason";
    static final String KEY_REBIND_ERROR = "rebind_error";

    private static final long HEARTBEAT_INTERVAL_MS = 10_000L;
    private static volatile ProbeNotificationListener activeInstance;
    private final Handler heartbeatHandler = new Handler(Looper.getMainLooper());
    private final Runnable heartbeatRunnable = new Runnable() {
        @Override
        public void run() {
            recordHeartbeat();
            heartbeatHandler.postDelayed(this, HEARTBEAT_INTERVAL_MS);
        }
    };

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        activeInstance = this;
        long now = System.currentTimeMillis();
        SharedPreferences preferences = preferences();
        preferences.edit()
                .putBoolean(KEY_CONNECTED, true)
                .putLong(KEY_LISTENER_HEARTBEAT, now)
                .putLong(KEY_LISTENER_CONNECTED_AT, now)
                .putInt(KEY_LISTENER_START_COUNT, preferences.getInt(KEY_LISTENER_START_COUNT, 0) + 1)
                .commit();
        heartbeatHandler.removeCallbacks(heartbeatRunnable);
        heartbeatHandler.postDelayed(heartbeatRunnable, HEARTBEAT_INTERVAL_MS);
        recoverLatestActiveNotification();
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        if (activeInstance == this) {
            activeInstance = null;
        }
        heartbeatHandler.removeCallbacks(heartbeatRunnable);
        preferences().edit()
                .putBoolean(KEY_CONNECTED, false)
                .putLong(KEY_LISTENER_HEARTBEAT, 0L)
                .putLong(KEY_LISTENER_DISCONNECTED_AT, System.currentTimeMillis())
                .commit();
        heartbeatHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                requestRebindIfStale(getApplicationContext(), "监听服务报告断开");
            }
        }, 1500L);
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn, RankingMap rankingMap) {
        if (sbn == null) {
            return;
        }

        SharedPreferences preferences = preferences();
        long now = System.currentTimeMillis();
        SharedPreferences.Editor editor = preferences.edit()
                .putInt(KEY_POSTED_COUNT, preferences.getInt(KEY_POSTED_COUNT, 0) + 1)
                .putString(KEY_LAST_ACTION, "通知出现")
                .putString(KEY_LAST_PACKAGE, sbn.getPackageName())
                .putLong(KEY_LAST_TIME, now)
                .putLong(KEY_LISTENER_HEARTBEAT, now);

        // Our own test notification proves callbacks work, but must not replace
        // the most recent third-party notification shown on the diagnostic page.
        boolean thirdParty = !getPackageName().equals(sbn.getPackageName());
        if (thirdParty && !NotificationNoiseFilter.isNoise(getApplicationContext(), sbn)) {
            captureInto(editor, sbn, now);
            editor.apply();
            SharedPreferences captured = preferences();
            String capturedTitle = captured.getString(KEY_CAPTURE_TITLE, "");
            String capturedBody = captured.getString(KEY_CAPTURE_BODY, "");
            if (SyncEngine.isRecallNotification(sbn.getPackageName(), capturedTitle, capturedBody)) {
                MessageHistoryStore.addLocalRecall(
                        getApplicationContext(),
                        null,
                        captured.getInt(KEY_CAPTURE_SLOT, 0),
                        captured.getString(KEY_CAPTURE_PACKAGE, sbn.getPackageName()),
                        captured.getString(KEY_CAPTURE_LABEL, "通知"),
                        now);
            } else {
                MessageHistoryStore.addLocal(
                        getApplicationContext(),
                        captured.getInt(KEY_CAPTURE_SLOT, 0),
                        captured.getString(KEY_CAPTURE_PACKAGE, sbn.getPackageName()),
                        captured.getString(KEY_CAPTURE_LABEL, "未知应用"),
                        captured.getString(KEY_CAPTURE_KIND, "message"),
                        capturedTitle,
                        capturedBody,
                        now);
            }
            if (SyncEngine.shouldSyncNotification(getApplicationContext(), sbn)) {
                SyncEngine.publishLatestCaptureAsync(getApplicationContext());
            }
        } else {
            editor.apply();
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn == null) {
            return;
        }
        SharedPreferences preferences = preferences();
        preferences.edit()
                .putInt(KEY_REMOVED_COUNT, preferences.getInt(KEY_REMOVED_COUNT, 0) + 1)
                .putString(KEY_LAST_ACTION, "通知移除")
                .putString(KEY_LAST_PACKAGE, sbn.getPackageName())
                .putLong(KEY_LAST_TIME, System.currentTimeMillis())
                .putLong(KEY_LISTENER_HEARTBEAT, System.currentTimeMillis())
                .apply();
        if (SyncEngine.shouldSyncNotification(getApplicationContext(), sbn)) {
            String label = appLabel(sbn.getPackageName());
            String kind = SyncEngine.classifyNotification(getApplicationContext(), sbn);
            SyncEngine.publishDismissAsync(
                    getApplicationContext(),
                    SyncEngine.slotForKey(sbn.getKey()),
                    sbn.getPackageName(),
                    label,
                    kind);
        }
    }

    static void resendActiveNotificationsAsync(Context context, String requestId) {
        final Context app = context.getApplicationContext();
        final String finalRequestId = requestId == null ? "" : requestId;
        final ProbeNotificationListener listener = activeInstance;
        if (listener == null) {
            SyncEngine.recordResendResult(app, 0);
            SyncEngine.publishResendResultAsync(app, finalRequestId, 0);
            return;
        }
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                listener.resendActiveNotifications(app, finalRequestId);
            }
        });
    }

    private void resendActiveNotifications(Context app, String requestId) {
        List<SyncEngine.RescanItem> items = new ArrayList<>();
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active != null) {
                for (StatusBarNotification sbn : active) {
                    if (sbn == null || getPackageName().equals(sbn.getPackageName())
                            || NotificationNoiseFilter.isNoise(app, sbn)
                            || !SyncEngine.shouldSyncNotification(app, sbn)) {
                        continue;
                    }
                    Notification notification = sbn.getNotification();
                    Bundle extras = notification == null ? null : notification.extras;
                    String title = limit(charSequence(extras, Notification.EXTRA_TITLE), 300);
                    String body = limit(extractBody(extras), 1200);
                    if (title.length() == 0) {
                        title = "（未提供标题）";
                    }
                    if (body.length() == 0) {
                        body = "（未提供正文或系统隐藏了正文）";
                    }
                    items.add(new SyncEngine.RescanItem(
                            sbn.getPackageName(),
                            appLabel(sbn.getPackageName()),
                            SyncEngine.classifyNotification(app, sbn),
                            title,
                            body,
                            sbn.getKey(),
                            sbn.getPostTime()));
                }
            }
        } catch (Throwable ignored) {
            // A bind race should not crash the listener service.
        }
        SyncEngine.publishRescannedBatchAsync(app, items);
        SyncEngine.recordResendResult(app, items.size());
        SyncEngine.publishResendResultAsync(app, requestId, items.size());
    }

    private void recordHeartbeat() {
        preferences().edit()
                .putBoolean(KEY_CONNECTED, true)
                .putLong(KEY_LISTENER_HEARTBEAT, System.currentTimeMillis())
                .apply();
    }

    private void recoverLatestActiveNotification() {
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active == null || active.length == 0) {
                return;
            }
            StatusBarNotification latest = null;
            for (StatusBarNotification candidate : active) {
                if (candidate == null || getPackageName().equals(candidate.getPackageName())) {
                    continue;
                }
                if (NotificationNoiseFilter.isNoise(getApplicationContext(), candidate)) {
                    continue;
                }
                if (latest == null || candidate.getPostTime() > latest.getPostTime()) {
                    latest = candidate;
                }
            }
            if (latest == null) {
                return;
            }

            SharedPreferences preferences = preferences();
            if (latest.getPostTime() <= preferences.getLong(KEY_CAPTURE_SOURCE_POST_TIME, 0L)) {
                return;
            }
            SharedPreferences.Editor editor = preferences.edit();
            captureInto(editor, latest, System.currentTimeMillis());
            editor.putInt(KEY_RECOVERED_COUNT, preferences.getInt(KEY_RECOVERED_COUNT, 0) + 1);
            editor.apply();
            SharedPreferences captured = preferences();
            String recoveredTitle = captured.getString(KEY_CAPTURE_TITLE, "");
            String recoveredBody = captured.getString(KEY_CAPTURE_BODY, "");
            if (SyncEngine.isRecallNotification(latest.getPackageName(), recoveredTitle, recoveredBody)) {
                MessageHistoryStore.addLocalRecall(
                        getApplicationContext(),
                        null,
                        captured.getInt(KEY_CAPTURE_SLOT, 0),
                        captured.getString(KEY_CAPTURE_PACKAGE, latest.getPackageName()),
                        captured.getString(KEY_CAPTURE_LABEL, "通知"),
                        System.currentTimeMillis());
            } else {
                MessageHistoryStore.addLocal(
                        getApplicationContext(),
                        captured.getInt(KEY_CAPTURE_SLOT, 0),
                        captured.getString(KEY_CAPTURE_PACKAGE, latest.getPackageName()),
                        captured.getString(KEY_CAPTURE_LABEL, "未知应用"),
                        captured.getString(KEY_CAPTURE_KIND, "message"),
                        recoveredTitle,
                        recoveredBody,
                        System.currentTimeMillis());
            }
        } catch (Throwable ignored) {
            // Recovery is best-effort; live callbacks remain the primary path.
        }
    }

    private void captureInto(SharedPreferences.Editor editor, StatusBarNotification sbn, long capturedAt) {
        Notification notification = sbn.getNotification();
        Bundle extras = notification == null ? null : notification.extras;
        String title = limit(charSequence(extras, Notification.EXTRA_TITLE), 300);
        String body = limit(extractBody(extras), 1200);
        editor.putString(KEY_CAPTURE_PACKAGE, sbn.getPackageName())
                .putString(KEY_CAPTURE_LABEL, appLabel(sbn.getPackageName()))
                .putLong(KEY_CAPTURE_TIME, capturedAt)
                .putLong(KEY_CAPTURE_SOURCE_POST_TIME, sbn.getPostTime())
                .putInt(KEY_CAPTURE_SLOT, SyncEngine.slotForKey(sbn.getKey()))
                .putString(KEY_CAPTURE_KIND, SyncEngine.classifyNotification(getApplicationContext(), sbn))
                .putString(KEY_CAPTURE_TITLE, title.length() == 0 ? "（未提供标题）" : title)
                .putString(KEY_CAPTURE_BODY, body.length() == 0 ? "（未提供正文或系统隐藏了正文）" : body)
                .putString(KEY_CAPTURE_DETAILS, describe(notification, sbn));
    }

    /**
     * Requests a system rebind only while the listener heartbeat is stale.
     * Returns true when a request was actually made.
     */
    static boolean requestRebindIfStale(Context context, String reason) {
        if (Build.VERSION.SDK_INT < 27) {
            return false;
        }
        try {
            NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            ComponentName component = new ComponentName(context, ProbeNotificationListener.class);
            if (manager == null || !manager.isNotificationListenerAccessGranted(component)) {
                return false;
            }

            SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            long now = System.currentTimeMillis();
            long heartbeat = preferences.getLong(KEY_LISTENER_HEARTBEAT, 0L);
            boolean heartFresh = preferences.getBoolean(KEY_CONNECTED, false)
                    && heartbeat > 0L
                    && now - heartbeat < 25_000L;
            if (heartFresh) {
                return false;
            }
            long lastRequest = preferences.getLong(KEY_REBIND_REQUEST_AT, 0L);
            if (now - lastRequest < 20_000L) {
                return false;
            }

            SharedPreferences.Editor editor = preferences.edit()
                    .putInt(KEY_REBIND_REQUEST_COUNT, preferences.getInt(KEY_REBIND_REQUEST_COUNT, 0) + 1)
                    .putLong(KEY_REBIND_REQUEST_AT, now)
                    .putString(KEY_REBIND_REASON, reason)
                    .remove(KEY_REBIND_ERROR);
            editor.apply();
            NotificationListenerService.requestRebind(component);
            return true;
        } catch (Throwable error) {
            SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            preferences.edit()
                    .putString(KEY_REBIND_ERROR, error.getClass().getSimpleName() + ": " + error.getMessage())
                    .apply();
            return false;
        }
    }

    private String extractBody(Bundle extras) {
        if (extras == null) {
            return "";
        }

        String messages = extractMessages(extras);
        if (messages.length() > 0) {
            return messages;
        }

        String bigText = charSequence(extras, Notification.EXTRA_BIG_TEXT);
        if (bigText.length() > 0) {
            return bigText;
        }

        String text = charSequence(extras, Notification.EXTRA_TEXT);
        if (text.length() > 0) {
            return text;
        }

        CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (lines != null && lines.length > 0) {
            StringBuilder builder = new StringBuilder();
            for (CharSequence line : lines) {
                if (!TextUtils.isEmpty(line)) {
                    if (builder.length() > 0) {
                        builder.append('\n');
                    }
                    builder.append(line);
                }
            }
            return builder.toString();
        }
        return "";
    }

    private String extractMessages(Bundle extras) {
        Parcelable[] rawMessages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (rawMessages == null || rawMessages.length == 0) {
            return "";
        }

        StringBuilder builder = new StringBuilder();
        int included = 0;
        int start = Math.max(0, rawMessages.length - 4);
        for (int index = start; index < rawMessages.length; index++) {
            if (!(rawMessages[index] instanceof Bundle)) {
                continue;
            }
            Bundle message = (Bundle) rawMessages[index];
            CharSequence text = message.getCharSequence("text");
            if (TextUtils.isEmpty(text)) {
                continue;
            }

            CharSequence sender = message.getCharSequence("sender");
            if (TextUtils.isEmpty(sender) && Build.VERSION.SDK_INT >= 28) {
                Object personObject = message.get("sender_person");
                if (personObject instanceof Person) {
                    sender = ((Person) personObject).getName();
                }
            }

            if (builder.length() > 0) {
                builder.append('\n');
            }
            if (!TextUtils.isEmpty(sender)) {
                builder.append(sender).append("：");
            }
            builder.append(text);
            included++;
        }
        return included == 0 ? "" : builder.toString();
    }

    private String describe(Notification notification, StatusBarNotification sbn) {
        if (notification == null) {
            return "系统未提供 Notification 对象";
        }
        StringBuilder details = new StringBuilder();
        details.append("类别：").append(notification.category == null ? "未设置" : notification.category);
        details.append("；可清除：").append(sbn.isClearable() ? "是" : "否");
        details.append("；分组摘要：")
                .append((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0 ? "是" : "否");
        details.append("；常驻通知：")
                .append((notification.flags & Notification.FLAG_ONGOING_EVENT) != 0 ? "是" : "否");
        details.append("；动作按钮：")
                .append(notification.actions == null ? 0 : notification.actions.length)
                .append(" 个");
        details.append("\n通知键：").append(limit(sbn.getKey(), 160));
        return details.toString();
    }

    private String appLabel(String packageName) {
        try {
            PackageManager manager = getPackageManager();
            ApplicationInfo info = manager.getApplicationInfo(packageName, 0);
            CharSequence label = manager.getApplicationLabel(info);
            return TextUtils.isEmpty(label) ? packageName : label.toString();
        } catch (Throwable ignored) {
            return packageName;
        }
    }

    private static String charSequence(Bundle extras, String key) {
        if (extras == null) {
            return "";
        }
        CharSequence value = extras.getCharSequence(key);
        return value == null ? "" : value.toString();
    }

    private static String limit(String value, int maximumLength) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.length() <= maximumLength) {
            return trimmed;
        }
        return trimmed.substring(0, maximumLength) + "…（已截断）";
    }

    private SharedPreferences preferences() {
        return getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
