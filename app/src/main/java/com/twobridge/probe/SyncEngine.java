package com.twobridge.probe;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.provider.Telephony;
import android.service.notification.StatusBarNotification;
import android.telecom.TelecomManager;
import android.text.TextUtils;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * v2 prototype transport: app-layer AES-GCM encryption over a public ntfy topic.
 * The public service only sees a derived topic and ciphertext.
 */
public final class SyncEngine {
    static final String PREFS = "sync_runtime";
    static final String KEY_PAIR_CODE = "pair_code";
    static final String KEY_PAIRED_AT = "paired_at";
    static final String KEY_RELAY_STATE = "relay_state";
    static final String KEY_RELAY_DETAIL = "relay_detail";
    static final String KEY_RELAY_UPDATED_AT = "relay_updated_at";
    static final String KEY_LAST_SEND_STATE = "last_send_state";
    static final String KEY_LAST_SEND_DETAIL = "last_send_detail";
    static final String KEY_LAST_SEND_AT = "last_send_at";
    static final String KEY_SENT_COUNT = "sent_count";
    static final String KEY_RECEIVED_COUNT = "received_count";
    static final String KEY_LAST_RECEIVED_ACTION = "last_received_action";
    static final String KEY_LAST_RECEIVED_APP = "last_received_app";
    static final String KEY_LAST_RECEIVED_TITLE = "last_received_title";
    static final String KEY_LAST_RECEIVED_BODY = "last_received_body";
    static final String KEY_LAST_RECEIVED_ORIGIN = "last_received_origin";
    static final String KEY_LAST_RECEIVED_AT = "last_received_at";
    static final String KEY_LAST_NTFY_ID = "last_ntfy_id";
    static final String KEY_RELAY_URL = "relay_url";
    static final String KEY_CUSTOM_DEVICE_NAME = "custom_device_name";
    static final String KEY_RESEND_REQUESTED_AT = "resend_requested_at";
    static final String KEY_RESEND_HANDLED_AT = "resend_handled_at";
    static final String KEY_RESEND_COUNT = "resend_count";

    private static final String DEFAULT_BASE_URL = "https://ntfy.sh";
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int CODE_LENGTH = 16;
    private static final int KDF_ITERATIONS = 120_000;
    private static final String MIRROR_CHANNEL = "sync_mirror";
    private static final String SEEN_IDS = "seen_event_ids";
    private static final String DEVICE_ID = "local_device_id";
    private static final Object CACHE_LOCK = new Object();
    private static final Object SEEN_LOCK = new Object();
    private static final SecureRandom RANDOM = new SecureRandom();

    private static Context appContext;
    private static ExecutorService publisher;
    private static volatile boolean subscriberStarted;
    private static volatile HttpURLConnection activeSubscription;
    private static volatile String cachedCode;
    private static volatile String cachedTopic;
    private static volatile SecretKey cachedKey;

    static final class Config {
        final String code;
        final String topic;
        final SecretKey key;
        final String baseUrl;

        Config(String code, String topic, SecretKey key, String baseUrl) {
            this.code = code;
            this.topic = topic;
            this.key = key;
            this.baseUrl = baseUrl;
        }
    }

    private SyncEngine() {
    }

    static Context init(Context context) {
        synchronized (CACHE_LOCK) {
            if (appContext == null) {
                appContext = context.getApplicationContext();
            }
            if (publisher == null) {
                publisher = Executors.newSingleThreadExecutor();
            }
            return appContext;
        }
    }

