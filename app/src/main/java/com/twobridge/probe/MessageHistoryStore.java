package com.twobridge.probe;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Persists the ten newest local-captured and remote-received notification events. */
public final class MessageHistoryStore {
    static final String KEY_LOCAL_HISTORY = "local_history_v1";
    static final String KEY_RECEIVED_HISTORY = "received_history_v1";
    // Enough raw history for 10 top-level cards, each expanding to 10 messages.
    private static final int MAX_ENTRIES = 100;
    private static final Object LOCK = new Object();

    static final class Entry {
        String id;
        String action;
        int slot;
        String packageName;
        String appName;
        String kind;
        String title;
        String body;
        long time;
        long receivedAt;

        boolean isDismiss() {
            return "recall".equals(action);
        }

        boolean isConversationMessage() {
            return !isDismiss()
                    && ("com.tencent.mm".equals(packageName) || "com.tencent.mobileqq".equals(packageName));
        }

        String conversationKey() {
            return packageName + ":" + slot;
        }
    }

    private MessageHistoryStore() {
    }

    static List<Entry> loadLocal(Context context) {
        synchronized (LOCK) {
            SharedPreferences preferences = context.getSharedPreferences(ProbeNotificationListener.PREFS, Context.MODE_PRIVATE);
            List<Entry> entries = load(preferences, KEY_LOCAL_HISTORY);
            boolean filtered = false;
            for (int index = entries.size() - 1; index >= 0; index--) {
                Entry entry = entries.get(index);
                if ("dismiss".equals(entry.action)
                        || NotificationNoiseFilter.isNoiseStored(context, entry.packageName,
                        entry.appName, entry.title, entry.body, entry.kind)) {
                    entries.remove(index);
                    filtered = true;
                }
            }
            if (filtered) {
                save(preferences, KEY_LOCAL_HISTORY, entries);
            }
            if (entries.isEmpty()) {
                Entry legacy = legacyLocal(preferences);
                if (legacy != null && !NotificationNoiseFilter.isNoiseStored(context,
                        legacy.packageName, legacy.appName, legacy.title, legacy.body, legacy.kind)) {
                    entries.add(legacy);
                    save(preferences, KEY_LOCAL_HISTORY, entries);
                }
            }
            return entries;
        }
    }

    static List<Entry> loadReceived(Context context) {
        synchronized (LOCK) {
            SharedPreferences preferences = context.getSharedPreferences(SyncEngine.PREFS, Context.MODE_PRIVATE);
            List<Entry> entries = load(preferences, KEY_RECEIVED_HISTORY);
            boolean filtered = false;
            for (int index = entries.size() - 1; index >= 0; index--) {
                if ("dismiss".equals(entries.get(index).action)) {
                    entries.remove(index);
                    filtered = true;
                }
            }
            if (filtered) {
                save(preferences, KEY_RECEIVED_HISTORY, entries);
            }
            if (entries.isEmpty()) {
                Entry legacy = legacyReceived(preferences);
                if (legacy != null) {
                    entries.add(legacy);
                    save(preferences, KEY_RECEIVED_HISTORY, entries);
                }
            }
            return entries;
        }
    }

    static void addLocal(Context context, int slot, String packageName, String appName,
                         String kind, String title, String body, long time) {
        synchronized (LOCK) {
            SharedPreferences preferences = context.getSharedPreferences(ProbeNotificationListener.PREFS, Context.MODE_PRIVATE);
            List<Entry> entries = load(preferences, KEY_LOCAL_HISTORY);
            Entry entry = new Entry();
            entry.id = UUID.randomUUID().toString();
            entry.action = "notify";
            entry.slot = slot;
            entry.packageName = safe(packageName);
            entry.appName = safe(appName, "未知应用");
            entry.kind = safe(kind, "message");
            entry.title = safe(title);
            entry.body = safe(body);
            entry.time = time > 0L ? time : System.currentTimeMillis();
            entry.receivedAt = System.currentTimeMillis();
            prependAndSave(preferences, KEY_LOCAL_HISTORY, entries, entry);
        }
    }

