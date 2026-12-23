package com.fy.facetranslate

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat
import com.fy.facetranslate.call.CallManager
import com.fy.facetranslate.call.VisualMode
import com.fy.facetranslate.data.Language
import com.fy.facetranslate.session.ConversationViewModel
import com.fy.facetranslate.session.Screen
import com.fy.facetranslate.ui.AppInfo
import com.fy.facetranslate.ui.AppTheme
import com.fy.facetranslate.ui.CallActions
import com.fy.facetranslate.ui.CallScreen
import com.fy.facetranslate.ui.HomeScreen
import com.fy.facetranslate.ui.MainScaffold
import com.fy.facetranslate.ui.MainTab
import com.fy.facetranslate.ui.SessionActions
import com.fy.facetranslate.ui.SessionScreen
import com.fy.facetranslate.ui.SettingsScreen
import com.fy.facetranslate.ui.SideActions

class MainActivity : ComponentActivity() {

    private val vm: ConversationViewModel by viewModels()

    private var selectedTab by mutableStateOf(MainTab.TRANSLATE)

    /** Pending action waiting on RECORD_AUDIO permission. */
    private var pendingTranslateFirst: Language? = null
    private var pendingStartCall = false
    private var pendingEnableCallMic = false
    private var showVoiceNotice by mutableStateOf(false)

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vm.setMicAllowed(granted)
        CallManager.updateMicPermission(granted)

