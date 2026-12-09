package org.remotehub.android.ui

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.remotehub.android.core.AppUpdater
import kotlinx.coroutines.flow.MutableStateFlow
import org.remotehub.android.core.AndroidActionSpec
import org.remotehub.android.core.AndroidAppLayer
import org.remotehub.android.core.AndroidGestureSlot
import org.remotehub.android.core.AndroidKeyAction
import org.remotehub.android.core.AndroidKeyBinding
import org.remotehub.android.core.AndroidKeyCatalog
import org.remotehub.android.core.AndroidRemotePhotoStore
import org.remotehub.android.core.UiElementSelector
import org.remotehub.android.core.AndroidRemoteProfile
import org.remotehub.android.core.AndroidSessionUiState
import org.remotehub.android.core.BondedBtItem
import org.remotehub.android.core.RemoteSessionController
import org.remotehub.android.core.RemoteSessionRuntime
import org.remotehub.android.service.RemoteAccessibilityService
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Semantic design tokens aligned with 10RemoteHub brand & WCAG AA contrast (>= 4.5:1).
 */
private object RhTokens {
    val Canvas = Color(0xFFFFFFFF)
    val GroupedBg = Color(0xFFF5F6F8)
    val SubtleFill = Color(0xFFF3F4F6)
    val Divider = Color(0xFFE5E7EB)
    val InkPrimary = Color(0xFF111827)
    val InkSecondary = Color(0xFF5B606A)
    val Accent = Color(0xFF0A84FF)
    val AccentSoft = Color(0xFFEBF4FF)
    val Good = Color(0xFF15803D)
    val GoodSoft = Color(0xFFECFDF3)
    val Warn = Color(0xFFB45309)
    val WarnSoft = Color(0xFFFFF7ED)
    val Danger = Color(0xFFDC2626)
}

private val RemoteHubColorScheme = lightColorScheme(
    primary = RhTokens.Accent,
    onPrimary = Color.White,
    primaryContainer = RhTokens.AccentSoft,
    onPrimaryContainer = RhTokens.Accent,
    secondary = RhTokens.InkPrimary,
    background = RhTokens.Canvas,
    onBackground = RhTokens.InkPrimary,
    surface = RhTokens.Canvas,
    onSurface = RhTokens.InkPrimary,
    surfaceVariant = RhTokens.SubtleFill,
    onSurfaceVariant = RhTokens.InkSecondary,
    outline = RhTokens.Divider,
    error = RhTokens.Danger,
)

/**
 * Plain-language UI strings verified by CopyContractTest.
 */
object AndroidCopy {
    const val title = "10RemoteHub 遥控器"
    const val onboardingTitle = "开启遥控器按键接管"
    const val onboardingAccessibility = "开启系统无障碍服务后，蓝牙遥控器按键可映射为刷视频、翻页与快捷操作"
    const val voiceComputer = "使用手机麦克风语音输入"
    const val voiceRemote = "使用遥控器麦克风按住说话"
}

private data class PendingWizardTarget(
    val isReplaceActive: Boolean,
    val name: String = "",
    val transport: String = "bluetooth",
    val deviceName: String = "",
    val deviceAddress: String = "",
)

class MainActivity : ComponentActivity() {
    private lateinit var session: RemoteSessionController
    private var pendingCaptureUri: Uri? = null
    private var pendingCaptureFile: File? = null
    private var pendingPhotoTarget: PendingWizardTarget? = null
    private var onWizardCompletedCallback: ((openCropper: Boolean) -> Unit)? = null
    private val pickedFileFlow = MutableStateFlow<Pair<String, String>?>(null)

    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            session.refreshBondedDevices()
        }

    private val takePictureLauncher =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
            val uri = pendingCaptureUri
            val tempFile = pendingCaptureFile
            pendingCaptureUri = null
            pendingCaptureFile = null
            if (saved && uri != null) {
                handlePickedPhotoUri(uri)
            }
            runCatching { tempFile?.delete() }
        }

    private val pickPhotoLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                handlePickedPhotoUri(uri)
            }
        }

    private val openDocumentLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
                val displayName = resolveDisplayName(uri)
                pickedFileFlow.value = uri.toString() to displayName
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
            navigationBarStyle = SystemBarStyle.light(
                android.graphics.Color.WHITE,
                android.graphics.Color.WHITE,
            ),
        )
        super.onCreate(savedInstanceState)
        session = RemoteSessionRuntime.get(applicationContext)
        requestBluetoothPermissionsIfNeeded()

        setContent {
            MaterialTheme(colorScheme = RemoteHubColorScheme) {
                val state by session.uiState.collectAsState()
                val pickedFile by pickedFileFlow.collectAsState()
                UpdatePromptHost()
                RemoteHubApp(
                    state = state,
                    pickedFileResult = pickedFile,
                    onConsumePickedFile = { pickedFileFlow.value = null },
                    onRequestPickFile = { openDocumentLauncher.launch(arrayOf("*/*")) },
                    onStartScreenPointPicker = { initX, initY, jumpPkg, jumpHome, onPicked, onCancel ->
                        val svc = RemoteAccessibilityService.instance ?: return@RemoteHubApp false
                        val crossApp = !jumpPkg.isNullOrBlank() || jumpHome
                        fun returnToApp() {
                            runCatching {
                                val backIntent = Intent(this@MainActivity, MainActivity::class.java).apply {
                                    addFlags(
                                        Intent.FLAG_ACTIVITY_NEW_TASK or
                                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                                    )
                                }
                                svc.startActivity(backIntent)
                            }
                        }
                        svc.showPointPickerOverlay(
                            initialNx = initX,
                            initialNy = initY,
                            startInBrowseMode = crossApp,
                            onConfirm = { nx, ny ->
                                onPicked(nx, ny)
                                returnToApp()
                            },
                            onCancel = {
                                onCancel()
                                if (crossApp) returnToApp()
                            },
                        )
                        if (!jumpPkg.isNullOrBlank()) {
                            val launched = runCatching {
                                val launchIntent = packageManager.getLaunchIntentForPackage(jumpPkg.trim())
                                if (launchIntent != null) {
                                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                                    svc.startActivity(launchIntent)
                                    true
                                } else {
                                    false
                                }
                            }.getOrDefault(false)
                            if (!launched) {
                                svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
                            }
                        } else if (jumpHome) {
                            svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
                        }
                        true
                    },
                    onStartUiElementPicker = { jumpPkg, jumpHome, onPicked, onCancel ->
                        val svc = RemoteAccessibilityService.instance ?: return@RemoteHubApp false
                        val crossApp = !jumpPkg.isNullOrBlank() || jumpHome
                        fun returnToApp() {
                            runCatching {
                                val backIntent = Intent(this@MainActivity, MainActivity::class.java).apply {
                                    addFlags(
                                        Intent.FLAG_ACTIVITY_NEW_TASK or
                                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                                    )
                                }
                                svc.startActivity(backIntent)
                            }
                        }
                        svc.showUiElementPickerOverlay(
                            startInBrowseMode = crossApp,
                            onConfirm = { selector ->
                                onPicked(selector)
                                returnToApp()
                            },
                            onCancel = {
                                onCancel()
                                if (crossApp) returnToApp()
                            },
                        )
                        if (!jumpPkg.isNullOrBlank()) {
                            val launched = runCatching {
                                val launchIntent = packageManager.getLaunchIntentForPackage(jumpPkg.trim())
                                if (launchIntent != null) {
                                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                                    svc.startActivity(launchIntent)
                                    true
                                } else {
                                    false
                                }
                            }.getOrDefault(false)
                            if (!launched) {
                                svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
                            }
                        } else if (jumpHome) {
                            svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
                        }
                        true
                    },
                    onRequestRefreshDevices = {
                        requestBluetoothPermissionsIfNeeded()
                        session.refreshBondedDevices()
                        session.refreshUsbDetection()
                    },
                    onRefreshInstalledApps = { session.refreshInstalledApps() },
                    onConnectUsbOtg = { session.scanAndConnectUsbOtg() },
                    onConnectBtQuietly = { address -> session.connectByAddress(address) },
                    onSetProbeMode = { session.setProbeMode(it) },
                    onLaunchCameraForWizard = { name, transport, devName, devAddr, onDone ->
                        pendingPhotoTarget = PendingWizardTarget(
                            isReplaceActive = false,
                            name = name,
                            transport = transport,
                            deviceName = devName,
                            deviceAddress = devAddr,
                        )
                        onWizardCompletedCallback = onDone
                        launchCameraCapture()
                    },
                    onLaunchGalleryForWizard = { name, transport, devName, devAddr, onDone ->
                        pendingPhotoTarget = PendingWizardTarget(
                            isReplaceActive = false,
                            name = name,
                            transport = transport,
                            deviceName = devName,
                            deviceAddress = devAddr,
                        )
                        onWizardCompletedCallback = onDone
                        pickPhotoLauncher.launch("image/*")
                    },
                    onCompleteWizardWithoutPhoto = { name, transport, devName, devAddr ->
                        session.createRemote(
                            name = name,
                            photoPath = null,
                            transport = transport,
                            deviceName = devName,
                            deviceAddress = devAddr,
                            startPhotoLearning = false,
                        )
                    },
                    onReplaceActivePhotoByCamera = { onDone ->
                        pendingPhotoTarget = PendingWizardTarget(isReplaceActive = true)
                        onWizardCompletedCallback = onDone
                        launchCameraCapture()
                    },
                    onReplaceActivePhotoByGallery = { onDone ->
                        pendingPhotoTarget = PendingWizardTarget(isReplaceActive = true)
                        onWizardCompletedCallback = onDone
                        pickPhotoLauncher.launch("image/*")
                    },
                    onCropActivePhoto = { l, t, r, b -> session.cropActiveRemotePhoto(l, t, r, b) },
                    onMoveBindingPosition = { id, x, y -> session.moveBindingPosition(id, x, y) },
                    onSelectRemote = { session.selectRemote(it) },
                    onRenameActiveRemote = { session.renameActiveRemote(it) },
                    onDeleteRemote = { session.deleteRemote(it) },
                    onSetPhotoLearningMode = { session.setPhotoLearningMode(it) },
                    onSelectPhotoSpot = { x, y -> session.selectPhotoSpot(x, y) },
                    onCancelPendingSpot = { session.cancelPendingPhotoSpot() },
                    onSetLearningMode = { session.setLearningMode(it) },
                    onUpsertBinding = { session.upsertBinding(it) },
                    onRemoveBinding = { session.removeBinding(it) },
                    onSetEditingLayer = { session.setEditingLayer(it) },
                    onAddAppLayer = { pkg, label -> session.addAppLayer(pkg, label) },
                    onDeleteAppLayer = { session.deleteAppLayer(it) },
                    onUpsertLayerOverride = { layerId, bindingId, s, d, l ->
                        session.upsertLayerOverride(layerId, bindingId, s, d, l)
                    },
                    onToggleRemapping = { session.setRemappingEnabled(it) },
                    onToggleRoot = { session.toggleRootEnhancedMode(it) },
                    onToggleCursorMode = { session.toggleCursorModeFromUi() },
                    onToggleBoxNavMode = { session.toggleBoxNavModeFromUi() },
                    onSetCursorSpeedLevel = { session.setCursorSpeedLevel(it) },
                    onOpenBluetoothSettings = { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                    onOpenAccessibilitySettings = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    onRequestIgnoreBatteryOptimizations = {
                        val intent = Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:$packageName"),
                        )
                        runCatching { startActivity(intent) }.onFailure {
                            startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.parse("package:$packageName")
                                }
                            )
                        }
                    },
                    onRequestOverlayPermission = {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName"),
                        )
                        runCatching { startActivity(intent) }.onFailure {
                            startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.parse("package:$packageName")
                                }
                            )
                        }
                    },
                    onToggleHudPreview = { session.toggleHudFromUi() },
                    onOpenOemSpecialPermissions = { brand ->
                        OemPermissionCatalog.openOemSpecialPermissions(this, brand)
                    },
                    onOpenNotificationSettings = {
                        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                            }
                        } else {
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.parse("package:$packageName")
                            }
                        }
                        runCatching { startActivity(intent) }
                    },
                    onOpenAppDetailsSettings = {
                        startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.parse("package:$packageName")
                            }
                        )
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        session.refreshSystemStates()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::session.isInitialized && session.onForegroundKeyEvent(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        // Keep RemoteSessionRuntime alive so RemoteAccessibilityService continues remapping
        // keys globally even after the user leaves or swipes away the UI window!
        if (::session.isInitialized) {
            session.setProbeMode(false)
            session.setPhotoLearningMode(false)
            session.setLearningMode(false)
        }
        super.onDestroy()
    }

    private fun resolveDisplayName(uri: Uri): String {
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx) ?: "已选文件"
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "已选文件" } ?: "已选文件"
    }

    private fun launchCameraCapture() {
        val (uri, file) = AndroidRemotePhotoStore.createTempCaptureUri(this)
        pendingCaptureUri = uri
        pendingCaptureFile = file
        takePictureLauncher.launch(uri)
    }

    private fun handlePickedPhotoUri(uri: Uri) {
        val target = pendingPhotoTarget ?: return
        pendingPhotoTarget = null
        val active = session.uiState.value.activeRemote
        val remoteId = if (target.isReplaceActive && active != null) active.id else UUID.randomUUID().toString()
        val savedPath = AndroidRemotePhotoStore.importPhotoUri(this, uri, remoteId) ?: return
        if (target.isReplaceActive && active != null) {
            session.updateActiveRemotePhoto(savedPath)
        } else {
            val fallbackName = target.name.ifBlank {
                target.deviceName.ifBlank {
                    val idx = session.uiState.value.remotes.size + 1
                    if (idx == 1) "我的遥控器" else "遥控器 $idx"
                }
            }
            session.createRemote(
                name = fallbackName,
                photoPath = savedPath,
                transport = target.transport,
                deviceName = target.deviceName,
                deviceAddress = target.deviceAddress,
                startPhotoLearning = true,
            )
        }
        onWizardCompletedCallback?.invoke(true)
        onWizardCompletedCallback = null
    }

    private fun requestBluetoothPermissionsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bluetoothPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN,
                )
            )
        } else {
            session.refreshBondedDevices()
        }
    }
}