    static void addReceivedNotify(Context context, String eventId, int slot, String packageName,
                                  String appName, String kind, String title, String body,
                                  long time, long receivedAt) {
        synchronized (LOCK) {
            SharedPreferences preferences = context.getSharedPreferences(SyncEngine.PREFS, Context.MODE_PRIVATE);
            List<Entry> entries = load(preferences, KEY_RECEIVED_HISTORY);
            Entry entry = new Entry();
            entry.id = TextUtils.isEmpty(eventId) ? UUID.randomUUID().toString() : eventId;
            entry.action = "notify";
            entry.slot = slot;
            entry.packageName = safe(packageName);
            entry.appName = safe(appName, "未知应用");
            entry.kind = safe(kind, "message");
            entry.title = safe(title);
            entry.body = safe(body);
            entry.time = time > 0L ? time : receivedAt;
            entry.receivedAt = receivedAt;
            prependAndSave(preferences, KEY_RECEIVED_HISTORY, entries, entry);
        }
    }

    static void addReceivedDismiss(Context context, String eventId, int slot, String packageName,
                                   String appName, long time, long receivedAt) {
        synchronized (LOCK) {
            SharedPreferences preferences = context.getSharedPreferences(SyncEngine.PREFS, Context.MODE_PRIVATE);
            List<Entry> entries = load(preferences, KEY_RECEIVED_HISTORY);
            Entry entry = new Entry();
            entry.id = TextUtils.isEmpty(eventId) ? UUID.randomUUID().toString() : eventId;
            entry.action = "recall";
            entry.slot = slot;
            entry.packageName = safe(packageName);
            entry.appName = safe(appName, "通知");
            entry.kind = "recall";
            entry.title = "撤回消息";
            entry.body = "对方撤回了一条" + entry.appName + "消息";
            entry.time = time > 0L ? time : receivedAt;
            entry.receivedAt = receivedAt;
            prependAndSave(preferences, KEY_RECEIVED_HISTORY, entries, entry);
        }
    }

    static void addLocalRecall(Context context, String eventId, int slot, String packageName,
                               String appName, long time) {
        synchronized (LOCK) {
            SharedPreferences preferences = context.getSharedPreferences(ProbeNotificationListener.PREFS, Context.MODE_PRIVATE);
            List<Entry> entries = load(preferences, KEY_LOCAL_HISTORY);
            Entry entry = new Entry();
            entry.id = TextUtils.isEmpty(eventId) ? UUID.randomUUID().toString() : eventId;
            entry.action = "recall";
            entry.slot = slot;
            entry.packageName = safe(packageName);
            entry.appName = safe(appName, "通知");
            entry.kind = "recall";
            entry.title = "撤回消息";
            entry.body = "对方撤回了一条" + entry.appName + "消息";
            entry.time = time > 0L ? time : System.currentTimeMillis();
            entry.receivedAt = System.currentTimeMillis();
            prependAndSave(preferences, KEY_LOCAL_HISTORY, entries, entry);
        }
    }

    private static void prependAndSave(SharedPreferences preferences, String key,
                                       List<Entry> existing, Entry newest) {
        List<Entry> updated = new ArrayList<>();
        updated.add(newest);
        for (Entry entry : existing) {
            if (updated.size() >= MAX_ENTRIES) {
                break;
            }
            updated.add(entry);
        }
        save(preferences, key, updated);
    }

