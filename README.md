# f2ft · 面对面翻译

面对面语音翻译的 Android App。旅行中，中文使用者和英语使用者共用一台手机：一方说话，手机识别后用另一方的语言把译文读出来，并在屏幕上显示双语字幕，播完自动轮到对方说。对方不需要安装应用，也不需要看懂中文界面。

语音识别、翻译和语音合成都由 Google Gemini Live API 实时完成。

## 功能

- **自动轮流对话**：按当前说话一侧的语言收音，句尾停顿后自动提交翻译；译文播完后自动轮到对方。
- **实时字幕**：说话过程中，字幕区用浅灰色实时显示识别出的原文；一句话说完后替换为最终原文。可在设置中关闭。
- **状态提示**：连接中显示橙色"正在连接"和加载圈；轮到说话时显示闪动的麦克风图标；播放译文时两侧都显示闪动的喇叭图标。
- **提前接话**：播报期间点对方的语言按钮，立即停止播报并切换说话方。
- **按住说话**：嘈杂环境下切换为按住说话、松手提交。
- **打字输入**：没有麦克风权限或不方便说话时，可以打字，走同样的翻译和播报流程。
- **面对面模式**：对方一侧的字幕和按钮整体旋转 180°，隔桌也能直接看。
- **放大与重播**：点译文放大显示，可重播最近的译文。
- **异常处理**：没听清时提示同侧重说；断网时保留原文，恢复后重试只更新同一条记录；切后台、锁屏或来电时停止收音和播报，回来后由用户点「继续」。
- **隐私**：对话记录只保存在内存中，结束对话即清除；不在手机上保存录音。

需求、交互原型和场景演示见 [`requirements/`](requirements/)。

## 模型

设置页分别配置两类模型。

**翻译播报模型**：识别说话内容、翻译并朗读译文。

| 模型 ID | 说明 |
|---|---|
| `gemini-4-live` | 最新全双工语音到语音模型，支持语音和文字输入 |
| `gemini-4-live-translate` | 最新专用同传模型，只接受语音输入，打字、重试和音色试听不可用；会持续翻译收到的声音，并自动判断语言，在轮流对话场景下效果不稳定 |
| `gemini-3.8-live`（默认） | 正式版，全双工语音到语音，延迟低，支持语音和文字输入 |
| `gemini-3.1-flash-live-preview` | 预览版 Live 模型 |
| `gemini-3.5-live-translate-preview` | 专用同传模型，只接受语音输入，打字、重试和音色试听不可用；会持续翻译收到的声音，并自动判断语言，在轮流对话场景下效果不稳定 |
| `gemini-2.5-flash-native-audio-preview-12-2025` | 上一代原生音频模型 |

**实时字幕模型**：只负责说话时实时显示原文，不参与翻译。

| 模型 ID | 说明 |
|---|---|
| `gemini-3.5-transcribe-live`（默认） | 实时转写模型，说话过程中持续返回识别结果 |
| 关闭 | 不显示实时字幕，一句话说完后才显示原文 |

App 为中译英、英译中各保持一条翻译播报连接；开启实时字幕时，两侧各再保持一条字幕连接。轮到哪一方说，麦克风音频就同时发给该侧的翻译播报连接和字幕连接，所以开启实时字幕后音频费用相应增加。

## 下载安装