private enum class NavTab(val label: String) {
    MAPPING("按键"),
    REMOTES("遥控器"),
    SETTINGS("设置"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RemoteHubApp(
    state: AndroidSessionUiState,
    pickedFileResult: Pair<String, String>?,
    onConsumePickedFile: () -> Unit,
    onRequestPickFile: () -> Unit,
    onStartScreenPointPicker: (Float, Float, String?, Boolean, (Float, Float) -> Unit, () -> Unit) -> Boolean,
    onStartUiElementPicker: (String?, Boolean, (UiElementSelector) -> Unit, () -> Unit) -> Boolean,
    onRequestRefreshDevices: () -> Unit,
    onRefreshInstalledApps: () -> Unit,
    onConnectUsbOtg: () -> Unit,
    onConnectBtQuietly: (String) -> Unit,
    onSetProbeMode: (Boolean) -> Unit,
    onLaunchCameraForWizard: (String, String, String, String, (Boolean) -> Unit) -> Unit,
    onLaunchGalleryForWizard: (String, String, String, String, (Boolean) -> Unit) -> Unit,
    onCompleteWizardWithoutPhoto: (String, String, String, String) -> Unit,
    onReplaceActivePhotoByCamera: ((Boolean) -> Unit) -> Unit,
    onReplaceActivePhotoByGallery: ((Boolean) -> Unit) -> Unit,
    onCropActivePhoto: (Float, Float, Float, Float) -> Boolean,
    onMoveBindingPosition: (String, Float, Float) -> Unit,
    onSelectRemote: (String) -> Unit,
    onRenameActiveRemote: (String) -> Unit,
    onDeleteRemote: (String) -> Unit,
    onSetPhotoLearningMode: (Boolean) -> Unit,
    onSelectPhotoSpot: (Float, Float) -> Unit,
    onCancelPendingSpot: () -> Unit,
    onSetLearningMode: (Boolean) -> Unit,
    onUpsertBinding: (AndroidKeyBinding) -> Unit,
    onRemoveBinding: (AndroidKeyBinding) -> Unit,
    onSetEditingLayer: (String?) -> Unit,
    onAddAppLayer: (String, String) -> Unit,
    onDeleteAppLayer: (String) -> Unit,
    onUpsertLayerOverride: (String, String, AndroidActionSpec?, AndroidActionSpec?, AndroidActionSpec?) -> Unit,
    onToggleRemapping: (Boolean) -> Unit,
    onToggleRoot: (Boolean) -> Unit,
    onToggleCursorMode: () -> Boolean,
    onToggleBoxNavMode: () -> Boolean,
    onSetCursorSpeedLevel: (Int) -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestIgnoreBatteryOptimizations: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onToggleHudPreview: () -> Boolean,
    onOpenOemSpecialPermissions: (AndroidOemBrand) -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenAppDetailsSettings: () -> Unit,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var wizardOpen by remember { mutableStateOf(false) }
    var cropperOpen by remember { mutableStateOf(false) }
    var editingBinding by remember { mutableStateOf<AndroidKeyBinding?>(null) }
    var showNoPhotoLearnSheet by remember { mutableStateOf(false) }
    var showRemoteSwitcher by remember { mutableStateOf(false) }
    var showAccessibilityGuide by remember { mutableStateOf(false) }
    var showOemPermissionGuide by remember { mutableStateOf(false) }
    var showAddAppLayerPicker by remember { mutableStateOf(false) }

    var pulseActive by remember { mutableStateOf(false) }
    LaunchedEffect(state.lastTriggeredAtMs) {
        if (state.lastTriggeredAtMs > 0L) {
            pulseActive = true
            delay(900)
            pulseActive = false
        }
    }

    // Full-screen photo cropper overlay right after taking/picking photo or clicking「裁剪照片」
    if (cropperOpen) {
        val path = state.activeRemote?.photoPath
        val bmp = remember(path) { path?.let { if (File(it).exists()) BitmapFactory.decodeFile(it) else null } }
        if (bmp != null) {
            PhotoCropOverlayScreen(
                bitmap = bmp,
                onCancel = { cropperOpen = false },
                onConfirmCrop = { l, t, r, b ->
                    onCropActivePhoto(l, t, r, b)
                    cropperOpen = false
                },
            )
            return
        } else {
            cropperOpen = false
        }
    }

    // Unified 3-step Add Remote Wizard (shared by ALL entry points!)
    if (wizardOpen) {
        AddRemoteWizardScreen(
            state = state,
            onClose = {
                onSetProbeMode(false)
                wizardOpen = false
            },
            onRefreshDevices = onRequestRefreshDevices,
            onOpenBluetoothSettings = onOpenBluetoothSettings,
            onConnectUsbOtg = onConnectUsbOtg,
            onConnectBtQuietly = onConnectBtQuietly,
            onSetProbeMode = onSetProbeMode,
            onTakePhoto = { name, transport, devName, devAddr ->
                onLaunchCameraForWizard(name, transport, devName, devAddr) { shouldCrop ->
                    wizardOpen = false
                    selectedTab = 0
                    cropperOpen = shouldCrop
                }
            },
            onPickGallery = { name, transport, devName, devAddr ->
                onLaunchGalleryForWizard(name, transport, devName, devAddr) { shouldCrop ->
                    wizardOpen = false
                    selectedTab = 0
                    cropperOpen = shouldCrop
                }
            },
            onSkipPhoto = { name, transport, devName, devAddr ->
                onCompleteWizardWithoutPhoto(name, transport, devName, devAddr)
                wizardOpen = false
                selectedTab = 0
            },
        )
        return
    }

    val openAddWizard = {
        onRequestRefreshDevices()
        wizardOpen = true
    }

    Scaffold(
        containerColor = if (selectedTab == 0 && state.activeRemote == null) RhTokens.Canvas else RhTokens.GroupedBg,
        bottomBar = {
            CleanBottomNavBar(
                selectedIndex = selectedTab,
                onSelect = { idx ->
                    selectedTab = idx
                    if (idx != 0 && state.photoLearningMode) {
                        onSetPhotoLearningMode(false)
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(bottom = innerPadding.calculateBottomPadding()),
        ) {
            when (NavTab.entries[selectedTab]) {
                NavTab.MAPPING -> MappingStageTab(
                    state = state,
                    pulseActive = pulseActive,
                    onStartAddRemote = openAddWizard,
                    onReplacePhotoByCamera = {
                        onReplaceActivePhotoByCamera { shouldCrop -> cropperOpen = shouldCrop }
                    },
                    onReplacePhotoByGallery = {
                        onReplaceActivePhotoByGallery { shouldCrop -> cropperOpen = shouldCrop }
                    },
                    onOpenCropper = { cropperOpen = true },
                    onMoveBindingPosition = onMoveBindingPosition,
                    onOpenRemoteSwitcher = { showRemoteSwitcher = true },
                    onSetEditingLayer = onSetEditingLayer,
                    onOpenAddAppLayer = {
                        onRefreshInstalledApps()
                        showAddAppLayerPicker = true
                    },
                    onDeleteAppLayer = onDeleteAppLayer,
                    onSetPhotoLearningMode = onSetPhotoLearningMode,
                    onSelectPhotoSpot = onSelectPhotoSpot,
                    onCancelPendingSpot = onCancelPendingSpot,
                    onEditBinding = {
                        onRefreshInstalledApps()
                        editingBinding = it
                    },
                    onOpenNoPhotoLearn = {
                        onSetLearningMode(true)
                        showNoPhotoLearnSheet = true
                    },
                    onOpenAccessibilityGuide = { showAccessibilityGuide = true },
                    onRequestIgnoreBatteryOptimizations = onRequestIgnoreBatteryOptimizations,
                    onRequestOverlayPermission = onRequestOverlayPermission,
                )
                NavTab.REMOTES -> RemotesTab(
                    state = state,
                    onStartAddRemote = openAddWizard,
                    onSelectRemote = {
                        onSelectRemote(it)
                        selectedTab = 0
                    },
                    onReconnectRemote = { remote ->
                        if (remote.transport == "usb") {
                            onConnectUsbOtg()
                        } else if (remote.deviceAddress.isNotBlank()) {
                            onConnectBtQuietly(remote.deviceAddress)
                        }
                    },
                    onDeleteRemote = onDeleteRemote,
                )
                NavTab.SETTINGS -> SettingsTab(
                    state = state,
                    onToggleRemapping = onToggleRemapping,
                    onToggleRoot = onToggleRoot,
                    onToggleCursorMode = {
                        if (!state.accessibilityEnabled) {
                            showAccessibilityGuide = true
                        } else {
                            onToggleCursorMode()
                        }
                    },
                    onToggleBoxNavMode = {
                        if (!state.accessibilityEnabled) {
                            showAccessibilityGuide = true
                        } else {
                            onToggleBoxNavMode()
                        }
                    },
                    onSetCursorSpeedLevel = onSetCursorSpeedLevel,
                    onOpenAccessibilityGuide = { showAccessibilityGuide = true },
                    onRequestIgnoreBatteryOptimizations = onRequestIgnoreBatteryOptimizations,
                    onRequestOverlayPermission = onRequestOverlayPermission,
                    onToggleHudPreview = {
                        if (!state.accessibilityEnabled) {
                            showAccessibilityGuide = true
                        } else {
                            onToggleHudPreview()
                        }
                    },
                    onOpenOemSpecialPermissions = onOpenOemSpecialPermissions,
                    onOpenNotificationSettings = onOpenNotificationSettings,
                    onOpenOemPermissionGuide = { showOemPermissionGuide = true },
                    onOpenAppDetailsSettings = onOpenAppDetailsSettings,
                )
            }
        }
    }

    if (showAccessibilityGuide) {
        AccessibilityGuideSheet(
            alreadyEnabled = state.accessibilityEnabled,
            onDismiss = { showAccessibilityGuide = false },
            onGoAccessibility = {
                showAccessibilityGuide = false
                onOpenAccessibilitySettings()
            },
            onGoAppDetails = {
                showAccessibilityGuide = false
                onOpenAppDetailsSettings()
            },
        )
    }

    if (showOemPermissionGuide) {
        OemPermissionGuideSheet(
            accessibilityEnabled = state.accessibilityEnabled,
            batteryOptimizationIgnored = state.batteryOptimizationIgnored,
            overlayPermissionGranted = state.overlayPermissionGranted,
            notificationsEnabled = state.notificationsEnabled,
            onDismiss = { showOemPermissionGuide = false },
            onOpenAccessibility = { onOpenAccessibilitySettings() },
            onRequestBatteryOpt = { onRequestIgnoreBatteryOptimizations() },
            onRequestOverlay = { onRequestOverlayPermission() },
            onOpenNotificationSettings = { onOpenNotificationSettings() },
            onOpenOemSpecial = { brand -> onOpenOemSpecialPermissions(brand) },
            onOpenAppDetails = { onOpenAppDetailsSettings() },
        )
    }

    editingBinding?.let { target ->
        GestureActionPickerSheet(
            binding = target,
            editingLayer = state.editingLayer,
            installedApps = state.installedApps,
            pickedFileResult = pickedFileResult,
            onConsumePickedFile = onConsumePickedFile,
            onRequestPickFile = onRequestPickFile,
            onStartScreenPointPicker = onStartScreenPointPicker,
            onStartUiElementPicker = onStartUiElementPicker,
            onDismiss = {
                RemoteAccessibilityService.instance?.hidePointPickerOverlay()
                RemoteAccessibilityService.instance?.hideUiElementPickerOverlay()
                editingBinding = null
            },
            onSaveGlobal = { updated ->
                onUpsertBinding(updated)
                editingBinding = null
            },
            onSaveLayerOverride = { layerId, s, d, l ->
                onUpsertLayerOverride(layerId, target.id, s, d, l)
                editingBinding = null
            },
            onDeleteBinding = {
                onRemoveBinding(target)
                editingBinding = null
            },
        )
    }

    if (showAddAppLayerPicker) {
        InstalledAppPickerSheet(
            title = "为哪个应用创建专属按键层",
            apps = state.installedApps,
            onDismiss = { showAddAppLayerPicker = false },
            onSelectApp = { app ->
                onAddAppLayer(app.packageName, app.label)
                showAddAppLayerPicker = false
            },
        )
    }

    if (showNoPhotoLearnSheet) {
        NoPhotoLearnKeySheet(
            state = state,
            onDismiss = {
                showNoPhotoLearnSheet = false
                onSetLearningMode(false)
            },
            onSave = { newBinding ->
                onUpsertBinding(newBinding)
                showNoPhotoLearnSheet = false
            },
        )
    }

    if (showRemoteSwitcher) {
        RemoteSwitcherSheet(
            state = state,
            onDismiss = { showRemoteSwitcher = false },
            onSelect = {
                onSelectRemote(it)
                showRemoteSwitcher = false
            },
            onRenameActive = { onRenameActiveRemote(it) },
            onStartAddRemote = {
                showRemoteSwitcher = false
                openAddWizard()
            },
        )
    }
}

/* ─────────────────────────── UNIFIED 3-STEP ADD REMOTE WIZARD ─────────────────────────── */

@Composable
private fun AddRemoteWizardScreen(
    state: AndroidSessionUiState,
    onClose: () -> Unit,
    onRefreshDevices: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onConnectUsbOtg: () -> Unit,
    onConnectBtQuietly: (String) -> Unit,
    onSetProbeMode: (Boolean) -> Unit,
    onTakePhoto: (String, String, String, String) -> Unit,
    onPickGallery: (String, String, String, String) -> Unit,
    onSkipPhoto: (String, String, String, String) -> Unit,
) {
    var step by remember { mutableIntStateOf(0) }
    var chosenTransport by remember { mutableStateOf("bluetooth") }
    var chosenDeviceName by remember { mutableStateOf("") }
    var chosenDeviceAddress by remember { mutableStateOf("") }
    var remoteNameInput by remember { mutableStateOf("") }
    var showOtherBtDevices by remember { mutableStateOf(false) }

    BackHandler {
        if (step > 0) {
            if (step == 1) onSetProbeMode(false)
            step -= 1
        } else {
            onClose()
        }
    }

    LaunchedEffect(step) {
        onSetProbeMode(step == 1)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RhTokens.Canvas)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton(
                onClick = {
                    if (step > 0) step -= 1 else onClose()
                },
            ) {
                Text(
                    text = if (step == 0) "取消" else "‹ 上一步",
                    fontSize = 15.sp,
                    color = RhTokens.InkPrimary,
                )
            }
            Text(
                text = "第 ${step + 1} 步 / 共 3 步",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = RhTokens.InkSecondary,
            )
            Spacer(modifier = Modifier.width(64.dp))
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            repeat(3) { idx ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(if (idx <= step) RhTokens.Accent else RhTokens.Divider),
                )
            }
        }

        when (step) {
            0 -> WizardStepSelectDevice(
                state = state,
                showOtherBt = showOtherBtDevices,
                onToggleShowOtherBt = { showOtherBtDevices = !showOtherBtDevices },
                onRefresh = onRefreshDevices,
                onOpenBluetoothSettings = onOpenBluetoothSettings,
                onSelectBluetooth = { item ->
                    chosenTransport = "bluetooth"
                    chosenDeviceName = item.name
                    chosenDeviceAddress = item.address
                    remoteNameInput = item.name
                    onConnectBtQuietly(item.address)
                    step = 1
                },
                onSelectUsb = {
                    chosenTransport = "usb"
                    chosenDeviceName = state.detectedUsbName.ifBlank { "USB 遥控器接收器" }
                    chosenDeviceAddress = ""
                    remoteNameInput = chosenDeviceName
                    onConnectUsbOtg()
                    step = 1
                },
            )

            1 -> WizardStepProbeKey(
                transport = chosenTransport,
                deviceName = chosenDeviceName,
                probeKeyName = state.probeKeyName,
                voiceReady = state.voiceReady,
                usbConnected = state.usbConnected,
                onRetryUsb = onConnectUsbOtg,
                onNext = { step = 2 },
            )

            2 -> WizardStepCapturePhoto(
                remoteName = remoteNameInput,
                onRemoteNameChange = { remoteNameInput = it },
                onTakePhoto = {
                    onTakePhoto(remoteNameInput, chosenTransport, chosenDeviceName, chosenDeviceAddress)
                },
                onPickGallery = {
                    onPickGallery(remoteNameInput, chosenTransport, chosenDeviceName, chosenDeviceAddress)
                },
                onSkipPhoto = {
                    onSkipPhoto(remoteNameInput, chosenTransport, chosenDeviceName, chosenDeviceAddress)
                },
            )
        }
    }
}

@Composable
private fun WizardStepSelectDevice(
    state: AndroidSessionUiState,
    showOtherBt: Boolean,
    onToggleShowOtherBt: () -> Unit,
    onRefresh: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onSelectBluetooth: (BondedBtItem) -> Unit,
    onSelectUsb: () -> Unit,
) {
    val likelyRemotes = state.bondedBtItems.filter { it.isLikelyRemote }
    val otherDevices = state.bondedBtItems.filterNot { it.isLikelyRemote }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 20.dp),
    ) {
        Text("选择要添加的遥控器", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = RhTokens.InkPrimary)
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "支持已配对的蓝牙遥控器，或插上 OTG 转接头的 USB 接收器。",
            fontSize = 14.sp,
            color = RhTokens.InkSecondary,
            lineHeight = 20.sp,
        )

