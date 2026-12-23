package com.fy.facetranslate.ui

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.fy.facetranslate.R
import com.fy.facetranslate.call.CallCaption
import com.fy.facetranslate.call.CallConnectionState
import com.fy.facetranslate.call.CallScenario
import com.fy.facetranslate.call.CallUiState
import com.fy.facetranslate.call.VisualMode
import com.fy.facetranslate.data.AppSettings
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class CallActions(
    val onToggleMic: () -> Unit,
    val onToggleScreenShare: () -> Unit,
    val onToggleCamera: () -> Unit,
    val onSwitchCamera: () -> Unit,
    val onToggleTorch: () -> Unit,
    val onInterruptAi: () -> Unit,
    val onHangUp: () -> Unit,
    val onSelectScenario: (CallScenario) -> Unit,
    val onSelectVoice: (String) -> Unit,
    val onUpdatePrompt: (String) -> Unit,
    val onToggleCaptions: () -> Unit,
    val onReconnect: () -> Unit,
    val onAttachPreviewTexture: (SurfaceTexture?) -> Unit,
    val onMoveToBackground: () -> Unit,
)

/**
 * Full-screen AI Call experience:
 * - Voice / Screen Share: dreamy pink-lavender-blue gradient, animated orb (softly faded behind
 *   borderless streaming captions when `字` is on), and rounded stop-square tap-to-interrupt cue.
 * - Camera: full-bleed HD preview, clean top bar (`···` on left, torch / flip / `字` on right),
 *   top frosted-white compact caption bar when `字` is on, and high-contrast viewfinder controls.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CallScreen(
    ui: CallUiState,
    actions: CallActions,
) {
    var showScenarioSheet by remember { mutableStateOf(false) }
    var showMoreSheet by remember { mutableStateOf(false) }
    var scenarioPicked by rememberSaveable { mutableStateOf(false) }
    var showBackDialog by remember { mutableStateOf(false) }

    val cameraOn = ui.visualMode == VisualMode.CAMERA
    val screenOn = ui.visualMode == VisualMode.SCREEN
    val topForeground = if (cameraOn) Color.White else Color(0xFF1F2329)

    androidx.activity.compose.BackHandler {
        showBackDialog = true
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 1. Background: HD camera preview OR dreamy pastel pink-to-sky gradient
        if (cameraOn) {
            CameraPreviewSurface(
                previewWidth = ui.cameraPreviewWidth,
                previewHeight = ui.cameraPreviewHeight,
                sensorOrientation = ui.cameraSensorOrientation,
                isFront = ui.facingFront,
                onAttachTexture = actions.onAttachPreviewTexture,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Black.copy(alpha = 0.40f),
                            0.22f to Color.Transparent,
                            0.68f to Color.Transparent,
                            1.0f to Color.Black.copy(alpha = 0.56f),
                        ),
                    ),
            )
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0xFFFCDDE8),
                            0.38f to Color(0xFFF3EBF8),
                            0.74f to Color(0xFFE8F1FC),
                            1.0f to Color(0xFFEBF4FD),
                        ),
                    ),
            )
        }

        // 2. Main Foreground Layout
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(8.dp))

            // Top bar differs cleanly between Camera mode (Image 2) and Voice/Screen mode (Image 1)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable { showMoreSheet = true }
                        .semantics { contentDescription = "更多选项" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_more_horiz),
                        contentDescription = "更多选项",
                        tint = topForeground,
                        modifier = Modifier.size(26.dp),
                    )
                }

                if (!cameraOn) {
                    val pillLabel = if (scenarioPicked || ui.scenario != CallScenario.FREE_CHAT) {
                        ui.scenario.title
                    } else {
                        "选择情景"
                    }
                    Surface(
                        onClick = { showScenarioSheet = true },
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0x18000000),
                    ) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .padding(horizontal = 18.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_grid_scenario),
                                contentDescription = null,
                                tint = topForeground,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = pillLabel,
                                color = topForeground,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    CaptionsToggleButton(
                        enabled = ui.showCaptions,
                        tint = topForeground,
                        onClick = actions.onToggleCaptions,
                    )
                } else {
                    // Camera mode top-right cluster (Image 2): Torch | Flip Camera | Captions
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        val torchSupported = !ui.facingFront && ui.flashAvailable
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .clickable(enabled = torchSupported, onClick = actions.onToggleTorch)
                                .semantics {
                                    contentDescription = if (ui.torchEnabled) "关闭手电筒" else "开启手电筒"
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(
                                    if (ui.torchEnabled) R.drawable.ic_flash_on else R.drawable.ic_flash_off,
                                ),
                                contentDescription = if (ui.torchEnabled) "关闭手电筒" else "开启手电筒",
                                tint = when {
                                    ui.torchEnabled -> Color(0xFFFDE047)
                                    torchSupported -> Color.White
                                    else -> Color.White.copy(alpha = 0.36f)
                                },
                                modifier = Modifier.size(24.dp),
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .clickable(onClick = actions.onSwitchCamera)
                                .semantics { contentDescription = "切换摄像头" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_flip_camera),
                                contentDescription = "切换摄像头",
                                tint = Color.White,
                                modifier = Modifier.size(24.dp),
                            )
                        }

                        CaptionsToggleButton(
                            enabled = ui.showCaptions,
                            tint = Color.White,
                            onClick = actions.onToggleCaptions,
                        )
                    }
                }
            }

            // Screen share indicator badge (non-camera mode)
            if (screenOn) {
                Spacer(Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Palette.AccentCall.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, Palette.AccentCall.copy(alpha = 0.28f)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(Palette.AccentCall),
                        )
                        Text(
                            text = "正在共享屏幕 · 可切后台继续对话",
                            color = Palette.AccentCall,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            // Center visual body & captions
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                if (!cameraOn) {
                    val orbAlpha by animateFloatAsState(
                        targetValue = if (ui.showCaptions) 0.26f else 1f,
                        animationSpec = tween(260),
                        label = "orbAlpha",
                    )
                    PastelVoiceOrb(
                        aiSpeaking = ui.aiSpeaking,
                        userLevel = ui.userAudioLevel,
                        aiLevel = ui.aiAudioLevel,
                        muted = !ui.micEnabled,
                        connecting = ui.connectionState == CallConnectionState.CONNECTING ||
                            ui.connectionState == CallConnectionState.RECONNECTING ||
                            ui.connectionState == CallConnectionState.SWITCHING_MODE,
                        modifier = Modifier
                            .size(232.dp)
                            .alpha(orbAlpha),
                    )

                    // Image 1: Borderless streaming captions directly over the gradient & faded orb
                    androidx.compose.animation.AnimatedVisibility(
                        visible = ui.showCaptions,
                        enter = fadeIn(tween(200)),
                        exit = fadeOut(tween(180)),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = 24.dp, bottom = 14.dp, start = 8.dp, end = 8.dp),
                    ) {
                        BorderlessCaptionsStream(captions = ui.captions)
                    }
                } else {
                    // Image 2: Compact frosted-white caption bar pinned directly under the top bar
                    androidx.compose.animation.AnimatedVisibility(
                        visible = ui.showCaptions,
                        enter = fadeIn(tween(180)),
                        exit = fadeOut(tween(150)),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(top = 10.dp),
                    ) {
                        CameraTopCaptionBar(captions = ui.captions)
                    }
                }
            }

            // Status indicator + text (supports tap-to-interrupt square when AI is speaking per Image 1)
            val canInterrupt = ui.aiSpeaking && ui.connectionState == CallConnectionState.CONNECTED
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .padding(bottom = 24.dp)
                    .then(
                        if (canInterrupt) {
                            Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(onClick = actions.onInterruptAi)
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        } else if (ui.connectionState == CallConnectionState.ERROR ||
                            ui.connectionState == CallConnectionState.RECONNECTING
                        ) {
                            Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(onClick = actions.onReconnect)
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        } else {
                            Modifier
                        },
                    ),
            ) {
                if (canInterrupt) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (cameraOn) Color.White else Color(0xFF6B7280)),
                    )
                } else {
                    AnimatedStatusDots(
                        active = ui.connectionState == CallConnectionState.CONNECTING ||
                            ui.connectionState == CallConnectionState.RECONNECTING ||
                            ui.connectionState == CallConnectionState.SWITCHING_MODE ||
                            (ui.micEnabled && ui.userAudioLevel > 0.08f),
                        dotColor = if (cameraOn) Color.White.copy(alpha = 0.92f) else Color(0xFF6B7280),
                    )
                }

                val statusText = when {
                    ui.connectionState == CallConnectionState.CONNECTING -> "正在连接 ${ui.callModel}…"
                    ui.connectionState == CallConnectionState.RECONNECTING -> {
                        val suffix = if (ui.bufferedAudioChunks > 0) "，已暂存语音" else ""
                        "正在自动重连（${ui.reconnectAttempt}/${ui.maxReconnectAttempts}）$suffix…"
                    }
                    ui.connectionState == CallConnectionState.SWITCHING_MODE -> "正在切换视觉模式…"
                    ui.connectionState == CallConnectionState.ERROR -> "连接已断开，点击重连"
                    canInterrupt -> "说话或点击打断"
                    !ui.micEnabled -> "麦克风已静音"
                    cameraOn && ui.cameraInterrupted -> "摄像头待恢复，你可以继续说话"
                    cameraOn -> "正在听…"
                    screenOn -> "正在共享屏幕，你可以开始说话"
                    else -> "你可以开始说话"
                }

                Text(
                    text = statusText,
                    color = when {
                        ui.connectionState == CallConnectionState.ERROR -> Color(0xFFEF4444)
                        cameraOn -> Color.White
                        else -> Color(0xFF525866)
                    },
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                )

                val subHint = ui.errorDetail ?: ui.notice
                if (!subHint.isNullOrBlank()) {
                    Text(
                        text = subHint,
                        color = if (ui.errorDetail != null) {
                            Color(0xFFEF4444)
                        } else if (cameraOn) {
                            Color.White.copy(alpha = 0.85f)
                        } else {
                            Palette.Muted
                        },
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                    )
                }
            }

            // Bottom 4 circular controls (Image 1 light styling vs Image 2 dark viewfinder styling)
            val darkCircleBg = Color(0x8A2E2E32)
            val lightIdleBg = Color(0xFFE3E4EA)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 1. Microphone toggle
                CallControlCircle(
                    iconRes = if (ui.micEnabled) R.drawable.ic_mic else R.drawable.ic_mic_off,
                    contentDesc = if (ui.micEnabled) "关闭麦克风" else "开启麦克风",
                    containerColor = when {
                        cameraOn -> darkCircleBg
                        ui.micEnabled -> Color.White
                        else -> lightIdleBg
                    },
                    iconTint = when {
                        cameraOn -> if (ui.micEnabled) Color.White else Color.White.copy(alpha = 0.65f)
                        ui.micEnabled -> Color(0xFF111827)
                        else -> Color(0xFF1F2329)
                    },
                    onClick = actions.onToggleMic,
                )

                // 2. Screen share toggle
                CallControlCircle(
                    iconRes = if (screenOn) R.drawable.ic_screen_share else R.drawable.ic_screen_share_off,
                    contentDesc = if (screenOn) "停止屏幕录制" else "开启屏幕录制",
                    containerColor = when {
                        screenOn -> Color.White
                        cameraOn -> darkCircleBg
                        else -> lightIdleBg
                    },
                    iconTint = when {
                        screenOn -> Color(0xFF111827)
                        cameraOn -> Color.White
                        else -> Color(0xFF1F2329)
                    },
                    onClick = actions.onToggleScreenShare,
                )

                // 3. Camera toggle (active in camera mode: pure white circle + black icon per Image 2)
                CallControlCircle(
                    iconRes = if (cameraOn) R.drawable.ic_videocam else R.drawable.ic_videocam_off,
                    contentDesc = if (cameraOn) "关闭摄像头" else "开启摄像头",
                    containerColor = if (cameraOn) Color.White else lightIdleBg,
                    iconTint = Color(0xFF111827),
                    onClick = actions.onToggleCamera,
                )

                // 4. Hang-up (red X)
                CallControlCircle(
                    iconRes = R.drawable.ic_close,
                    contentDesc = "挂断通话",
                    containerColor = if (cameraOn) darkCircleBg else lightIdleBg,
                    iconTint = Color(0xFFEF4444),
                    onClick = actions.onHangUp,
                )
            }

            Spacer(Modifier.height(16.dp))
            Text(
                text = "内容由 AI 生成",
                color = if (cameraOn) Color.White.copy(alpha = 0.68f) else Color(0xFF9CA3AF),
                fontSize = 12.sp,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }
    }

    // Scenario Picker Bottom Sheet
    if (showScenarioSheet) {
        ModalBottomSheet(
            onDismissRequest = { showScenarioSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Palette.Card,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("选择情景", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)
                Text("不同情景会切换对应系统提示词并实时生效。", fontSize = 13.sp, color = Palette.Muted)
                Spacer(Modifier.height(2.dp))
                CallScenario.entries.forEach { scenario ->
                    val selected = ui.scenario == scenario
                    Surface(
                        onClick = {
                            scenarioPicked = true
                            showScenarioSheet = false
                            actions.onSelectScenario(scenario)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = if (selected) Palette.AccentCallSoft else Palette.Background,
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) Palette.AccentCall else Palette.Line,
                        ),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    scenario.title,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) Palette.AccentCall else Palette.Ink,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(scenario.subtitle, fontSize = 13.sp, color = Palette.Muted)
                            }
                            if (selected) {
                                Text("当前", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Palette.AccentCall)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
        }
    }

    // More Options Bottom Sheet (`...`) — also includes Scenario selector for Camera mode
    if (showMoreSheet) {
        var promptDraft by remember(ui.effectivePrompt) { mutableStateOf(ui.effectivePrompt) }
        ModalBottomSheet(
            onDismissRequest = { showMoreSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Palette.Card,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("通话设置", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Palette.Background,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("模型：${ui.callModel}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Palette.Ink)
                        Text(
                            if (ui.proactiveVideoActive) {
                                "Proactive Video：已开启（实时视觉主动感知）"
                            } else {
                                "Proactive Video：待开启（打开摄像头或屏幕录制后自动启用）"
                            },
                            fontSize = 12.sp,
                            color = if (ui.proactiveVideoActive) Palette.AccentCall else Palette.Muted,
                        )
                    }
                }

                Text("应用场景", fontWeight = FontWeight.SemiBold, color = Palette.Ink)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CallScenario.entries.forEach { s ->
                        FilterChip(
                            selected = ui.scenario == s,
                            onClick = {
                                scenarioPicked = true
                                actions.onSelectScenario(s)
                            },
                            label = { Text(s.title) },
                        )
                    }
                }

                Text("通话音色", fontWeight = FontWeight.SemiBold, color = Palette.Ink)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppSettings.PRESET_VOICES.forEach { v ->
                        FilterChip(
                            selected = ui.voice == v,
                            onClick = { actions.onSelectVoice(v) },
                            label = { Text(v) },
                        )
                    }
                }

                Text("当前情景系统提示词（仅本次通话有效）", fontWeight = FontWeight.SemiBold, color = Palette.Ink)
                OutlinedTextField(
                    value = promptDraft,
                    onValueChange = { promptDraft = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 220.dp),
                    shape = RoundedCornerShape(14.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SecondaryButton(
                        text = "恢复默认",
                        onClick = {
                            promptDraft = ui.scenario.systemPrompt
                            actions.onUpdatePrompt(ui.scenario.systemPrompt)
                        },
                        modifier = Modifier.weight(1f),
                    )
                    PrimaryButton(
                        text = "应用提示词",
                        onClick = {
                            actions.onUpdatePrompt(promptDraft)
                            showMoreSheet = false
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(14.dp))
            }
        }
    }

    // Hardware Back confirmation: background vs hang-up
    if (showBackDialog) {
        AlertDialog(
            onDismissRequest = { showBackDialog = false },
            title = { Text("通话进行中") },
            text = { Text("你可以将通话切到后台继续语音或画面交流，或直接挂断本次通话。") },
            confirmButton = {
                TextButton(onClick = {
                    showBackDialog = false
                    actions.onMoveToBackground()
                }) { Text("后台继续") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showBackDialog = false
                    actions.onHangUp()
                }) { Text("挂断通话", color = Palette.Error) }
            },
        )
    }
}

/**
 * Top-right `字` toggle button. Shows a crisp check-circle badge at bottom-right when captions
 * are active, matching Images 1 & 2.
 */
