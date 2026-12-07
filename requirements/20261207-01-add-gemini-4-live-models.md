# 设置页新增 gemini-4-live 与 gemini-4-live-translate 模型选项

- 编号：20261207-01
- 状态：已完成
- 版本：v1
- 创建日期：2026-12-07
- 确认记录：v1 于 2026-12-07 确认

## 背景

用户原话："增加对gemini-4-live和gemini-4-live-translate两个模型的选择。"

现有设置页的翻译播报模型预设列表为：`gemini-3.8-live`（默认）、`gemini-3.1-flash-live-preview`、`gemini-3.5-live-translate-preview`、`gemini-2.5-flash-native-audio-preview-12-2025`。需要新增两个 Gemini 4 系列模型供选择。

## 目标

用户在设置页可以从预设列表中选择 `gemini-4-live` 或 `gemini-4-live-translate` 作为翻译播报模型，并正常完成连接、翻译、播报。

## 需求范围

1. `SettingsStore.kt` 的预设模型列表（`TRANSLATE_MODELS`，位于 `android/app/src/main/java/com/fy/facetranslate/data/SettingsStore.kt`）加入 `gemini-4-live` 和 `gemini-4-live-translate`。
2. 设置页（`SettingsScreen.kt`）的模型提示文字（`supportingText`）中补充这两个模型的说明。
3. `gemini-4-live-translate` 按"同传模型"处理：现有逻辑通过模型 ID 包含 `live-translate` 判断，`gemini-4-live-translate` 自然命中该规则（只接受语音输入、打字和音色试听不可用、使用 `translationConfig` 配置格式）。
4. `gemini-4-live` 按普通全双工 Live 模型处理：`sendText` 走 `realtimeInput.text` 路径（非 `gemini-2` 分支），setup 消息不带 `thinkingConfig`（现有分支只匹配 `gemini-3.1` / `gemini-2.5`），带 systemInstruction。
5. 同步更新 `README.md` 的可选模型表和 `docs/architecture.md` 中相关说明。

## 不在范围内

- 不改变默认模型（仍为 `gemini-3.8-live`）。
- 不修改实时字幕模型（`gemini-3.5-transcribe-live`）相关的任何逻辑。
- 不改动连接、轮次、字幕等既有机制。

## 验收标准

1. 设置页模型预设中能看到并可点选 `gemini-4-live` 和 `gemini-4-live-translate`。
2. 选择 `gemini-4-live` 后连接成功，语音输入能翻译并朗读译文，打字输入可用，音色试听可用。
3. 选择 `gemini-4-live-translate` 后连接成功，语音输入能翻译并朗读译文；打字入口和音色试听不可用（与现有 `gemini-3.5-live-translate-preview` 行为一致）。
4. 其余预设模型行为不受影响。
5. `README.md` 模型表包含这两个新模型。

## 影响范围

- `android/app/src/main/java/com/fy/facetranslate/data/SettingsStore.kt`（预设列表）
- `android/app/src/main/java/com/fy/facetranslate/ui/SettingsScreen.kt`（提示文字）
- `README.md`、`docs/architecture.md`

## 待确认问题

1. `gemini-4-live-translate` 的 Live API 配置格式是否与 `gemini-3.5-live-translate-preview` 相同（`translationConfig` 放在 `generationConfig` 内）？我按相同处理；若实测被服务端拒绝，再按实际错误调整。
2. `gemini-4-live` 是否需要 `thinkingConfig`（如 `thinkingLevel`）？现有代码只为 3.1 / 2.5 系列设置，我按"不设置"处理。
3. 两个模型在设置页模型提示文字中的描述文案，是否有官方说明可参考？没有的话我按与 3.x 对应模型相同的描述处理。

## 变更记录

- v1（2026-12-07）：首次整理。
- 2026-12-07：开发与测试完成（语音输入路径用户选择跳过），状态改为已完成。