        Spacer(modifier = Modifier.height(24.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("蓝牙遥控器", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.InkSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "刷新",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = RhTokens.Accent,
                    modifier = Modifier.clickable { onRefresh() }.padding(vertical = 4.dp),
                )
                Text(
                    text = "去系统蓝牙配对",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = RhTokens.Accent,
                    modifier = Modifier.clickable { onOpenBluetoothSettings() }.padding(vertical = 4.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)

        if (likelyRemotes.isEmpty() && otherDevices.isEmpty()) {
            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("还没有已配对的蓝牙设备", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = RhTokens.InkPrimary)
                Text("先点右上角「去系统蓝牙配对」，把遥控器连上手机蓝牙后返回即可。", fontSize = 13.sp, color = RhTokens.InkSecondary)
            }
        } else {
            if (likelyRemotes.isEmpty()) {
                Text(
                    text = "未自动识别到遥控器类设备，可展开下方全部蓝牙设备手动选择。",
                    fontSize = 13.sp,
                    color = RhTokens.InkSecondary,
                    modifier = Modifier.padding(vertical = 14.dp),
                )
            } else {
                likelyRemotes.forEach { item ->
                    DeviceChoiceRow(
                        title = item.name,
                        subtitle = item.categoryHint,
                        highlight = true,
                        onClick = { onSelectBluetooth(item) },
                    )
                    HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
                }
            }

            if (otherDevices.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleShowOtherBt() }
                        .padding(vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (showOtherBt) "收起其他蓝牙设备" else "显示其他已配对蓝牙设备（${otherDevices.size}）",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = RhTokens.InkSecondary,
                    )
                    Text(if (showOtherBt) "▴" else "▾", fontSize = 13.sp, color = RhTokens.InkSecondary)
                }
                if (showOtherBt) {
                    HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
                    otherDevices.forEach { item ->
                        DeviceChoiceRow(
                            title = item.name,
                            subtitle = item.categoryHint,
                            highlight = false,
                            onClick = { onSelectBluetooth(item) },
                        )
                        HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(28.dp))

        Text("USB 接收器（OTG 转接头）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.InkSecondary)
        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)

        val usbFound = state.usbConnected || state.detectedUsbName.isNotBlank()
        DeviceChoiceRow(
            title = if (usbFound) state.detectedUsbName.ifBlank { "USB 遥控器接收器" } else "检测已插入的 USB 接收器",
            subtitle = if (state.usbConnected) "已连接并就绪 · 点此继续"
            else if (usbFound) "已检测到硬件 · 点此授权并继续"
            else "自带小接收器的遥控器插上 OTG 转接头后点此检测",
            highlight = usbFound,
            onClick = onSelectUsb,
        )
        HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
    }
}

@Composable
private fun DeviceChoiceRow(title: String, subtitle: String, highlight: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                fontSize = 16.sp,
                fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Medium,
                color = RhTokens.InkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                fontSize = 13.sp,
                color = if (highlight) RhTokens.Good else RhTokens.InkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text("选择 ›", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.Accent)
    }
}

@Composable
private fun WizardStepProbeKey(
    transport: String,
    deviceName: String,
    probeKeyName: String,
    voiceReady: Boolean,
    usbConnected: Boolean,
    onRetryUsb: () -> Unit,
    onNext: () -> Unit,
) {
    val verified = probeKeyName.isNotBlank()
    val looksVoiceRemote = voiceReady || deviceName.contains("Chromecast", ignoreCase = true) ||
        deviceName.contains("Google", ignoreCase = true) || deviceName.contains("MiRC", ignoreCase = true)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 20.dp),
    ) {
        Text("按一下遥控器试试", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = RhTokens.InkPrimary)
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "当前设备：$deviceName（${if (transport == "usb") "USB 接收器" else "蓝牙"}）",
            fontSize = 14.sp,
            color = RhTokens.InkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        // Auto-detected voice capability callout (aligned with Desktop!)
        if (looksVoiceRemote) {
            Spacer(modifier = Modifier.height(14.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(RhTokens.GoodSoft)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(RhTokens.Good))
                Text(
                    text = if (voiceReady) {
                        "已接入 USB 遥控器专属通道（按键零延迟、不漏原键，支持全局改键与虚拟鼠标）。"
                    } else {
                        "已接入遥控器专属通道，按键通信就绪。"
                    },
                    fontSize = 12.sp,
                    color = RhTokens.Good,
                    lineHeight = 17.sp,
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(modifier = Modifier.size(140.dp), contentAlignment = Alignment.Center) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val ringColor = if (verified) RhTokens.Good else RhTokens.Accent
                    drawCircle(color = ringColor.copy(alpha = 0.10f), radius = size.minDimension / 2f)
                    drawCircle(
                        color = ringColor.copy(alpha = 0.35f),
                        radius = size.minDimension * 0.38f,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                    drawCircle(color = ringColor, radius = 14.dp.toPx())
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            Text(
                text = if (verified) "已收到按键「$probeKeyName」" else "按一下方向键、确认键或专属键",
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (verified) RhTokens.Good else RhTokens.InkPrimary,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (verified) {
                    "通信完全正常！提示：非 Root 安卓系统会保留物理「小房子/Home」键，其余按键都能自由学键与改键。"
                } else if (transport == "usb" && !usbConnected) {
                    "如果弹出了 USB 权限框，点「允许」后再按一下遥控器。"
                } else {
                    "请勿按小房子/Home 键测试（系统会直接回桌面），按方向键、OK 或 YouTube/Netflix 键即可。"
                },
                fontSize = 13.sp,
                color = RhTokens.InkSecondary,
                textAlign = TextAlign.Center,
                lineHeight = 19.sp,
                modifier = Modifier.padding(horizontal = 8.dp),
            )

            if (transport == "usb" && !usbConnected) {
                Spacer(modifier = Modifier.height(12.dp))
                TextButton(onClick = onRetryUsb) {
                    Text("重新请求 USB 权限", fontSize = 14.sp, color = RhTokens.Accent)
                }
            }
        }

        Button(
            onClick = onNext,
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (verified) RhTokens.Accent else RhTokens.InkPrimary,
            ),
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) {
            Text(
                text = if (verified) "下一步：拍张照学键" else "跳过测通信，直接去拍照",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun WizardStepCapturePhoto(
    remoteName: String,
    onRemoteNameChange: (String) -> Unit,
    onTakePhoto: () -> Unit,
    onPickGallery: () -> Unit,
    onSkipPhoto: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 20.dp),
    ) {
        Text("给遥控器拍一张正面照", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = RhTokens.InkPrimary)
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "拍完会自动进入裁剪框，框出遥控器本体后按钮大一倍、点得更准。",
            fontSize = 14.sp,
            color = RhTokens.InkSecondary,
            lineHeight = 20.sp,
        )

        Spacer(modifier = Modifier.height(18.dp))

        // Separate label above input so MIUI/HyperOS font scaling NEVER causes label ghosting/overlap!
        Text("遥控器名称", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = RhTokens.InkSecondary)
        Spacer(modifier = Modifier.height(6.dp))
        OutlinedTextField(
            value = remoteName,
            onValueChange = onRemoteNameChange,
            placeholder = { Text("例如：谷歌遥控器") },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = RhTokens.Accent,
                unfocusedBorderColor = RhTokens.Divider,
            ),
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Canvas(modifier = Modifier.size(width = 108.dp, height = 186.dp)) {
                    val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)
                    drawRoundRect(
                        color = RhTokens.Accent.copy(alpha = 0.45f),
                        topLeft = Offset(4.dp.toPx(), 4.dp.toPx()),
                        size = Size(size.width - 8.dp.toPx(), size.height - 8.dp.toPx()),
                        cornerRadius = CornerRadius(24.dp.toPx()),
                        style = Stroke(width = 2.dp.toPx(), pathEffect = dash),
                    )
                    drawCircle(color = RhTokens.SubtleFill, radius = 22.dp.toPx(), center = Offset(size.width / 2f, size.height * 0.34f))
                    drawCircle(color = RhTokens.Accent.copy(alpha = 0.25f), radius = 10.dp.toPx(), center = Offset(size.width / 2f, size.height * 0.34f))
                    drawCircle(color = RhTokens.Divider, radius = 7.dp.toPx(), center = Offset(size.width * 0.36f, size.height * 0.62f))
                    drawCircle(color = RhTokens.Divider, radius = 7.dp.toPx(), center = Offset(size.width * 0.64f, size.height * 0.62f))
                    drawCircle(color = RhTokens.Divider, radius = 7.dp.toPx(), center = Offset(size.width * 0.36f, size.height * 0.76f))
                    drawCircle(color = RhTokens.Divider, radius = 7.dp.toPx(), center = Offset(size.width * 0.64f, size.height * 0.76f))
                }
                Text("垂直正对遥控器拍摄，拍完可裁剪放大", fontSize = 13.sp, color = RhTokens.InkSecondary)
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = onTakePhoto,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = RhTokens.Accent),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Text("打开相机拍照", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(
                onClick = onPickGallery,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, RhTokens.Divider),
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                Text("从相册选照片", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = RhTokens.InkPrimary)
            }
            TextButton(onClick = onSkipPhoto, modifier = Modifier.fillMaxWidth()) {
                Text("暂不拍照，直接按键学键", fontSize = 13.sp, color = RhTokens.InkSecondary)
            }
        }
    }
}

