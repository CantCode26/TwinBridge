# Architecture

## Components

TwinBridge is a single-process Android app with no third-party runtime dependencies.

| Component | Responsibility |
| --- | --- |
| `ProbeActivity` | Three-tab UI, pairing, history cards, file picker, permission shortcuts |
| `ProbeNotificationListener` | Receives posted/removed events, maintains a heartbeat, scans active unread notifications for resend |
| `NotificationNoiseFilter` | Removes permission/system/service noise before local history or sync |
| `SyncEngine` | Pair-code KDF, AES-GCM events, ntfy JSON stream, mirror notifications, dedupe, resend requests |
| `MessageHistoryStore` | Stores up to 100 raw local/received entries; UI builds at most ten top-level cards and ten messages per WeChat/QQ conversation |
| `DirectTransferEngine` | UDP broadcast discovery on port 45789 and encrypted TCP file transfer on port 45800 |
| `ProbeGuardService` | Foreground `dataSync` service that keeps listener, relay stream, and nearby server alive |
| `ProbeWatchdogReceiver` | Periodic alarm that restarts the guard and requests notification-listener rebind if its heartbeat is stale |
| `ProbeBootReceiver` | Best-effort restart after reboot or package update |

## Notification event flow

```mermaid
flowchart LR
    A[Third-party notification] --> B[NotificationNoiseFilter]
    B -->|noise| X[Drop from local capture]
    B -->|allowed| C[MessageHistoryStore local]
    C --> D[SyncEngine AES-256-GCM]
    D --> E[ntfy-compatible relay]
    E --> F[Peer SyncEngine decrypt + dedupe]
    F --> G[MessageHistoryStore received]
    F --> H[Mirrored notification]
```

The relay topic and AES key are derived from the normalized 16-character pairing code:

```text
topic = hex(SHA-256("twobridge-topic-v1:" + code))[0:32]
salt  = SHA-256("twobridge-salt-v1:" + code)
key   = PBKDF2-HMAC-SHA256(code, salt, 120000, 32 bytes)
```

The PBKDF2 implementation uses `Mac("HmacSHA256")` directly so API 23 and current Android releases produce identical bytes.

## Resend and deduplication

- The receiving phone publishes an encrypted `resend_request` event.
- The other phone scans `NotificationListenerService.getActiveNotifications()`.
- Eligible active notifications are republished with a stable dedupe key based on `type`, package name, notification slot, and original post time.
- The receiver stores recent dedupe keys in private preferences, so repeated refreshes do not duplicate messages.

## Nearby file protocol

1. Devices with the same pairing code broadcast a JSON presence packet over UDP port 45789 every 1.5 seconds.
2. Both devices listen on TCP port 45800.
3. The sender sends `TBTF` version 1 plus a random 16-byte salt.
4. Both sides derive a per-session AES-256 key from the pairing code and salt.
5. An encrypted metadata frame describes file name, MIME type, size, and sender label.
6. File data is sent in independently authenticated AES-GCM frames of at most 256 KB, followed by a zero-length sentinel.
7. The receiver writes through MediaStore Downloads (`Download/TwinBridge`) on Android 10+, or app-specific Downloads on older versions, then sends an encrypted acknowledgement.

## Lifecycle and Android compatibility

- `minSdk 23`, `targetSdk 34`, compiled with SDK 35.
- Android 13+ requests `POST_NOTIFICATIONS` at runtime.
- MediaStore Downloads is guarded to API 29+ with a file fallback.
- Foreground-service types and typed `startForeground` calls are guarded to API 29+.
- `PendingIntent.FLAG_IMMUTABLE` is available from API 23, the minimum supported version.
- OEM battery/autostart controls remain user-managed because Android exposes no portable public API for them.
