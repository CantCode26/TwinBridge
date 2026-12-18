package com.twobridge.probe;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.TextUtils;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Nearby encrypted file transfer over the local network or phone hotspot.
 * Discovery uses UDP broadcast; files use authenticated AES-GCM frames over TCP.
 */
public final class DirectTransferEngine {
    static final int UDP_PORT = 45_789;
    static final int TCP_PORT = 45_800;
    private static final String SERVICE_NAME = "twinbridge-direct-v1";
    private static final byte[] MAGIC = new byte[]{'T', 'B', 'F', 'T', 1};
    private static final int CHUNK_SIZE = 256 * 1024;
    private static final long PEER_STALE_MS = 12_000L;
    private static final String FILE_CHANNEL = "file_transfer";
    private static final int FILE_NOTIFICATION_ID = 8100;
    private static final SecureRandom RANDOM = new SecureRandom();

    private static Context appContext;
    private static volatile boolean started;
    private static volatile DatagramSocket udpSocket;
    private static volatile ServerSocket serverSocket;
    private static WifiManager.MulticastLock multicastLock;
    private static ExecutorService senderExecutor;
    private static ExecutorService receiverExecutor;
    private static final Map<String, PeerInfo> PEERS = new ConcurrentHashMap<>();
    private static final CopyOnWriteArrayList<TransferInfo> TRANSFERS = new CopyOnWriteArrayList<>();

    static final class PeerInfo {
        final String deviceId;
        final String label;
        final String host;
        final int port;
        volatile long lastSeen;

        PeerInfo(String deviceId, String label, String host, int port, long lastSeen) {
            this.deviceId = deviceId;
            this.label = label;
            this.host = host;
            this.port = port;
            this.lastSeen = lastSeen;
        }
    }

    static final class TransferInfo {
        final String id;
        final boolean outgoing;
        final String peerLabel;
        volatile String fileName;
        volatile long totalBytes;
        volatile long transferredBytes;
        volatile long speedBytesPerSecond;
        volatile String status;
        volatile String message;
        volatile String savedPath;
        volatile long updatedAt;

        TransferInfo(String id, boolean outgoing, String peerLabel, String fileName) {
            this.id = id;
            this.outgoing = outgoing;
            this.peerLabel = peerLabel;
            this.fileName = fileName;
            this.status = outgoing ? "等待发送" : "正在接收";
            this.updatedAt = System.currentTimeMillis();
        }
    }

    private static final class FileMeta {
        String name;
        long size;
        String mime;
    }

    private DirectTransferEngine() {
    }

    static synchronized void ensureStarted(Context context) {
        if (started) {
            return;
        }
        appContext = context.getApplicationContext();
        started = true;
        senderExecutor = Executors.newSingleThreadExecutor();
        receiverExecutor = Executors.newCachedThreadPool();
        acquireMulticastLock(appContext);
        startDaemon("TwinBridge-DirectUdp", new Runnable() {
            @Override
            public void run() {
                discoveryLoop();
            }
        });
        startDaemon("TwinBridge-DirectTcp", new Runnable() {
            @Override
            public void run() {
                receiveServerLoop();
            }
        });
    }

    static List<PeerInfo> snapshotPeers() {
        long now = SystemClock.elapsedRealtime();
        for (Map.Entry<String, PeerInfo> entry : PEERS.entrySet()) {
            PeerInfo peer = entry.getValue();
            if (now - peer.lastSeen > PEER_STALE_MS && PEERS.get(entry.getKey()) == peer) {
                PEERS.remove(entry.getKey());
            }
        }
        List<PeerInfo> result = new ArrayList<>(PEERS.values());
        Collections.sort(result, new Comparator<PeerInfo>() {
            @Override
            public int compare(PeerInfo left, PeerInfo right) {
                return left.label.compareToIgnoreCase(right.label);
            }
        });
        return result;
    }

    static List<TransferInfo> snapshotTransfers() {
        return new ArrayList<>(TRANSFERS);
    }