/* ─────────────────────────── Bottom Navigation Bar ─────────────────────────── */

@Composable
private fun CleanBottomNavBar(selectedIndex: Int, onSelect: (Int) -> Unit) {
    Surface(color = RhTokens.Canvas) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
            HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                NavTab.entries.forEachIndexed { index, tab ->
                    val selected = index == selectedIndex
                    val tint = if (selected) RhTokens.Accent else RhTokens.InkSecondary
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelect(index) }
                            .padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        TabGlyph(tab = tab, tint = tint, selected = selected)
                        Text(
                            text = tab.label,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = tint,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TabGlyph(tab: NavTab, tint: Color, selected: Boolean) {
    val strokeW = if (selected) 2.0f else 1.6f
    Canvas(modifier = Modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = strokeW * density, cap = StrokeCap.Round)
        when (tab) {
            NavTab.MAPPING -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.22f, h * 0.08f),
                    size = Size(w * 0.56f, h * 0.84f),
                    cornerRadius = CornerRadius(w * 0.24f),
                    style = stroke,
                )
                drawCircle(color = tint, radius = w * 0.11f, center = Offset(w * 0.50f, h * 0.36f), style = stroke)
                drawCircle(color = tint, radius = w * 0.055f, center = Offset(w * 0.42f, h * 0.68f))
                drawCircle(color = tint, radius = w * 0.055f, center = Offset(w * 0.58f, h * 0.68f))
            }
            NavTab.REMOTES -> {
                drawCircle(color = tint, radius = w * 0.09f, center = Offset(w * 0.50f, h * 0.50f))
                drawArc(color = tint, startAngle = -50f, sweepAngle = 100f, useCenter = false, topLeft = Offset(w * 0.22f, h * 0.22f), size = Size(w * 0.56f, h * 0.56f), style = stroke)
                drawArc(color = tint, startAngle = 130f, sweepAngle = 100f, useCenter = false, topLeft = Offset(w * 0.22f, h * 0.22f), size = Size(w * 0.56f, h * 0.56f), style = stroke)
                drawArc(color = tint, startAngle = -55f, sweepAngle = 110f, useCenter = false, topLeft = Offset(w * 0.06f, h * 0.06f), size = Size(w * 0.88f, h * 0.88f), style = stroke)
                drawArc(color = tint, startAngle = 125f, sweepAngle = 110f, useCenter = false, topLeft = Offset(w * 0.06f, h * 0.06f), size = Size(w * 0.88f, h * 0.88f), style = stroke)
            }
            NavTab.SETTINGS -> {
                drawLine(tint, Offset(w * 0.12f, h * 0.30f), Offset(w * 0.88f, h * 0.30f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawCircle(color = RhTokens.Canvas, radius = w * 0.11f, center = Offset(w * 0.36f, h * 0.30f))
                drawCircle(color = tint, radius = w * 0.11f, center = Offset(w * 0.36f, h * 0.30f), style = stroke)
                drawLine(tint, Offset(w * 0.12f, h * 0.70f), Offset(w * 0.88f, h * 0.70f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawCircle(color = RhTokens.Canvas, radius = w * 0.11f, center = Offset(w * 0.66f, h * 0.70f))
                drawCircle(color = tint, radius = w * 0.11f, center = Offset(w * 0.66f, h * 0.70f), style = stroke)
            }
        }
    }
}

/* ─────────────────────────── TAB 0: 按键 ─────────────────────────── */

@Composable
private fun MappingStageTab(
    state: AndroidSessionUiState,
    pulseActive: Boolean,
    onStartAddRemote: () -> Unit,
    onReplacePhotoByCamera: () -> Unit,
    onReplacePhotoByGallery: () -> Unit,
    onOpenCropper: () -> Unit,
    onMoveBindingPosition: (String, Float, Float) -> Unit,
    onOpenRemoteSwitcher: () -> Unit,
    onSetEditingLayer: (String?) -> Unit,
    onOpenAddAppLayer: () -> Unit,
    onDeleteAppLayer: (String) -> Unit,
    onSetPhotoLearningMode: (Boolean) -> Unit,
    onSelectPhotoSpot: (Float, Float) -> Unit,
    onCancelPendingSpot: () -> Unit,
    onEditBinding: (AndroidKeyBinding) -> Unit,
    onOpenNoPhotoLearn: () -> Unit,
    onOpenAccessibilityGuide: () -> Unit,
    onRequestIgnoreBatteryOptimizations: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
) {
    val active = state.activeRemote

    if (active == null) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(RhTokens.Canvas)
                .padding(horizontal = 24.dp),
        ) {
            Spacer(modifier = Modifier.height(28.dp))
            Text("添加你的遥控器", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = RhTokens.InkPrimary, letterSpacing = (-0.4).sp)
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "三步完成配对与拍照学键，把手里闲置遥控器变成刷视频和快捷控制神器。",
                fontSize = 15.sp,
                color = RhTokens.InkSecondary,
                lineHeight = 22.sp,
            )
            Spacer(modifier = Modifier.height(36.dp))
            Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                OnboardingStepLine("1", "选择设备", "选已配对的蓝牙遥控器，或插上 OTG USB 接收器")
                OnboardingStepLine("2", "按一下测通信", "确认按键能通，自动识别是否带麦克风语音")
                OnboardingStepLine("3", "拍张照裁剪学键", "框出遥控器点着录键，支持单击、双击和长按")
            }
            Spacer(modifier = Modifier.weight(1f))
            if (!state.accessibilityEnabled) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(RhTokens.WarnSoft)
                        .clickable { onOpenAccessibilityGuide() }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("全局改键需开启系统「无障碍」权限", fontSize = 13.sp, color = RhTokens.Warn, modifier = Modifier.weight(1f))
                    Text("去开启 ›", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.Warn)
                }
                Spacer(modifier = Modifier.height(14.dp))
            }
            Button(
                onClick = onStartAddRemote,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = RhTokens.Accent),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Text("添加遥控器", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(modifier = Modifier.height(20.dp))
        }
        return
    }

    val photoBitmap = remember(active.photoPath) {
        active.photoPath?.let { path ->
            if (File(path).exists()) BitmapFactory.decodeFile(path) else null
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Slim top bar (clean non-overlapping pill with weight + ellipsis)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .clip(CircleShape)
                    .background(RhTokens.Canvas)
                    .clickable { onOpenRemoteSwitcher() }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val online = state.usbConnected || state.bleConnected || (state.accessibilityEnabled && state.remappingEnabled)
                Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(if (online) RhTokens.Good else RhTokens.InkSecondary))
                Text(
                    text = active.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = RhTokens.InkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text("▾", fontSize = 11.sp, color = RhTokens.InkSecondary)
            }

            Spacer(modifier = Modifier.weight(1f))

            if (photoBitmap != null) {
                Surface(
                    shape = CircleShape,
                    color = if (state.photoLearningMode) RhTokens.Accent else RhTokens.AccentSoft,
                    modifier = Modifier.clickable { onSetPhotoLearningMode(!state.photoLearningMode) },
                ) {
                    Text(
                        text = if (state.photoLearningMode) "完成学键" else "+ 点照片学键",
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (state.photoLearningMode) Color.White else RhTokens.Accent,
                    )
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(shape = CircleShape, color = RhTokens.Canvas, modifier = Modifier.clickable { onReplacePhotoByCamera() }) {
                        Text("补拍照片", modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), fontSize = 13.sp, color = RhTokens.InkPrimary)
                    }
                    Surface(shape = CircleShape, color = RhTokens.AccentSoft, modifier = Modifier.clickable { onOpenNoPhotoLearn() }) {
                        Text("+ 录键", modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.Accent)
                    }
                }
            }
        }

        // Integrated App Layer strip (aligned with Desktop!) — only when not in learning mode
        if (!state.photoLearningMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LayerPill(
                    label = "全局默认",
                    selected = state.editingLayerId == null,
                    onClick = { onSetEditingLayer(null) },
                )
                active.appLayers.forEach { layer ->
                    LayerPill(
                        label = layer.appName,
                        selected = state.editingLayerId == layer.id,
                        onClick = { onSetEditingLayer(layer.id) },
                        onRemove = if (state.editingLayerId == layer.id) ({ onDeleteAppLayer(layer.id) }) else null,
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, RhTokens.Divider),
                    modifier = Modifier.clickable { onOpenAddAppLayer() },
                ) {
                    Text(
                        text = "+ 应用层",
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                        fontSize = 12.sp,
                        color = RhTokens.InkSecondary,
                    )
                }
            }
        }

        if (!state.accessibilityEnabled) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 6.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(RhTokens.WarnSoft)
                    .clickable { onOpenAccessibilityGuide() }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("切到其他 App 使用前请开启「无障碍」", fontSize = 12.sp, color = RhTokens.Warn, modifier = Modifier.weight(1f))
                Text("去开启 ›", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.Warn)
            }
        } else if (!state.batteryOptimizationIgnored) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 6.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(RhTokens.WarnSoft)
                    .clickable { onRequestIgnoreBatteryOptimizations() }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "防切到抖音/微信后失效：请允许后台无限制运行",
                    fontSize = 12.sp,
                    color = RhTokens.Warn,
                    modifier = Modifier.weight(1f),
                )
                Text("一键允许 ›", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.Warn)
            }
        } else if (!state.overlayPermissionGranted) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 6.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(RhTokens.AccentSoft)
                    .clickable { onRequestOverlayPermission() }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "在桌面/其他 App 里一键打开应用需开启「显示在其他应用上层」",
                    fontSize = 12.sp,
                    color = RhTokens.Accent,
                    modifier = Modifier.weight(1f),
                )
                Text("去开启 ›", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.Accent)
            }
        }

        if (photoBitmap != null) {
            RemotePhotoInteractiveStage(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = if (state.photoLearningMode) 16.dp else 8.dp, vertical = 4.dp),
                bitmap = photoBitmap,
                bindings = active.bindings,
                editingLayer = state.editingLayer,
                photoLearningMode = state.photoLearningMode,
                pendingX = state.pendingPhotoX,
                pendingY = state.pendingPhotoY,
                triggeredKeyCode = if (pulseActive) state.lastTriggeredKeyCode else null,
                triggeredScanCode = if (pulseActive) state.lastTriggeredScanCode else null,
                triggeredTrigger = if (pulseActive) state.lastTriggeredTrigger else null,
                onTapPhoto = onSelectPhotoSpot,
                onMoveBinding = onMoveBindingPosition,
                onTapBinding = onEditBinding,
            )

            if (state.photoLearningMode) {
                val waitingKey = state.pendingPhotoX != null
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(RhTokens.Canvas)
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (waitingKey) RhTokens.Accent else RhTokens.Good),
                            )
                            Text(
                                text = if (waitingKey) "现在按下手里遥控器上对应的实体键…"
                                else "点照片录新键，或按住圆点拖动微调位置（已录 ${active.bindings.size} 键）",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (waitingKey) RhTokens.Accent else RhTokens.InkPrimary,
                            )
                        }
                        if (waitingKey) {
                            Text(
                                text = "取消",
                                fontSize = 13.sp,
                                color = RhTokens.InkSecondary,
                                modifier = Modifier.clickable { onCancelPendingSpot() }.padding(horizontal = 6.dp, vertical = 4.dp),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MiniChip("裁剪放大", onClick = onOpenCropper)
                        MiniChip("重拍", onClick = onReplacePhotoByCamera)
                        MiniChip("换图", onClick = onReplacePhotoByGallery)
                        Spacer(modifier = Modifier.weight(1f))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = RhTokens.Accent,
                            modifier = Modifier.clickable { onSetPhotoLearningMode(false) },
                        ) {
                            Text("完成", modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        }
                    }
                }
            } else {
                val editingLayer = state.editingLayer
                val assignedCount = active.bindings.count { b ->
                    if (editingLayer != null) {
                        val ov = editingLayer.overrides[b.id]
                        ov != null && !ov.isEmpty
                    } else b.hasAnyAction
                }
                Text(
                    text = if (active.bindings.isEmpty()) {
                        "点右上角「+ 点照片学键」开始标记按键"
                    } else if (pulseActive && state.lastKeyAction.isNotBlank()) {
                        "已触发：${state.lastKeyAction}"
                    } else if (editingLayer != null) {
                        "「${editingLayer.appName}」专属层已定制 $assignedCount 键 · 点卡片或按键即可修改"
                    } else {
                        "已录 ${active.bindings.size} 键 · 已设 $assignedCount 键 · 点卡片即可设单击 / 双击 / 长按"
                    },
                    fontSize = 12.sp,
                    color = if (pulseActive && state.lastKeyAction.isNotBlank()) RhTokens.Good else RhTokens.InkSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                if (active.bindings.isEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 64.dp, bottom = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("还没有录入按键", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.InkPrimary)
                        Text(
                            text = "点右上角「+ 录键」按实体键录入，或者点「补拍照片」在照片上标键。",
                            fontSize = 14.sp,
                            color = RhTokens.InkSecondary,
                            textAlign = TextAlign.Center,
                            lineHeight = 20.sp,
                        )
                    }
                } else {
                    GroupedListSurface {
                        active.bindings.forEachIndexed { idx, b ->
                            if (idx > 0) HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
                            val isLit = pulseActive && b.matchesKey(
                                state.lastTriggeredKeyCode ?: -1,
                                state.lastTriggeredScanCode ?: 0,
                                state.lastTriggeredTrigger.orEmpty(),
                            )
                            val effSingle = state.editingLayer?.overrides?.get(b.id)?.single ?: b.single
                            val extraSlots = buildList {
                                val dbl = state.editingLayer?.overrides?.get(b.id)?.doubleTap ?: b.doubleTap
                                val lng = state.editingLayer?.overrides?.get(b.id)?.longPress ?: b.longPress
                                if (dbl.isAssigned) add("双击")
                                if (lng.isAssigned) add("长按")
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onEditBinding(b) }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (isLit) RhTokens.Good else if (b.hasAnyAction) RhTokens.Accent else RhTokens.Divider),
                                    )
                                    Text(b.keyName, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = RhTokens.InkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(
                                    text = effSingle.summaryText() + if (extraSlots.isNotEmpty()) " +${extraSlots.joinToString("/")}" else "",
                                    fontSize = 13.sp,
                                    color = if (effSingle.isAssigned || extraSlots.isNotEmpty()) RhTokens.Accent else RhTokens.InkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LayerPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    onRemove: (() -> Unit)? = null,
) {
    Surface(
        shape = CircleShape,
        color = if (selected) RhTokens.InkPrimary else RhTokens.Canvas,
        modifier = Modifier.clickable { onClick() },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) Color.White else RhTokens.InkPrimary,
                maxLines = 1,
            )
            if (onRemove != null) {
                Text(
                    text = "×",
                    fontSize = 13.sp,
                    color = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.clickable { onRemove() },
                )
            }
        }
    }
}

