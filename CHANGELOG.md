# Changelog

## 3.3.5

- Added encrypted direct LAN/hotspot notification delivery with peer acknowledgements, bypassing public ntfy quotas when devices are nearby.
- Added network-change detection to replace stale ntfy streams immediately after switching to or from a hotspot.
- Added adaptive polling, batched unread-notification resend, and HTTP 429 backoff for shared-IP networks.
- Added in-page operation receipts for relay delivery, refresh requests, unread scans, and polling.
- Stopped treating ordinary notification removal as a message recall; legacy false recall records are cleaned automatically.
- Added content-fingerprint deduplication, device-ID rotation on upgrade/re-pair, and real rescanned-unread recovery.

## 3.3.0

- Added a custom device communication name in the Device page (blank restores REDMI/HONOR defaults).
- Added Android 13+ notification permission request and an app notification settings shortcut.
- Replaced JCE PBKDF2 provider usage with a portable PBKDF2-HMAC-SHA256 implementation for consistent pairing keys from Android 6 through Android 16+.
- Restricted custom relay URLs to HTTPS.
- Converted the project into a standard Gradle Android repository for open-source distribution.

## 3.2.0

- Filtered permission notices, system services, ongoing cards, and other non-message noise from local capture history.
- Added manual receive refresh: an encrypted request asks the other phone to rescan active unread notifications and resend them.
- Added stable notification deduplication keys for safe resend.

## 3.1.0 / 3.1.1

- Moved sync overview to the Device page and reorganized the Notifications page.
- Added expandable ten-card history lists and nested WeChat/QQ conversation stacks with ten messages per stack.
- Recorded withdrawals separately from original messages.
- Removed device names from history and mirrored notifications.

## 3.0.0

- Added a three-tab interface for Notifications, Files, and Device.
- Added encrypted nearby file transfer over the same LAN or phone hotspot.
- Added configurable ntfy-compatible relay URL.

## 2.0.0 - 2.1.0

- Added encrypted notification sync through ntfy.
- Added SMS and incoming-call notification support.

## 1.0.0 - 1.4.0

- Initial startup, notification listener, foreground guard, watchdog, and rebind diagnostics.
