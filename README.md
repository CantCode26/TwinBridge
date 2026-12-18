<div align="center">

# 双桥 TwinBridge

**两台 Android 手机之间的加密通知同步与附近文件直传工具**

<a href="https://github.com/CantCode26/TwinBridge/releases/download/v3.3.5/TwinBridge-v3.3.5.apk">
  <img alt="下载最新版 APK v3.3.5" src="https://img.shields.io/badge/⬇️_下载最新版_APK-v3.3.5-0D8B80?style=for-the-badge" />
</a>

[⬇️ 直接下载 APK](https://github.com/CantCode26/TwinBridge/releases/download/v3.3.5/TwinBridge-v3.3.5.apk) · [GitHub Releases](../../releases/latest) · [SHA-256 校验值](dist/SHA256SUMS.txt) · [MIT License](LICENSE)

</div>

> [!WARNING]
> **这是一个处于早期阶段的意向调查项目，目前还比较不完整。**
>
> 当前版本主要用于验证“Android 双机通知同步 + 附近文件直传”是否真的有需求，图标、UI、兼容性、稳定性和文档都还有很大的完善空间。
>
> 欢迎在 [Issues](../../issues) 提出你的使用场景、功能需求或改进建议，也非常欢迎提交 Pull Request 一起开发。**如果你使用苹果或华为 HarmonyOS NEXT，也欢迎在 Issue 中表达需求**；如果需求足够多，后续可以尝试探索其他平台。

> [!NOTE]
> **关于回复速度与联系作者**
>
> 我可能无法及时回复 GitHub Issue。提交 Issue 仍然非常有帮助，我会尽量查看；如果你有重要反馈、合作意向，或希望直接联系作者，建议发送邮件至 [2026003061@mails.cust.edu.cn](mailto:2026003061@mails.cust.edu.cn) 或 [2705509583@qq.com](mailto:2705509583@qq.com)。

> [!IMPORTANT]
> **适用范围：Android 手机之间。** 当前支持 Android 6.0 及以上版本，已在 Android 10（HONOR）与 Android 16（REDMI / 澎湃 OS 3）真机上验证。暂不支持 iOS、HarmonyOS NEXT、Windows 或 macOS 客户端。

## 这个项目解决什么问题

当你同时使用两台 Android 手机，却缺少统一的系统级互传协议时，消息提醒和文件往往需要在两台设备之间来回切换。双桥尝试用同一个应用打通两件事：

- 把一台手机上的重要通知加密同步到另一台手机；
- 在两台手机连接同一 Wi‑Fi 或手机热点时直接、加密地传输文件。

项目不依赖 root、Google Play 服务或厂商私有协议，也不申请读取短信数据库、联系人或通话记录。

## 主要功能

- **加密通知同步**：支持微信、QQ、系统默认短信应用和系统来电通知。
- **消息镜像与撤回**：在另一台手机显示镜像通知，并记录原消息与撤回动作。
- **按需补发**：接收端可以请求另一端重新扫描未读通知并重发，避免网络短暂中断造成漏收。
- **噪音过滤**：自动剔除权限调用提示、常驻服务卡片和其他系统噪音。
- **附近文件直传**：同一局域网或手机热点下自动发现设备，支持多文件队列、进度、速度和完整性校验。
- **后台守护**：前台同步服务、心跳与看门狗，尽量降低国产系统清理后台造成的漏消息。
- **自定义设备名**：可以把设备通讯名字改成自己喜欢的名称。
- **原生轻量实现**：纯 Android Java API，无第三方运行时依赖，无原生 `.so` 库，安装包不到 100 KB。

## 界面截图

<p align="center">
  <img src="docs/screenshots/notifications.jpg" width="30%" alt="通知同步页面" />
  &nbsp;
  <img src="docs/screenshots/file-transfer.jpg" width="30%" alt="文件直传页面" />
  &nbsp;
  <img src="docs/screenshots/device-settings.jpg" width="30%" alt="设备和配对页面" />
</p>
<p align="center">
  <sub>通知同步 · 文件直传 · 设备与中继（配对码、局域网地址和中继地址已打码）</sub>
</p>

## 下载与安装

### 最新版本：TwinBridge v3.3.5

**➡️ [下载 TwinBridge-v3.3.5.apk（GitHub Release 直链）](https://github.com/CantCode26/TwinBridge/releases/download/v3.3.5/TwinBridge-v3.3.5.apk)**

点击上面的 Release 直链会直接开始下载 APK，不再先打开 GitHub 的文件预览页面。也可以在 [GitHub Releases](../../releases/latest) 中查看全部版本。

- 包名：`com.twobridge.probe`
- 最低系统：Android 6.0（API 23）
- 文件大小：约 103 KB
- SHA-256：`2b14ea8ba6a02c8a84c17e7e5bb1cc150b25d434178c83b145a399fc305822f4`
- 校验文件：[dist/SHA256SUMS.txt](dist/SHA256SUMS.txt)

下载 APK 后，在两台 Android 手机上分别安装。首次安装需要允许系统浏览器或文件管理器“安装未知应用”。

## 快速开始

1. 在两台手机安装同一个 APK，并打开应用。
2. 按提示授予通知权限，并在系统设置中开启“通知使用权 / 通知监听”。
3. 关闭电池优化，允许应用自启动和后台活动；荣耀和小米设备建议在最近任务中锁定应用。
4. 进入“设备”页，一台手机生成配对码，另一台输入同一组配对码。
5. 两台手机都显示中继“已连接”后，可以在“通知”页发送测试消息。
6. 文件传输时，让两台手机连接同一个 Wi‑Fi，或一台开热点、另一台连接热点，然后在“文件”页选择附近设备并发送文件。接收到的文件保存在系统“下载/TwinBridge”。

> 配对码相当于密码，请不要发送到公开群聊或公开截图。

## 网络与安全原理

### 通知同步：应用层端到端加密

通知同步默认使用公共 `ntfy.sh` 作为消息中继，也可以改成任何 HTTPS 的 ntfy 兼容自建服务。中继只负责转发和短暂缓存消息，不参与密钥保存。

```text
16 位配对码
   ├─ SHA-256 域分离 → 随机样式的 ntfy 主题
   └─ PBKDF2-HMAC-SHA256（120,000 次）→ 256 位 AES 密钥

通知事件 → AES-256-GCM 加密 → ntfy 中继 → 另一台手机解密
```

- 通知标题、正文、应用信息和设备名字都会在手机上先加密，再发送给中继。
- 中继只能看到派生主题、消息时间、大小和密文，无法直接读取通知内容。
- 每个事件使用随机 96 位 GCM nonce，并带有认证标签，篡改后的密文会被拒绝。
- PBKDF2-HMAC-SHA256 使用跨版本一致的实现，Android 6 到 Android 16+ 会派生出相同的密钥。
- 应用不申请 `READ_SMS`、`RECEIVE_SMS`、`READ_CONTACTS`、`READ_PHONE_STATE` 或通话记录权限；短信和来电来自系统通知层。

### 文件直传：文件不经过中继

- 配对码相同的两台手机会在局域网内通过 UDP 广播互相发现。
- 文件通过手机之间的 TCP 连接直接传输，不经过 `ntfy`，也不消耗蜂窝流量。
- 每次传输使用随机盐和配对码派生临时 AES 会话密钥，文件按 256 KB 分块进行 AES-GCM 认证加密。
- 接收端校验分块认证标签和字节数，完成后才把文件发布到系统“下载/TwinBridge”。

### 安全边界

- 当前采用共享配对码的对称模型，知道配对码的人可以解密或伪造该配对的消息。
- 局域网发现广播会在当前局域网暴露设备通讯名、IP 地址和截断的配对指纹。
- 公共 `ntfy.sh` 不提供 SLA，国内不同运营商的实际连通性可能不同；对稳定性有要求时建议部署自己的 HTTPS ntfy 兼容服务。
- 项目尚未经过独立安全审计。后续计划升级为扫码交换设备公钥、Android Keystore 和密钥轮换。

更详细的设计说明见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) 和 [SECURITY.md](SECURITY.md)。

## 当前还不完整的地方

这个仓库首先是一次需求调查和可运行原型验证。现阶段仍存在以下不足：

- 应用图标、配色、排版和交互仍在持续调整，欢迎设计和 UI 贡献。
- 文件传输目前只支持同一 Wi‑Fi 或手机热点，尚未实现无路由器的 Wi‑Fi Direct、蓝牙传输、断点续传和蜂窝网络文件中转。
- 来电同步仅支持通知提醒，不能远程接听、挂断或转接原通话。
- 配对方式仍是共享配对码，尚未升级为扫码公钥配对。
- 不同厂商系统的后台限制、通知样式和来电通知实现存在差异，需要更多真机测试和反馈。
- 目前仅支持两台 Android 手机；如果苹果、华为 HarmonyOS NEXT 用户需求较多，后续可以尝试探索。

## 参与调查与贡献

即使你暂时不写代码，也可以通过以下方式参与：

- 在 [Issues](../../issues) 说明你的手机型号、系统版本和使用场景；
- 提出你最希望增加的功能，例如 Wi‑Fi Direct、蓝牙互传、更多通知应用、扫码配对、续航优化等；
- 反馈图标、UI 和交互建议；
- 提交 Pull Request，直接参与功能开发或机型适配。

开发与提交规范见 [CONTRIBUTING.md](CONTRIBUTING.md)。提交日志或截图前，请隐藏配对码、个人通知、IP 地址和中继地址。

> **联系说明：** 作者可能无法及时回复所有 Issue。如果需要直接联系或发送重要反馈，请优先通过邮件联系 [2026003061@mails.cust.edu.cn](mailto:2026003061@mails.cust.edu.cn) 或 [2705509583@qq.com](mailto:2705509583@qq.com)。

## 从源码构建

需要 JDK 17、Android SDK Platform 35、Build Tools 35.0.0。

```bash
export ANDROID_HOME=/path/to/android-sdk
./gradlew lintDebug assembleDebug
```

Windows：

```powershell
$env:ANDROID_HOME = "C:\path\to\android-sdk"
.\gradlew.bat lintDebug assembleDebug
```

Debug APK 输出到 `app/build/outputs/apk/debug/`。

Release 签名通过环境变量提供，仓库不会包含任何签名密钥：

```bash
export TWINBRIDGE_KEYSTORE=/secure/path/release.p12
export TWINBRIDGE_KEYSTORE_PASSWORD=your-store-password
export TWINBRIDGE_KEY_ALIAS=your-key-alias
export TWINBRIDGE_KEY_PASSWORD=your-key-password
./gradlew assembleRelease
```

## 项目结构

```text
app/src/main/java/com/twobridge/probe/
  ProbeActivity.java              三页主界面与消息历史交互
  ProbeNotificationListener.java  通知监听、心跳和未读通知重发
  NotificationNoiseFilter.java    系统噪音过滤
  SyncEngine.java                 配对、密钥派生、中继与通知镜像
  MessageHistoryStore.java        本地与接收历史记录
  DirectTransferEngine.java       局域网发现与加密文件传输
  ProbeGuardService.java          前台同步服务
  ProbeWatchdogReceiver.java      定时看门狗
  ProbeBootReceiver.java          开机与更新恢复
```

包名 `com.twobridge.probe` 与 `Probe*` 组件名保留了早期原型的名称，用于兼容已经授予的通知监听权限。

## 许可证

[MIT License](LICENSE)