@Composable
private fun OnboardingStepLine(num: String, title: String, desc: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier.size(30.dp).clip(CircleShape).background(RhTokens.AccentSoft),
            contentAlignment = Alignment.Center,
        ) {
            Text(num, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = RhTokens.Accent)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.InkPrimary)
            Text(desc, fontSize = 14.sp, color = RhTokens.InkSecondary, lineHeight = 20.sp)
        }
    }
}

private data class GestureCalloutRow(
    val badge: String,
    val badgeBg: Color,
    val badgeFg: Color,
    val actionText: String,
)

private data class PreparedCalloutCard(
    val binding: AndroidKeyBinding,
    val posX: Float,
    val posY: Float,
    val rows: List<GestureCalloutRow>,
    val isAppOverride: Boolean,
    val isAssigned: Boolean,
    val isLit: Boolean,
)

private fun plainCalloutActionLabel(spec: AndroidActionSpec): String = when (spec.action) {
    AndroidKeyAction.NONE -> "未设置"
    AndroidKeyAction.PASSTHROUGH -> "保持手机默认"
    AndroidKeyAction.SCROLL_UP -> "上滑上一条"
    AndroidKeyAction.SCROLL_DOWN -> "下滑下一条"
    AndroidKeyAction.SWIPE_LEFT -> "左滑下一张"
    AndroidKeyAction.SWIPE_RIGHT -> "右滑上一张"
    AndroidKeyAction.DOUBLE_TAP_LIKE -> "双击点赞"
    AndroidKeyAction.TAP_CENTER -> "暂停 / 播放"
    AndroidKeyAction.CLICK_UI_ELEMENT -> spec.paramLabel.ifBlank {
        UiElementSelector.fromJsonOrNull(spec.param)?.friendlySummaryLabel() ?: "点界面按钮"
    }
    AndroidKeyAction.TAP_POINT -> spec.paramLabel.ifBlank { "定点点击" }
    AndroidKeyAction.HOLD_POINT -> spec.paramLabel.ifBlank { "按住指定位置" }
    AndroidKeyAction.BOX_NAV_TOGGLE -> "开关框选导航"
    AndroidKeyAction.CURSOR_TOGGLE -> "开关虚拟鼠标"
    AndroidKeyAction.BACK -> "返回上一页"
    AndroidKeyAction.HOME -> "回到桌面"
    AndroidKeyAction.RECENTS -> "切换多任务"
    AndroidKeyAction.NOTIFICATIONS -> "下拉通知栏"
    AndroidKeyAction.QUICK_SETTINGS -> "下拉控制中心"
    AndroidKeyAction.SCREENSHOT -> "系统截屏"
    AndroidKeyAction.LOCK_SCREEN -> "立即锁屏"
    AndroidKeyAction.HUD_TOGGLE -> "按键速查图"
    AndroidKeyAction.VOLUME_UP -> "音量 +"
    AndroidKeyAction.VOLUME_DOWN -> "音量 −"
    AndroidKeyAction.MUTE -> "手机静音"
    AndroidKeyAction.PLAY_PAUSE -> "播放 / 暂停"
    AndroidKeyAction.NEXT_TRACK -> "下一集 / 下一首"
    AndroidKeyAction.PREVIOUS_TRACK -> "上一集 / 上一首"
    AndroidKeyAction.LAUNCH_APP -> "打开 ${spec.paramLabel.ifBlank { "应用" }}"
    AndroidKeyAction.OPEN_FILE -> "打开 ${spec.paramLabel.ifBlank { "文件" }}"
    AndroidKeyAction.OPEN_URL -> "打开 ${spec.paramLabel.ifBlank { "网页" }}"
    AndroidKeyAction.NINE_KEY_TOGGLE -> "九键拼音输入"
    AndroidKeyAction.TYPE_TEXT -> "输入「${spec.param.take(6)}」"
    AndroidKeyAction.VOICE_HOLD -> "按住语音输入"
    AndroidKeyAction.MACRO -> {
        if (spec.paramLabel.isNotBlank()) {
            spec.paramLabel
        } else {
            val steps = AndroidKeyCatalog.deserializeMacroSteps(spec.param)
            if (steps.isNotEmpty()) {
                steps.joinToString("+") { st ->
                    when (st.action) {
                        AndroidKeyAction.DOUBLE_TAP_LIKE -> "点赞"
                        AndroidKeyAction.SCROLL_DOWN -> "滑下一条"
                        AndroidKeyAction.SCROLL_UP -> "滑上一条"
                        else -> st.action.shortLabel
                    }
                }
            } else {
                "连续动作"
            }
        }
    }
}

private fun solveVerticalCalloutTops(
    desiredCenters: List<Float>,
    heights: List<Float>,
    minY: Float,
    maxY: Float,
    gap: Float,
): List<Float> {
    val n = desiredCenters.size
    if (n == 0) return emptyList()

    // Pool Adjacent Violators (PAVA): merges overlapping neighbors symmetrically around their mean desired Y
    data class Block(
        var startIdx: Int,
        var endIdx: Int,
        var totalSpan: Float, // sum of heights + internal gaps
        var weightedOffsetSum: Float, // sum over k in block of (desiredCenter[k] - centerOffsetFromBlockTop[k])
    ) {
        val count: Int get() = endIdx - startIdx + 1
        val top: Float get() = weightedOffsetSum / count.toFloat()
    }

    val blocks = ArrayDeque<Block>()
    for (i in 0 until n) {
        val centerOffset = heights[i] / 2f
        var cur = Block(
            startIdx = i,
            endIdx = i,
            totalSpan = heights[i],
            weightedOffsetSum = desiredCenters[i] - centerOffset,
        )
        while (blocks.isNotEmpty()) {
            val prev = blocks.last()
            if (prev.top + prev.totalSpan + gap <= cur.top) break
            blocks.removeLast()
            val shiftForCur = prev.totalSpan + gap
            // Recompute cur's offsets relative to prev's top
            val mergedWeightedSum = prev.weightedOffsetSum + (cur.weightedOffsetSum - cur.count * shiftForCur)
            cur = Block(
                startIdx = prev.startIdx,
                endIdx = cur.endIdx,
                totalSpan = prev.totalSpan + gap + cur.totalSpan,
                weightedOffsetSum = mergedWeightedSum,
            )
        }
        blocks.addLast(cur)
    }

    val tops = FloatArray(n)
    for (b in blocks) {
        var cursor = b.top
        for (i in b.startIdx..b.endIdx) {
            tops[i] = cursor
            cursor += heights[i] + gap
        }
    }

    // Clamp cleanly inside [minY, maxY] while preserving non-overlap
    if (tops[0] < minY) {
        var cursor = minY
        for (i in 0 until n) {
            if (tops[i] < cursor) tops[i] = cursor
            cursor = tops[i] + heights[i] + gap
        }
    }
    if (tops[n - 1] + heights[n - 1] > maxY) {
        var bottomLimit = maxY
        for (i in n - 1 downTo 0) {
            if (tops[i] + heights[i] > bottomLimit) {
                tops[i] = bottomLimit - heights[i]
            }
            bottomLimit = tops[i] - gap
        }
    }
    if (tops[0] < minY) {
        val shift = minY - tops[0]
        for (i in 0 until n) tops[i] += shift
    }
    return tops.toList()
}

@Composable
private fun RemotePhotoInteractiveStage(
    modifier: Modifier,
    bitmap: Bitmap,
    bindings: List<AndroidKeyBinding>,
    editingLayer: AndroidAppLayer?,
    photoLearningMode: Boolean,
    pendingX: Float?,
    pendingY: Float?,
    triggeredKeyCode: Int?,
    triggeredScanCode: Int?,
    triggeredTrigger: String?,
    onTapPhoto: (Float, Float) -> Unit,
    onMoveBinding: (String, Float, Float) -> Unit,
    onTapBinding: (AndroidKeyBinding) -> Unit,
) {
    if (!photoLearningMode) {
        RemotePhotoLeaderCalloutStage(
            modifier = modifier,
            bitmap = bitmap,
            bindings = bindings,
            editingLayer = editingLayer,
            triggeredKeyCode = triggeredKeyCode,
            triggeredScanCode = triggeredScanCode,
            triggeredTrigger = triggeredTrigger,
            onTapBinding = onTapBinding,
        )
        return
    }

    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    val density = LocalDensity.current

    // Live parent-space drag state (zero coordinate feedback loop -> 120fps smooth tracking!)
    var draggingBindingId by remember { mutableStateOf<String?>(null) }
    var draggingX by remember { mutableFloatStateOf(0.5f) }
    var draggingY by remember { mutableFloatStateOf(0.5f) }
    var placingNewSpot by remember { mutableStateOf(false) }
    var placingX by remember { mutableFloatStateOf(0.5f) }
    var placingY by remember { mutableFloatStateOf(0.5f) }

    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val containerW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val containerH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val imgAspect = bitmap.width.toFloat() / bitmap.height.toFloat().coerceAtLeast(1f)
        val boxAspect = containerW / containerH

        val fittedW: Float
        val fittedH: Float
        if (imgAspect > boxAspect) {
            fittedW = containerW
            fittedH = containerW / imgAspect
        } else {
            fittedH = containerH
            fittedW = containerH * imgAspect
        }

        val fittedWDp = with(density) { fittedW.toDp() }
        val fittedHDp = with(density) { fittedH.toDp() }
        val hitRadiusPx = with(density) { 28.dp.toPx() }
        val dragSlopPx = with(density) { 6.dp.toPx() }

        Box(
            modifier = Modifier
                .size(width = fittedWDp, height = fittedHDp)
                .shadow(4.dp, RoundedCornerShape(18.dp))
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFFE8EBF0))
                .pointerInput(photoLearningMode, bindings, fittedW, fittedH) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startPos = down.position
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)

                        val hitBinding = bindings
                            .filter { it.posX != null && it.posY != null }
                            .minByOrNull { b ->
                                val bx = b.posX!! * w
                                val by = b.posY!! * h
                                kotlin.math.hypot(bx - startPos.x, by - startPos.y)
                            }
                            ?.takeIf { b ->
                                val bx = b.posX!! * w
                                val by = b.posY!! * h
                                kotlin.math.hypot(bx - startPos.x, by - startPos.y) <= hitRadiusPx
                            }

                        var moved = false
                        var curNx = (startPos.x / w).coerceIn(0.03f, 0.97f)
                        var curNy = (startPos.y / h).coerceIn(0.03f, 0.97f)

                        if (hitBinding != null) {
                            draggingBindingId = hitBinding.id
                            draggingX = hitBinding.posX!!
                            draggingY = hitBinding.posY!!
                        } else {
                            placingNewSpot = true
                            placingX = curNx
                            placingY = curNy
                        }
                        down.consume()

                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            val pos = change.position
                            if (!moved && kotlin.math.hypot(pos.x - startPos.x, pos.y - startPos.y) > dragSlopPx) {
                                moved = true
                            }
                            curNx = (pos.x / w).coerceIn(0.03f, 0.97f)
                            curNy = (pos.y / h).coerceIn(0.03f, 0.97f)
                            if (hitBinding != null) {
                                if (moved) {
                                    draggingX = curNx
                                    draggingY = curNy
                                }
                            } else {
                                placingX = curNx
                                placingY = curNy
                            }
                            change.consume()
                        }

                        if (hitBinding != null) {
                            val finalX = draggingX
                            val finalY = draggingY
                            draggingBindingId = null
                            if (moved) {
                                onMoveBinding(hitBinding.id, finalX, finalY)
                            } else {
                                onTapPhoto(finalX, finalY)
                            }
                        } else {
                            val finalX = placingX
                            val finalY = placingY
                            placingNewSpot = false
                            onTapPhoto(finalX, finalY)
                        }
                    }
                },
        ) {
            Image(
                bitmap = imageBitmap,
                contentDescription = "遥控器照片",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )

            bindings.forEach { b ->
                val basePx = b.posX ?: return@forEach
                val basePy = b.posY ?: return@forEach
                val isBeingDragged = draggingBindingId == b.id
                val renderX = if (isBeingDragged) draggingX else basePx
                val renderY = if (isBeingDragged) draggingY else basePy
                val assigned = b.hasAnyAction
                val cxPx = (renderX * fittedW).roundToInt()
                val cyPx = (renderY * fittedH).roundToInt()
                val dotDp = if (isBeingDragged) 32.dp else 24.dp
                val dotSizePx = with(density) { dotDp.roundToPx() }

                Box(
                    modifier = Modifier
                        .offset { IntOffset(cxPx - dotSizePx / 2, cyPx - dotSizePx / 2) }
                        .size(dotDp)
                        .shadow(if (isBeingDragged) 8.dp else 3.dp, CircleShape)
                        .clip(CircleShape)
                        .background(
                            if (isBeingDragged) RhTokens.Accent.copy(alpha = 0.88f)
                            else if (assigned) RhTokens.Accent
                            else Color.White.copy(alpha = 0.94f)
                        )
                        .border(
                            width = 2.dp,
                            color = if (isBeingDragged || assigned) Color.White else RhTokens.Accent,
                            shape = CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isBeingDragged) "+" else b.keyName.take(2),
                        fontSize = if (isBeingDragged) 14.sp else 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isBeingDragged || assigned) Color.White else RhTokens.Accent,
                        maxLines = 1,
                    )
                }
            }

            val activeCrosshairX: Float? = when {
                draggingBindingId != null -> draggingX
                placingNewSpot -> placingX
                pendingX != null -> pendingX
                else -> null
            }
            val activeCrosshairY: Float? = when {
                draggingBindingId != null -> draggingY
                placingNewSpot -> placingY
                pendingY != null -> pendingY
                else -> null
            }

            if (activeCrosshairX != null && activeCrosshairY != null) {
                val txPx = (activeCrosshairX * fittedW).roundToInt()
                val tyPx = (activeCrosshairY * fittedH).roundToInt()
                val isActivelySliding = draggingBindingId != null || placingNewSpot

                if (isActivelySliding) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val x = activeCrosshairX * size.width
                        val y = activeCrosshairY * size.height
                        val guideColor = RhTokens.Accent.copy(alpha = 0.55f)
                        drawLine(guideColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
                        drawLine(guideColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                    }
                }

                if (draggingBindingId == null) {
                    val targetSizePx = with(density) { 44.dp.roundToPx() }
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(txPx - targetSizePx / 2, tyPx - targetSizePx / 2) }
                            .size(44.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawCircle(color = RhTokens.Accent.copy(alpha = 0.22f), radius = size.minDimension / 2f)
                            drawCircle(
                                color = RhTokens.Accent,
                                radius = size.minDimension / 2f - 2.dp.toPx(),
                                style = Stroke(width = 2.2.dp.toPx()),
                            )
                            drawCircle(color = Color.White, radius = 4.dp.toPx())
                        }
                    }
                }
            }
        }
    }
}

