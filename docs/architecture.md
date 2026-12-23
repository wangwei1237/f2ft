# 开发架构与构建约束

本文档描述 f2ft 的代码结构、运行机制、编码约定和构建验证方法。修改代码前先阅读相关章节；改动涉及这里描述的结构或约束时，同步更新本文档。

## 1. 项目与目录

f2ft 是面对面语音翻译 Android App：中文使用者和英语使用者共用一台手机轮流说话，Google Gemini Live API 通过全双工 WebSocket 实时完成识别、翻译和朗读。产品行为以 `requirements/产品需求.md` 为准。

- `requirements/`：产品需求、交互原型、演示视频、图标原图，以及按日期编号的需求文档（见 `docs/development-process.md`）。
- `docs/`：开发流程（`development-process.md`）和本文档。
- `.github/workflows/release.yml`：手动触发的发布工作流，见第 6 节"版本号与发布"。
- `android/`：Gradle 工程，单模块 `:app`，包名 `com.fy.facetranslate`。
- `.devtools/make_icons.py`：由 `requirements/icon.png` 生成启动图标（需要 Pillow）。`.devtools/` 下其他文件是本地调试脚本，已被 git 忽略。

## 2. 代码结构

```
android/app/src/main/java/com/fy/facetranslate/
├── MainActivity.kt                 三栏导航协调、权限与 MediaProjection 授权、前后台分流
├── audio/
│   ├── MicRecorder.kt              16 kHz 单声道 PCM 采集，约 100 ms 一块，开启降噪和回声消除
│   └── PcmPlayer.kt                24 kHz PCM 流式播放
├── call/
│   ├── CallForegroundService.kt    后台通话前台服务（动态 microphone|camera|mediaProjection 类型与常驻通知）
│   ├── CallManager.kt              Application 级 AI 通话状态机、音频/视觉互斥协调与 Proactive Video 重连
│   ├── CallScenario.kt             预置应用场景（自由对话、模拟面试、英语陪练、一辩高下）与系统提示词
│   ├── CameraFrameCapturer.kt      原生 Camera2 前后摄切换、预览绑定与脱离 UI 的后台 1 fps ImageReader 采集
│   └── ScreenFrameCapturer.kt      原生 MediaProjection + VirtualDisplay + ImageReader 1 fps 屏幕采集
├── data/
│   ├── Language.kt                 中英两侧的语言代码和各自语言的界面文案
│   ├── SettingsStore.kt            设置读写，API Key 用 Android Keystore 加密（翻译与通话共用）
│   └── UpdateChecker.kt            查询 GitHub 最新正式版、比较版本号、选择匹配架构的 APK
├── live/
│   ├── CallLiveClient.kt           AI 通话专用的 Live 连接（模型由 CallLiveConfig 指定）
│   ├── CallTranscribeClient.kt     AI 通话开启实时字幕时按需建立的自动多语流式转写连接（gemini-3.5-transcribe-live）
│   └── GeminiLiveClient.kt         面对面翻译 Live API 协议：setup 消息、音频/文字输入、服务端消息解析
├── session/
│   ├── ConversationViewModel.kt    面对面翻译轮流对话状态机、连接管理、测试连接、音色试听
│   └── Models.kt                   面对面翻译 UiState、Phase、Record
└── ui/                             Compose 界面：MainScaffold、HomeScreen、SessionScreen、CallScreen、SettingsScreen、Theme
```

## 3. 运行机制

### 连接

- **翻译播报连接**：中译英、英译中各一条，开始对话时建立。轮到哪一方说，麦克风音频就发给哪一条。翻译行为由 `systemInstruction` 中的口译提示词约束。
- **实时字幕连接**：开启实时字幕时，中文、英文两侧各一条，使用转写模型（默认 `gemini-3.5-transcribe-live`，只返回文字）。说话时，同一份麦克风音频同时发给翻译播报连接和字幕连接。
  - 字幕连接返回的 `interimInputTranscription` 只用于浅灰色实时显示，不参与翻译，也不写入对话记录。
  - 翻译播报模型返回的 `inputTranscription` 是最终原文，到达后替换实时字幕。
  - 字幕连接的错误不显示给用户；断开后在下一轮开始时重连。

### 状态与轮次

- 所有界面状态变化都在主线程进行；WebSocket 和麦克风回调先切回主线程再修改状态。
- 被取消的轮次返回的迟到结果，绝不能更新更新的轮次。ViewModel 会核对回调来自当前轮次的连接；轮次在中途被打断时，关闭并重建该方向的连接（翻译和字幕都一样）。修改轮次逻辑时必须保持这一点。
- 播报和重播期间不收音；正常播报结束才交给对方，重播不改变轮次。

### AI 实时通话与后台保活

Camera2 打开设备是异步操作：摄像头线程用代次标识打开请求，预览挂载不重复打开正在启动的设备，切换镜头后忽略旧设备回调。Duplex 的近静音音频包不作为轮次结束信号，也不触发播放轨道重建。

