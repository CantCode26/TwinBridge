package com.twobridge.probe;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Direct LAN/hotspot delivery for encrypted sync events, with UDP acknowledgements. */
public final class DirectNotificationChannel {
    private static final int PORT = 45_790;
    private static final String EVENT_PREFIX = "TBN1:";
    private static final String ACK_PREFIX = "TBA1:";
    private static final Object START_LOCK = new Object();
    private static final Object SEND_LOCK = new Object();
    private static final Map<String, PendingAck> PENDING = new ConcurrentHashMap<>();

    private static Context appContext;
    private static DatagramSocket socket;
    private static boolean started;

    private static final class PendingAck {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean completed = new AtomicBoolean(false);
        final String description;

        PendingAck(String description) {
            this.description = description == null ? "局域网直连" : description;
        }
    }

    private DirectNotificationChannel() {
    }

    static void ensureStarted(Context context) {
        synchronized (START_LOCK) {
            if (started) {
                return;
            }
            try {
                final Context app = context.getApplicationContext();
                DatagramSocket localSocket = new DatagramSocket(null);
                localSocket.setReuseAddress(true);
                localSocket.setBroadcast(true);
                localSocket.bind(new InetSocketAddress(PORT));
                localSocket.setSoTimeout(1000);
                appContext = app;
                socket = localSocket;
                started = true;
                Thread thread = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        receiveLoop(localSocket, app);
                    }
                }, "TwinBridge-DirectNotify");
                thread.setDaemon(true);
                thread.start();
            } catch (Throwable ignored) {
                started = false;
                socket = null;
            }
        }
    }

    /**
     * Sends an already encrypted event to nearby paired peers and waits for a
     * decryptable acknowledgement. Returns true only when a peer received it.
     */
    static boolean sendAndAwait(Context context, String eventId, String ciphertext,
                                String description, long timeoutMs) {
        if (eventId == null || eventId.isEmpty() || ciphertext == null) {
            return false;
        }
        Context app = context.getApplicationContext();
        ensureStarted(app);
        DatagramSocket localSocket = socket;
        if (!started || localSocket == null) {
            return false;
        }
        DirectTransferEngine.ensureStarted(app);
        List<DirectTransferEngine.PeerInfo> peers = DirectTransferEngine.snapshotPeers();
        if (peers.isEmpty()) {
            return false;
        }

        PendingAck pending = new PendingAck(description);
        PENDING.put(eventId, pending);
        long deadline = SystemClock.elapsedRealtime() + Math.max(300L, timeoutMs);
        byte[] packetBytes = (EVENT_PREFIX + ciphertext).getBytes(StandardCharsets.UTF_8);
        try {
            for (DirectTransferEngine.PeerInfo peer : peers) {
                InetAddress address = InetAddress.getByName(peer.host);
                for (int attempt = 0; attempt < 3 && SystemClock.elapsedRealtime() < deadline; attempt++) {
                    synchronized (SEND_LOCK) {
                        localSocket.send(new DatagramPacket(packetBytes, packetBytes.length, address, PORT));
                    }
                    long remaining = deadline - SystemClock.elapsedRealtime();
                    if (remaining <= 0L) {
                        break;
                    }
                    if (pending.latch.await(Math.min(90L, remaining), TimeUnit.MILLISECONDS)) {
                        return true;
                    }
                }
                if (pending.latch.getCount() == 0L) {
                    return true;
                }
            }
            long remaining = deadline - SystemClock.elapsedRealtime();
            return remaining > 0L
                    ? pending.latch.await(remaining, TimeUnit.MILLISECONDS)
                    : pending.completed.get();
        } catch (Throwable ignored) {
            return pending.completed.get();
        } finally {
            if (PENDING.get(eventId) == pending) {
                PENDING.remove(eventId);
            }
        }
    }

    private static void receiveLoop(DatagramSocket localSocket, Context app) {
        byte[] buffer = new byte[32 * 1024];
        while (started && !localSocket.isClosed()) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                localSocket.receive(packet);
                String message = new String(packet.getData(), packet.getOffset(), packet.getLength(),
                        StandardCharsets.UTF_8);
                if (message.startsWith(EVENT_PREFIX)) {
                    handleEvent(app, localSocket, message.substring(EVENT_PREFIX.length()),
                            packet.getAddress(), packet.getPort());
                } else if (message.startsWith(ACK_PREFIX)) {
                    handleAck(app, message.substring(ACK_PREFIX.length()));
                }
            } catch (SocketTimeoutException ignored) {
                // Periodic wake-up to observe shutdown.
            } catch (Throwable ignored) {
                // Ignore malformed or foreign LAN datagrams.
            }
        }
    }

    private static void handleEvent(Context app, DatagramSocket localSocket, String ciphertext,
                                    InetAddress senderAddress, int senderPort) {
        try {
            SyncEngine.Config config = SyncEngine.getActiveConfig(app);
            if (config == null) {
                return;
            }
            String plaintext = SyncEngine.decryptPayload(config.key, ciphertext);
            JSONObject payload = new JSONObject(plaintext);
            String eventId = payload.optString("id", "");
            if (eventId.isEmpty()) {
                return;
            }
            SyncEngine.processDecryptedPayload(app, plaintext);

            JSONObject ack = new JSONObject();
            ack.put("type", "direct_ack");
            ack.put("id", eventId);
            String ackCipher = SyncEngine.encryptPayload(
                    config.key, ack.toString().getBytes(StandardCharsets.UTF_8));
            byte[] ackBytes = (ACK_PREFIX + ackCipher).getBytes(StandardCharsets.UTF_8);
            synchronized (SEND_LOCK) {
                localSocket.send(new DatagramPacket(ackBytes, ackBytes.length, senderAddress, senderPort));
            }
        } catch (Throwable ignored) {
            // Wrong pairing key or unrelated traffic: send no acknowledgement.
        }
    }

    private static void handleAck(Context app, String ciphertext) {
        try {
            SyncEngine.Config config = SyncEngine.getActiveConfig(app);
            if (config == null) {
                return;
            }
            String plaintext = SyncEngine.decryptPayload(config.key, ciphertext);
            JSONObject ack = new JSONObject(plaintext);
            if (!"direct_ack".equals(ack.optString("type"))) {
                return;
            }
            String eventId = ack.optString("id", "");
            PendingAck pending = PENDING.get(eventId);
            if (pending != null && pending.completed.compareAndSet(false, true)) {
                SharedPreferences preferences = SyncEngine.preferences(app);
                long now = System.currentTimeMillis();
                preferences.edit()
                        .putString(SyncEngine.KEY_LAST_SEND_STATE, "对方已收到")
                        .putString(SyncEngine.KEY_LAST_SEND_DETAIL,
                                pending.description + " · 局域网直连")
                        .putLong(SyncEngine.KEY_LAST_SEND_AT, now)
                        .putInt(SyncEngine.KEY_SENT_COUNT,
                                preferences.getInt(SyncEngine.KEY_SENT_COUNT, 0) + 1)
                        .apply();
                pending.latch.countDown();
            }
        } catch (Throwable ignored) {
            // Ignore forged or differently encrypted acknowledgements.
        }
    }
}