    private static List<Entry> load(SharedPreferences preferences, String key) {
        List<Entry> entries = new ArrayList<>();
        String raw = preferences.getString(key, "");
        if (TextUtils.isEmpty(raw)) {
            return entries;
        }
        try {
            JSONArray array = new JSONArray(raw);
            for (int index = 0; index < array.length() && entries.size() < MAX_ENTRIES; index++) {
                JSONObject object = array.optJSONObject(index);
                if (object == null) {
                    continue;
                }
                Entry entry = new Entry();
                entry.id = object.optString("id", UUID.randomUUID().toString());
                entry.action = object.optString("action", "notify");
                entry.slot = object.optInt("slot", 0);
                entry.packageName = object.optString("pkg", "");
                entry.appName = object.optString("app", "未知应用");
                entry.kind = object.optString("kind", "message");
                entry.title = object.optString("title", "");
                entry.body = object.optString("body", "");
                entry.time = object.optLong("time", 0L);
                entry.receivedAt = object.optLong("received_at", entry.time);
                entries.add(entry);
            }
        } catch (Throwable ignored) {
            entries.clear();
        }
        return entries;
    }

    private static void save(SharedPreferences preferences, String key, List<Entry> entries) {
        JSONArray array = new JSONArray();
        int count = 0;
        for (Entry entry : entries) {
            if (count++ >= MAX_ENTRIES) {
                break;
            }
            try {
                JSONObject object = new JSONObject();
                object.put("id", entry.id);
                object.put("action", entry.action);
                object.put("slot", entry.slot);
                object.put("pkg", entry.packageName);
                object.put("app", entry.appName);
                object.put("kind", entry.kind);
                object.put("title", entry.title);
                object.put("body", entry.body);
                object.put("time", entry.time);
                object.put("received_at", entry.receivedAt);
                array.put(object);
            } catch (Throwable ignored) {
                // Skip a malformed entry without losing the rest.
            }
        }
        preferences.edit().putString(key, array.toString()).apply();
    }

    private static Entry legacyLocal(SharedPreferences preferences) {
        long time = preferences.getLong(ProbeNotificationListener.KEY_CAPTURE_TIME, 0L);
        if (time == 0L) {
            return null;
        }
        Entry entry = new Entry();
        entry.id = "legacy-local-" + time;
        entry.action = "notify";
        entry.slot = preferences.getInt(ProbeNotificationListener.KEY_CAPTURE_SLOT, 0);
        entry.packageName = preferences.getString(ProbeNotificationListener.KEY_CAPTURE_PACKAGE, "");
        entry.appName = preferences.getString(ProbeNotificationListener.KEY_CAPTURE_LABEL, "未知应用");
        entry.kind = preferences.getString(ProbeNotificationListener.KEY_CAPTURE_KIND, "message");
        entry.title = preferences.getString(ProbeNotificationListener.KEY_CAPTURE_TITLE, "");
        entry.body = preferences.getString(ProbeNotificationListener.KEY_CAPTURE_BODY, "");
        entry.time = time;
        entry.receivedAt = time;
        return entry;
    }

    private static Entry legacyReceived(SharedPreferences preferences) {
        long time = preferences.getLong(SyncEngine.KEY_LAST_RECEIVED_AT, 0L);
        if (time == 0L) {
            return null;
        }
        String legacyAction = preferences.getString(SyncEngine.KEY_LAST_RECEIVED_ACTION, "收到事件");
        boolean dismiss = legacyAction != null && legacyAction.contains("撤回");
        if (dismiss) {
            // Older versions mislabeled every cleared notification as a recall.
            return null;
        }
        Entry entry = new Entry();
        entry.id = "legacy-received-" + time;
        entry.action = "notify";
        entry.slot = 0;
        entry.packageName = "";
        entry.appName = preferences.getString(SyncEngine.KEY_LAST_RECEIVED_APP, "未知应用");
        entry.kind = "message";
        entry.title = preferences.getString(SyncEngine.KEY_LAST_RECEIVED_TITLE, "");
        entry.body = preferences.getString(SyncEngine.KEY_LAST_RECEIVED_BODY, "");
        entry.time = time;
        entry.receivedAt = time;
        return entry;
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String safe(String value, String fallback) {
        return TextUtils.isEmpty(value) ? fallback : value;
    }
}