`gemini-live-duplex-1` 使用 [`/v1beta/interactions/live`](https://aistudio.google.com/docs/live-api/live-interactions)，以 `interaction.create` 和 `store: false` 创建会话，以 interaction ID 重连。输入为 16 kHz PCM（静音时发送零帧）和 1 FPS JPEG，输出为连续 24 kHz PCM。切换视觉输入不重建 Duplex 会话。下述 `sessionResumption`、`goAway` 和 `proactivity` 设置仅适用于默认模型的 BidiGenerateContent 连接。

拨号时将 `AppSettings.callModel` 固定到 `CallUiState.callModel`。首次连接、断线重连及视觉模式切换均从此处构建 `CallLiveConfig`，不重读设置。字幕连接独立读取转写模型。

- **独立于 Activity 生命周期**：`CallManager` 持有通话状态、WebSocket、麦克风、播放器及视频/屏幕采集器，应用切后台时不受 `MainActivity.onStop()` 暂停影响（面对面翻译仍按原规则在 `onStop()` 时暂停）。
- **动态前台服务类型**：`CallForegroundService` 声明 `microphone|camera|mediaProjection`，运行时按当前已授权与激活的能力通过 `ServiceCompat.startForeground` 传入精确位掩码；开启屏幕录制时必须先携带 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` 启动前台服务，再调用 `MediaProjectionManager.getMediaProjection`。
- **视觉输入互斥与 Proactive Video**：摄像头与屏幕录制互斥；摄像头端前后镜头均解耦高清预览（`SurfaceTexture` ≤ 1920 px + 连续对焦）与轻量模型上传（`ImageReader` ≤ 960 px 采样，缩放至长边 ≤ 768 px、JPEG 70% @ 1 fps），后置支持原生 `FLASH_MODE_TORCH` 补光灯；屏幕录制以长边 ≤ 768 px、JPEG 70% @ 1 fps 发送。所有视频/屏幕帧均受 `256 KB` WebSocket 队列背压限流保护，弱网时优先保语音。纯语音与视觉模式之间切换时会重建 `gemini-4-live` 会话以切换 `proactivity` 配置；摄像头与屏幕录制互切无需重建会话。
- **自动重连与重连期语音零丢失**：`CallLiveClient` 启用 `sessionResumption`（缓存服务端 `sessionResumptionUpdate.newHandle`、解析 `goAway` 提前无感换链；handle 失效或字段被拒时自动降级为新会话）；`CallManager` 对非致命断连与 12 秒握手超时执行指数退避自动重连（最多 6 次）并监听 `ConnectivityManager.NetworkCallback` 在网络恢复瞬间立即重连。重连期间由 `CallManager` 跨连接持有内存级 `pendingAudioBuffer`（上限 30 秒）与 `recentAudioRing`（1.5 秒回溯），新连接 `setupComplete` 后按严格顺序补发，确保不丢话；挂断即清空。
- **按需实时流式字幕与回声屏蔽**：通话中开启 `字` 字幕时，按需并行建立 `CallTranscribeClient`（`gemini-3.5-transcribe-live`，省略 `languageCodes` 自动多语识别）实现用户边说边实时出字；AI 播报期间暂停向转写流发送音频防止扬声器回声串字；手动点击打断通过 `suppressCurrentAiTurn` 立即停播并丢弃本轮剩余音频分片；关闭 `字` 或挂断时立即断开转写连接。
- **摄像头前后台衔接**：`CameraFrameCapturer` 直接管理 `SurfaceTexture` 缓冲尺寸与独立 `YUV_420_888` `ImageReader`；切后台时解绑 `SurfaceTexture` 避免管线阻塞，切回前台时自动重新绑定预览并在系统回收后自动重开相机。

### 版本信息与更新检测

- 设置页"关于"一节（`ui/AboutSection.kt`）显示 `PackageManager` 中的 `versionName`、`versionCode` 和 `Build.SUPPORTED_ABIS` 的首选架构。
- 「检查更新」只在用户点击时调用 `https://api.github.com/repos/wangwei1237/f2ft/releases/latest`（不需要登录，每个 IP 每小时 60 次；超时 10 秒）。`tag_name` 去掉 `v` 后按 `X.Y.Z` 逐段比较；当前版本不是 `X.Y.Z`（如本地构建的 `1.0`）时视为开发版本。
- 下载地址从 Release 附件中按 `Build.SUPPORTED_ABIS` 顺序匹配 `f2ft-<版本>-<架构>.apk`，找不到时用 `universal`。下载和安装交给系统浏览器，App 不申请安装权限。
- 这一功能依赖发布工作流的标签格式（`vX.Y.Z`）和 APK 命名（`f2ft-<版本>-<架构>.apk`），修改任一方时两边要一起改。

## 4. Gemini Live API 约束

- 端点：`wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=...`
- 音频输入：16-bit PCM、16 kHz、单声道、`audio/pcm;rate=16000`，约 100 ms 一块。音频输出：24 kHz PCM。
- 默认翻译播报模型 `gemini-3.8-live`：只在一句话结束后返回 `inputTranscription`，没有实时识别结果。
- `gemini-3.5-transcribe-live`：只输出文字（`responseModalities: ["TEXT"]`），通过 `inputAudioTranscription.languageCodes` 指定识别语言；说话过程中持续返回 `interimInputTranscription`（每次是整句的当前假设），句末返回 `inputTranscription`。
- `gemini-4-live` / `gemini-4-live-translate`：与 3.x 对应模型行为一致（前者普通全双工模型、走 `realtimeInput.text` 文字输入；后者命中 `live-translate` 规则，按下面的同传配置格式处理）。AI 通话向选定模型请求全双工打断（`activityHandling: "START_OF_ACTIVITY_INTERRUPTS"`）与上下文滑窗压缩；开启摄像头或屏幕录制时在 `setup` 中请求 `proactivity: { "proactiveAudio": true, "proactiveVideo": true }` 及 `realtimeInputConfig.turnCoverage: "TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO"`，并通过 `realtimeInput.video` 发送 `image/jpeg` 帧。
- `gemini-3.5-live-translate-preview` 的配置格式与其他模型不同，且官方文档与实际不符：
  - `translationConfig` 必须放在 `generationConfig` 内（放在顶层会被拒绝，返回 1007）。
  - `inputAudioTranscription` / `outputAudioTranscription` 必须放在 `setup` 顶层（放在 `generationConfig` 内会被拒绝）。
  - 目标语言代码取自其支持列表（`zh-Hans`、`en`），存放在 `Language.translationCode`。
  - 不支持系统指令、文字输入和音色选择。
- 服务端先校验 setup 格式、再校验 API Key，所以可以用无效 Key 检查配置格式：格式正确时返回 `1007 API key not valid`。
- 模型 ID 和字段名变化频繁，修改前先查最新官方文档。

## 5. 编码约定

- 使用 Kotlin 和 Jetpack Compose，不使用依赖注入框架。除 `app/build.gradle.kts` 中已有的库外，非必要不新增依赖。
- 与周围代码保持一致的命名和注释密度。
- 每一侧的界面文案放在 `Language` 中，并用该侧自己的语言显示；手机主人使用的页面（开始页、设置页）用中文。
- 触控区域至少 48 dp，按钮带文字标签。
- 图标用矢量资源（`res/drawable/`），不引入图标库。

## 6. 构建与验证

### 构建

必须使用 JDK 17（本机默认 JDK 可能更新，构建不支持）：

```bash
cd android
JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-17.jdk/Contents/Home ./gradlew :app:assembleDebug
JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-17.jdk/Contents/Home ./gradlew :app:installDebug
```

- `android/local.properties` 存放 `sdk.dir`，不提交到仓库。
- Gradle 和依赖下载需要联网。
- 构建必须没有编译错误；新增代码不应引入编译警告。
- APK 按 CPU 架构拆分（`splits.abi`）：每次构建在 `app/build/outputs/apk/<debug|release>/` 下输出 `app-arm64-v8a-*`、`app-armeabi-v7a-*`、`app-x86_64-*`、`app-x86-*` 和包含全部架构的 `app-universal-*`。手动安装到真机时用 `app-arm64-v8a-debug.apk` 或 `app-universal-debug.apk`。

### 版本号与发布

- 版本号通过 Gradle 参数传入：`-PappVersion=X.Y.Z`。`versionName` 等于该值，`versionCode = X × 10000 + Y × 100 + Z`（Y、Z 不超过 99，格式不对时构建失败）。不传时使用默认值 `1.0` / `1`。
- release 签名从环境变量读取：`RELEASE_KEYSTORE_FILE`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`。没有这些变量时，release 包不签名，不能安装。
- 正式发布只通过 GitHub Actions 工作流 `.github/workflows/release.yml`（手动触发，输入版本号）：校验版本号 → 检查标签是否已存在 → 用仓库 Secrets 中的密钥签名构建 → 改名为 `f2ft-<版本>-<架构>.apk` 并校验签名 → 创建标签 `v<版本>` 和 Release 并上传。
- 发布密钥的本地备份在 `~/.f2ft-release/`（不在仓库内）。不要提交密钥文件或密码。
- 本机网络无法下载 lint 依赖时，本地验证 release 构建可以加 `-x lintVitalAnalyzeRelease -x lintVitalReportRelease -x lintVitalRelease`；CI 中保留 lint 检查。

### 真机验证

- 目前没有单元测试，改动通过"构建 → 安装到真机 → 操作受影响的流程 → 截图"来验证，测试报告要求见 `docs/development-process.md`。
- `adb devices` 列表为空时，`adb kill-server && adb start-server` 通常可以恢复。`installDebug` 报 "No connected devices" 时，可以改用 `adb -s <设备号> install -r app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`。
- 测试设备（华为 ALN-AL80）没有 `screenrecord`，也没有 Google 服务和可用的系统语音识别。需要连续画面时，在手机上循环执行 `screencap`。
- 需要语音输入时，可以用电脑扬声器朗读测试句（中文 `say -v Tingting`，英文 `say -v Samantha`）。测试环境里的其他声音也会被识别，记录结果时要区分。
- 无法在真机上验证的内容，要明确说明，不能当作已通过。
