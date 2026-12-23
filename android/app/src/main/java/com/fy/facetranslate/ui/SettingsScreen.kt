package com.fy.facetranslate.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fy.facetranslate.data.AppSettings
import com.fy.facetranslate.data.UpdateResult

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    initial: AppSettings,
    onSave: (AppSettings) -> Unit,
    onTest: (AppSettings, (List<Pair<String, String?>>) -> Unit) -> Unit,
    onPreview: (AppSettings, (playing: Boolean, error: String?) -> Unit) -> Unit,
    onStopPreview: () -> Unit,
    appInfo: AppInfo,
    onCheckUpdate: (String, (UpdateResult) -> Unit) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    var apiKey by remember(initial) { mutableStateOf(initial.apiKey) }
    var showKey by remember { mutableStateOf(false) }
    var model by remember(initial) { mutableStateOf(initial.model) }
    var callModel by remember(initial) { mutableStateOf(initial.callModel) }
    var transcribeModel by remember(initial) { mutableStateOf(initial.transcribeModel) }
    var voice by remember(initial) { mutableStateOf(initial.voice) }
    var silence by remember(initial) { mutableStateOf(initial.silenceMs.toString()) }
    var testResult by remember { mutableStateOf<List<Pair<String, String?>>?>(null) }
    var testing by remember { mutableStateOf(false) }
    var previewing by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf<String?>(null) }
    var savedBanner by remember { mutableStateOf(false) }

    DisposableEffect(Unit) { onDispose(onStopPreview) }

    fun current() = initial.copy(
        apiKey = apiKey.trim(),
        model = model.trim(),
        callModel = callModel,
        transcribeModel = transcribeModel.trim(),
        voice = voice.trim(),
        silenceMs = silence.toIntOrNull()?.coerceIn(300, 3000) ?: AppSettings.DEFAULT_SILENCE_MS,
    )

    fun preview() {
        val candidate = current()
        previewError = when {
            candidate.apiKey.isBlank() -> "请先填写 API Key"
            !candidate.canPreviewVoice -> "当前翻译播报模型不支持选择音色，无法试听"
            else -> null
        }
        if (previewError != null) return
        onPreview(candidate) { playing, error ->
            previewing = playing
            previewError = error?.let { "试听失败：$it" }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Palette.Background)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column {
            Text("设置", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)
            Text("密钥全应用共用，翻译与通话共享配置", fontSize = 14.sp, color = Palette.Muted)
        }

        if (savedBanner) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = Palette.PrimarySoft,
            ) {
                Text(
                    "设置已保存",
                    color = Palette.Primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }

        // Card 1: Shared API Key
        SectionCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Gemini API Key", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)
                Text(
                    "面对面翻译与 AI 实时通话共用此密钥。",
                    color = Palette.Muted,
                    fontSize = 13.sp,
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it; testResult = null; savedBanner = false },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    placeholder = { Text("在 Google AI Studio 创建的 API Key") },
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecondaryButton(if (showKey) "隐藏密钥" else "显示密钥", { showKey = !showKey })
                    Text(
                        "Android Keystore 加密保存于本机，不备份。",
                        color = Palette.Muted,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        SectionCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("AI 通话模型", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)
                Text("保存后从下次拨号生效，不影响翻译或实时字幕。", color = Palette.Muted, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppSettings.CALL_MODELS.forEach { id ->
                        FilterChip(
                            selected = callModel == id,
                            onClick = { callModel = id; savedBanner = false },
                            label = { Text(id) },
                        )
                    }
                }
            }
        }

        // Card 2: Face-to-Face Translation Models
        SectionCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("面对面翻译模型", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)
                Text("负责识别说话内容、翻译并朗读译文，不影响 AI 通话。", color = Palette.Muted, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppSettings.PRESET_MODELS.forEach { id ->
                        FilterChip(
                            selected = model == id,
                            onClick = { model = id; testResult = null; savedBanner = false },
                            label = { Text(id) },
                        )
                    }
                }
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it; testResult = null; savedBanner = false },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    label = { Text("翻译播报模型 ID（可自定义）") },
                )
                Text(
                    "gemini-4-live / gemini-3.8-live 支持语音和文字输入；" +
                        "gemini-4-live-translate / gemini-3.5-live-translate-preview 为专用同传模型，只接受语音输入，打字、重试与音色试听不可用。",
                    color = Palette.Muted,
                    fontSize = 12.sp,
                )

                Spacer(Modifier.height(4.dp))
                Text("实时字幕模型", fontWeight = FontWeight.SemiBold, color = Palette.Ink)
                Text("说话时实时显示识别出的原文，不参与翻译。", color = Palette.Muted, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppSettings.PRESET_TRANSCRIBE_MODELS.forEach { id ->
                        FilterChip(
                            selected = transcribeModel == id,
                            onClick = { transcribeModel = id; testResult = null; savedBanner = false },
                            label = { Text(id) },
                        )
                    }
                    FilterChip(
                        selected = transcribeModel.isBlank(),
                        onClick = { transcribeModel = ""; testResult = null; savedBanner = false },
                        label = { Text("关闭") },
                    )
                }
                OutlinedTextField(
                    value = transcribeModel,
                    onValueChange = { transcribeModel = it; testResult = null; savedBanner = false },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    label = { Text("实时字幕模型 ID（留空即关闭）") },
                )
                Text("开启后，说话的音频会同时发送给两个模型，音频费用相应增加。", color = Palette.Muted, fontSize = 12.sp)
            }
        }

        // Card 3: Voice & Pause
        SectionCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("语音与停顿", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)
                Text("播报音色（面对面翻译与 AI 通话默认共用）", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppSettings.PRESET_VOICES.forEach { v ->
                        FilterChip(
                            selected = voice == v,
                            onClick = { voice = v; savedBanner = false; preview() },
                            label = { Text(v) },
                        )
                    }
                }
                val canPreview = current().canPreviewVoice
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SecondaryButton(if (previewing) "正在试听…" else "试听", { preview() }, enabled = canPreview)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        if (canPreview) "选择音色后会自动试听一句英文示例。" else "当前翻译播报模型不支持选择音色，无法试听。",
                        color = Palette.Muted,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
                previewError?.takeIf { canPreview }?.let { Text(it, color = Palette.Error, fontSize = 13.sp) }

                Spacer(Modifier.height(4.dp))
                Text("句尾停顿阈值（毫秒）", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                OutlinedTextField(
                    value = silence,
                    onValueChange = { silence = it.filter(Char::isDigit).take(4); savedBanner = false },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Text(
                    "面对面翻译自动模式下说话人停顿多久算一句话结束，范围 300–3000。",
                    color = Palette.Muted,
                    fontSize = 12.sp,
                )
            }
        }

        // Card 4: Test & Save
        SectionCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SecondaryButton(
                    if (testing) "正在测试…" else "测试连接",
                    {
                        testing = true
                        testResult = null
                        onTest(current()) { results ->
                            testing = false
                            testResult = results
                        }
                    },
                    Modifier.fillMaxWidth(),
                    enabled = !testing && apiKey.isNotBlank() && model.isNotBlank(),
                )
                testResult?.forEach { (label, error) ->
                    Text(
                        "$label：" + (error?.let { "连接失败：$it" } ?: "连接成功"),
                        color = if (error == null) Palette.Primary else Palette.Error,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                PrimaryButton(
                    "保存设置",
                    {
                        onSave(current())
                        savedBanner = true
                    },
                    Modifier.fillMaxWidth(),
                )
            }
        }

        // Card 5: About & Update
        SectionCard {
            AboutSection(appInfo, onCheckUpdate, onOpenUrl)
        }
    }
}