@Composable
private fun CaptionsToggleButton(
    enabled: Boolean,
    tint: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = if (enabled) "隐藏字幕" else "显示字幕" },
        contentAlignment = Alignment.Center,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = "字",
                color = tint,
                fontSize = 22.sp,
                fontWeight = FontWeight.Medium,
            )
            if (enabled) {
                Canvas(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 4.dp, y = 2.dp)
                        .size(13.dp),
                ) {
                    val r = size.minDimension / 2f
                    drawCircle(color = tint, radius = r)
                    val checkColor = if (tint == Color.White) Color(0xFF1F2329) else Color.White
                    val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    val path = androidx.compose.ui.graphics.Path().apply {
                        moveTo(size.width * 0.27f, size.height * 0.52f)
                        lineTo(size.width * 0.44f, size.height * 0.68f)
                        lineTo(size.width * 0.75f, size.height * 0.34f)
                    }
                    drawPath(path = path, color = checkColor, style = stroke)
                }
            }
        }
    }
}

/**
 * Borderless streaming captions overlaid directly on the pastel gradient (Image 1 style).
 * User utterances appear in soft muted gray; AI replies appear in crisp dark ink.
 */
@Composable
private fun BorderlessCaptionsStream(captions: List<CallCaption>) {
    val listState = rememberLazyListState()
    LaunchedEffect(captions.size, captions.lastOrNull()?.text?.length) {
        if (captions.isNotEmpty()) listState.animateScrollToItem(captions.lastIndex)
    }

    if (captions.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            contentAlignment = Alignment.TopStart,
        ) {
            Text(
                text = "实时字幕已开启，说话后将在此实时显示…",
                color = Color(0xFF7B7379),
                fontSize = 17.sp,
                lineHeight = 26.sp,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        return
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        items(captions, key = { it.id }) { item ->
            Text(
                text = item.text,
                color = when {
                    item.fromUser && item.isInterim -> Color(0xFF9A9299)
                    item.fromUser -> Color(0xFF766F75)
                    else -> Color(0xFF18181B)
                },
                fontSize = if (item.fromUser) 19.sp else 21.sp,
                lineHeight = if (item.fromUser) 28.sp else 32.sp,
                fontWeight = if (item.fromUser) FontWeight.Normal else FontWeight.Medium,
            )
        }
    }
}

/**
 * Compact frosted-white caption strip positioned directly below the camera top bar (Image 2 style),
 * leaving the lower viewfinder unobstructed.
 */
@Composable
private fun CameraTopCaptionBar(captions: List<CallCaption>) {
    val listState = rememberLazyListState()
    LaunchedEffect(captions.size, captions.lastOrNull()?.text?.length) {
        if (captions.isNotEmpty()) listState.animateScrollToItem(captions.lastIndex)
    }

    Surface(
        modifier = Modifier.fillMaxWidth().heightIn(min = 66.dp, max = 146.dp),
        shape = RoundedCornerShape(18.dp),
        color = Color.White.copy(alpha = 0.84f),
        shadowElevation = 2.dp,
    ) {
        if (captions.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 20.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = "实时字幕已开启，说话后将在此实时显示…",
                    color = Color(0xFF6B7280),
                    fontSize = 15.sp,
                )
            }
        } else {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(captions, key = { it.id }) { item ->
                    Text(
                        text = item.text,
                        color = when {
                            item.fromUser && item.isInterim -> Color(0xFF8C929C)
                            item.fromUser -> Color(0xFF525866)
                            else -> Color(0xFF111827)
                        },
                        fontSize = 18.sp,
                        lineHeight = 27.sp,
                        fontWeight = if (item.fromUser) FontWeight.Normal else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun CallControlCircle(
    iconRes: Int,
    contentDesc: String,
    containerColor: Color,
    iconTint: Color,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .size(64.dp)
            .semantics { contentDescription = contentDesc },
        shape = CircleShape,
        color = containerColor,
        shadowElevation = if (containerColor == Color.White) 3.dp else 0.dp,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = contentDesc,
                tint = iconTint,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

@Composable
private fun PastelVoiceOrb(
    aiSpeaking: Boolean,
    userLevel: Float,
    aiLevel: Float,
    muted: Boolean,
    connecting: Boolean,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "orb")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(7500, easing = LinearEasing)),
        label = "phase",
    )
    val breathe by transition.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.04f,
        animationSpec = infiniteRepeatable(tween(2400), RepeatMode.Reverse),
        label = "breathe",
    )
    val energy = when {
        aiSpeaking -> 0.45f + aiLevel * 0.55f
        muted -> 0f
        else -> userLevel * 0.7f
    }
    val smoothEnergy by animateFloatAsState(energy, animationSpec = tween(140), label = "energy")

    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val baseRadius = size.minDimension * 0.43f * (breathe + smoothEnergy * 0.12f)

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0x55E9D5FF),
                    Color(0x28FBCFE8),
                    Color.Transparent,
                ),
                center = Offset(cx, cy),
                radius = baseRadius * (1.28f + smoothEnergy * 0.18f),
            ),
            radius = baseRadius * (1.28f + smoothEnergy * 0.18f),
            center = Offset(cx, cy),
        )

        val shiftX = cos(phase) * baseRadius * 0.22f
        val shiftY = sin(phase) * baseRadius * 0.22f
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.0f to Color(0xFFFFFDF7),
                    0.35f to Color(0xFFE7D6FA),
                    0.72f to Color(0xFFD9B8F8),
                    1.0f to Color(0xFFF3B5E8),
                ),
                center = Offset(cx - baseRadius * 0.34f + shiftX * 0.4f, cy - baseRadius * 0.34f + shiftY * 0.4f),
                radius = baseRadius * 1.45f,
            ),
            radius = baseRadius,
            center = Offset(cx, cy),
        )

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0x99FFF8E7),
                    Color(0x44C4B5FD),
                    Color.Transparent,
                ),
                center = Offset(cx - baseRadius * 0.28f - shiftX * 0.5f, cy + baseRadius * 0.36f - shiftY * 0.5f),
                radius = baseRadius * 0.95f,
            ),
            radius = baseRadius,
            center = Offset(cx, cy),
        )

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    if (aiSpeaking) Color(0xAAEC4899) else Color(0x66F472B6),
                    Color(0x44A78BFA),
                    Color.Transparent,
                ),
                center = Offset(cx + baseRadius * 0.35f + shiftX * 0.3f, cy + baseRadius * 0.28f + shiftY * 0.3f),
                radius = baseRadius * 0.9f,
            ),
            radius = baseRadius,
            center = Offset(cx, cy),
        )

        if (connecting) {
            drawCircle(
                color = Color.White.copy(alpha = 0.65f),
                radius = baseRadius * 1.07f,
                center = Offset(cx, cy),
                style = Stroke(width = 3.dp.toPx()),
            )
        }
    }
}