    static boolean sendFiles(Context context, String peerId, List<Uri> uris) {
        ensureStarted(context);
        final PeerInfo peer = PEERS.get(peerId);
        if (peer == null || uris == null || uris.isEmpty()) {
            return false;
        }
        for (final Uri uri : uris) {
            final TransferInfo transfer = new TransferInfo(
                    UUID.randomUUID().toString(), true, peer.label, "准备文件…");
            addTransfer(transfer);
            senderExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    sendOneFile(appContext, peer, uri, transfer);
                }
            });
        }
        return true;
    }

    private static void discoveryLoop() {
        long lastPresence = 0L;
        String activePairHash = "";
        byte[] buffer = new byte[4096];
        while (started) {
            try {
                if (udpSocket == null) {
                    DatagramSocket socket = new DatagramSocket(null);
                    socket.setReuseAddress(true);
                    socket.setBroadcast(true);
                    socket.bind(new InetSocketAddress(UDP_PORT));
                    udpSocket = socket;
                    lastPresence = 0L;
                }
                DatagramSocket socket = udpSocket;
                String code = SyncEngine.getStoredCode(appContext);
                String pairHash = TextUtils.isEmpty(code) ? "" : pairFingerprint(code);
                if (!pairHash.equals(activePairHash)) {
                    activePairHash = pairHash;
                    PEERS.clear();
                    lastPresence = 0L;
                }
                long now = SystemClock.elapsedRealtime();
                if (!TextUtils.isEmpty(pairHash) && now - lastPresence >= 1500L) {
                    sendPresence(socket, code, pairHash);
                    lastPresence = now;
                }
                socket.setSoTimeout(350);
                try {
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    socket.receive(packet);
                    String json = new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8);
                    handlePresence(json, packet.getAddress().getHostAddress(), code, pairHash);
                } catch (SocketTimeoutException ignored) {
                    // Time to announce again.
                }
            } catch (Throwable error) {
                closeQuietly(udpSocket);
                udpSocket = null;
                sleepQuietly(1500L);
            }
        }
    }

    private static void sendPresence(DatagramSocket socket, String code, String pairHash) throws Exception {
        JSONObject presence = new JSONObject();
        presence.put("service", SERVICE_NAME);
        presence.put("device_id", SyncEngine.getDeviceId(appContext));
        presence.put("name", SyncEngine.getDeviceLabel(appContext));
        presence.put("port", TCP_PORT);
        presence.put("pair", pairHash);
        byte[] data = presence.toString().getBytes(StandardCharsets.UTF_8);
        for (InetAddress address : broadcastAddresses()) {
            try {
                socket.send(new DatagramPacket(data, data.length, address, UDP_PORT));
            } catch (Throwable ignored) {
                // Try the remaining interface broadcasts.
            }
        }
    }

    private static Set<InetAddress> broadcastAddresses() {
        Set<InetAddress> addresses = new LinkedHashSet<>();
        try {
            addresses.add(InetAddress.getByName("255.255.255.255"));
        } catch (Throwable ignored) {
            // Continue with interface broadcast addresses.
        }
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface networkInterface = interfaces.nextElement();
                if (!networkInterface.isUp() || networkInterface.isLoopback()) {
                    continue;
                }
                for (InterfaceAddress interfaceAddress : networkInterface.getInterfaceAddresses()) {
                    InetAddress broadcast = interfaceAddress.getBroadcast();
                    if (broadcast instanceof Inet4Address) {
                        addresses.add(broadcast);
                    }
                }
            }
        } catch (Throwable ignored) {
            // Global broadcast remains available.
        }
        return addresses;
    }

    private static void handlePresence(String json, String host, String code, String expectedPairHash) {
        if (TextUtils.isEmpty(code) || TextUtils.isEmpty(expectedPairHash)) {
            return;
        }
        try {
            JSONObject object = new JSONObject(json);
            if (!SERVICE_NAME.equals(object.optString("service"))) {
                return;
            }
            if (!expectedPairHash.equals(object.optString("pair"))) {
                return;
            }
            String deviceId = object.optString("device_id", "");
            if (TextUtils.isEmpty(deviceId) || deviceId.equals(SyncEngine.getDeviceId(appContext))) {
                return;
            }
            String label = object.optString("name", "另一台手机");
            int port = object.optInt("port", TCP_PORT);
            if (port < 1 || port > 65535) {
                return;
            }
            PEERS.put(deviceId, new PeerInfo(deviceId, label, host, port, SystemClock.elapsedRealtime()));
        } catch (Throwable ignored) {
            // Ignore unrelated UDP traffic.
        }
    }

    private static void receiveServerLoop() {
        while (started) {
            try {
                if (serverSocket == null) {
                    ServerSocket socket = new ServerSocket();
                    socket.setReuseAddress(true);
                    socket.bind(new InetSocketAddress(TCP_PORT));
                    serverSocket = socket;
                }
                final Socket client = serverSocket.accept();
                receiverExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        receiveOneFile(client);
                    }
                });
            } catch (Throwable error) {
                closeQuietly(serverSocket);
                serverSocket = null;
                sleepQuietly(1500L);
            }
        }
    }

    private static void sendOneFile(Context context, PeerInfo peer, Uri uri, TransferInfo transfer) {
        Socket socket = null;
        ReceiveTarget unused = null;
        try {
            FileMeta meta = queryFileMeta(context, uri);
            transfer.fileName = meta.name;
            transfer.totalBytes = meta.size;
            transfer.status = "连接中";
            transfer.updatedAt = System.currentTimeMillis();

            String code = SyncEngine.getStoredCode(context);
            if (TextUtils.isEmpty(code)) {
                throw new IllegalStateException("尚未设置配对码");
            }
            socket = new Socket();
            socket.connect(new InetSocketAddress(peer.host, peer.port), 12_000);
            socket.setSoTimeout(60_000);
            socket.setTcpNoDelay(true);
            DataOutputStream output = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), CHUNK_SIZE));
            DataInputStream input = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 16 * 1024));

            byte[] salt = new byte[16];
            RANDOM.nextBytes(salt);
            output.write(MAGIC);
            output.write(salt);
            SecretKey key = deriveSessionKey(code, salt);

            JSONObject metadata = new JSONObject();
            metadata.put("type", "file");
            metadata.put("id", transfer.id);
            metadata.put("name", meta.name);
            metadata.put("mime", meta.mime);
            metadata.put("size", meta.size);
            metadata.put("sender_name", SyncEngine.getDeviceLabel(context));
            writeEncryptedFrame(output, key, metadata.toString().getBytes(StandardCharsets.UTF_8));
            output.flush();

            transfer.status = "发送中";
            transfer.updatedAt = System.currentTimeMillis();
            InputStream fileInput = context.getContentResolver().openInputStream(uri);
            if (fileInput == null) {
                throw new IllegalStateException("无法打开所选文件");
            }
            byte[] buffer = new byte[CHUNK_SIZE];
            long totalSent = 0L;
            long speedBaseTime = SystemClock.elapsedRealtime();
            long speedBaseBytes = 0L;
            try {
                int read;
                while ((read = fileInput.read(buffer)) >= 0) {
                    if (read == 0) {
                        continue;
                    }
                    byte[] chunk = read == buffer.length ? buffer : copyOf(buffer, read);
                    writeEncryptedFrame(output, key, chunk);
                    output.flush();
                    totalSent += read;
                    long now = SystemClock.elapsedRealtime();
                    if (now - speedBaseTime >= 500L) {
                        transfer.speedBytesPerSecond = (totalSent - speedBaseBytes) * 1000L / Math.max(1L, now - speedBaseTime);
                        speedBaseTime = now;
                        speedBaseBytes = totalSent;
                    }
                    transfer.transferredBytes = totalSent;
                    transfer.updatedAt = System.currentTimeMillis();
                }
            } finally {
                fileInput.close();
            }
            output.writeInt(0);
            output.flush();

            byte[] ackBytes = readEncryptedFrame(input, key, 32 * 1024);
            if (ackBytes == null) {
                throw new IllegalStateException("对方未返回确认");
            }
            JSONObject ack = new JSONObject(new String(ackBytes, StandardCharsets.UTF_8));
            if (!ack.optBoolean("ok", false)) {
                throw new IllegalStateException(ack.optString("error", "对方接收失败"));
            }

            if (meta.size >= 0L) {
                transfer.transferredBytes = meta.size;
            } else {
                transfer.transferredBytes = totalSent;
            }
            transfer.totalBytes = totalSent;
            transfer.speedBytesPerSecond = 0L;
            transfer.status = "发送成功";
            transfer.message = "对方已保存";
            transfer.updatedAt = System.currentTimeMillis();
            postCompletion(context, "文件发送成功", meta.name + " → " + peer.label);
        } catch (Throwable error) {
            transfer.status = "发送失败";
            transfer.message = shortError(error);
            transfer.speedBytesPerSecond = 0L;
            transfer.updatedAt = System.currentTimeMillis();
        } finally {
            closeQuietly(socket);
        }
    }

    private static void receiveOneFile(Socket socket) {
        ReceiveTarget target = null;
        SecretKey key = null;
        DataInputStream input = null;
        DataOutputStream output = null;
        TransferInfo transfer = null;
        try {
            socket.setSoTimeout(60_000);
            input = new DataInputStream(new BufferedInputStream(socket.getInputStream(), CHUNK_SIZE));
            output = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 16 * 1024));
            byte[] magic = new byte[MAGIC.length];
            input.readFully(magic);
            for (int index = 0; index < MAGIC.length; index++) {
                if (magic[index] != MAGIC[index]) {
                    throw new IllegalStateException("协议标识不匹配");
                }
            }
            byte[] salt = new byte[16];
            input.readFully(salt);
            String code = SyncEngine.getStoredCode(appContext);
            if (TextUtils.isEmpty(code)) {
                throw new IllegalStateException("本机尚未设置配对码");
            }
            key = deriveSessionKey(code, salt);

            byte[] metadataBytes = readEncryptedFrame(input, key, 64 * 1024);
            if (metadataBytes == null) {
                throw new IllegalStateException("缺少文件元数据");
            }
            JSONObject metadata = new JSONObject(new String(metadataBytes, StandardCharsets.UTF_8));
            String name = sanitizeFileName(metadata.optString("name", "received.bin"));
            String mime = metadata.optString("mime", "application/octet-stream");
            if (TextUtils.isEmpty(mime)) {
                mime = "application/octet-stream";
            }
            long expectedSize = metadata.optLong("size", -1L);
            String senderName = metadata.optString("sender_name", "另一台手机");

            transfer = new TransferInfo(UUID.randomUUID().toString(), false, senderName, name);
            transfer.totalBytes = expectedSize;
            addTransfer(transfer);

            target = createReceiveTarget(appContext, name, mime);
            long received = 0L;
            long speedBaseTime = SystemClock.elapsedRealtime();
            long speedBaseBytes = 0L;
            while (true) {
                byte[] chunk = readEncryptedFrame(input, key, CHUNK_SIZE);
                if (chunk == null) {
                    break;
                }
                target.output.write(chunk);
                received += chunk.length;
                if (expectedSize >= 0L && received > expectedSize) {
                    throw new IllegalStateException("文件大小校验失败");
                }
                long now = SystemClock.elapsedRealtime();
                if (now - speedBaseTime >= 500L) {
                    transfer.speedBytesPerSecond = (received - speedBaseBytes) * 1000L / Math.max(1L, now - speedBaseTime);
                    speedBaseTime = now;
                    speedBaseBytes = received;
                }
                transfer.transferredBytes = received;
                transfer.updatedAt = System.currentTimeMillis();
            }
            target.output.flush();
            target.output.close();
            target.output = null;
            if (expectedSize >= 0L && received != expectedSize) {
                throw new IllegalStateException("接收字节数与声明大小不一致");
            }
            target.finish();

            JSONObject ack = new JSONObject();
            ack.put("ok", true);
            ack.put("name", target.finalName);
            writeEncryptedFrame(output, key, ack.toString().getBytes(StandardCharsets.UTF_8));
            output.flush();

            transfer.totalBytes = received;
            transfer.transferredBytes = received;
            transfer.speedBytesPerSecond = 0L;
            transfer.status = "接收成功";
            transfer.savedPath = target.displayPath;
            transfer.message = "已保存到 " + target.displayPath;
            transfer.updatedAt = System.currentTimeMillis();
            postCompletion(appContext, "文件接收成功", target.finalName + " 已保存到 " + target.displayPath);
        } catch (Throwable error) {
            if (target != null) {
                target.abort();
            }
            if (transfer != null) {
                transfer.status = "接收失败";
                transfer.message = shortError(error);
                transfer.speedBytesPerSecond = 0L;
                transfer.updatedAt = System.currentTimeMillis();
            }
            if (output != null && key != null) {
                try {
                    JSONObject ack = new JSONObject();
                    ack.put("ok", false);
                    ack.put("error", shortError(error));
                    writeEncryptedFrame(output, key, ack.toString().getBytes(StandardCharsets.UTF_8));
                    output.flush();
                } catch (Throwable ignored) {
                    // The sender may already be disconnected.
                }
            }
        } finally {
            closeQuietly(socket);
        }
    }

    private static FileMeta queryFileMeta(Context context, Uri uri) {
        FileMeta meta = new FileMeta();
        meta.name = "file.bin";
        meta.size = -1L;
        meta.mime = context.getContentResolver().getType(uri);
        if (TextUtils.isEmpty(meta.mime)) {
            meta.mime = "application/octet-stream";
        }
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(
                    uri, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                    meta.name = sanitizeFileName(cursor.getString(nameIndex));
                }
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    meta.size = cursor.getLong(sizeIndex);
                }
            }
        } catch (Throwable ignored) {
            // Name and size have safe fallbacks.
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        return meta;
    }

    private static ReceiveTarget createReceiveTarget(Context context, String name, String mime) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/TwinBridge");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                throw new IllegalStateException("无法在下载目录创建文件");
            }
            OutputStream output = resolver.openOutputStream(uri, "w");
            if (output == null) {
                resolver.delete(uri, null, null);
                throw new IllegalStateException("无法写入下载目录");
            }
            return new ReceiveTarget(context, uri, null, output, name, "下载/TwinBridge/" + name, mime);
        }

        File folder = new File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "TwinBridge");
        if (!folder.exists() && !folder.mkdirs()) {
            throw new IllegalStateException("无法创建接收目录");
        }
        File file = new File(folder, name);
        return new ReceiveTarget(context, null, file, new FileOutputStream(file), name,
                "应用专属下载目录/TwinBridge/" + name, mime);
    }

    private static final class ReceiveTarget {
        final Context context;
        final Uri uri;
        final File file;
        OutputStream output;
        final String finalName;
        final String displayPath;
        final String mime;

        ReceiveTarget(Context context, Uri uri, File file, OutputStream output,
                      String finalName, String displayPath, String mime) {
            this.context = context;
            this.uri = uri;
            this.file = file;
            this.output = output;
            this.finalName = finalName;
            this.displayPath = displayPath;
            this.mime = mime;
        }

        void finish() {
            if (uri != null && Build.VERSION.SDK_INT >= 29) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.IS_PENDING, 0);
                context.getContentResolver().update(uri, values, null, null);
            }
        }

        void abort() {
            if (output != null) {
                try {
                    output.close();
                } catch (Throwable ignored) {
                    // Nothing else to close.
                }
                output = null;
            }
            try {
                if (uri != null) {
                    context.getContentResolver().delete(uri, null, null);
                }
                if (file != null) {
                    file.delete();
                }
            } catch (Throwable ignored) {
                // Best-effort cleanup of an incomplete file.
            }
        }
    }

    private static SecretKey deriveSessionKey(String code, byte[] salt) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update("twobridge-file-session-v1:".getBytes(StandardCharsets.UTF_8));
        digest.update(code.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) ':');
        digest.update(salt);
        return new SecretKeySpec(digest.digest(), "AES");
    }

    private static void writeEncryptedFrame(DataOutputStream output, SecretKey key, byte[] plaintext) throws Exception {
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
        byte[] ciphertext = cipher.doFinal(plaintext);
        output.writeInt(ciphertext.length);
        output.write(nonce);
        output.write(ciphertext);
    }

    private static byte[] readEncryptedFrame(DataInputStream input, SecretKey key, int maximumPlainBytes) throws Exception {
        int cipherLength = input.readInt();
        if (cipherLength == 0) {
            return null;
        }
        if (cipherLength < 16 || cipherLength > maximumPlainBytes + 16) {
            throw new IllegalStateException("加密帧长度异常");
        }
        byte[] nonce = new byte[12];
        input.readFully(nonce);
        byte[] ciphertext = new byte[cipherLength];
        input.readFully(ciphertext);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, nonce));
        return cipher.doFinal(ciphertext);
    }

    private static String pairFingerprint(String code) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(("twobridge-direct-pair-v1:" + code).getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(16);
            for (int index = 0; index < 8; index++) {
                builder.append(String.format(Locale.ROOT, "%02x", digest[index] & 0xFF));
            }
            return builder.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String sanitizeFileName(String raw) {
        String name = raw == null ? "" : raw.trim();
        StringBuilder builder = new StringBuilder();
        for (int index = 0; index < name.length() && builder.length() < 120; index++) {
            char character = name.charAt(index);
            if (character < 32 || character == '/' || character == '\\' || character == ':'
                    || character == '*' || character == '?' || character == '"' || character == '<'
                    || character == '>' || character == '|') {
                builder.append('_');
            } else {
                builder.append(character);
            }
        }
        String cleaned = builder.toString().trim();
        if (cleaned.length() == 0 || ".".equals(cleaned) || "..".equals(cleaned)) {
            return "received.bin";
        }
        return cleaned;
    }

    private static byte[] copyOf(byte[] buffer, int length) {
        byte[] copy = new byte[length];
        System.arraycopy(buffer, 0, copy, 0, length);
        return copy;
    }

    private static void addTransfer(TransferInfo transfer) {
        TRANSFERS.add(0, transfer);
        while (TRANSFERS.size() > 20) {
            TRANSFERS.remove(TRANSFERS.size() - 1);
        }
    }

    private static void postCompletion(Context context, String title, String text) {
        try {
            NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(FILE_CHANNEL) == null) {
                NotificationChannel channel = new NotificationChannel(
                        FILE_CHANNEL, "文件传输结果", NotificationManager.IMPORTANCE_DEFAULT);
                channel.setDescription("文件直接传输的完成提醒");
                manager.createNotificationChannel(channel);
            }
            Intent openIntent = new Intent(context, ProbeActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra("open_tab", "files");
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pendingIntent = PendingIntent.getActivity(context, 0, openIntent, flags);
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(context, FILE_CHANNEL)
                    : new Notification.Builder(context);
            builder.setSmallIcon(android.R.drawable.stat_notify_more)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setContentIntent(pendingIntent)
                    .setAutoCancel(true);
            manager.notify(FILE_NOTIFICATION_ID, builder.build());
        } catch (Throwable ignored) {
            // In-app transfer state remains available if notifications are blocked.
        }
    }

    private static void acquireMulticastLock(Context context) {
        try {
            WifiManager wifiManager = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wifiManager != null) {
                multicastLock = wifiManager.createMulticastLock("TwinBridgeDirect");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (Throwable ignored) {
            // Broadcast discovery still works on many networks without the lock.
        }
    }

    private static void startDaemon(String name, Runnable runnable) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        thread.start();
    }

    private static String shortError(Throwable error) {
        String message = error.getMessage();
        String value = error.getClass().getSimpleName() + (TextUtils.isEmpty(message) ? "" : ": " + message);
        return value.length() > 160 ? value.substring(0, 160) + "…" : value;
    }

    private static void sleepQuietly(long milliseconds) {
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static void closeQuietly(DatagramSocket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (Throwable ignored) {
                // Already closed.
            }
        }
    }

    private static void closeQuietly(ServerSocket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (Throwable ignored) {
                // Already closed.
            }
        }
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (Throwable ignored) {
                // Already closed.
            }
        }
    }
}