        pendingTranslateFirst?.let {
            pendingTranslateFirst = null
            vm.startSession(it)
            return@registerForActivityResult
        }
        if (pendingStartCall) {
            pendingStartCall = false
            launchCallAfterPermission(granted)
            return@registerForActivityResult
        }
        if (pendingEnableCallMic) {
            pendingEnableCallMic = false
            if (granted) CallManager.setMicEnabled(true)
        }
    }

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            CallManager.enableCamera()
        } else {
            Toast.makeText(this, "未授予摄像头权限，无法开启视频", Toast.LENGTH_SHORT).show()
        }
    }

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        // Non-blocking: ongoing notification appears when granted; call still runs regardless.
    }

    private val screenCaptureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == RESULT_OK && data != null) {
                CallManager.startScreenShareWithConsent(result.resultCode, data)
            } else {
                CallManager.onScreenShareFailed("已取消屏幕录制")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        CallManager.init(application)
        CallManager.setOnCallEnded {
            selectedTab = MainTab.TRANSLATE
        }
        vm.setMicAllowed(hasMic())
        CallManager.updateMicPermission(hasMic())

        setContent {
            AppTheme {
                val translateUi = vm.ui
                val callUi = CallManager.ui

                when {
                    callUi.active -> {
                        CallScreen(ui = callUi, actions = callActions())
                    }
                    translateUi.screen == Screen.SESSION -> {
                        SessionScreen(translateUi, sessionActions())
                    }
                    else -> {
                        MainScaffold(
                            selectedTab = selectedTab,
                            onSelectTab = ::onTabSelected,
                        ) {
                            when (selectedTab) {
                                MainTab.TRANSLATE -> HomeScreen(
                                    owner = translateUi.owner,
                                    needsApiKey = translateUi.needsApiKey,
                                    onSwap = vm::swapLanguages,
                                    onStart = ::startTranslate,
                                    onGoSettings = { selectedTab = MainTab.SETTINGS },
                                )
                                MainTab.SETTINGS -> SettingsScreen(
                                    initial = vm.settings,
                                    onSave = vm::saveSettings,
                                    onTest = vm::testConnection,
                                    onPreview = vm::previewVoice,
                                    onStopPreview = vm::stopPreview,
                                    appInfo = appInfo(),
                                    onCheckUpdate = vm::checkForUpdate,
                                    onOpenUrl = ::openUrl,
                                )
                                MainTab.CALL -> {
                                    // Tapping Call immediately enters full-screen CallScreen; fallback renders Translate.
                                    HomeScreen(
                                        owner = translateUi.owner,
                                        needsApiKey = translateUi.needsApiKey,
                                        onSwap = vm::swapLanguages,
                                        onStart = ::startTranslate,
                                        onGoSettings = { selectedTab = MainTab.SETTINGS },
                                    )
                                }
                            }
                        }
                    }
                }

                if (showVoiceNotice) {
                    AlertDialog(
                        onDismissRequest = {
                            showVoiceNotice = false
                            pendingTranslateFirst = null
                            pendingStartCall = false
                        },
                        title = { Text("语音需联网处理") },
                        text = {
                            Text("说话内容会实时发送到 Google Gemini 处理。本应用不在手机上保存录音和对话记录。接下来请允许使用麦克风。")
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                showVoiceNotice = false
                                getPreferences(MODE_PRIVATE).edit().putBoolean(KEY_NOTICE_SHOWN, true).apply()
                                micPermission.launch(Manifest.permission.RECORD_AUDIO)
                            }) { Text("知道了") }
                        },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_CALL, false) && CallManager.ui.active) {
            CallManager.onAppForegrounded()
        }
    }

    private fun onTabSelected(tab: MainTab) {
        if (tab == MainTab.CALL) {
            requestStartCall()
            return
        }
        vm.stopPreview()
        selectedTab = tab
    }

    private fun requestStartCall() {
        vm.stopPreview()
        if (vm.settings.apiKey.isBlank()) {
            Toast.makeText(this, "请先在设置中配置 Gemini API Key", Toast.LENGTH_SHORT).show()
            selectedTab = MainTab.SETTINGS
            return
        }
        requestNotificationPermissionIfNeeded()
        if (hasMic()) {
            launchCallAfterPermission(micAllowed = true)
            return
        }
        pendingStartCall = true
        if (!getPreferences(MODE_PRIVATE).getBoolean(KEY_NOTICE_SHOWN, false)) {
            showVoiceNotice = true
        } else {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun launchCallAfterPermission(micAllowed: Boolean) {
        CallManager.startCall(
            apiKey = vm.settings.apiKey,
            defaultVoice = vm.settings.voice,
            transcribeModelId = vm.settings.transcribeModel,
            callModel = vm.settings.callModel,
            micAllowed = micAllowed,
        )
    }

    private fun callActions() = CallActions(
        onToggleMic = {
            if (!CallManager.ui.micAllowed && !CallManager.ui.micEnabled) {
                pendingEnableCallMic = true
                micPermission.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                CallManager.toggleMic()
            }
        },
        onToggleScreenShare = {
            if (CallManager.ui.visualMode == VisualMode.SCREEN) {
                CallManager.disableScreenShare()
            } else {
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
            }
        },
        onToggleCamera = {
            if (CallManager.ui.visualMode == VisualMode.CAMERA) {
                CallManager.disableCamera()
            } else if (hasCamera()) {
                CallManager.enableCamera()
            } else {
                cameraPermission.launch(Manifest.permission.CAMERA)
            }
        },
        onSwitchCamera = CallManager::switchCameraFacing,
        onToggleTorch = CallManager::toggleTorch,
        onInterruptAi = CallManager::interruptAi,
        onHangUp = CallManager::endCall,
        onSelectScenario = CallManager::selectScenario,
        onSelectVoice = CallManager::selectVoice,
        onUpdatePrompt = CallManager::updateCustomPrompt,
        onToggleCaptions = CallManager::toggleCaptions,
        onReconnect = CallManager::reconnect,
        onAttachPreviewTexture = CallManager::attachCameraPreviewTexture,
        onMoveToBackground = { moveTaskToBack(true) },
    )

    private fun sessionActions() = SessionActions(
        side = SideActions(
            onSpeak = vm::takeTurn,
            onPress = vm::pressToTalk,
            onRelease = vm::releaseToTalk,
            onType = vm::openKeyboard,
            onRetry = vm::retry,
            onResume = vm::resume,
            onZoom = vm::openZoom,
        ),
        onEnd = vm::endSession,
        onToggleFace = vm::toggleFaceToFace,
        onToggleHold = vm::toggleHoldMode,
        onReplay = vm::replay,
        onCloseZoom = vm::closeZoom,
        onSendTyped = vm::sendTyped,
        onCancelTyping = vm::cancelKeyboard,
        onRequestMic = ::requestMicAgain,
        onPauseForDialog = vm::pause,
        onResumeAfterDialog = vm::resume,
    )

    private fun startTranslate(first: Language) {
        if (vm.settings.apiKey.isBlank()) {
            Toast.makeText(this, "请先在设置中配置 Gemini API Key", Toast.LENGTH_SHORT).show()
            selectedTab = MainTab.SETTINGS
            return
        }
        if (hasMic()) {
            vm.setMicAllowed(true)
            vm.startSession(first)
            return
        }
        pendingTranslateFirst = first
        if (!getPreferences(MODE_PRIVATE).getBoolean(KEY_NOTICE_SHOWN, false)) {
            showVoiceNotice = true
        } else {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun requestMicAgain() {
        if (shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getPreferences(MODE_PRIVATE).getBoolean(KEY_NOTIF_ASKED, false)
        ) {
            getPreferences(MODE_PRIVATE).edit().putBoolean(KEY_NOTIF_ASKED, true).apply()
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun appInfo(): AppInfo {
        val pkg = packageManager.getPackageInfo(packageName, 0)
        return AppInfo(pkg.versionName ?: "?", PackageInfoCompat.getLongVersionCode(pkg), Build.SUPPORTED_ABIS.first())
    }

    /** Opens a link (project page, release page, APK download) in the browser. */
    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "没有可以打开链接的浏览器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun hasMic() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun hasCamera() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    override fun onStart() {
        super.onStart()
        val micOk = hasMic()
        vm.setMicAllowed(micOk)
        CallManager.updateMicPermission(micOk)
        CallManager.onAppForegrounded()
    }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) return
        // Face-to-face translate pauses on background; AI Call continues uninterrupted via CallForegroundService.
        if (CallManager.ui.active) {
            CallManager.onAppBackgrounded()
        } else {
            vm.pause()
        }
    }

    override fun onDestroy() {
        if (!isChangingConfigurations) {
            CallManager.setOnCallEnded(null)
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_OPEN_CALL = "open_call"
        private const val KEY_NOTICE_SHOWN = "voice_notice_shown"
        private const val KEY_NOTIF_ASKED = "notif_permission_asked"
    }
}
