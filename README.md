# 双桥 TwinBridge

双桥是一个面向两台 Android 手机的个人互传工具：把微信、QQ、短信和来电提醒加密同步到另一台手机，并在同一个 Wi‑Fi 或手机热点下直接、加密地传输文件。

项目使用原生 Android Java API 实现，不依赖 Google Play 服务、AndroidX、Compose 或原生 `.so` 库，最低支持 Android 6.0（API 23）。

## 功能

- **加密通知同步**：通过可替换的 ntfy 兼容中继传输端到端加密的通知事件。
- **消息与来电**：支持微信、QQ、系统默认短信应用和 `CATEGORY_CALL` 来电通知。
- **三级消息浏览**：通知页板块 → 最多 10 张一级卡片 → 微信/QQ 同一会话内最多 10 条消息。
- **撤回记录**：原消息与“撤回消息”动作分别保存。
- **噪音过滤**：自动过滤权限提示、系统服务、常驻通知、进度条和非消息类系统通知。
- **手动补发**：接收端可请求另一端重新扫描通知栏中的未读通知并重发，重复事件自动去重。
- **附近文件直传**：同一局域网或手机热点下自动发现设备，使用 AES‑GCM 分块认证加密传输文件，支持多文件队列和进度/速度显示。
- **自定义设备名**：设备页可以设置最多 24 个字符的通讯名字；留空恢复默认的 `REDMI` / `HONOR` 名称。
- **后台守护**：前台服务、监听心跳、看门狗、自动重绑、开机恢复和电池优化入口。

## 当前边界

- 这是个人设备间同步工具，不是即时通信软件的替代品，也没有经过第三方安全审计。
- 公共 `https://ntfy.sh` 只适合验证和个人使用，不提供 SLA；国内网络质量取决于运营商。
- 文件传输目前只支持同一 Wi‑Fi 或手机热点，尚未实现 Wi‑Fi Direct 无路由器直连、蓝牙传输、断点续传和蜂窝文件中转。
- 来电只同步通知，不能接听、挂断或转接原通话。
- 刷新补发只扫描通知栏中仍未清除的通知；已经清除的通知不会重新发送。
- 部分厂商会限制后台服务。请按设备页提示关闭电池优化并允许自启动/后台活动；“强行停止”后需要手动重新打开应用。

## 环境要求

- 两台 Android 6.0（API 23）及以上手机，建议 Android 10 及以上。
- 通知同步需要联网，默认使用 `https://ntfy.sh`，也可以换成 HTTPS 的 ntfy 兼容自建服务。
- 文件直传需要两台手机连接同一个 Wi‑Fi，或一台手机开启热点、另一台连接热点。

## 安装与使用

1. 在两台手机安装同一个 APK。
2. 打开应用，授予通知权限并开启“通知使用权/通知监听”。
3. 按系统提示关闭电池优化，并在荣耀/小米等设备上允许自启动和后台活动。
4. 在“设备”页生成配对码，通过可信方式发送给另一台手机并输入同一组配对码。
5. 两台手机都显示中继“已连接”后，在“通知”页发送端到端测试消息。
6. 文件传输：两台手机连接同一网络，进入“文件”页，等待附近设备出现后选择文件发送。接收文件保存在系统“下载/TwinBridge”。

配对码等同于密码。不要把它发送到公开群聊或截图到公共网络。

## 构建

需要 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0。

```bash
export ANDROID_HOME=/path/to/android-sdk
./gradlew assembleDebug
```

Windows：

```powershell
$env:ANDROID_HOME = "C:\path\to\android-sdk"
.\gradlew.bat assembleDebug
```

Debug APK 输出到 `app/build/outputs/apk/debug/`。

### 签名 Release

仓库不包含任何签名密钥。请通过环境变量或 Gradle 属性提供自己的密钥：

```bash
export TWINBRIDGE_KEYSTORE=/secure/path/release.p12
export TWINBRIDGE_KEYSTORE_PASSWORD=your-store-password
export TWINBRIDGE_KEY_ALIAS=your-key-alias
export TWINBRIDGE_KEY_PASSWORD=your-key-password
./gradlew assembleRelease
```

如果未提供密钥，`assembleRelease` 会生成未签名 APK。切勿把 `.jks`、`.keystore`、`.p12`、密码或带有个人配对码的状态文件提交到 Git。

## 权限说明

| 权限 | 用途 |
| --- | --- |
| 通知使用权（系统特殊权限） | 读取允许同步的通知，并镜像另一台手机的通知 |
| `POST_NOTIFICATIONS`（Android 13+） | 显示前台守护通知、镜像通知和传输结果 |
| `INTERNET` / `ACCESS_NETWORK_STATE` | 连接通知中继 |
| `ACCESS_WIFI_STATE` / `CHANGE_WIFI_MULTICAST_STATE` | 局域网广播发现附近设备 |
| `FOREGROUND_SERVICE*` | 保持监听、中继和附近传输 |
| `RECEIVE_BOOT_COMPLETED` | 重启后尝试恢复前台守护 |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 引导用户关闭电池优化 |

应用不申请 `READ_SMS`、`RECEIVE_SMS`、`READ_CONTACTS`、`READ_PHONE_STATE` 或通话记录权限。短信和来电只从系统通知层读取。

## 安全与隐私

- 配对码通过 PBKDF2‑HMAC‑SHA256（120,000 次）派生 ntfy 主题和 256 位 AES 密钥；该算法不依赖新系统版本的 JCE Provider，在 Android 6 到 Android 16+ 上结果一致。
- 通知事件使用 AES‑256‑GCM 加密。公共中继可以看到派生主题、收发时间和密文大小，不能读取标题或正文。
- 局域网文件使用配对码和每次连接的随机盐派生会话密钥，每个 256 KB 分块单独进行 AES‑GCM 认证加密。
- 局域网发现广播会暴露设备通讯名字、局域网地址和配对指纹；配对指纹不能直接还原配对码。
- 当前采用共享配对码的对称模型，适合个人验证。生产级身份认证应升级为扫码交换设备公钥、非对称密钥交换、Android Keystore 和密钥轮换。

更多设计说明见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)，安全问题见 [SECURITY.md](SECURITY.md)。

## 项目结构

```text
app/src/main/java/com/twobridge/probe/
  ProbeActivity.java              三页主界面与历史卡片交互
  ProbeNotificationListener.java  通知监听、心跳、未读通知重发
  NotificationNoiseFilter.java    系统噪音过滤
  SyncEngine.java                 配对、KDF、ntfy 中继与通知镜像
  MessageHistoryStore.java        本机/接收历史与去重数据
  DirectTransferEngine.java       局域网发现与加密 TCP 文件传输
  ProbeGuardService.java          前台同步服务
  ProbeWatchdogReceiver.java      定时看门狗
  ProbeBootReceiver.java          开机/更新恢复
```

包名 `com.twobridge.probe` 和 `Probe*` 组件名属于早期原型的兼容标识，升级时保留它们可以继承已经授予的通知监听权限。

## 贡献

欢迎提交 Issue 和 Pull Request。请先阅读 [CONTRIBUTING.md](CONTRIBUTING.md)。提交日志、截图或调试信息前，请删除配对码、真实通知内容、设备标识、IP 地址和个人中继地址。

## 许可证

[MIT License](LICENSE)
