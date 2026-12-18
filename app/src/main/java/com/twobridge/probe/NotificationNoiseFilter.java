package com.twobridge.probe;

import android.app.Notification;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.provider.Telephony;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

import java.util.Locale;

/** Filters OEM permission notices, ongoing service cards, and other non-message noise. */
public final class NotificationNoiseFilter {
    private static final String[] NOISE_PACKAGES = new String[]{
            "com.android.systemui",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.settings",
            "com.android.providers.security",
            "com.miui.securitycenter",
            "com.miui.securitycore",
            "com.lbe.security.miui",
            "com.miui.powerkeeper",
            "com.miui.audioeffect",
            "com.miui.cleanmaster",
            "com.huawei.systemmanager",
            "com.hihonor.systemmanager"
    };

    private static final String[] NOISE_LABEL_WORDS = new String[]{
            "音质音效", "权限管理", "系统更新", "软件更新", "手机管家", "安全中心",
            "应用商店", "应用市场", "下载管理", "清理加速", "手机清理", "系统服务",
            "打印服务", "密码管理"
    };

    private static final String[] PRIVACY_ACTIONS = new String[]{
            "正在调用", "正在使用", "正在访问", "正在读取", "正在获取", "后台使用",
            "权限使用", "调用权限", "敏感权限", "已获取位置"
    };

    private static final String[] PRIVACY_OBJECTS = new String[]{
            "麦克风", "相机", "摄像头", "位置", "定位", "通讯录", "剪贴板",
            "照片", "媒体", "文件", "权限", "隐私", "录音"
    };

    private NotificationNoiseFilter() {
    }

    static boolean isNoise(Context context, StatusBarNotification sbn) {
        if (sbn == null) {
            return true;
        }
        Notification notification = sbn.getNotification();
        if (notification == null) {
            return true;
        }
        String packageName = sbn.getPackageName();
        String category = notification.category;
        if (isCoreNotification(context, packageName, category, null)) {
            return false;
        }
        if (isNoisePackage(packageName)) {
            return true;
        }
        if (isNoiseCategory(category)) {
            return true;
        }
        int flags = notification.flags;
        if ((flags & Notification.FLAG_ONGOING_EVENT) != 0
                || (flags & Notification.FLAG_FOREGROUND_SERVICE) != 0) {
            return true;
        }

        String title = stringExtra(notification, Notification.EXTRA_TITLE);
        String body = notification.extras == null ? "" : notification.extras.getCharSequence(Notification.EXTRA_TEXT) == null
                ? "" : String.valueOf(notification.extras.getCharSequence(Notification.EXTRA_TEXT));
        String label = appLabel(context, packageName);
        if (isNoiseLabel(label) || looksLikePrivacyNotice(label, title, body)) {
            return true;
        }

        if (isSystemApp(context, packageName) && !isUsefulSystemCategory(category)) {
            return true;
        }
        return false;
    }

    static boolean isNoiseStored(Context context, String packageName, String appName,
                                 String title, String body, String kind) {
        if (isCoreNotification(context, packageName, null, kind)) {
            return false;
        }
        if (isNoisePackage(packageName) || isNoiseLabel(appName)
                || looksLikePrivacyNotice(appName, title, body)) {
            return true;
        }
        return isSystemApp(context, packageName);
    }

    private static boolean isCoreNotification(Context context, String packageName,
                                              String category, String kind) {
        if ("com.tencent.mm".equals(packageName) || "com.tencent.mobileqq".equals(packageName)) {
            return true;
        }
        if (Notification.CATEGORY_CALL.equals(category) || "call".equals(kind)) {
            return true;
        }
        try {
            String smsPackage = Telephony.Sms.getDefaultSmsPackage(context);
            if (!TextUtils.isEmpty(smsPackage) && smsPackage.equals(packageName)) {
                return true;
            }
        } catch (Throwable ignored) {
            // Continue with package-only matching.
        }
        return "sms".equals(kind);
    }

    private static boolean isNoisePackage(String packageName) {
        if (TextUtils.isEmpty(packageName)) {
            return false;
        }
        for (String candidate : NOISE_PACKAGES) {
            if (candidate.equals(packageName)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNoiseCategory(String category) {
        if (TextUtils.isEmpty(category)) {
            return false;
        }
        return Notification.CATEGORY_SERVICE.equals(category)
                || Notification.CATEGORY_PROGRESS.equals(category)
                || Notification.CATEGORY_TRANSPORT.equals(category)
                || Notification.CATEGORY_STATUS.equals(category)
                || Notification.CATEGORY_SYSTEM.equals(category)
                || Notification.CATEGORY_NAVIGATION.equals(category)
                || Notification.CATEGORY_STOPWATCH.equals(category)
                || Notification.CATEGORY_WORKOUT.equals(category)
                || "android.category.device".equals(category)
                || "android.category.location_sharing".equals(category);
    }

    private static boolean isUsefulSystemCategory(String category) {
        if (TextUtils.isEmpty(category)) {
            return false;
        }
        return Notification.CATEGORY_MESSAGE.equals(category)
                || Notification.CATEGORY_EMAIL.equals(category)
                || Notification.CATEGORY_SOCIAL.equals(category)
                || Notification.CATEGORY_EVENT.equals(category)
                || Notification.CATEGORY_REMINDER.equals(category)
                || Notification.CATEGORY_ALARM.equals(category)
                || Notification.CATEGORY_CALL.equals(category);
    }

    private static boolean isNoiseLabel(String label) {
        if (TextUtils.isEmpty(label)) {
            return false;
        }
        for (String word : NOISE_LABEL_WORDS) {
            if (label.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static boolean looksLikePrivacyNotice(String label, String title, String body) {
        String combined = ((label == null ? "" : label) + " "
                + (title == null ? "" : title) + " "
                + (body == null ? "" : body)).toLowerCase(Locale.ROOT);
        boolean action = false;
        for (String word : PRIVACY_ACTIONS) {
            if (combined.contains(word)) {
                action = true;
                break;
            }
        }
        if (!action) {
            return combined.contains("权限被") || combined.contains("正在后台运行");
        }
        for (String word : PRIVACY_OBJECTS) {
            if (combined.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSystemApp(Context context, String packageName) {
        if (TextUtils.isEmpty(packageName)) {
            return false;
        }
        try {
            PackageManager manager = context.getPackageManager();
            ApplicationInfo info = manager.getApplicationInfo(packageName, 0);
            int systemFlags = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
            return (info.flags & systemFlags) != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String appLabel(Context context, String packageName) {
        try {
            PackageManager manager = context.getPackageManager();
            ApplicationInfo info = manager.getApplicationInfo(packageName, 0);
            CharSequence label = manager.getApplicationLabel(info);
            return label == null ? packageName : label.toString();
        } catch (Throwable ignored) {
            return packageName;
        }
    }

    private static String stringExtra(Notification notification, String key) {
        if (notification.extras == null) {
            return "";
        }
        CharSequence value = notification.extras.getCharSequence(key);
        return value == null ? "" : value.toString();
    }
}