@Composable
private fun AnimatedStatusDots(active: Boolean, dotColor: Color) {
    val transition = rememberInfiniteTransition(label = "dots")
    val tick by transition.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = infiniteRepeatable(tween(950, easing = LinearEasing)),
        label = "tick",
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { index ->
            val alpha = if (!active) {
                0.78f
            } else {
                val dist = kotlin.math.abs(tick - index).coerceAtMost(1f)
                1f - dist * 0.55f
            }
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(dotColor.copy(alpha = alpha)),
            )
        }
    }
}

/**
 * Full-bleed HD Camera2 preview via [TextureView]. Passes the [SurfaceTexture] directly to
 * [CameraFrameCapturer] so the exact high-res preview buffer size is set for both front and back
 * lenses whenever the camera opens or switches.
 */
@Composable
private fun CameraPreviewSurface(
    previewWidth: Int,
    previewHeight: Int,
    sensorOrientation: Int,
    isFront: Boolean,
    onAttachTexture: (SurfaceTexture?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    LaunchedEffect(previewWidth, previewHeight, sensorOrientation, isFront) {
        textureViewRef?.let { tv ->
            if (tv.width > 0 && tv.height > 0) {
                applyCenterCropTransform(tv, previewWidth, previewHeight, sensorOrientation)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { onAttachTexture(null) }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                textureViewRef = this
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                        applyCenterCropTransform(this@apply, previewWidth, previewHeight, sensorOrientation)
                        onAttachTexture(st)
                    }

                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                        applyCenterCropTransform(this@apply, previewWidth, previewHeight, sensorOrientation)
                    }

                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        onAttachTexture(null)
                        return true
                    }

                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
            }
        },
    )
}

private fun applyCenterCropTransform(
    view: TextureView,
    bufferWidth: Int,
    bufferHeight: Int,
    sensorOrientation: Int,
) {
    val viewW = view.width.toFloat()
    val viewH = view.height.toFloat()
    if (viewW <= 0f || viewH <= 0f || bufferWidth <= 0 || bufferHeight <= 0) return

    val rotated = sensorOrientation == 90 || sensorOrientation == 270
    val contentW = if (rotated) bufferHeight.toFloat() else bufferWidth.toFloat()
    val contentH = if (rotated) bufferWidth.toFloat() else bufferHeight.toFloat()

    val viewRatio = viewW / viewH
    val contentRatio = contentW / contentH
    val scaleX: Float
    val scaleY: Float
    if (contentRatio > viewRatio) {
        scaleX = contentRatio / viewRatio
        scaleY = 1f
    } else {
        scaleX = 1f
        scaleY = viewRatio / contentRatio
    }

    val matrix = Matrix().apply {
        setScale(scaleX, scaleY, viewW / 2f, viewH / 2f)
    }
    view.setTransform(matrix)
}