/**
 * Desktop-aligned Leader-Line Multi-Gesture Callout Stage:
 * Shows the centered remote photograph with unobstructed button icons, crisp elbow leader lines,
 * and clickable left/right callout cards displaying full plain-language Single / Double / Hold actions.
 */
@Composable
private fun RemotePhotoLeaderCalloutStage(
    modifier: Modifier,
    bitmap: Bitmap,
    bindings: List<AndroidKeyBinding>,
    editingLayer: AndroidAppLayer?,
    triggeredKeyCode: Int?,
    triggeredScanCode: Int?,
    triggeredTrigger: String?,
    onTapBinding: (AndroidKeyBinding) -> Unit,
) {
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    val density = LocalDensity.current

    val positionedBindings = remember(bindings) {
        bindings.filter { it.posX != null && it.posY != null }
    }

    val allCards = remember(
        positionedBindings,
        editingLayer,
        triggeredKeyCode,
        triggeredScanCode,
        triggeredTrigger,
    ) {
        val anyAssigned = positionedBindings.any { b ->
            val ov = editingLayer?.overrides?.get(b.id)
            (ov != null && !ov.isEmpty) || b.hasAnyAction
        }
        val compactFilter = positionedBindings.size > 15 && anyAssigned

        positionedBindings.mapNotNull { b ->
            val px = b.posX ?: return@mapNotNull null
            val py = b.posY ?: return@mapNotNull null
            val layerOv = editingLayer?.overrides?.get(b.id)
            val isAppOverride = editingLayer != null && layerOv != null && !layerOv.isEmpty
            val effSingle = layerOv?.single ?: b.single
            val effDouble = layerOv?.doubleTap ?: b.doubleTap
            val effLong = layerOv?.longPress ?: b.longPress
            val isAssigned = effSingle.isAssigned || effDouble.isAssigned || effLong.isAssigned
            if (compactFilter && !isAssigned) return@mapNotNull null

            val isLit = (triggeredKeyCode != null || !triggeredTrigger.isNullOrBlank()) &&
                b.matchesKey(triggeredKeyCode ?: -1, triggeredScanCode ?: 0, triggeredTrigger.orEmpty())

            val rows = buildList {
                if (effSingle.action == AndroidKeyAction.HOLD_POINT) {
                    add(
                        GestureCalloutRow(
                            badge = if (effSingle.sendEnter) "点按" else "按住",
                            badgeBg = Color(0xFFECFDF5),
                            badgeFg = Color(0xFF047857),
                            actionText = plainCalloutActionLabel(effSingle),
                        )
                    )
                } else {
                    if (effSingle.isAssigned) {
                        add(
                            GestureCalloutRow(
                                badge = "单击",
                                badgeBg = Color(0xFFEFF6FF),
                                badgeFg = Color(0xFF1D4ED8),
                                actionText = plainCalloutActionLabel(effSingle),
                            )
                        )
                    }
                    if (effDouble.isAssigned) {
                        add(
                            GestureCalloutRow(
                                badge = "双击",
                                badgeBg = Color(0xFFF3E8FF),
                                badgeFg = Color(0xFF7E22CE),
                                actionText = plainCalloutActionLabel(effDouble),
                            )
                        )
                    }
                    if (effLong.isAssigned) {
                        add(
                            GestureCalloutRow(
                                badge = "长按",
                                badgeBg = Color(0xFFFFF7ED),
                                badgeFg = Color(0xFFC2410C),
                                actionText = plainCalloutActionLabel(effLong),
                            )
                        )
                    }
                }
            }

            PreparedCalloutCard(
                binding = b,
                posX = px,
                posY = py,
                rows = rows,
                isAppOverride = isAppOverride,
                isAssigned = isAssigned,
                isLit = isLit,
            )
        }
    }

    val (leftCards, rightCards) = remember(allCards) {
        val left = mutableListOf<PreparedCalloutCard>()
        val right = mutableListOf<PreparedCalloutCard>()
        val center = mutableListOf<PreparedCalloutCard>()
        allCards.forEach { c ->
            when {
                c.posX < 0.43f -> left.add(c)
                c.posX > 0.57f -> right.add(c)
                else -> center.add(c)
            }
        }
        fun weightOf(list: List<PreparedCalloutCard>): Int =
            list.sumOf { 1 + it.rows.size.coerceAtLeast(1) }

        center.sortedBy { it.posY }.forEach { c ->
            // Prefer the side without an existing button at nearly identical Y to avoid crossing buttons
            val leftConflict = left.any { kotlin.math.abs(it.posY - c.posY) < 0.035f }
            val rightConflict = right.any { kotlin.math.abs(it.posY - c.posY) < 0.035f }
            when {
                !leftConflict && rightConflict -> left.add(c)
                leftConflict && !rightConflict -> right.add(c)
                weightOf(left) <= weightOf(right) -> left.add(c)
                else -> right.add(c)
            }
        }
        // Sort top-to-bottom; at equal Y in the upper half (cards sit above pins), place inner pin above outer pin so up-outward rays never cross
        val sortedLeft = left.sortedWith(
            compareBy<PreparedCalloutCard> { (it.posY * 100f).roundToInt() }
                .thenBy { if (it.posY < 0.35f) -it.posX else it.posX }
        )
        val sortedRight = right.sortedWith(
            compareBy<PreparedCalloutCard> { (it.posY * 100f).roundToInt() }
                .thenBy { if (it.posY < 0.35f) it.posX else -it.posX }
        )
        sortedLeft to sortedRight
    }

    BoxWithConstraints(modifier = modifier) {
        val viewportW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val viewportH = constraints.maxHeight.toFloat().coerceAtLeast(1f)

        val headerH = with(density) { 15.dp.toPx() }
        val rowH = with(density) { 17.5.dp.toPx() }
        val cardPadV = with(density) { 10.dp.toPx() }
        val cardGap = with(density) { 6.dp.toPx() }
        val edgeMarginY = with(density) { 4.dp.toPx() }

        fun cardHeightPx(c: PreparedCalloutCard): Float =
            cardPadV + headerH + c.rows.size.coerceAtLeast(1) * rowH

        fun stackTotalPx(list: List<PreparedCalloutCard>): Float {
            if (list.isEmpty()) return 0f
            return list.sumOf { cardHeightPx(it).toDouble() }.toFloat() +
                (list.size - 1) * cardGap + edgeMarginY * 2f
        }

        val neededStackH = maxOf(stackTotalPx(leftCards), stackTotalPx(rightCards))
        val stageH = maxOf(viewportH, neededStackH)
        val needsScroll = stageH > viewportH + 2f

        val sideColW = (viewportW * 0.332f).coerceAtLeast(with(density) { 106.dp.toPx() })
        val elbowGap = with(density) { 6.5.dp.toPx() }
        val maxPhotoW = (viewportW - sideColW * 2f - elbowGap * 2f).coerceAtLeast(with(density) { 82.dp.toPx() })
        val maxPhotoH = (stageH - edgeMarginY * 2f).coerceAtLeast(with(density) { 180.dp.toPx() })
        val imgAspect = bitmap.width.toFloat() / bitmap.height.toFloat().coerceAtLeast(1f)

        val photoW: Float
        val photoH: Float
        if (maxPhotoW / maxPhotoH > imgAspect) {
            photoH = maxPhotoH
            photoW = photoH * imgAspect
        } else {
            photoW = maxPhotoW
            photoH = photoW / imgAspect
        }
        val photoLeft = (viewportW - photoW) / 2f
        val initialPhotoTop = (stageH - photoH) / 2f

        val leftHeights = leftCards.map { cardHeightPx(it) }
        val rawLeftTops = solveVerticalCalloutTops(
            desiredCenters = leftCards.map { initialPhotoTop + it.posY.coerceIn(0.02f, 0.98f) * photoH },
            heights = leftHeights,
            minY = edgeMarginY,
            maxY = stageH - edgeMarginY,
            gap = cardGap,
        )

        val rightHeights = rightCards.map { cardHeightPx(it) }
        val rawRightTops = solveVerticalCalloutTops(
            desiredCenters = rightCards.map { initialPhotoTop + it.posY.coerceIn(0.02f, 0.98f) * photoH },
            heights = rightHeights,
            minY = edgeMarginY,
            maxY = stageH - edgeMarginY,
            gap = cardGap,
        )

        // Optically center the combined bounding box (photo + left/right callout stacks) in stageH
        val groupMinY = buildList {
            add(initialPhotoTop)
            if (rawLeftTops.isNotEmpty()) add(rawLeftTops.first())
            if (rawRightTops.isNotEmpty()) add(rawRightTops.first())
        }.minOrNull() ?: initialPhotoTop
        val groupMaxY = buildList {
            add(initialPhotoTop + photoH)
            if (rawLeftTops.isNotEmpty()) add(rawLeftTops.last() + leftHeights.last())
            if (rawRightTops.isNotEmpty()) add(rawRightTops.last() + rightHeights.last())
        }.maxOrNull() ?: (initialPhotoTop + photoH)
        val opticalShiftY = (((stageH - (groupMaxY - groupMinY)) / 2f) - groupMinY)
            .coerceIn(edgeMarginY - groupMinY, (stageH - edgeMarginY) - groupMaxY)

        val photoTop = initialPhotoTop + opticalShiftY
        val leftTops = rawLeftTops.map { it + opticalShiftY }
        val rightTops = rawRightTops.map { it + opticalShiftY }

        val stageWDp = with(density) { viewportW.toDp() }
        val stageHDp = with(density) { stageH.toDp() }
        val sideColWDp = with(density) { sideColW.toDp() }
        val photoWDp = with(density) { photoW.toDp() }
        val photoHDp = with(density) { photoH.toDp() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (needsScroll) Modifier.verticalScroll(rememberScrollState()) else Modifier),
        ) {
            Box(modifier = Modifier.size(width = stageWDp, height = stageHDp)) {
                // 1. Centered Remote Photograph (unobstructed so real hardware icons remain legible)
                Box(
                    modifier = Modifier
                        .offset { IntOffset(photoLeft.roundToInt(), photoTop.roundToInt()) }
                        .size(width = photoWDp, height = photoHDp)
                        .shadow(3.dp, RoundedCornerShape(16.dp))
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFFEEF1F5)),
                ) {
                    Image(
                        bitmap = imageBitmap,
                        contentDescription = "遥控器照片",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // 2. Crisp Elbow Leader Lines + Refined Pin Anchors
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val pinOuterR = 4.2.dp.toPx()
                    val pinInnerR = 1.8.dp.toPx()
                    val litHaloR = 9.dp.toPx()

                    fun drawLeaderGroup(
                        cards: List<PreparedCalloutCard>,
                        tops: List<Float>,
                        heights: List<Float>,
                        isLeft: Boolean,
                    ) {
                        cards.forEachIndexed { idx, c ->
                            val pinX = photoLeft + c.posX.coerceIn(0.02f, 0.98f) * photoW
                            val pinY = photoTop + c.posY.coerceIn(0.02f, 0.98f) * photoH
                            val cardMidY = tops[idx] + heights[idx] / 2f
                            val attachX = if (isLeft) sideColW else (viewportW - sideColW)
                            val elbowX = if (isLeft) {
                                minOf(photoLeft - 3.dp.toPx(), (attachX + pinX) * 0.5f)
                            } else {
                                maxOf(photoLeft + photoW + 3.dp.toPx(), (attachX + pinX) * 0.5f)
                            }

                            val inLayerMode = editingLayer != null
                            val lineColor = when {
                                c.isLit -> RhTokens.Good
                                c.isAppOverride -> RhTokens.Accent
                                inLayerMode -> Color(0xFF94A3B8).copy(alpha = 0.45f)
                                c.isAssigned -> RhTokens.Accent.copy(alpha = 0.55f)
                                else -> Color(0xFF94A3B8).copy(alpha = 0.40f)
                            }
                            val strokeW = when {
                                c.isLit -> 2.2.dp.toPx()
                                c.isAppOverride -> 1.7.dp.toPx()
                                else -> 1.2.dp.toPx()
                            }

                            val path = Path().apply {
                                moveTo(pinX, pinY)
                                lineTo(elbowX, cardMidY)
                                lineTo(attachX, cardMidY)
                            }
                            drawPath(
                                path = path,
                                color = lineColor,
                                style = Stroke(
                                    width = strokeW,
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round,
                                ),
                            )

                            if (c.isLit) {
                                drawCircle(
                                    color = RhTokens.Good.copy(alpha = 0.26f),
                                    radius = litHaloR,
                                    center = Offset(pinX, pinY),
                                )
                            }
                            val dotColor = when {
                                c.isLit -> RhTokens.Good
                                c.isAppOverride -> RhTokens.Accent
                                inLayerMode -> Color(0xFF64748B)
                                c.isAssigned -> RhTokens.Accent
                                else -> Color(0xFF94A3B8)
                            }
                            drawCircle(color = Color.White, radius = pinOuterR + 1.1.dp.toPx(), center = Offset(pinX, pinY))
                            drawCircle(color = dotColor, radius = pinOuterR, center = Offset(pinX, pinY))
                            drawCircle(color = Color.White, radius = pinInnerR, center = Offset(pinX, pinY))
                        }
                    }

                    drawLeaderGroup(leftCards, leftTops, leftHeights, isLeft = true)
                    drawLeaderGroup(rightCards, rightTops, rightHeights, isLeft = false)
                }

                // Subtle touch hit targets on the photo pins as well
                positionedBindings.forEach { b ->
                    val px = b.posX ?: return@forEach
                    val py = b.posY ?: return@forEach
                    val hitPx = with(density) { 26.dp.roundToPx() }
                    val cx = (photoLeft + px * photoW).roundToInt()
                    val cy = (photoTop + py * photoH).roundToInt()
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(cx - hitPx / 2, cy - hitPx / 2) }
                            .size(26.dp)
                            .clip(CircleShape)
                            .clickable { onTapBinding(b) },
                    )
                }

                // 3. Left & Right Multi-Gesture Callout Cards
                @Composable
                fun RenderCalloutCard(
                    card: PreparedCalloutCard,
                    leftPx: Int,
                    topPx: Int,
                    heightPx: Float,
                ) {
                    val inLayerMode = editingLayer != null
                    val cardHeightDp = with(density) { heightPx.toDp() }
                    val bgColor = when {
                        card.isLit -> RhTokens.GoodSoft
                        card.isAppOverride -> Color(0xFFF0F7FF)
                        inLayerMode -> Color.White.copy(alpha = 0.78f)
                        else -> Color.White
                    }
                    val borderColor = when {
                        card.isLit -> RhTokens.Good
                        card.isAppOverride -> RhTokens.Accent
                        inLayerMode -> RhTokens.Divider.copy(alpha = 0.75f)
                        card.isAssigned -> Color(0xFFD6E4F5)
                        else -> RhTokens.Divider
                    }
                    val borderWidth = if (card.isLit || card.isAppOverride) 1.4.dp else 0.9.dp

                    Surface(
                        modifier = Modifier
                            .offset { IntOffset(leftPx, topPx) }
                            .size(width = sideColWDp, height = cardHeightDp)
                            .clickable { onTapBinding(card.binding) },
                        shape = RoundedCornerShape(10.dp),
                        color = bgColor,
                        border = BorderStroke(borderWidth, borderColor),
                        shadowElevation = if (inLayerMode && !card.isAppOverride) 0.dp else 1.5.dp,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = card.binding.keyName,
                                    fontSize = 9.5.sp,
                                    lineHeight = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = when {
                                        card.isLit -> RhTokens.Good
                                        card.isAppOverride -> RhTokens.Accent
                                        else -> RhTokens.InkSecondary
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (card.isAppOverride) {
                                    Text(
                                        text = "专属",
                                        fontSize = 8.5.sp,
                                        lineHeight = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = RhTokens.Accent,
                                    )
                                }
                            }

                            if (card.rows.isEmpty()) {
                                Text(
                                    text = "未设动作 · 点此设置",
                                    fontSize = 10.sp,
                                    lineHeight = 13.sp,
                                    color = RhTokens.InkSecondary.copy(alpha = 0.7f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else {
                                card.rows.forEach { row ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(
                                                    if (inLayerMode && !card.isAppOverride)
                                                        RhTokens.SubtleFill
                                                    else row.badgeBg
                                                )
                                                .padding(horizontal = 4.dp, vertical = 1.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = row.badge,
                                                fontSize = 8.5.sp,
                                                lineHeight = 10.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (inLayerMode && !card.isAppOverride)
                                                    RhTokens.InkSecondary
                                                else row.badgeFg,
                                                maxLines = 1,
                                            )
                                        }
                                        Text(
                                            text = row.actionText,
                                            fontSize = 10.5.sp,
                                            lineHeight = 13.sp,
                                            fontWeight = if (inLayerMode && !card.isAppOverride)
                                                FontWeight.Medium
                                            else FontWeight.SemiBold,
                                            color = if (inLayerMode && !card.isAppOverride)
                                                RhTokens.InkSecondary
                                            else RhTokens.InkPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                leftCards.forEachIndexed { idx, card ->
                    RenderCalloutCard(
                        card = card,
                        leftPx = 0,
                        topPx = leftTops[idx].roundToInt(),
                        heightPx = leftHeights[idx],
                    )
                }

                val rightColLeftPx = (viewportW - sideColW).roundToInt()
                rightCards.forEachIndexed { idx, card ->
                    RenderCalloutCard(
                        card = card,
                        leftPx = rightColLeftPx,
                        topPx = rightTops[idx].roundToInt(),
                        heightPx = rightHeights[idx],
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniChip(label: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = RhTokens.SubtleFill,
        modifier = Modifier.clickable { onClick() },
    ) {
        Text(label, modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp), fontSize = 12.sp, fontWeight = FontWeight.Medium, color = RhTokens.InkPrimary)
    }
}

/* ─────────────────────────── TAB 1: 遥控器 ─────────────────────────── */

@Composable
private fun RemotesTab(
    state: AndroidSessionUiState,
    onStartAddRemote: () -> Unit,
    onSelectRemote: (String) -> Unit,
    onReconnectRemote: (AndroidRemoteProfile) -> Unit,
    onDeleteRemote: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("遥控器", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = RhTokens.InkPrimary)
            Surface(shape = CircleShape, color = RhTokens.Accent, modifier = Modifier.clickable { onStartAddRemote() }) {
                Text("+ 添加遥控器", modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            }
        }

        if (state.remotes.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 72.dp, start = 16.dp, end = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("还没有添加遥控器", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.InkPrimary)
                Text(
                    text = "点右上角「+ 添加遥控器」，按步骤选设备、测通信、拍张照就能开始用。",
                    fontSize = 14.sp,
                    color = RhTokens.InkSecondary,
                    textAlign = TextAlign.Center,
                    lineHeight = 20.sp,
                )
            }
        } else {
            GroupedListSurface {
                state.remotes.forEachIndexed { idx, remote ->
                    if (idx > 0) HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
                    val isActive = remote.id == state.activeRemote?.id
                    val transportLabel = if (remote.transport == "usb") "USB 接收器" else "蓝牙"
                    val liveReady = if (remote.transport == "usb") state.usbConnected else (state.bleConnected || state.accessibilityEnabled)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectRemote(remote.id) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(if (isActive && liveReady) RhTokens.Good else RhTokens.Divider),
                                )
                                Text(
                                    text = remote.name,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = RhTokens.InkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (isActive) {
                                    Text("当前", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.Accent)
                                }
                            }
                            Text(
                                text = "$transportLabel · 已录 ${remote.bindings.size} 键" +
                                    if (isActive && state.voiceReady) " · 支持语音" else "",
                                fontSize = 13.sp,
                                color = RhTokens.InkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            if (remote.transport == "usb" && !state.usbConnected) {
                                TextButton(onClick = { onReconnectRemote(remote) }) {
                                    Text("重连", fontSize = 13.sp, color = RhTokens.Accent)
                                }
                            }
                            TextButton(onClick = { onDeleteRemote(remote.id) }) {
                                Text("删除", fontSize = 13.sp, color = RhTokens.Danger)
                            }
                        }
                    }
                }
            }
        }
    }
}

/* ─────────────────────────── TAB 2: 设置 ─────────────────────────── */

@Composable
private fun SettingsTab(
    state: AndroidSessionUiState,
    onToggleRemapping: (Boolean) -> Unit,
    onToggleRoot: (Boolean) -> Unit,
    onToggleCursorMode: () -> Unit,
    onToggleBoxNavMode: () -> Unit,
    onSetCursorSpeedLevel: (Int) -> Unit,
    onOpenAccessibilityGuide: () -> Unit,
    onRequestIgnoreBatteryOptimizations: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onToggleHudPreview: () -> Unit,
    onOpenOemSpecialPermissions: (AndroidOemBrand) -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenOemPermissionGuide: () -> Unit,
    onOpenAppDetailsSettings: () -> Unit,
) {
    val detectedBrand = remember { OemPermissionCatalog.detectBrand() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("设置", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = RhTokens.InkPrimary, modifier = Modifier.padding(horizontal = 4.dp))

        GroupedListSurface {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                SettingToggleRow(
                    title = "启用遥控器自定义按键",
                    subtitle = "关闭后按键临时恢复手机默认行为",
                    checked = state.remappingEnabled,
                    onCheckedChange = onToggleRemapping,
                )
            }
        }

        Text("框选导航与虚拟鼠标", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.InkSecondary, modifier = Modifier.padding(start = 6.dp))
        GroupedListSurface {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SettingToggleRow(
                    title = "屏幕框选导航（像电视盒子跳格子）",
                    subtitle = "自动识别当前应用的所有卡片与按钮框 · 方向键跳格（触底自动翻页）· 确定点开 · 返回退出",
                    checked = state.boxNavModeActive,
                    onCheckedChange = { onToggleBoxNavMode() },
                )
                HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
                SettingToggleRow(
                    title = "屏幕虚拟鼠标",
                    subtitle = "方向键移动（长按加速）· 确定键点击 · 返回键退出；可在「按键」页绑到任意键一键开关",
                    checked = state.cursorModeActive,
                    onCheckedChange = { onToggleCursorMode() },
                )
                HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("光标移动速度", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = RhTokens.InkPrimary)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(RhTokens.SubtleFill)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf(0 to "慢（精细）", 1 to "标准", 2 to "快").forEach { (level, label) ->
                            val selected = state.cursorSpeedLevel == level
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) RhTokens.Canvas else Color.Transparent)
                                    .clickable { onSetCursorSpeedLevel(level) }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) RhTokens.Accent else RhTokens.InkSecondary,
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
                PermissionRow(
                    title = "预览按键速查浮层（HUD）",
                    subtitle = "随时浮在当前 App 上方查看「当前应用专属层 + 全局通用按键」；也可绑到遥控器键",
                    ready = state.accessibilityEnabled,
                    onClick = onToggleHudPreview,
                )
            }
        }

        Text("系统权限", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.InkSecondary, modifier = Modifier.padding(start = 6.dp))
        GroupedListSurface {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                PermissionRow(
                    title = "无障碍服务（全局改键与虚拟鼠标必需）",
                    subtitle = if (state.accessibilityEnabled) "已开启" else "未开启 · 点击查看三步开启指引",
                    ready = state.accessibilityEnabled,
                    onClick = onOpenAccessibilityGuide,
                )
                HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
                PermissionRow(
                    title = "显示在其他应用上层（后台打开应用必需）",
                    subtitle = if (state.overlayPermissionGranted) "已开启" else "未开启 · 没开时在桌面长按打开 Apple Music/抖音/微信会被系统拦住",
                    ready = state.overlayPermissionGranted,
                    onClick = onRequestOverlayPermission,
                )
                HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
                PermissionRow(
                    title = "后台不冻结（切到抖音/微信/QQ 必需）",
                    subtitle = if (state.batteryOptimizationIgnored) "已允许后台无限制运行" else "未允许 · 小米/华为切出 App 会冻住按键服务，点此一键允许",
                    ready = state.batteryOptimizationIgnored,
                    onClick = onRequestIgnoreBatteryOptimizations,
                )
                HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
                PermissionRow(
                    title = "通知权限（静音常驻防杀后台）",
                    subtitle = if (state.notificationsEnabled) "已开启（静音常驻，不响铃不弹窗）" else "未开启 · 安卓 13+ 需允许通知以保持后台保活不被清掉",
                    ready = state.notificationsEnabled,
                    onClick = onOpenNotificationSettings,
                )
                HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
                PermissionRow(
                    title = detectedBrand.specialPermTitle,
                    subtitle = "本机识别为「${detectedBrand.displayName}」，直达系统后台弹窗 / 启动管理页",
                    ready = state.batteryOptimizationIgnored && state.overlayPermissionGranted,
                    onClick = { onOpenOemSpecialPermissions(detectedBrand) },
                )
                HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
                PermissionRow(
                    title = "故障排查 & 各机型权限指南（折叠）",
                    subtitle = "无障碍受限/USB安装 · 省电防清后台 · 6 大手机/平板品牌分步路径",
                    ready = state.accessibilityEnabled && state.batteryOptimizationIgnored && state.overlayPermissionGranted && state.notificationsEnabled,
                    onClick = onOpenOemPermissionGuide,
                )
                HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
                PermissionRow(
                    title = "应用详情（电量策略 / 受限设置）",
                    subtitle = "查看系统应用信息页（省电策略选「无限制」、右上角允许受限设置）",
                    ready = state.batteryOptimizationIgnored && state.overlayPermissionGranted,
                    onClick = onOpenAppDetailsSettings,
                )
            }
        }

        if (state.rootAvailable || state.rootRunning) {
            Text("高级（已检测到 Root）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.InkSecondary, modifier = Modifier.padding(start = 6.dp))
            GroupedListSurface {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    SettingToggleRow(
                        title = "底层独占增强模式",
                        subtitle = "拦截连系统无障碍也收不到的特殊遥控器按键（含 Home 键）",
                        checked = state.rootRunning,
                        onCheckedChange = onToggleRoot,
                    )
                }
            }
        }

        UpdateSettingsSection()
    }
}

