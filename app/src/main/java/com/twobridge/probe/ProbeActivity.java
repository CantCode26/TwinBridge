package com.twobridge.probe;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Integrated TwinBridge v3 UI: notifications, encrypted sync, and nearby files. */
public final class ProbeActivity extends Activity {
    private static final int REQUEST_PICK_FILES = 3001;
    private static final int REQUEST_NOTIFICATIONS = 3002;
    private static final int TAB_NOTIFICATIONS = 0;
    private static final int TAB_FILES = 1;
    private static final int TAB_DEVICE = 2;

    private static final int COLOR_BG = Color.rgb(244, 247, 251);
    private static final int COLOR_INK = Color.rgb(15, 32, 56);
    private static final int COLOR_MUTED = Color.rgb(92, 108, 130);
    private static final int COLOR_ACCENT = Color.rgb(13, 139, 128);
    private static final int COLOR_ACCENT_DARK = Color.rgb(10, 110, 103);
    private static final int COLOR_ACCENT_SOFT = Color.rgb(225, 246, 242);
    private static final int COLOR_BLUE = Color.rgb(45, 104, 213);
    private static final int COLOR_WHITE = Color.WHITE;

    private FrameLayout tabContent;
    private TextView tabNotifications;
    private TextView tabFiles;
    private TextView tabDevice;
    private int currentTab = TAB_NOTIFICATIONS;

    private View notificationsTab;
    private View filesTab;
    private View deviceTab;

    private boolean receiveExpanded;
    private boolean localExpanded;
    private TextView receiveSummaryView;
    private TextView receiveToggleView;
    private LinearLayout receiveHistoryContainer;
    private String receiveHistorySignature = "";
    private TextView localSummaryView;
    private TextView localToggleView;
    private LinearLayout localHistoryContainer;
    private String localHistorySignature = "";
    private final Set<String> expandedConversationKeys = new HashSet<>();
    private TextView operationStatusView;

    private TextView fileStatusView;
    private LinearLayout peerListContainer;
    private LinearLayout transferListContainer;
    private String peerSignature = "";

    private TextView deviceOverviewView;
    private TextView deviceStatusView;
    private EditText pairInput;
    private EditText relayInput;
    private EditText deviceNameInput;
    private String selectedPeerId;

    private final Handler refreshHandler = new Handler(Looper.getMainLooper());
    private final Runnable refreshRunnable = new Runnable() {
        @Override
        public void run() {
            refreshCurrentTab();
            refreshHandler.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureWindow();
        notificationsTab = createNotificationsTab();
        filesTab = createFilesTab();
        deviceTab = createDeviceTab();
        setContentView(createRoot());

        ProbeGuardService.start(this);
        SyncEngine.ensureStarted(this);
        DirectTransferEngine.ensureStarted(this);

        String storedCode = SyncEngine.getStoredCode(this);
        if (!TextUtils.isEmpty(storedCode)) {
            pairInput.setText(SyncEngine.formatCode(storedCode));
        }
        relayInput.setText(SyncEngine.getRelayUrl(this));
        deviceNameInput.setText(SyncEngine.getDeviceLabel(this));
        ensureNotificationPermission();
        int requestedTab = tabFromIntent(getIntent());
        showTab(requestedTab);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        int requestedTab = tabFromIntent(intent);
        if (requestedTab >= 0) {
            showTab(requestedTab);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshHandler.removeCallbacks(refreshRunnable);
        refreshHandler.post(refreshRunnable);
    }

    @Override
    protected void onPause() {
        refreshHandler.removeCallbacks(refreshRunnable);
        super.onPause();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_PICK_FILES || resultCode != RESULT_OK || data == null) {
            return;
        }
        List<Uri> uris = new ArrayList<>();
        ClipData clipData = data.getClipData();
        if (clipData != null) {
            for (int index = 0; index < clipData.getItemCount(); index++) {
                Uri uri = clipData.getItemAt(index).getUri();
                if (uri != null) {
                    rememberUriPermission(uri);
                    uris.add(uri);
                }
            }
        } else if (data.getData() != null) {
            rememberUriPermission(data.getData());
            uris.add(data.getData());
        }
        if (uris.isEmpty()) {
            Toast.makeText(this, "没有选择文件。", Toast.LENGTH_SHORT).show();
            return;
        }
        if (TextUtils.isEmpty(selectedPeerId)
                || !DirectTransferEngine.sendFiles(this, selectedPeerId, uris)) {
            Toast.makeText(this, "附近设备已离线，请重新搜索后再试。", Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, "已加入发送队列，共 " + uris.size() + " 个文件。", Toast.LENGTH_SHORT).show();
        showTab(TAB_FILES);
    }

    private void configureWindow() {
        Window window = getWindow();
        window.setStatusBarColor(COLOR_BG);
        window.setNavigationBarColor(COLOR_WHITE);
        window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
    }

    private int tabFromIntent(Intent intent) {
        String requested = intent == null ? null : intent.getStringExtra("open_tab");
        if ("files".equals(requested)) {
            return TAB_FILES;
        }
        if ("device".equals(requested)) {
            return TAB_DEVICE;
        }
        return intent == null || !intent.hasExtra("open_tab") ? TAB_NOTIFICATIONS : currentTab;
    }

    private View createRoot() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);

        tabContent = new FrameLayout(this);
        root.addView(tabContent, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout navigation = new LinearLayout(this);
        navigation.setOrientation(LinearLayout.HORIZONTAL);
        navigation.setGravity(Gravity.CENTER_VERTICAL);
        navigation.setPadding(dp(10), dp(7), dp(10), dp(8));
        navigation.setBackgroundColor(COLOR_WHITE);
        navigation.setElevation(dp(10));
        tabNotifications = createTab("通知");
        tabFiles = createTab("文件");
        tabDevice = createTab("设备");
        navigation.addView(tabNotifications);
        navigation.addView(tabFiles);
        navigation.addView(tabDevice);
        root.addView(navigation, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(64)));
        return root;
    }