    static void ensureStarted(Context context) {
        Context app = init(context);
        synchronized (CACHE_LOCK) {
            if (subscriberStarted) {
                return;
            }
            subscriberStarted = true;
            Thread thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    subscribeLoop();
                }
            }, "TwinBridge-NtfySubscriber");
            thread.setDaemon(true);
            thread.start();
        }
    }

    static void restart(Context context) {
        Context app = init(context);
        clearConfigCache();
        HttpURLConnection connection = activeSubscription;
        if (connection != null) {
            try {
                connection.disconnect();
            } catch (Throwable ignored) {
                // The reader thread will reconnect using the new configuration.
            }
        }
        setRelayState(app, "准备连接", "配对配置已更新");
        ensureStarted(app);
    }

    static String generatePairCode() {
        StringBuilder compact = new StringBuilder(CODE_LENGTH);
        for (int index = 0; index < CODE_LENGTH; index++) {
            compact.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return formatCode(compact.toString());
    }

    static String formatCode(String compactCode) {
        String normalized = normalizeCode(compactCode);
        StringBuilder formatted = new StringBuilder();
        for (int index = 0; index < normalized.length(); index++) {
            if (index > 0 && index % 4 == 0) {
                formatted.append('-');
            }
            formatted.append(normalized.charAt(index));
        }
        return formatted.toString();
    }

    static String normalizeCode(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("-", "")
                .replace(" ", "")
                .replace("\n", "")
                .replace("\r", "")
                .replace("\t", "")
                .toUpperCase(Locale.ROOT);
    }

    static boolean isValidCode(String raw) {
        String normalized = normalizeCode(raw);
        if (normalized.length() != CODE_LENGTH) {
            return false;
        }
        for (int index = 0; index < normalized.length(); index++) {
            if (ALPHABET.indexOf(normalized.charAt(index)) < 0) {
                return false;
            }
        }
        return true;
    }

    static boolean savePairCode(Context context, String rawCode) {
        String normalized = normalizeCode(rawCode);
        if (!isValidCode(normalized)) {
            return false;
        }
        Context app = init(context);
        String previousCode = preferences(app).getString(KEY_PAIR_CODE, "");
        SharedPreferences.Editor editor = preferences(app).edit()
                .putString(KEY_PAIR_CODE, normalized)
                .putLong(KEY_PAIRED_AT, System.currentTimeMillis());
        if (!normalized.equals(previousCode)) {
            editor.remove(KEY_LAST_NTFY_ID);
        }
        editor.apply();
        restart(app);
        return true;
    }

    static String getStoredCode(Context context) {
        return normalizeCode(preferences(init(context)).getString(KEY_PAIR_CODE, ""));
    }

    static String getRelayUrl(Context context) {
        String value = preferences(init(context)).getString(KEY_RELAY_URL, DEFAULT_BASE_URL);
        return TextUtils.isEmpty(value) ? DEFAULT_BASE_URL : value;
    }

    static boolean saveRelayUrl(Context context, String rawUrl) {
        String value = rawUrl == null ? "" : rawUrl.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        try {
            URL parsed = new URL(value);
            String protocol = parsed.getProtocol();
            if (!"https".equalsIgnoreCase(protocol) || TextUtils.isEmpty(parsed.getHost())) {
                return false;
            }
        } catch (Throwable ignored) {
            return false;
        }
        Context app = init(context);
        SharedPreferences preferences = preferences(app);
        String previous = preferences.getString(KEY_RELAY_URL, DEFAULT_BASE_URL);
        SharedPreferences.Editor editor = preferences.edit().putString(KEY_RELAY_URL, value);
        if (!value.equals(previous)) {
            editor.remove(KEY_LAST_NTFY_ID);
        }
        editor.apply();
        restart(app);
        return true;
    }

    static String getDeviceLabel(Context context) {
        String customName = preferences(init(context)).getString(KEY_CUSTOM_DEVICE_NAME, "");
        if (!TextUtils.isEmpty(customName)) {
            return customName;
        }
        return getDefaultDeviceLabel();
    }

    static String getDefaultDeviceLabel() {
        String manufacturer = safe(Build.MANUFACTURER).toUpperCase(Locale.ROOT);
        String brand = safe(Build.BRAND).toUpperCase(Locale.ROOT);
        if (manufacturer.contains("HONOR") || brand.contains("HONOR")) {
            return "HONOR";
        }
        if (manufacturer.contains("XIAOMI") || manufacturer.contains("REDMI")
                || brand.contains("XIAOMI") || brand.contains("REDMI")) {
            return "REDMI";
        }
        return manufacturer;
    }

    static String saveDeviceName(Context context, String rawName) {
        String cleaned = sanitizeDeviceName(rawName);
        Context app = init(context);
        SharedPreferences.Editor editor = preferences(app).edit();
        if (TextUtils.isEmpty(cleaned)) {
            editor.remove(KEY_CUSTOM_DEVICE_NAME);
        } else {
            editor.putString(KEY_CUSTOM_DEVICE_NAME, cleaned);
        }
        editor.apply();
        return getDeviceLabel(app);
    }

    static String sanitizeDeviceName(String rawName) {
        if (rawName == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        boolean previousSpace = false;
        int characters = 0;
        for (int offset = 0; offset < rawName.length(); ) {
            int codePoint = rawName.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (Character.isISOControl(codePoint) || Character.isWhitespace(codePoint)) {
                if (!previousSpace && builder.length() > 0) {
                    builder.append(' ');
                    previousSpace = true;
                }
                continue;
            }
            if (characters >= 24) {
                break;
            }
            builder.appendCodePoint(codePoint);
            characters++;
            previousSpace = false;
        }
        return builder.toString().trim();
    }

    static String getDeviceId(Context context) {
        SharedPreferences preferences = preferences(init(context));
        String id = preferences.getString(DEVICE_ID, "");
        if (TextUtils.isEmpty(id)) {
            id = UUID.randomUUID().toString();
            preferences.edit().putString(DEVICE_ID, id).apply();
        }
        return id;
    }

    static void publishLatestCaptureAsync(Context context) {
        final Context app = init(context);
        final Config config = loadConfig(app);
        if (config == null) {
            return;
        }
        SharedPreferences capture = app.getSharedPreferences(ProbeNotificationListener.PREFS, Context.MODE_PRIVATE);
        long capturedAt = capture.getLong(ProbeNotificationListener.KEY_CAPTURE_TIME, 0L);
        if (capturedAt == 0L) {
            return;
        }
        try {
            int slot = capture.getInt(ProbeNotificationListener.KEY_CAPTURE_SLOT, 0);
            String packageName = capture.getString(ProbeNotificationListener.KEY_CAPTURE_PACKAGE, "");
            String appName = capture.getString(ProbeNotificationListener.KEY_CAPTURE_LABEL, "未知应用");
            String kind = capture.getString(ProbeNotificationListener.KEY_CAPTURE_KIND, "message");
            String title = limit(capture.getString(ProbeNotificationListener.KEY_CAPTURE_TITLE, ""), 100);
            String body = limit(capture.getString(ProbeNotificationListener.KEY_CAPTURE_BODY, ""), 500);
            if (NotificationNoiseFilter.isNoiseStored(app, packageName, appName, title, body, kind)) {
                return;
            }
            long postTime = capture.getLong(
                    ProbeNotificationListener.KEY_CAPTURE_SOURCE_POST_TIME, capturedAt);
            JSONObject event = baseEvent(app, "notify", slot);
            event.put("pkg", packageName);
            event.put("app", appName);
            event.put("kind", kind);
            event.put("title", title);
            event.put("body", body);
            event.put("source_ts", capturedAt);
            event.put("dedupe", dedupeKey("notify", packageName, slot, postTime));
            enqueuePublish(app, config, event, "最近捕获的通知");
        } catch (Throwable error) {
            setSendResult(app, false, shortError(error));
        }
    }

    static void publishTestAsync(Context context) {
        final Context app = init(context);
        final Config config = loadConfig(app);
        if (config == null) {
            setSendResult(app, false, "尚未设置配对码");
            return;
        }
        try {
            JSONObject event = baseEvent(app, "notify", RANDOM.nextInt() & 0x7FFFFFFF);
            event.put("pkg", "com.twobridge.test");
            event.put("app", "双桥测试");
            event.put("kind", "message");
            event.put("title", "端到端加密测试");
            event.put("body", "这是一条端到端加密通知测试");
            event.put("source_ts", System.currentTimeMillis());
            enqueuePublish(app, config, event, "测试消息");
        } catch (Throwable error) {
            setSendResult(app, false, shortError(error));
        }
    }

    static void publishDismissAsync(Context context, int slot, String packageName,
                                    String appName, String kind) {
        final Context app = init(context);
        final Config config = loadConfig(app);
        if (config == null) {
            return;
        }
        try {
            JSONObject event = baseEvent(app, "dismiss", slot);
            event.put("pkg", packageName == null ? "" : packageName);
            event.put("app", appName == null ? "通知" : appName);
            event.put("kind", kind == null ? "dismiss" : kind);
            enqueuePublish(app, config, event, "通知撤回");
        } catch (Throwable error) {
            setSendResult(app, false, shortError(error));
        }
    }

    static void publishRescannedNotificationAsync(Context context, String packageName, String appName,
                                                  String kind, String title, String body,
                                                  String notificationKey, long postTime) {
        final Context app = init(context);
        final Config config = loadConfig(app);
        if (config == null) {
            return;
        }
        try {
            int slot = slotForKey(notificationKey);
            JSONObject event = baseEvent(app, "notify", slot);
            event.put("pkg", packageName);
            event.put("app", appName);
            event.put("kind", kind);
            event.put("title", limit(title, 100));
            event.put("body", limit(body, 500));
            event.put("source_ts", postTime > 0L ? postTime : System.currentTimeMillis());
            event.put("dedupe", dedupeKey("notify", packageName, slot, postTime));
            enqueuePublish(app, config, event, "重新发送未读通知");
        } catch (Throwable error) {
            setSendResult(app, false, shortError(error));
        }
    }

    static void requestResendAsync(Context context) {
        final Context app = init(context);
        final Config config = loadConfig(app);
        if (config == null) {
            return;
        }
        try {
            JSONObject event = baseEvent(app, "resend_request", 0);
            enqueuePublish(app, config, event, "请求另一端重发未读通知");
            preferences(app).edit()
                    .putLong(KEY_RESEND_REQUESTED_AT, System.currentTimeMillis())
                    .apply();
        } catch (Throwable error) {
            setSendResult(app, false, shortError(error));
        }
    }

    static void recordResendResult(Context context, int count) {
        preferences(context).edit()
                .putInt(KEY_RESEND_COUNT, count)
                .putLong(KEY_RESEND_HANDLED_AT, System.currentTimeMillis())
                .apply();
    }

    static boolean shouldSyncNotification(Context context, StatusBarNotification sbn) {
        if (sbn == null || context.getPackageName().equals(sbn.getPackageName())) {
            return false;
        }
        Notification notification = sbn.getNotification();
        if (notification == null) {
            return false;
        }
        if (NotificationNoiseFilter.isNoise(context, sbn)) {
            return false;
        }
        // Group summaries duplicate child notifications and often contain only a count.
        if ((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
            return false;
        }

        String packageName = sbn.getPackageName();
        if ("com.tencent.mm".equals(packageName) || "com.tencent.mobileqq".equals(packageName)) {
            return true;
        }

        // Incoming-call notifications are normally tagged with CATEGORY_CALL by
        // the OEM dialer/InCallUI. This works without READ_PHONE_STATE or call-log access.
        if (Notification.CATEGORY_CALL.equals(notification.category)) {
            return true;
        }

        try {
            String defaultSmsPackage = Telephony.Sms.getDefaultSmsPackage(context);
            if (!TextUtils.isEmpty(defaultSmsPackage) && defaultSmsPackage.equals(packageName)) {
                return true;
            }
        } catch (Throwable ignored) {
            // Continue with the remaining policy checks.
        }

        try {
            TelecomManager telecomManager = (TelecomManager) context.getSystemService(Context.TELECOM_SERVICE);
            String defaultDialer = telecomManager == null ? null : telecomManager.getDefaultDialerPackage();
            if (!TextUtils.isEmpty(defaultDialer) && defaultDialer.equals(packageName)
                    && Notification.CATEGORY_CALL.equals(notification.category)) {
                return true;
            }
        } catch (Throwable ignored) {
            // CATEGORY_CALL above is the primary cross-OEM signal.
        }
        return false;
    }

    static String classifyNotification(Context context, StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null) {
            return "message";
        }
        Notification notification = sbn.getNotification();
        if (Notification.CATEGORY_CALL.equals(notification.category)) {
            return "call";
        }
        try {
            String defaultSmsPackage = Telephony.Sms.getDefaultSmsPackage(context);
            if (!TextUtils.isEmpty(defaultSmsPackage) && defaultSmsPackage.equals(sbn.getPackageName())) {
                return "sms";
            }
        } catch (Throwable ignored) {
            // Treat unknown packages as ordinary messages.
        }
        return "message";
    }

    static int slotForKey(String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((key == null ? "" : key).getBytes(StandardCharsets.UTF_8));
            int value = ((digest[0] & 0xFF) << 24)
                    | ((digest[1] & 0xFF) << 16)
                    | ((digest[2] & 0xFF) << 8)
                    | (digest[3] & 0xFF);
            return value == 0 ? 1 : value;
        } catch (Throwable ignored) {
            return 1;
        }
    }

    private static String dedupeKey(String type, String packageName, int slot, long postTime) {
        return type + "|" + packageName + "|" + slot + "|" + postTime;
    }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static JSONObject baseEvent(Context context, String type, int slot) throws Exception {
        JSONObject event = new JSONObject();
        event.put("v", 1);
        event.put("id", UUID.randomUUID().toString());
        event.put("origin", getDeviceId(context));
        event.put("origin_name", getDeviceLabel(context));
        event.put("type", type);
        event.put("slot", slot);
        event.put("ts", System.currentTimeMillis());
        return event;
    }

    private static void enqueuePublish(final Context app, final Config config,
                                       final JSONObject event, final String description) {
        init(app);
        setSendResult(app, true, "正在发送：" + description);
        publisher.execute(new Runnable() {
            @Override
            public void run() {
                publishBlocking(app, config, event, description);
            }
        });
    }

    private static void publishBlocking(Context app, Config config, JSONObject event, String description) {
        HttpURLConnection connection = null;
        try {
            byte[] plain = event.toString().getBytes(StandardCharsets.UTF_8);
            String ciphertext = encrypt(config.key, plain);
            URL url = new URL(config.baseUrl + "/" + config.topic);
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(15_000);
            connection.setReadTimeout(20_000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
            byte[] body = ciphertext.getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(body.length);
            OutputStream output = connection.getOutputStream();
            output.write(body);
            output.close();

            int responseCode = connection.getResponseCode();
            if (responseCode < 200 || responseCode >= 300) {
                String detail = readLimited(connection.getErrorStream(), 300);
                throw new IllegalStateException("HTTP " + responseCode + (TextUtils.isEmpty(detail) ? "" : " " + detail));
            }
            readLimited(connection.getInputStream(), 500);

            SharedPreferences preferences = preferences(app);
            preferences.edit()
                    .putString(KEY_LAST_SEND_STATE, "发送成功")
                    .putString(KEY_LAST_SEND_DETAIL, description)
                    .putLong(KEY_LAST_SEND_AT, System.currentTimeMillis())
                    .putInt(KEY_SENT_COUNT, preferences.getInt(KEY_SENT_COUNT, 0) + 1)
                    .apply();
        } catch (Throwable error) {
            setSendResult(app, false, shortError(error));
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static void subscribeLoop() {
        while (true) {
            Context app = appContext;
            if (app == null) {
                sleepQuietly(1000L);
                continue;
            }
            Config config = loadConfig(app);
            if (config == null) {
                setRelayState(app, "未配对", "请在两台手机上设置相同配对码");
                sleepQuietly(2000L);
                continue;
            }

            HttpURLConnection connection = null;
            try {
                String lastMessageId = preferences(app).getString(KEY_LAST_NTFY_ID, "");
                String streamUrl = config.baseUrl + "/" + config.topic + "/json";
                if (!TextUtils.isEmpty(lastMessageId)) {
                    streamUrl += "?since=" + Uri.encode(lastMessageId);
                }
                URL url = new URL(streamUrl);
                connection = (HttpURLConnection) url.openConnection();
                activeSubscription = connection;
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(15_000);
                connection.setReadTimeout(90_000);
                connection.setRequestProperty("Accept", "application/x-ndjson");
                connection.setRequestProperty("Cache-Control", "no-cache");
                int responseCode = connection.getResponseCode();
                if (responseCode != 200) {
                    String detail = readLimited(connection.getErrorStream(), 300);
                    throw new IllegalStateException("HTTP " + responseCode + (TextUtils.isEmpty(detail) ? "" : " " + detail));
                }

                setRelayState(app, "已连接", "正在监听加密主题");
                BufferedReader reader = new BufferedReader(new InputStreamReader(
                        connection.getInputStream(), StandardCharsets.UTF_8));
                String line;
                while ((line = reader.readLine()) != null) {
                    processStreamLine(app, config, line);
                }
                setRelayState(app, "连接已结束", "准备自动重连");
            } catch (Throwable error) {
                if (activeSubscription == connection || activeSubscription == null) {
                    setRelayState(app, "连接异常", shortError(error));
                }
            } finally {
                if (activeSubscription == connection) {
                    activeSubscription = null;
                }
                if (connection != null) {
                    connection.disconnect();
                }
            }
            sleepQuietly(3000L);
        }
    }

    private static void processStreamLine(Context app, Config config, String line) {
        if (TextUtils.isEmpty(line)) {
            return;
        }
        try {
            JSONObject envelope = new JSONObject(line);
            String event = envelope.optString("event", "");
            if (!TextUtils.isEmpty(event) && !"message".equals(event)) {
                return;
            }
            String message = envelope.optString("message", "");
            if (TextUtils.isEmpty(message)) {
                return;
            }
            String ntfyId = envelope.optString("id", "");
            if (!TextUtils.isEmpty(ntfyId)) {
                preferences(app).edit().putString(KEY_LAST_NTFY_ID, ntfyId).apply();
            }

            String plaintext = decrypt(config.key, message);
            JSONObject payload = new JSONObject(plaintext);
            String origin = payload.optString("origin", "");
            if (TextUtils.isEmpty(origin) || origin.equals(getDeviceId(app))) {
                return;
            }
            String eventId = payload.optString("id", "");
            String dedupe = payload.optString("dedupe", "");
            String seenId = TextUtils.isEmpty(dedupe) ? eventId : dedupe;
            if (TextUtils.isEmpty(seenId) || isSeen(app, origin, seenId)) {
                return;
            }
            handleIncomingEvent(app, payload);
        } catch (Throwable ignored) {
            // Foreign topic noise or an event encrypted with a previous pairing code.
        }
    }

    private static void handleIncomingEvent(Context app, JSONObject payload) {
        String type = payload.optString("type", "");
        String eventId = payload.optString("id", "");
        int slot = payload.optInt("slot", 0);
        long now = System.currentTimeMillis();
        long sourceTs = payload.optLong("ts", now);
        if ("resend_request".equals(type)) {
            ProbeNotificationListener.resendActiveNotificationsAsync(app);
            return;
        }
        if ("dismiss".equals(type)) {
            String packageName = payload.optString("pkg", "");
            String appName = payload.optString("app", "通知");
            NotificationManager manager = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.cancel(mirrorNotificationId(slot));
            }
            MessageHistoryStore.addReceivedDismiss(app, eventId, slot, packageName, appName, sourceTs, now);
            preferences(app).edit()
                    .putString(KEY_LAST_RECEIVED_ACTION, "对方撤回了一条通知")
                    .putString(KEY_LAST_RECEIVED_APP, appName)
                    .putLong(KEY_LAST_RECEIVED_AT, now)
                    .apply();
            return;
        }
        if (!"notify".equals(type)) {
            return;
        }

        String appName = payload.optString("app", "未知应用");
        String packageName = payload.optString("pkg", "");
        String title = payload.optString("title", "");
        String body = payload.optString("body", "");
        String originName = payload.optString("origin_name", "另一台手机");
        String kind = payload.optString("kind", "message");
        long sourceTime = payload.optLong("source_ts", sourceTs);
        if (NotificationNoiseFilter.isNoiseStored(app, packageName, appName, title, body, kind)) {
            return;
        }
        try {
            showMirrorNotification(app, slot, appName, title, body, kind);
        } catch (Throwable error) {
            // The inbox record below still preserves the received event.
        }
        MessageHistoryStore.addReceivedNotify(app, eventId, slot, packageName, appName, kind,
                title, body, sourceTime, now);

        SharedPreferences preferences = preferences(app);
        preferences.edit()
                .putInt(KEY_RECEIVED_COUNT, preferences.getInt(KEY_RECEIVED_COUNT, 0) + 1)
                .putString(KEY_LAST_RECEIVED_ACTION, "收到同步通知")
                .putString(KEY_LAST_RECEIVED_APP, appName)
                .putString(KEY_LAST_RECEIVED_TITLE, title)
                .putString(KEY_LAST_RECEIVED_BODY, body)
                .putString(KEY_LAST_RECEIVED_ORIGIN, originName)
                .putLong(KEY_LAST_RECEIVED_AT, now)
                .apply();
    }

    private static void showMirrorNotification(Context app, int slot,
                                               String appName, String title, String body, String kind) {
        NotificationManager manager = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(MIRROR_CHANNEL) == null) {
            NotificationChannel channel = new NotificationChannel(
                    MIRROR_CHANNEL, "另一台手机的通知", NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("显示从另一台手机同步过来的通知");
            manager.createNotificationChannel(channel);
        }

        Intent openIntent = new Intent(app, ProbeActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            pendingFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent contentIntent = PendingIntent.getActivity(app, 0, openIntent, pendingFlags);
        String content = TextUtils.isEmpty(title) ? body : title + "\n" + body;

        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(app, MIRROR_CHANNEL)
                : new Notification.Builder(app);
        builder.setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(appName)
                .setContentText(TextUtils.isEmpty(title) ? body : title + "：" + body)
                .setStyle(new Notification.BigTextStyle().bigText(content))
                .setContentIntent(contentIntent)
                .setCategory("call".equals(kind) ? Notification.CATEGORY_CALL : Notification.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setWhen(System.currentTimeMillis())
                .setShowWhen(true);
        manager.notify(mirrorNotificationId(slot), builder.build());
    }

    private static boolean isSeen(Context app, String origin, String eventId) {
        String key = origin + ":" + eventId;
        synchronized (SEEN_LOCK) {
            SharedPreferences preferences = preferences(app);
            JSONArray array;
            try {
                array = new JSONArray(preferences.getString(SEEN_IDS, "[]"));
            } catch (Throwable ignored) {
                array = new JSONArray();
            }
            for (int index = 0; index < array.length(); index++) {
                if (key.equals(array.optString(index))) {
                    return true;
                }
            }
            JSONArray updated = new JSONArray();
            int start = Math.max(0, array.length() - 99);
            for (int index = start; index < array.length(); index++) {
                updated.put(array.optString(index));
            }
            updated.put(key);
            preferences.edit().putString(SEEN_IDS, updated.toString()).apply();
            return false;
        }
    }

    private static Config loadConfig(Context context) {
        String code = normalizeCode(preferences(context).getString(KEY_PAIR_CODE, ""));
        if (!isValidCode(code)) {
            return null;
        }
        String relayUrl = preferences(context).getString(KEY_RELAY_URL, DEFAULT_BASE_URL);
        if (TextUtils.isEmpty(relayUrl)) {
            relayUrl = DEFAULT_BASE_URL;
        }
        String cacheKey = code + "@" + relayUrl;
        if (cacheKey.equals(cachedCode) && !TextUtils.isEmpty(cachedTopic) && cachedKey != null) {
            return new Config(code, cachedTopic, cachedKey, relayUrl);
        }
        synchronized (CACHE_LOCK) {
            if (cacheKey.equals(cachedCode) && !TextUtils.isEmpty(cachedTopic) && cachedKey != null) {
                return new Config(code, cachedTopic, cachedKey, relayUrl);
            }
            try {
                byte[] topicDigest = MessageDigest.getInstance("SHA-256")
                        .digest(("twobridge-topic-v1:" + code).getBytes(StandardCharsets.UTF_8));
                String topic = toHex(topicDigest).substring(0, 32);
                byte[] salt = MessageDigest.getInstance("SHA-256")
                        .digest(("twobridge-salt-v1:" + code).getBytes(StandardCharsets.UTF_8));
                byte[] keyBytes = pbkdf2HmacSha256(code, salt, KDF_ITERATIONS, 32);
                SecretKey key = new SecretKeySpec(keyBytes, "AES");
                cachedCode = cacheKey;
                cachedTopic = topic;
                cachedKey = key;
                return new Config(code, topic, key, relayUrl);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static void clearConfigCache() {
        synchronized (CACHE_LOCK) {
            cachedCode = null;
            cachedTopic = null;
            cachedKey = null;
        }
    }

    /**
     * RFC 2898 PBKDF2-HMAC-SHA256 using only Mac, which is available on every
     * supported Android version. Pairing codes are ASCII, so JCE and this
     * implementation derive identical bytes on Android 6 through Android 16+.
     */
    private static byte[] pbkdf2HmacSha256(String password, byte[] salt,
                                           int iterations, int keyLengthBytes) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(password.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        int hashLength = mac.getMacLength();
        int blocks = (keyLengthBytes + hashLength - 1) / hashLength;
        byte[] result = new byte[blocks * hashLength];
        for (int block = 1; block <= blocks; block++) {
            byte[] blockSalt = new byte[salt.length + 4];
            System.arraycopy(salt, 0, blockSalt, 0, salt.length);
            blockSalt[salt.length] = (byte) (block >>> 24);
            blockSalt[salt.length + 1] = (byte) (block >>> 16);
            blockSalt[salt.length + 2] = (byte) (block >>> 8);
            blockSalt[salt.length + 3] = (byte) block;

            byte[] u = mac.doFinal(blockSalt);
            byte[] t = u.clone();
            for (int iteration = 1; iteration < iterations; iteration++) {
                u = mac.doFinal(u);
                for (int index = 0; index < t.length; index++) {
                    t[index] ^= u[index];
                }
            }
            System.arraycopy(t, 0, result, (block - 1) * hashLength, hashLength);
        }
        if (result.length == keyLengthBytes) {
            return result;
        }
        byte[] truncated = new byte[keyLengthBytes];
        System.arraycopy(result, 0, truncated, 0, keyLengthBytes);
        return truncated;
    }

    private static String encrypt(SecretKey key, byte[] plaintext) throws Exception {
        byte[] iv = new byte[12];
        RANDOM.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
        byte[] ciphertext = cipher.doFinal(plaintext);
        ByteArrayOutputStream output = new ByteArrayOutputStream(3 + iv.length + ciphertext.length);
        output.write('T');
        output.write('B');
        output.write('1');
        output.write(iv);
        output.write(ciphertext);
        return Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP);
    }

    private static String decrypt(SecretKey key, String encoded) throws Exception {
        byte[] envelope = Base64.decode(encoded, Base64.DEFAULT);
        if (envelope.length < 3 + 12 + 16 || envelope[0] != 'T' || envelope[1] != 'B' || envelope[2] != '1') {
            throw new IllegalArgumentException("unknown envelope");
        }
        byte[] iv = new byte[12];
        System.arraycopy(envelope, 3, iv, 0, iv.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        byte[] plaintext = cipher.doFinal(envelope, 3 + iv.length, envelope.length - 3 - iv.length);
        return new String(plaintext, StandardCharsets.UTF_8);
    }

    private static int mirrorNotificationId(int slot) {
        return 100_000 + (slot & 0x0FFFFFFF);
    }

    private static void setRelayState(Context context, String state, String detail) {
        preferences(context).edit()
                .putString(KEY_RELAY_STATE, state)
                .putString(KEY_RELAY_DETAIL, detail)
                .putLong(KEY_RELAY_UPDATED_AT, System.currentTimeMillis())
                .apply();
    }

    private static void setSendResult(Context context, boolean sending, String detail) {
        preferences(context).edit()
                .putString(KEY_LAST_SEND_STATE, sending ? "正在发送" : "发送失败")
                .putString(KEY_LAST_SEND_DETAIL, detail)
                .putLong(KEY_LAST_SEND_AT, System.currentTimeMillis())
                .apply();
    }

    private static String readLimited(InputStream input, int maximumBytes) {
        if (input == null) {
            return "";
        }
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int total = 0;
            int read;
            while (total < maximumBytes && (read = input.read(buffer, 0, Math.min(buffer.length, maximumBytes - total))) >= 0) {
                output.write(buffer, 0, read);
                total += read;
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8).trim();
        } catch (Throwable ignored) {
            return "";
        } finally {
            try {
                input.close();
            } catch (Throwable ignored) {
                // Nothing else to close.
            }
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            builder.append(String.format(Locale.ROOT, "%02x", value & 0xFF));
        }
        return builder.toString();
    }

    private static String limit(String value, int maximumCharacters) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.length() <= maximumCharacters) {
            return trimmed;
        }
        return trimmed.substring(0, maximumCharacters) + "…";
    }

    private static String shortError(Throwable error) {
        String message = error.getMessage();
        String value = error.getClass().getSimpleName() + (TextUtils.isEmpty(message) ? "" : ": " + message);
        return limit(value, 180);
    }

    private static String safe(String value) {
        return TextUtils.isEmpty(value) ? "Android" : value;
    }

    private static void sleepQuietly(long milliseconds) {
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