到 [Releases](https://github.com/wangwei1237/f2ft/releases) 页面下载最新版本的 APK，按手机的 CPU 架构选择：

| 文件 | 适用设备 |
|---|---|
| `f2ft-<版本>-arm64-v8a.apk` | 绝大多数近几年的 Android 手机（64 位 ARM），推荐 |
| `f2ft-<版本>-armeabi-v7a.apk` | 较老的 32 位 ARM 手机 |
| `f2ft-<版本>-x86_64.apk` | 64 位 x86 设备，如电脑上的 Android 模拟器 |
| `f2ft-<版本>-x86.apk` | 32 位 x86 设备（少见） |
| `f2ft-<版本>-universal.apk` | 包含所有架构，体积最大；不确定时选这个 |

在手机上打开 APK 安装；如果系统提示，允许"安装未知来源应用"。要求 Android 8.0 及以上，需要联网。

**检查更新**：打开 App 的「设置」，页面底部"关于"一节显示当前版本和手机架构。点「检查更新」会查询 GitHub 上的最新正式版；有新版本时，点「下载更新」用浏览器下载与本机架构匹配的 APK，下载完成后手动安装即可覆盖旧版本。只在点击时检查，不会在后台联网。

## 配置 API Key

API Key 不写在代码里，安装后在 App 内配置：

1. 在 [Google AI Studio](https://aistudio.google.com/) 创建 Gemini API Key。
2. 打开 App，点首页右上角「设置」。
3. 粘贴 API Key，选择翻译播报模型、实时字幕模型和播报音色，可调整句尾停顿阈值（默认 800 毫秒）。点选音色后会自动试听一句英文示例，也可以点「试听」再听一遍。
4. 点「测试连接」，翻译播报和实时字幕会分别显示结果，都显示「连接成功」后点「保存」。

Key 使用 Android Keystore 的 AES-GCM 密钥加密后保存在 App 私有存储中，并已排除系统备份。

## 构建与安装

环境要求：JDK 17、Android SDK（compileSdk 36）；运行设备为 Android 8.0（API 26）及以上，需要联网。

```bash
cd android
./gradlew :app:assembleDebug    # 在 app/build/outputs/apk/debug/ 下按架构生成 app-<架构>-debug.apk
./gradlew :app:installDebug     # 安装到已通过 USB 调试连接的手机（自动选择匹配的架构）
```

首次构建前，在 `android/local.properties` 中写入 SDK 路径，例如 `sdk.dir=/Users/you/Library/Android/sdk`。

## 发布新版本

发布由 GitHub Actions 工作流 [`Release APK`](.github/workflows/release.yml) 完成，只能手动触发：

1. 打开仓库的 Actions 页面，选择 "Release APK"，点 "Run workflow"。
2. 输入版本号，格式为 `X.Y.Z`（如 `0.0.2`），Y 和 Z 不超过 99。版本号必须比已发布的版本大，且不能重复。
3. 工作流会编译、签名 5 个 APK，创建标签 `v<版本号>` 和对应的 Release，并上传 APK。

App 的 `versionName` 就是输入的版本号，`versionCode` 按 `X × 10000 + Y × 100 + Z` 计算，所以新版本可以直接覆盖安装旧版本。

**签名密钥**：APK 用固定的发布密钥签名，密钥保存在仓库 Secrets 中（`RELEASE_KEYSTORE_BASE64`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`），不在代码仓库里。密钥丢失后，新版本将无法覆盖安装旧版本，务必另外备份密钥文件和密码。

## 代码结构

主要模块：`live/`（Live API 协议）、`session/`（轮流对话状态机）、`audio/`（采集与播放）、`data/`（语言与设置）、`ui/`（Compose 界面）。详细的结构、运行机制和构建验证方法见 [`docs/architecture.md`](docs/architecture.md)，开发流程见 [`docs/development-process.md`](docs/development-process.md)。

## 应用图标

图标由 `requirements/icon.png` 生成。换图后运行以下命令重新生成各分辨率资源（需要 Pillow）：

```bash
python3 .devtools/make_icons.py
```

## 已知限制

- 首版只支持普通话和英语，需要联网。
- 译文的文字和声音同时流式到达，无法严格做到先显示文字再播放声音。
- 实时字幕从开始说话到出现第一段文字约需 4–5 秒；短句的实时效果有限。
- 接话时，新说话一侧可能短暂显示"正在连接"，实际上已在收音。
- 端到端延迟、外放回录和嘈杂环境表现尚未做系统测试。

## License

[Apache License 2.0](LICENSE)