    private TextView createTab(String label) {
        TextView tab = new TextView(this);
        tab.setText(label);
        tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tab.setGravity(Gravity.CENTER);
        tab.setClickable(true);
        tab.setFocusable(true);
        tab.setPadding(dp(8), dp(10), dp(8), dp(10));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        params.setMargins(dp(4), 0, dp(4), 0);
        tab.setLayoutParams(params);
        tab.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (view == tabNotifications) {
                    showTab(TAB_NOTIFICATIONS);
                } else if (view == tabFiles) {
                    showTab(TAB_FILES);
                } else {
                    showTab(TAB_DEVICE);
                }
            }
        });
        return tab;
    }

    private void showTab(int tab) {
        currentTab = tab;
        tabContent.removeAllViews();
        View selected = tab == TAB_FILES ? filesTab : tab == TAB_DEVICE ? deviceTab : notificationsTab;
        if (selected.getParent() instanceof ViewGroup) {
            ((ViewGroup) selected.getParent()).removeView(selected);
        }
        tabContent.addView(selected, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        styleTab(tabNotifications, tab == TAB_NOTIFICATIONS);
        styleTab(tabFiles, tab == TAB_FILES);
        styleTab(tabDevice, tab == TAB_DEVICE);
        refreshCurrentTab();
    }

    private void styleTab(TextView tab, boolean selected) {
        tab.setTextColor(selected ? COLOR_ACCENT_DARK : COLOR_MUTED);
        tab.setTypeface(Typeface.create("sans-serif", selected ? Typeface.BOLD : Typeface.NORMAL));
        tab.setBackground(selected
                ? rounded(COLOR_ACCENT_SOFT, 22)
                : rounded(Color.TRANSPARENT, 22));
    }

    private View createNotificationsTab() {
        LinearLayout content = createPageContent();
        addHeader(content, "通知同步", "消息与来电", "微信、QQ、短信和系统来电通知会加密同步到另一台手机。");

        content.addView(sectionLabel("接收消息"));
        content.addView(createExpandableHistoryCard(false));

        content.addView(sectionLabel("本机最近捕获"));
        content.addView(createExpandableHistoryCard(true));

        content.addView(sectionLabel("快捷操作"));
        content.addView(primaryButton("刷新接收消息（请求另一端重发）", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (TextUtils.isEmpty(SyncEngine.getStoredCode(ProbeActivity.this))) {
                    Toast.makeText(ProbeActivity.this, "请先到“设备”页设置配对码。", Toast.LENGTH_LONG).show();
                } else {
                    SyncEngine.requestResendAsync(ProbeActivity.this);
                    Toast.makeText(ProbeActivity.this, "已请求另一端重发，回执会显示在下方。", Toast.LENGTH_LONG).show();
                }
            }
        }));
        content.addView(primaryButton("发送端到端测试消息", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                SyncEngine.publishTestAsync(ProbeActivity.this);
                Toast.makeText(ProbeActivity.this, "已提交测试消息，请查看另一台手机。", Toast.LENGTH_SHORT).show();
            }
        }));
        content.addView(secondaryButton("重发本机最近捕获的通知", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                SharedPreferences capture = getSharedPreferences(ProbeNotificationListener.PREFS, MODE_PRIVATE);
                if (capture.getLong(ProbeNotificationListener.KEY_CAPTURE_TIME, 0L) == 0L) {
                    Toast.makeText(ProbeActivity.this, "还没有捕获到第三方通知。", Toast.LENGTH_LONG).show();
                } else {
                    SyncEngine.publishLatestCaptureManualAsync(ProbeActivity.this);
                    Toast.makeText(ProbeActivity.this, "已提交重发，回执会显示在下方。", Toast.LENGTH_LONG).show();
                }
            }
        }));

        content.addView(sectionLabel("操作回执"));
        operationStatusView = createTextCard("等待操作…");
        content.addView(operationStatusView);

        content.addView(smallNote("点击板块卡片展开最多 10 张一级卡片；微信和 QQ 的同一会话只占一张并显示该会话最新消息，再点这张会话卡片可展开最多 10 条消息。系统权限提示、常驻服务等噪音通知会自动从“本机最近捕获”中剔除。对方撤回时，原消息与“撤回消息”动作分别保留。"));
        return wrapScroll(content);
    }

    private View createFilesTab() {
        LinearLayout content = createPageContent();
        addHeader(content, "附近直传", "文件直连", "两台手机连接同一个 Wi‑Fi，或一台开热点让另一台连接。文件不经过 ntfy。");

        content.addView(sectionLabel("直连状态"));
        fileStatusView = createTextCard("正在启动附近设备发现…");
        content.addView(fileStatusView);

        content.addView(primaryButton("选择文件并发送", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                List<DirectTransferEngine.PeerInfo> peers = DirectTransferEngine.snapshotPeers();
                if (peers.isEmpty()) {
                    Toast.makeText(ProbeActivity.this, "还没有发现附近设备，请确认同一网络并稍等片刻。", Toast.LENGTH_LONG).show();
                } else if (peers.size() == 1) {
                    openFilePicker(peers.get(0).deviceId);
                } else {
                    Toast.makeText(ProbeActivity.this, "发现多台设备，请在下方选择接收设备。", Toast.LENGTH_LONG).show();
                }
            }
        }));

        content.addView(sectionLabel("附近设备"));
        peerListContainer = new LinearLayout(this);
        peerListContainer.setOrientation(LinearLayout.VERTICAL);
        content.addView(peerListContainer);

        content.addView(secondaryButton("立即重新搜索", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                peerSignature = "";
                refreshFiles();
                Toast.makeText(ProbeActivity.this, "正在通过局域网广播搜索附近设备。", Toast.LENGTH_SHORT).show();
            }
        }));

        content.addView(sectionLabel("传输记录"));
        transferListContainer = new LinearLayout(this);
        transferListContainer.setOrientation(LinearLayout.VERTICAL);
        content.addView(transferListContainer);

        content.addView(smallNote("文件使用配对码派生的会话密钥逐块进行 AES‑GCM 认证加密。接收成功后保存到系统“下载/TwinBridge”。当前只支持同一 Wi‑Fi 或手机热点；没有局域网时，两台手机都需要联网才能后续增加中继传输。"));
        return wrapScroll(content);
    }

    private View createDeviceTab() {
        LinearLayout content = createPageContent();
        addHeader(content, "配对与后台", "设备和中继", "两台手机必须设置同一个配对码。配对码用于加密通知和认证附近文件传输。");

        content.addView(sectionLabel("同步概况"));
        deviceOverviewView = createTextCard("正在读取同步状态…");
        content.addView(deviceOverviewView);

        content.addView(sectionLabel("自定义设备名"));
        deviceNameInput = new EditText(this);
        deviceNameInput.setHint("REDMI / HONOR");
        deviceNameInput.setSingleLine(true);
        deviceNameInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        deviceNameInput.setTextColor(COLOR_INK);
        deviceNameInput.setHintTextColor(Color.rgb(148, 163, 184));
        deviceNameInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        deviceNameInput.setBackground(roundedStroke(COLOR_WHITE, Color.rgb(203, 213, 225), 14));
        deviceNameInput.setPadding(dp(14), dp(11), dp(14), dp(11));
        LinearLayout.LayoutParams deviceNameParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        deviceNameParams.bottomMargin = dp(9);
        content.addView(deviceNameInput, deviceNameParams);
        content.addView(secondaryButton("保存设备名", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                String savedName = SyncEngine.saveDeviceName(
                        ProbeActivity.this, deviceNameInput.getText().toString());
                deviceNameInput.setText(savedName);
                hideKeyboard();
                peerSignature = "";
                Toast.makeText(ProbeActivity.this, "通讯名字已更新为 " + savedName, Toast.LENGTH_SHORT).show();
                refreshCurrentTab();
            }
        }));
        content.addView(smallNote("最多 24 个字符。留空保存会恢复默认名称（REDMI / HONOR）。新名字会用于附近设备发现和后续发送的同步事件，无需重新配对。"));

        content.addView(sectionLabel("配对码"));
        pairInput = new EditText(this);
        pairInput.setHint("ABCD-EFGH-JKLM-NPQR");
        pairInput.setSingleLine(true);
        pairInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        pairInput.setTypeface(Typeface.MONOSPACE);
        pairInput.setTextColor(COLOR_INK);
        pairInput.setHintTextColor(Color.rgb(148, 163, 184));
        pairInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        pairInput.setBackground(roundedStroke(COLOR_WHITE, Color.rgb(203, 213, 225), 14));
        pairInput.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams inputParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inputParams.bottomMargin = dp(10);
        content.addView(pairInput, inputParams);

        content.addView(primaryButton("生成新配对码并保存", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                String code = SyncEngine.generatePairCode();
                pairInput.setText(code);
                SyncEngine.savePairCode(ProbeActivity.this, code);
                Toast.makeText(ProbeActivity.this, "新配对码已保存，请在另一台输入同一组。", Toast.LENGTH_LONG).show();
                peerSignature = "";
                refreshCurrentTab();
            }
        }));
        content.addView(secondaryButton("使用输入框中的配对码连接", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                String raw = pairInput.getText().toString();
                if (!SyncEngine.savePairCode(ProbeActivity.this, raw)) {
                    Toast.makeText(ProbeActivity.this, "配对码应为 16 位字母和数字。", Toast.LENGTH_LONG).show();
                } else {
                    pairInput.setText(SyncEngine.formatCode(raw));
                    hideKeyboard();
                    peerSignature = "";
                    Toast.makeText(ProbeActivity.this, "配对码已保存，中继和附近发现正在重连。", Toast.LENGTH_LONG).show();
                    refreshCurrentTab();
                }
            }
        }));

        content.addView(sectionLabel("中继服务器"));
        relayInput = new EditText(this);
        relayInput.setHint("https://ntfy.sh");
        relayInput.setSingleLine(true);
        relayInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        relayInput.setTypeface(Typeface.MONOSPACE);
        relayInput.setTextColor(COLOR_INK);
        relayInput.setHintTextColor(Color.rgb(148, 163, 184));
        relayInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        relayInput.setBackground(roundedStroke(COLOR_WHITE, Color.rgb(203, 213, 225), 14));
        relayInput.setPadding(dp(14), dp(11), dp(14), dp(11));
        LinearLayout.LayoutParams relayParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        relayParams.bottomMargin = dp(9);
        content.addView(relayInput, relayParams);
        content.addView(secondaryButton("保存中继地址并重新连接", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (SyncEngine.saveRelayUrl(ProbeActivity.this, relayInput.getText().toString())) {
                    relayInput.setText(SyncEngine.getRelayUrl(ProbeActivity.this));
                    hideKeyboard();
                    Toast.makeText(ProbeActivity.this, "中继地址已保存，正在重新连接。", Toast.LENGTH_LONG).show();
                    refreshCurrentTab();
                } else {
                    Toast.makeText(ProbeActivity.this, "请输入有效的 https:// 中继地址。", Toast.LENGTH_LONG).show();
                }
            }
        }));

        content.addView(sectionLabel("中继与运行状态"));
        deviceStatusView = createTextCard("正在读取状态…");
        content.addView(deviceStatusView);

        content.addView(sectionLabel("后台权限"));
        content.addView(secondaryButton("打开通知监听授权", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                openNotificationListenerSettings();
            }
        }));
        content.addView(secondaryButton("打开本应用通知设置", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                openAppNotificationSettings();
            }
        }));
        content.addView(secondaryButton("请求忽略电池优化", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                requestIgnoreBatteryOptimizations();
            }
        }));
        content.addView(secondaryButton("打开应用启动管理", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                openStartupManagement();
            }
        }));

        content.addView(smallNote("现在的中继是公共免费 ntfy：只转发端到端密文，不需要你购买服务器。当公共通道出现限速、连接不稳定或需要完全自控时，再换成自建中继或 QQ 官方机器人；届时只需替换中继地址与凭据，配对、加密、通知和文件直传逻辑无需重写。"));
        return wrapScroll(content);
    }

    private void refreshCurrentTab() {
        if (currentTab == TAB_FILES) {
            refreshFiles();
        } else if (currentTab == TAB_DEVICE) {
            refreshDevice();
        } else {
            refreshNotifications();
        }
    }

    private void refreshNotifications() {
        if (receiveSummaryView == null || localSummaryView == null) {
            return;
        }
        refreshHistoryCard(false);
        refreshHistoryCard(true);
        refreshOperationStatus();
    }

    private void refreshOperationStatus() {
        if (operationStatusView == null) {
            return;
        }
        SharedPreferences sync = getSharedPreferences(SyncEngine.PREFS, MODE_PRIVATE);
        String sendState = sync.getString(SyncEngine.KEY_LAST_SEND_STATE, "尚未发送");
        String sendDetail = sync.getString(SyncEngine.KEY_LAST_SEND_DETAIL, "");
        long sendAt = sync.getLong(SyncEngine.KEY_LAST_SEND_AT, 0L);
        long requestedAt = sync.getLong(SyncEngine.KEY_RESEND_REQUESTED_AT, 0L);
        long resultAt = sync.getLong(SyncEngine.KEY_RESEND_RESULT_AT, 0L);
        String scanResult = resultAt > 0L
                ? sync.getInt(SyncEngine.KEY_RESEND_RESULT_COUNT, 0) + " 条未读 · " + formatTime(resultAt)
                : requestedAt > 0L ? "等待另一端响应" : "无";
        operationStatusView.setText(
                "最近发送   " + sendState
                        + (TextUtils.isEmpty(sendDetail) ? "" : " · " + limit(sendDetail, 80))
                        + "\n发送时间   " + formatTime(sendAt)
                        + "\n刷新请求   " + formatTime(requestedAt)
                        + "\n扫描回执   " + scanResult
                        + "\n最近轮询   " + formatTime(sync.getLong(SyncEngine.KEY_RELAY_LAST_POLL_AT, 0L)));
    }

    private View createExpandableHistoryCard(final boolean localHistory) {
        LinearLayout card = createCardContainer();

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setClickable(true);
        header.setFocusable(true);
        header.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (localHistory) {
                    localExpanded = !localExpanded;
                } else {
                    receiveExpanded = !receiveExpanded;
                }
                refreshHistoryCard(localHistory);
            }
        });

        TextView summary = new TextView(this);
        summary.setTextColor(COLOR_INK);
        summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        summary.setLineSpacing(dp(4), 1f);
        header.addView(summary, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView toggle = new TextView(this);
        toggle.setTextColor(COLOR_ACCENT_DARK);
        toggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        toggle.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams toggleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        toggleParams.topMargin = dp(10);
        header.addView(toggle, toggleParams);
        card.addView(header);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClickable(true);
        list.setFocusable(true);
        list.setVisibility(View.GONE);
        LinearLayout.LayoutParams listParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        listParams.topMargin = dp(14);
        card.addView(list, listParams);

        if (localHistory) {
            localSummaryView = summary;
            localToggleView = toggle;
            localHistoryContainer = list;
        } else {
            receiveSummaryView = summary;
            receiveToggleView = toggle;
            receiveHistoryContainer = list;
        }
        return card;
    }

    private static final class HistoryGroup {
        final String key;
        final boolean conversation;
        final List<MessageHistoryStore.Entry> entries = new ArrayList<>();

        HistoryGroup(String key, boolean conversation) {
            this.key = key;
            this.conversation = conversation;
        }
    }

    private List<HistoryGroup> buildTopLevelGroups(List<MessageHistoryStore.Entry> entries) {
        java.util.LinkedHashMap<String, HistoryGroup> groups = new java.util.LinkedHashMap<>();
        for (MessageHistoryStore.Entry entry : entries) {
            boolean conversation = entry.isConversationMessage();
            String key = conversation
                    ? "conversation:" + entry.conversationKey()
                    : "single:" + entry.id;
            HistoryGroup group = groups.get(key);
            if (group == null) {
                if (groups.size() >= 10) {
                    continue;
                }
                group = new HistoryGroup(key, conversation);
                groups.put(key, group);
            }
            if (group.entries.size() < 10) {
                group.entries.add(entry);
            }
        }
        return new ArrayList<>(groups.values());
    }

    private void refreshHistoryCard(boolean localHistory) {
        TextView summary = localHistory ? localSummaryView : receiveSummaryView;
        TextView toggle = localHistory ? localToggleView : receiveToggleView;
        LinearLayout container = localHistory ? localHistoryContainer : receiveHistoryContainer;
        boolean expanded = localHistory ? localExpanded : receiveExpanded;
        if (summary == null || toggle == null || container == null) {
            return;
        }

        List<MessageHistoryStore.Entry> entries = localHistory
                ? MessageHistoryStore.loadLocal(this)
                : MessageHistoryStore.loadReceived(this);
        String emptyText = localHistory ? "暂无本机捕获记录" : "暂无接收消息";
        List<HistoryGroup> groups = buildTopLevelGroups(entries);
        if (groups.isEmpty()) {
            summary.setText(emptyText + "\n" + (localHistory
                    ? "微信、QQ、短信或来电通知到达后，会自动记录在这里。"
                    : "另一台手机同步过来的通知会记录在这里。"));
            toggle.setText("暂无记录");
            container.setVisibility(View.GONE);
            container.removeAllViews();
            if (localHistory) {
                localHistorySignature = "";
            } else {
                receiveHistorySignature = "";
            }
            return;
        }

        MessageHistoryStore.Entry latest = entries.get(0);
        summary.setText(
                "最新 · " + latest.appName + "  " + formatTime(latest.time) + "\n"
                        + titleFor(latest) + "\n"
                        + limit(bodyFor(latest), 90));
        toggle.setText(expanded
                ? "▾ 收起"
                : "▸ 展开最近 " + groups.size() + " 张卡片");
        container.setVisibility(expanded ? View.VISIBLE : View.GONE);

        StringBuilder signatureBuilder = new StringBuilder();
        for (HistoryGroup group : groups) {
            signatureBuilder.append(group.key).append('[');
            for (MessageHistoryStore.Entry entry : group.entries) {
                signatureBuilder.append(entry.id).append('|')
                        .append(entry.action).append('|')
                        .append(entry.time).append('|')
                        .append(entry.title).append('|')
                        .append(entry.body).append(';');
            }
            signatureBuilder.append(']');
        }
        String signature = signatureBuilder.toString();
        String previousSignature = localHistory ? localHistorySignature : receiveHistorySignature;
        if (expanded && (!signature.equals(previousSignature) || container.getChildCount() == 0)) {
            renderHistoryList(container, groups, localHistory);
            if (localHistory) {
                localHistorySignature = signature;
            } else {
                receiveHistorySignature = signature;
            }
        }
    }

    private void renderHistoryList(LinearLayout container, List<HistoryGroup> groups, boolean localHistory) {
        container.removeAllViews();
        for (final HistoryGroup group : groups) {
            if (!group.conversation) {
                LinearLayout single = new LinearLayout(this);
                single.setOrientation(LinearLayout.VERTICAL);
                single.setBackground(roundedStroke(Color.rgb(248, 250, 252), Color.rgb(226, 232, 240), 14));
                single.setPadding(dp(12), dp(11), dp(12), dp(11));
                LinearLayout.LayoutParams singleParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                singleParams.bottomMargin = dp(9);
                single.setLayoutParams(singleParams);
                single.addView(createHistoryEntryView(group.entries.get(0)));
                container.addView(single);
                continue;
            }

            final String stateKey = (localHistory ? "local:" : "received:") + group.key;
            final boolean stackExpanded = expandedConversationKeys.contains(stateKey);
            final LinearLayout stack = new LinearLayout(this);
            stack.setOrientation(LinearLayout.VERTICAL);
            stack.setBackground(roundedStroke(Color.rgb(248, 250, 252),
                    group.entries.size() > 1 ? Color.rgb(153, 225, 217) : Color.rgb(226, 232, 240), 14));
            stack.setPadding(dp(12), dp(11), dp(12), dp(11));
            LinearLayout.LayoutParams stackParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stackParams.bottomMargin = dp(9);
            stack.setLayoutParams(stackParams);
            stack.setClickable(true);
            stack.setFocusable(true);

            LinearLayout stackHeader = new LinearLayout(this);
            stackHeader.setOrientation(LinearLayout.HORIZONTAL);
            stackHeader.setGravity(Gravity.CENTER_VERTICAL);

            TextView stackTitle = new TextView(this);
            stackTitle.setText(group.entries.get(0).appName + " · 同一会话 · "
                    + group.entries.size() + " 条");
            stackTitle.setTextColor(COLOR_ACCENT_DARK);
            stackTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            stackTitle.setTypeface(Typeface.DEFAULT_BOLD);
            stackHeader.addView(stackTitle, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView stackAction = new TextView(this);
            stackAction.setText(stackExpanded ? "▾ 收起" : "▸ 展开");
            stackAction.setTextColor(COLOR_ACCENT_DARK);
            stackAction.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            stackAction.setTypeface(Typeface.DEFAULT_BOLD);
            stackHeader.addView(stackAction);
            stack.addView(stackHeader, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            if (stackExpanded) {
                View headerDivider = new View(this);
                headerDivider.setBackgroundColor(Color.rgb(226, 232, 240));
                LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
                dividerParams.topMargin = dp(9);
                dividerParams.bottomMargin = dp(10);
                stack.addView(headerDivider, dividerParams);
                for (int index = 0; index < group.entries.size(); index++) {
                    if (index > 0) {
                        View divider = new View(this);
                        divider.setBackgroundColor(Color.rgb(226, 232, 240));
                        LinearLayout.LayoutParams itemDividerParams = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
                        itemDividerParams.topMargin = dp(10);
                        itemDividerParams.bottomMargin = dp(10);
                        stack.addView(divider, itemDividerParams);
                    }
                    stack.addView(createHistoryEntryView(group.entries.get(index)));
                }
            } else {
                LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                previewParams.topMargin = dp(9);
                stack.addView(createHistoryEntryView(group.entries.get(0)), previewParams);
            }

            stack.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    if (!expandedConversationKeys.remove(stateKey)) {
                        expandedConversationKeys.add(stateKey);
                    }
                    List<MessageHistoryStore.Entry> entries = localHistory
                            ? MessageHistoryStore.loadLocal(ProbeActivity.this)
                            : MessageHistoryStore.loadReceived(ProbeActivity.this);
                    renderHistoryList(container, buildTopLevelGroups(entries), localHistory);
                }
            });
            container.addView(stack);
        }
    }

    private View createHistoryEntryView(MessageHistoryStore.Entry entry) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);

        TextView meta = new TextView(this);
        meta.setText(entry.appName + "  ·  " + formatTime(entry.time));
        meta.setTextColor(entry.isDismiss() ? Color.rgb(180, 83, 9) : COLOR_MUTED);
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        meta.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(meta);

        TextView title = new TextView(this);
        title.setText(titleFor(entry));
        title.setTextColor(COLOR_INK);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleParams.topMargin = dp(4);
        row.addView(title, titleParams);

        TextView body = new TextView(this);
        body.setText(bodyFor(entry));
        body.setTextColor(Color.rgb(51, 65, 85));
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        body.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyParams.topMargin = dp(3);
        row.addView(body, bodyParams);
        return row;
    }

    private String titleFor(MessageHistoryStore.Entry entry) {
        if (entry.isDismiss()) {
            return "撤回消息";
        }
        return TextUtils.isEmpty(entry.title) ? "（未提供标题）" : entry.title;
    }

    private String bodyFor(MessageHistoryStore.Entry entry) {
        if (entry.isDismiss()) {
            return "对方撤回了一条" + entry.appName + "通知";
        }
        return TextUtils.isEmpty(entry.body) ? "（未提供正文）" : entry.body;
    }

    private void refreshFiles() {
        if (fileStatusView == null) {
            return;
        }
        boolean paired = !TextUtils.isEmpty(SyncEngine.getStoredCode(this));
        List<DirectTransferEngine.PeerInfo> peers = DirectTransferEngine.snapshotPeers();
        String status;
        if (!paired) {
            status = "尚未设置配对码\n请到“设备”页设置相同配对码后，再返回搜索附近设备。";
        } else if (peers.isEmpty()) {
            status = "正在搜索附近设备…\n请确认两台手机都打开应用，并连接同一 Wi‑Fi 或手机热点。";
        } else {
            status = "已发现 " + peers.size() + " 台附近设备\n双方配对码一致，可以开始加密直传。";
        }
        fileStatusView.setText(status);

        StringBuilder signature = new StringBuilder();
        for (DirectTransferEngine.PeerInfo peer : peers) {
            signature.append(peer.deviceId).append('|').append(peer.host).append('|').append(peer.label).append(';');
        }
        if (!signature.toString().equals(peerSignature)) {
            peerSignature = signature.toString();
            peerListContainer.removeAllViews();
            if (peers.isEmpty()) {
                peerListContainer.addView(createTextCard(paired
                        ? "等待附近设备上线…\n如果一直搜索不到，请检查手机热点是否允许设备互访，或关闭 Wi‑Fi 的“客户端隔离”。"
                        : "设置配对码后才会广播附近的已配对设备。"));
            } else {
                for (final DirectTransferEngine.PeerInfo peer : peers) {
                    peerListContainer.addView(createPeerCard(peer));
                }
            }
        }

        transferListContainer.removeAllViews();
        List<DirectTransferEngine.TransferInfo> transfers = DirectTransferEngine.snapshotTransfers();
        if (transfers.isEmpty()) {
            transferListContainer.addView(createTextCard("暂无文件传输记录。\n选择文件后，这里会显示连接、进度、速度和保存位置。"));
        } else {
            for (DirectTransferEngine.TransferInfo transfer : transfers) {
                transferListContainer.addView(createTransferCard(transfer));
            }
        }
    }

    private View createPeerCard(final DirectTransferEngine.PeerInfo peer) {
        LinearLayout card = createCardContainer();

        TextView title = new TextView(this);
        title.setText(peer.label);
        title.setTextColor(COLOR_INK);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(title);

        TextView detail = new TextView(this);
        detail.setText("● 在线   " + peer.host + " · 加密直连");
        detail.setTextColor(COLOR_ACCENT_DARK);
        detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams detailParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        detailParams.topMargin = dp(4);
        detailParams.bottomMargin = dp(12);
        card.addView(detail, detailParams);

        card.addView(primaryButton("发送文件给此设备", new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                openFilePicker(peer.deviceId);
            }
        }));
        return card;
    }

    private View createTransferCard(DirectTransferEngine.TransferInfo transfer) {
        LinearLayout card = createCardContainer();
        TextView title = new TextView(this);
        title.setText((transfer.outgoing ? "发送 · " : "接收 · ") + transfer.fileName);
        title.setTextColor(COLOR_INK);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(title);

        String progressText;
        if (transfer.totalBytes > 0L) {
            int percent = (int) Math.min(100L, transfer.transferredBytes * 100L / transfer.totalBytes);
            progressText = transfer.status + " · " + percent + "% · "
                    + formatBytes(transfer.transferredBytes) + " / " + formatBytes(transfer.totalBytes);
            if (transfer.speedBytesPerSecond > 0L) {
                progressText += " · " + formatBytes(transfer.speedBytesPerSecond) + "/s";
            }
        } else {
            progressText = transfer.status + (transfer.transferredBytes > 0L
                    ? " · " + formatBytes(transfer.transferredBytes) : "");
        }

        TextView state = new TextView(this);
        state.setText(progressText);
        state.setTextColor("发送失败".equals(transfer.status) || "接收失败".equals(transfer.status)
                ? Color.rgb(185, 28, 28) : COLOR_MUTED);
        state.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams stateParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stateParams.topMargin = dp(5);
        stateParams.bottomMargin = dp(8);
        card.addView(state, stateParams);

        ProgressBar progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(ColorStateList.valueOf(COLOR_ACCENT));
        int value;
        if (transfer.totalBytes > 0L) {
            value = (int) Math.min(1000L, transfer.transferredBytes * 1000L / transfer.totalBytes);
        } else {
            value = "发送成功".equals(transfer.status) || "接收成功".equals(transfer.status) ? 1000 : 0;
        }
        progress.setProgress(value);
        card.addView(progress, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10)));

        if (!TextUtils.isEmpty(transfer.message)) {
            TextView message = new TextView(this);
            message.setText(transfer.message);
            message.setTextColor("发送失败".equals(transfer.status) || "接收失败".equals(transfer.status)
                    ? Color.rgb(185, 28, 28) : COLOR_MUTED);
            message.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            LinearLayout.LayoutParams messageParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            messageParams.topMargin = dp(6);
            card.addView(message, messageParams);
        }
        return card;
    }

    private void refreshDevice() {
        if (deviceStatusView == null || deviceOverviewView == null) {
            return;
        }
        long now = System.currentTimeMillis();
        SharedPreferences sync = getSharedPreferences(SyncEngine.PREFS, MODE_PRIVATE);
        SharedPreferences capture = getSharedPreferences(ProbeNotificationListener.PREFS, MODE_PRIVATE);
        String code = SyncEngine.getStoredCode(this);
        String pairing = TextUtils.isEmpty(code) ? "未设置" : "已设置 · 尾号 " + code.substring(code.length() - 4);
        long relayTime = sync.getLong(SyncEngine.KEY_RELAY_UPDATED_AT, 0L);
        long listenerHeartbeat = capture.getLong(ProbeNotificationListener.KEY_LISTENER_HEARTBEAT, 0L);
        long guardHeartbeat = capture.getLong(ProbeGuardService.KEY_HEARTBEAT, 0L);
        boolean listenerFresh = isListenerAccessGranted() && listenerHeartbeat > 0L && now - listenerHeartbeat < 30_000L;
        boolean guardFresh = capture.getBoolean(ProbeGuardService.KEY_RUNNING, false)
                && guardHeartbeat > 0L && now - guardHeartbeat < 60_000L;
        String relayState = sync.getString(SyncEngine.KEY_RELAY_STATE, "未启动");
        boolean relayConnected = "已连接".equals(relayState);
        long resendRequestedAt = sync.getLong(SyncEngine.KEY_RESEND_REQUESTED_AT, 0L);
        long resendResultAt = sync.getLong(SyncEngine.KEY_RESEND_RESULT_AT, 0L);
        String resendResult = resendResultAt > 0L
                ? sync.getInt(SyncEngine.KEY_RESEND_RESULT_COUNT, 0) + " 条 · " + formatTime(resendResultAt)
                : resendRequestedAt > 0L ? "等待另一端响应" : "无";
        deviceOverviewView.setText(
                "中继连接   " + relayState + "\n"
                        + "通知监听   " + (listenerFresh ? "正常" : "异常或未授权") + "\n"
                        + "发送成功   " + sync.getInt(SyncEngine.KEY_SENT_COUNT, 0) + " 条\n"
                        + "接收成功   " + sync.getInt(SyncEngine.KEY_RECEIVED_COUNT, 0) + " 条\n"
                        + "同步范围   微信 / QQ / 默认短信 / 来电"
                        + (relayConnected ? "" : "\n中继详情   "
                        + limit(sync.getString(SyncEngine.KEY_RELAY_DETAIL, ""), 100)));
        deviceStatusView.setText(
                "设备   " + SyncEngine.getDeviceLabel(this) + "\n"
                        + "配对   " + pairing + "\n"
                        + "中继地址   " + SyncEngine.getRelayUrl(this) + "\n"
                        + "详情   " + limit(sync.getString(SyncEngine.KEY_RELAY_DETAIL, "等待后台服务"), 100) + "\n"
                        + "更新时间   " + formatTime(relayTime) + "\n"
                        + "最近轮询   " + formatTime(sync.getLong(SyncEngine.KEY_RELAY_LAST_POLL_AT, 0L)) + "\n"
                        + "前台服务   " + (guardFresh ? "运行中" : "未运行") + "\n"
                        + "电池优化   " + (isIgnoringBatteryOptimizations() ? "已忽略" : "未忽略") + "\n"
                        + "最近发送   " + sync.getString(SyncEngine.KEY_LAST_SEND_STATE, "尚未发送")
                        + (TextUtils.isEmpty(sync.getString(SyncEngine.KEY_LAST_SEND_DETAIL, "")) ? ""
                        : " · " + limit(sync.getString(SyncEngine.KEY_LAST_SEND_DETAIL, ""), 70)) + "\n"
                        + "刷新请求   " + formatTime(resendRequestedAt) + "\n"
                        + "扫描结果   " + resendResult);
    }

    private void openFilePicker(String peerId) {
        if (TextUtils.isEmpty(SyncEngine.getStoredCode(this))) {
            Toast.makeText(this, "请先到“设备”页设置配对码。", Toast.LENGTH_LONG).show();
            return;
        }
        selectedPeerId = peerId;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQUEST_PICK_FILES);
        } catch (Throwable error) {
            Toast.makeText(this, "无法打开系统文件选择器。", Toast.LENGTH_LONG).show();
        }
    }

    private void rememberUriPermission(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Throwable ignored) {
            // Temporary read permission is sufficient for the immediate transfer.
        }
    }

    private void hideKeyboard() {
        try {
            InputMethodManager manager = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (manager != null) {
                View focus = getCurrentFocus();
                if (focus != null) {
                    manager.hideSoftInputFromWindow(focus.getWindowToken(), 0);
                }
            }
        } catch (Throwable ignored) {
            // Keyboard may already be closed.
        }
    }

    private boolean isListenerAccessGranted() {
        ComponentName component = new ComponentName(this, ProbeNotificationListener.class);
        if (Build.VERSION.SDK_INT >= 27) {
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            return manager != null && manager.isNotificationListenerAccessGranted(component);
        }
        String enabled = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return !TextUtils.isEmpty(enabled)
                && (enabled.contains(component.flattenToString()) || enabled.contains(component.flattenToShortString()));
    }

    private void ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
        }
    }

    private void openAppNotificationSettings() {
        try {
            Intent intent;
            if (Build.VERSION.SDK_INT >= 26) {
                intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            } else {
                intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName()));
            }
            startActivity(intent);
        } catch (Throwable error) {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Throwable ignored) {
                Toast.makeText(this, "无法打开应用通知设置。", Toast.LENGTH_LONG).show();
            }
        }
    }

    private void openNotificationListenerSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        } catch (Throwable firstError) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Throwable secondError) {
                Toast.makeText(this, "无法打开系统设置。", Toast.LENGTH_LONG).show();
            }
        }
    }

    private boolean isIgnoringBatteryOptimizations() {
        PowerManager manager = (PowerManager) getSystemService(POWER_SERVICE);
        return manager != null && manager.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void requestIgnoreBatteryOptimizations() {
        if (isIgnoringBatteryOptimizations()) {
            Toast.makeText(this, "本应用已经在电池优化白名单中。", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable firstError) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable secondError) {
                Toast.makeText(this, "无法打开电池优化设置。", Toast.LENGTH_LONG).show();
            }
        }
    }

    private void openStartupManagement() {
        ComponentName[] candidates = new ComponentName[]{
                new ComponentName("com.huawei.systemmanager",
                        "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                new ComponentName("com.hihonor.systemmanager",
                        "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
        };
        for (ComponentName candidate : candidates) {
            try {
                startActivity(new Intent().setComponent(candidate));
                return;
            } catch (Throwable ignored) {
                // Try the next OEM component.
            }
        }
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
            Toast.makeText(this, "已打开应用详情；请在系统设置中调整自启动和后台活动。", Toast.LENGTH_LONG).show();
        } catch (Throwable error) {
            Toast.makeText(this, "无法打开应用启动管理。", Toast.LENGTH_LONG).show();
        }
    }

    private LinearLayout createPageContent() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(22), dp(18), dp(30));
        return content;
    }

    private ScrollView wrapScroll(LinearLayout content) {
        ScrollView scrollView = new ScrollView(this);
        scrollView.setFillViewport(true);
        scrollView.setBackgroundColor(COLOR_BG);
        scrollView.setFitsSystemWindows(true);
        scrollView.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scrollView;
    }

    private void addHeader(LinearLayout content, String badge, String title, String subtitle) {
        TextView badgeView = new TextView(this);
        badgeView.setText(badge);
        badgeView.setTextColor(COLOR_ACCENT_DARK);
        badgeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        badgeView.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(badgeView);

        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextColor(COLOR_INK);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 29);
        titleView.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleParams.topMargin = dp(3);
        content.addView(titleView, titleParams);

        TextView subtitleView = new TextView(this);
        subtitleView.setText(subtitle);
        subtitleView.setTextColor(COLOR_MUTED);
        subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        subtitleView.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams subtitleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subtitleParams.topMargin = dp(7);
        subtitleParams.bottomMargin = dp(16);
        content.addView(subtitleView, subtitleParams);
    }

    private TextView sectionLabel(String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextColor(COLOR_ACCENT_DARK);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(7);
        params.bottomMargin = dp(8);
        label.setLayoutParams(params);
        return label;
    }

    private LinearLayout createCardContainer() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(COLOR_WHITE, 18));
        card.setElevation(dp(2));
        card.setPadding(dp(16), dp(15), dp(16), dp(15));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(12);
        card.setLayoutParams(params);
        return card;
    }

    private TextView createTextCard(String text) {
        TextView card = new TextView(this);
        card.setText(text);
        card.setTextColor(COLOR_INK);
        card.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        card.setLineSpacing(dp(4), 1f);
        card.setTextIsSelectable(true);
        card.setBackground(rounded(COLOR_WHITE, 18));
        card.setElevation(dp(2));
        card.setPadding(dp(16), dp(15), dp(16), dp(15));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(12);
        card.setLayoutParams(params);
        return card;
    }

    private TextView smallNote(String text) {
        TextView note = new TextView(this);
        note.setText(text);
        note.setTextColor(COLOR_MUTED);
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        note.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(5);
        params.bottomMargin = dp(10);
        note.setLayoutParams(params);
        return note;
    }

    private Button primaryButton(String label, View.OnClickListener listener) {
        return styledButton(label, COLOR_ACCENT, COLOR_WHITE, listener, true);
    }

    private Button secondaryButton(String label, View.OnClickListener listener) {
        return styledButton(label, COLOR_WHITE, COLOR_INK, listener, false);
    }

    private Button styledButton(String label, int background, int textColor,
                                View.OnClickListener listener, boolean primary) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(textColor);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        button.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(14), dp(12), dp(14), dp(12));
        button.setMinHeight(dp(48));
        button.setStateListAnimator(null);
        Drawable base = primary ? rounded(background, 15) : roundedStroke(background, Color.rgb(203, 213, 225), 15);
        button.setBackground(new RippleDrawable(
                ColorStateList.valueOf(primary ? Color.argb(45, 255, 255, 255) : Color.argb(30, 0, 0, 0)),
                base, null));
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(9);
        button.setLayoutParams(params);
        return button;
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radiusDp));
        return drawable;
    }

    private GradientDrawable roundedStroke(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable drawable = rounded(fillColor, radiusDp);
        drawable.setStroke(dp(1), strokeColor);
        return drawable;
    }

    private String formatTime(long timestamp) {
        if (timestamp == 0L) {
            return "无";
        }
        return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(new Date(timestamp));
    }

    private String formatBytes(long bytes) {
        if (bytes < 1024L) {
            return bytes + " B";
        }
        double value = bytes;
        String[] units = new String[]{"KB", "MB", "GB", "TB"};
        int unit = -1;
        do {
            value /= 1024.0;
            unit++;
        } while (value >= 1024.0 && unit < units.length - 1);
        return String.format(Locale.ROOT, unit == 0 ? "%.1f %s" : "%.2f %s", value, units[unit]);
    }

    private String limit(String value, int maximumCharacters) {
        if (value == null) {
            return "";
        }
        return value.length() <= maximumCharacters ? value : value.substring(0, maximumCharacters) + "…";
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