/* ─────────────────────────── Other Sheets ─────────────────────────── */

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun NoPhotoLearnKeySheet(
    state: AndroidSessionUiState,
    onDismiss: () -> Unit,
    onSave: (AndroidKeyBinding) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var chosenAction by remember { mutableStateOf(AndroidKeyAction.SCROLL_DOWN) }
    val learnedCode = state.learnedKeyCode
    val learnedScan = state.learnedScanCode
    val learnedTrig = state.learnedTrigger
    val captured = learnedCode != null || learnedScan > 0 || !learnedTrig.isNullOrBlank()
    val capturedName = if (captured) AndroidKeyCatalog.friendlyKeyName(learnedCode ?: 0, learnedScan, learnedTrig.orEmpty()) else ""

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = RhTokens.Canvas) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("录入按键", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = RhTokens.InkPrimary)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (captured) RhTokens.GoodSoft else RhTokens.AccentSoft)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = if (captured) "已收到：$capturedName" else "请按下遥控器上想自定义的按键…",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (captured) RhTokens.Good else RhTokens.Accent,
                )
            }
            if (captured) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AndroidKeyAction.entries.filter {
                        it != AndroidKeyAction.NONE && it.group in listOf("刷屏与触控", "系统控制", "媒体控制")
                    }.forEach { act ->
                        val selected = chosenAction == act
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) RhTokens.AccentSoft else RhTokens.SubtleFill,
                            border = if (selected) BorderStroke(1.5.dp, RhTokens.Accent) else null,
                            modifier = Modifier.clickable { chosenAction = act },
                        ) {
                            Text(act.label, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), fontSize = 13.sp, color = if (selected) RhTokens.Accent else RhTokens.InkPrimary)
                        }
                    }
                }
                Button(
                    onClick = {
                        onSave(
                            AndroidKeyBinding(
                                keyCode = learnedCode ?: 0,
                                scanCode = learnedScan,
                                trigger = learnedTrig ?: AndroidKeyCatalog.makeTrigger(learnedCode ?: 0, learnedScan),
                                keyName = capturedName,
                                single = AndroidActionSpec(action = chosenAction),
                            )
                        )
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = RhTokens.Accent),
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                ) {
                    Text("保存该键", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RemoteSwitcherSheet(
    state: AndroidSessionUiState,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    onRenameActive: (String) -> Unit,
    onStartAddRemote: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var renameInput by remember(state.activeRemote?.id) { mutableStateOf(state.activeRemote?.name.orEmpty()) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = RhTokens.Canvas) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("切换遥控器", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = RhTokens.InkPrimary)

            state.remotes.forEach { remote ->
                val isActive = remote.id == state.activeRemote?.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isActive) RhTokens.AccentSoft else RhTokens.SubtleFill)
                        .clickable { onSelect(remote.id) }
                        .padding(horizontal = 14.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = remote.name,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isActive) RhTokens.Accent else RhTokens.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${if (remote.transport == "usb") "USB 接收器" else "蓝牙"} · 已录 ${remote.bindings.size} 键",
                            fontSize = 12.sp,
                            color = RhTokens.InkSecondary,
                        )
                    }
                    if (isActive) {
                        Text("当前", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.Accent)
                    }
                }
            }

            if (state.activeRemote != null) {
                Text("修改当前遥控器名称", fontSize = 12.sp, color = RhTokens.InkSecondary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = renameInput,
                        onValueChange = { renameInput = it },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = { onRenameActive(renameInput) },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = RhTokens.InkPrimary),
                    ) {
                        Text("改名")
                    }
                }
            }

            Button(
                onClick = onStartAddRemote,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = RhTokens.Accent),
                modifier = Modifier.fillMaxWidth().height(50.dp),
            ) {
                Text("+ 添加新遥控器", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccessibilityGuideSheet(
    alreadyEnabled: Boolean,
    onDismiss: () -> Unit,
    onGoAccessibility: () -> Unit,
    onGoAppDetails: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = RhTokens.Canvas) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = if (alreadyEnabled) "无障碍服务已开启" else "怎么开启遥控器按键接管",
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                color = RhTokens.InkPrimary,
            )
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                OnboardingStepLine("1", "进入「已下载的应用」", "在系统无障碍页面里点「已下载的应用」（部分手机叫「已安装的服务」）。")
                OnboardingStepLine("2", "点进「10RemoteHub 遥控器辅助服务」", "只需要开启我们这一项，不需要动系统自带的其他无障碍功能。")
                OnboardingStepLine("3", "打开开关并确认", "拨开开关点允许，返回本应用就能在其他 App 里全局改键。")
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(RhTokens.WarnSoft)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("如果提示「受限制的设置 / 未知来源」？", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.Warn)
                Text(
                    text = "手动安装的 APK 会被安卓默认锁一次：在应用信息页右上角打开「允许受限制的设置」（小米澎湃 OS 可改用商店安装或开发者 USB 安装）。",
                    fontSize = 12.sp,
                    color = RhTokens.Warn,
                    lineHeight = 18.sp,
                )
                TextButton(onClick = onGoAppDetails, contentPadding = PaddingValues(0.dp)) {
                    Text("去应用信息页 ›", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.Warn)
                }
            }
            Button(
                onClick = onGoAccessibility,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = RhTokens.Accent),
                modifier = Modifier.fillMaxWidth().height(50.dp),
            ) {
                Text("去系统无障碍", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/* ─────────────────────────── Shared Flat Primitives ─────────────────────────── */

@Composable
private fun GroupedListSurface(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = RhTokens.Canvas,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            content()
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = RhTokens.InkPrimary)
            Text(subtitle, fontSize = 13.sp, color = RhTokens.InkSecondary, lineHeight = 18.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = RhTokens.Accent,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = RhTokens.Divider,
                uncheckedBorderColor = RhTokens.Divider,
            ),
        )
    }
}

