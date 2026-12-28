# Changelog / 更新记录

## 0.14.2

仅发布手表端。手表会校验下载摘要、包名、版本和签名，校验通过后由系统确认安装。使用新证书的 v0.14.1 可在「设置 → 在线更新」下载本版并确认安装。此次更新沿用同一签名，版本号升至 62，未更改聊天协议。其他签名的安装包无法直接覆盖，请先保留旧应用并核对来源。

Watch-only release. On v0.14.1 signed with the same certificate, open Settings → Online update and confirm installation. This build increments the Android version code to 62 without changing the chat protocol. Installations signed with another key cannot update in place.

## 0.13.10

- Send watch answers through the desktop question flow so Codex can resolve its prompt and display the answer normally.
- Highlight and reveal the current conversation when opening the watch's chat list. Conversation rows use the existing haptics setting.
- Group the repository into `docs/`, `packaging/` and `src/`, with one companion start/stop launcher at the root.

手表答复走电脑端原生问答流程。打开聊天列表会定位并高亮当前会话，会话行沿用触感反馈设置。仓库按文档、打包和源码整理，根目录使用同一个入口启动或停止电脑连接服务。

## 0.13.9

- Check the latest stable GitHub Release when the watch app starts and show a manual update reminder for newer versions.
- Use one companion window for LAN discovery pairing and one-time pairing over an existing TCP tunnel.
- Preserve saved connection addresses, chats and drafts across mode switches, and keep settings and list scroll positions stable.
- Match downloads to the source version, verify the Gradle distribution, and remove the old pairing and tunnel tooling.
- Use a new release signing key. A watch with the GitHub v0.13.0 build needs a manual reinstall. [Upgrade steps](INSTALL.en.md#upgrading-an-existing-installation)

手表启动时会检查 GitHub 正式版本并提示手动更新。电脑端统一用启动窗口完成局域网配对和外网一次性配对。新版保留已保存连接及草稿，修复滚动与设置跳位，并整理安装和构建流程。

本版更换了发布签名，从 GitHub 发布的 v0.13.0 升级时需要手动重新安装。 [升级步骤](INSTALL.zh-CN.md#升级已安装的版本)

## Installation and showcase update

- Copyable Chinese/English AI installation runbooks and one setup entry point.
- Prebuilt APK download with SHA-256 verification; installation preserves data and never retries by uninstalling.
- Dedicated signing identity for public release APKs; signing secrets remain outside the repository.
- 53-second real-watch showcase using fictional data, plus a self-contained offline HTML player with installation prompts.
- The Chinese/English README embeds GitHub's native video attachment player, rather than requiring a download.
- Companion startup/stop uses a canonical project path, including mapped network drives, and refuses to stop an unrelated PID.
- Demo fixture accepts only synthetic controls and rejects chat sending, desktop navigation and other task operations.
- Watch recording restored the original application, connection and 60-second screen timeout, and removed its temporary app/port mapping.

## 0.13.0 — public source snapshot

- Shared desktop/watch conversations, per-chat drafts, project/history management, response interruption and supported approvals.
- LAN discovery and explicitly approved pairing; optional fixed-domain Cloudflare named tunnel.
- Compact model/reasoning selector, account usage display, interactive back navigation, continuous crown scrolling and configurable haptics.
- Public application identity `org.watchchat.app`, MIT code/documentation license, separately documented runtime artwork.
- Bilingual setup and maintenance instructions; ignored private runtime state; staged/history privacy checks.
- Validated: 49 Android tests, 75 bridge tests, 9 tooling tests and 11 Node tests; Android debug/release builds and lint (zero errors, existing warnings remain).
- Build validation used the explicitly enabled repository mirror after the default Maven endpoint failed its network TLS handshake. No live chat messages, desktop approvals, physical watch installation or public-tunnel end-to-end test were performed for this public snapshot.

本次为公开源码快照；公开版使用独立应用标识。私人版本的签名、连接、草稿和真实截图不包含在内。当前界面主要为中文，完整英文界面仍待贡献。