@Composable
private fun PermissionRow(
    title: String,
    subtitle: String,
    ready: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = RhTokens.InkPrimary)
            Text(subtitle, fontSize = 13.sp, color = if (ready) RhTokens.Good else RhTokens.InkSecondary)
        }
        Text(
            text = if (ready) "已开启" else "去开启 ›",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (ready) RhTokens.Good else RhTokens.Accent,
        )
    }
}

/** 设置页底部「关于与更新」：显示当前版本，手动检查、下载、校验并安装新版。 */
@Composable
private fun UpdateSettingsSection() {
    val ctx = LocalContext.current
    val st by AppUpdater.state.collectAsState()
    val current = remember { AppUpdater.currentVersion(ctx) }
    Text("关于与更新", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RhTokens.InkSecondary, modifier = Modifier.padding(start = 6.dp))
    GroupedListSurface {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("当前版本 $current", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = RhTokens.InkPrimary)
            val (line, color) = when (val s = st) {
                AppUpdater.State.Idle -> "打开软件时会自动检查，有新版会提醒" to RhTokens.InkSecondary
                AppUpdater.State.Checking -> "正在检查…" to RhTokens.InkSecondary
                is AppUpdater.State.UpToDate -> "已是最新版本" to RhTokens.Good
                is AppUpdater.State.Available -> "发现新版本 ${s.info.version}" to RhTokens.Accent
                is AppUpdater.State.Downloading ->
                    (if (s.attempt > 1) "直连较慢，已换备用线路 ${s.attempt - 1}… ${s.percent}%" else "正在下载 ${s.info.version}… ${s.percent}%") to RhTokens.Accent
                is AppUpdater.State.ReadyToInstall -> "${s.info.version} 已下载并通过校验，点安装" to RhTokens.Good
                is AppUpdater.State.Failed -> s.message to RhTokens.Danger
            }
            Text(line, fontSize = 13.sp, color = color, lineHeight = 18.sp)
            when (val s = st) {
                is AppUpdater.State.Available -> Button(onClick = { AppUpdater.startDownload(ctx, s.info) }) {
                    Text("下载并安装")
                }
                is AppUpdater.State.ReadyToInstall -> Button(onClick = { AppUpdater.install(ctx, s.apk) }) {
                    Text("安装")
                }
                is AppUpdater.State.Downloading, AppUpdater.State.Checking -> Unit
                else -> OutlinedButton(onClick = { AppUpdater.startCheck(ctx) }) {
                    Text("检查更新")
                }
            }
            Text(
                "安装前会核对发布者签名和安装包校验值；第一次更新时系统会要求允许本软件「安装未知应用」。",
                fontSize = 12.sp,
                color = RhTokens.InkSecondary,
                lineHeight = 16.sp,
            )
        }
    }
}

/**
 * 打开软件时后台检查一次（每 12 小时最多一次），发现新版弹一次提醒。点「立即更新」后显示下载进度，
 * 下载并校验完直接拉起系统安装；需要先允许「安装未知应用」时，回到软件仍留着「安装」弹窗。
 */
@Composable
private fun UpdatePromptHost() {
    val ctx = LocalContext.current
    val st by AppUpdater.state.collectAsState()
    var following by remember { mutableStateOf(false) }
    var installed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { AppUpdater.maybeAutoCheck(ctx.applicationContext) }
    LaunchedEffect(st) {
        val s = st
        if (following && !installed && s is AppUpdater.State.ReadyToInstall) {
            installed = AppUpdater.install(ctx, s.apk)
            if (installed) following = false
        }
    }
    when (val s = st) {
        is AppUpdater.State.Available -> if (s.prompt) {
            AlertDialog(
                onDismissRequest = { AppUpdater.dismissPrompt(skipVersion = false, ctx = ctx) },
                title = { Text("发现新版本 ${s.info.version}") },
                text = { Text("当前是 ${AppUpdater.currentVersion(ctx)}。更新会下载新安装包，核对签名后交给系统安装，原有设置保留。") },
                confirmButton = {
                    TextButton(onClick = {
                        AppUpdater.dismissPrompt(skipVersion = false, ctx = ctx)
                        following = true
                        installed = false
                        AppUpdater.startDownload(ctx, s.info)
                    }) { Text("立即更新") }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = { AppUpdater.dismissPrompt(skipVersion = true, ctx = ctx) }) { Text("跳过此版本") }
                        TextButton(onClick = { AppUpdater.dismissPrompt(skipVersion = false, ctx = ctx) }) { Text("以后再说") }
                    }
                },
            )
        }
        is AppUpdater.State.Downloading -> if (following) {
            AlertDialog(
                onDismissRequest = {},
                title = { Text("正在下载 ${s.info.version}") },
                text = {
                    Text(
                        if (s.attempt > 1) "直连较慢，已换备用线路 ${s.attempt - 1}（已下载 ${s.percent}%）。完成后会自动核对签名并打开系统安装。"
                        else "已下载 ${s.percent}%，完成后会自动核对签名并打开系统安装。",
                    )
                },
                confirmButton = { TextButton(onClick = { following = false }) { Text("后台下载") } },
            )
        }
        is AppUpdater.State.ReadyToInstall -> if (following) {
            AlertDialog(
                onDismissRequest = { following = false },
                title = { Text("新版本已下载") },
                text = { Text("${s.info.version} 已通过签名校验。系统要求先允许本软件「安装未知应用」，允许后回来点安装。") },
                confirmButton = {
                    TextButton(onClick = {
                        installed = AppUpdater.install(ctx, s.apk)
                        if (installed) following = false
                    }) { Text("安装") }
                },
                dismissButton = { TextButton(onClick = { following = false }) { Text("稍后") } },
            )
        }
        is AppUpdater.State.Failed -> if (following) {
            AlertDialog(
                onDismissRequest = { following = false },
                title = { Text("更新没有完成") },
                text = { Text("${s.message}。可以稍后在「设置 → 关于与更新」里重试。") },
                confirmButton = { TextButton(onClick = { following = false }) { Text("知道了") } },
            )
        }
        else -> Unit
    }
}
