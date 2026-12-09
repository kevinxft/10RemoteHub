package org.remotehub.android.core

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.remotehub.android.asr.AsrConfig
import org.remotehub.android.asr.OpenAiCompatibleAsrEngine
import org.remotehub.android.asr.VoiceAsrEngine
import org.remotehub.android.root.RootEvdevBridge
import org.remotehub.android.service.RemoteAccessibilityService
import org.remotehub.android.service.RemoteImeService
import org.remotehub.android.transport.BleGattBridge
import org.remotehub.android.transport.UsbOtgBridge
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Bounded 16 kHz mono 16-bit PCM capture buffer (unit-testable on JVM, R7-21).
 */
internal class VoiceCaptureBuffer(
    val maxBytes: Int = MAX_CAPTURE_PCM_BYTES,
) {
    companion object {
        // 60 seconds @ 16,000 Hz * 2 bytes/sample = 1,920,000 bytes (matches Desktop 60s cap).
        const val MAX_CAPTURE_PCM_BYTES = 16_000 * 2 * 60
    }

    private val lock = Any()
    private val out = ByteArrayOutputStream()

    fun reset() {
        synchronized(lock) {
            out.reset()
        }
    }

    fun size(): Int = synchronized(lock) { out.size() }

    fun append(chunk: ByteArray): Boolean {
        if (chunk.isEmpty()) return false
        synchronized(lock) {
            val remaining = maxBytes - out.size()
            if (remaining <= 0) return true
            val toWrite = minOf(chunk.size, remaining)
            out.write(chunk, 0, toWrite)
            return out.size() >= maxBytes
        }
    }

    fun takeAndReset(): ByteArray {
        synchronized(lock) {
            val bytes = out.toByteArray()
            out.reset()
            return bytes
        }
    }
}

/**
 * Persistence interface for ASR settings so both production Android Keystore storage and JVM
 * unit tests share one atomic contract (R8-17, R9-11).
 */
interface AsrConfigStore {
    fun load(): AsrConfig
    fun save(config: AsrConfig): Result<Unit>
}

/**
 * Android Keystore-backed ASR preference store (R8-17, R9-11):
 * Encrypts the API key BEFORE writing ANY preference field so a Keystore failure can NEVER
 * commit a new endpoint URL paired with a stale encrypted key from an earlier configuration!
 */
class AndroidKeystoreAsrConfigStore(
    context: Context,
) : AsrConfigStore {
    private companion object {
        const val PREFS_NAME = "remotehub_asr_prefs"
        const val KEY_BASE_URL = "asr_base_url"
        const val KEY_MODEL = "asr_model"
        const val KEY_API_KEY_ENC = "asr_api_key_enc"
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "remotehub_asr_key_v1"
        const val GCM_TAG_BITS = 128
        const val GCM_IV_BYTES = 12
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): AsrConfig {
        val url = prefs.getString(KEY_BASE_URL, "")?.trim().orEmpty()
        val model = prefs.getString(KEY_MODEL, "whisper-1")?.trim().orEmpty().ifEmpty { "whisper-1" }
        val apiKey = prefs.getString(KEY_API_KEY_ENC, null)?.let(::decryptSecret).orEmpty()
        return AsrConfig(
            apiBaseUrl = url,
            apiKey = apiKey,
            model = model,
        )
    }

    override fun save(config: AsrConfig): Result<Unit> = runCatching {
        val secret = config.apiKey.trim()
        // Encrypt FIRST before modifying any SharedPreferences field (R9-11)!
        val encryptedSecret: String? = if (secret.isEmpty()) {
            null
        } else {
            encryptSecret(secret)
                ?: throw IllegalStateException("系统密钥库不可用，无法安全加密保存接口密钥，已中止保存。")
        }
        val editor = prefs.edit()
            .putString(KEY_BASE_URL, config.apiBaseUrl.trim())
            .putString(KEY_MODEL, config.model.trim().ifEmpty { "whisper-1" })
        if (encryptedSecret == null) {
            editor.remove(KEY_API_KEY_ENC)
        } else {
            editor.putString(KEY_API_KEY_ENC, encryptedSecret)
        }
        if (!editor.commit()) {
            throw IllegalStateException("写入本地配置失败，请重试。")
        }
    }

    private fun getOrCreateKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: run {
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            gen.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            gen.generateKey()
        }
    }.getOrNull()

    private fun encryptSecret(plain: String): String? = runCatching {
        val key = getOrCreateKey() ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(StandardCharsets.UTF_8))
        val combined = ByteArray(iv.size + ct.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ct, 0, combined, iv.size, ct.size)
        Base64.encodeToString(combined, Base64.NO_WRAP)
    }.getOrNull()

    private fun decryptSecret(encoded: String): String? = runCatching {
        val key = getOrCreateKey() ?: return null
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        if (combined.size <= GCM_IV_BYTES) return null
        val iv = combined.copyOfRange(0, GCM_IV_BYTES)
        val ct = combined.copyOfRange(GCM_IV_BYTES, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        String(cipher.doFinal(ct), StandardCharsets.UTF_8)
    }.getOrNull()
}

data class BondedBtItem(
    val address: String,
    val name: String,
    val isLikelyRemote: Boolean,
    val categoryHint: String,
)

data class AndroidSessionUiState(
    val useRemoteMic: Boolean = true,
    val bleConnected: Boolean = false,
    val keyReady: Boolean = false,
    val voiceReady: Boolean = false,
    val recordingActive: Boolean = false,
    val connectedDeviceName: String = "",
    val statusMessage: String = "还没有添加遥控器，先选一个设备开始配置。",
    val lastCommittedText: String = "",
    val lastKeyAction: String = "",
    val lastTriggeredKeyCode: Int? = null,
    val lastTriggeredScanCode: Int? = null,
    val lastTriggeredTrigger: String? = null,
    val lastTriggeredAtMs: Long = 0L,
    val asrApiBaseUrl: String = "",
    val asrApiKey: String = "",
    val asrModel: String = "whisper-1",
    val bondedDevices: List<Pair<String, String>> = emptyList(),
    val bondedBtItems: List<BondedBtItem> = emptyList(),
    val detectedUsbName: String = "",
    val usbConnected: Boolean = false,
    val nativeCoreReady: Boolean = false,
    val rootAvailable: Boolean = false,
    val rootRunning: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val batteryOptimizationIgnored: Boolean = false,
    val overlayPermissionGranted: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val imeEnabled: Boolean = false,
    val remappingEnabled: Boolean = true,
    val probeMode: Boolean = false,
    val probeKeyName: String = "",
    val probeKeyAtMs: Long = 0L,
    val learningMode: Boolean = false,
    val photoLearningMode: Boolean = false,
    val pendingPhotoX: Float? = null,
    val pendingPhotoY: Float? = null,
    val learnedKeyCode: Int? = null,
    val learnedScanCode: Int = 0,
    val learnedTrigger: String? = null,
    val remotes: List<AndroidRemoteProfile> = emptyList(),
    val activeRemoteId: String? = null,
    val editingLayerId: String? = null,
    val foregroundPackage: String = "",
    val installedApps: List<InstalledAppInfo> = emptyList(),
    val bindings: List<AndroidKeyBinding> = emptyList(),
    val cursorModeActive: Boolean = false,
    val boxNavModeActive: Boolean = false,
    /** 0 = 慢, 1 = 标准, 2 = 快 */
    val cursorSpeedLevel: Int = 1,
    val nineKeyActive: Boolean = false,
) {
    val activeRemote: AndroidRemoteProfile?
        get() = remotes.firstOrNull { it.id == activeRemoteId } ?: remotes.firstOrNull()

    val editingLayer: AndroidAppLayer?
        get() = activeRemote?.appLayers?.firstOrNull { it.id == editingLayerId }
}

/**
 * Process-wide singleton holder so `MainActivity` and `RemoteAccessibilityService` ALWAYS share
 * the exact same [RemoteSessionController] instance (preventing stale activity recreation or
 * swiping the UI away from breaking key probing or background remapping).
 */
object RemoteSessionRuntime {
    @Volatile
    private var instance: RemoteSessionController? = null

    fun get(context: Context): RemoteSessionController =
        instance ?: synchronized(this) {
            instance ?: RemoteSessionController(context.applicationContext).also { instance = it }
        }
}

/**
 * Lifecycle-owned controller wiring [LocalMobileCoreBridge], [BleGattBridge], [VoiceAsrEngine],
 * [RemoteAccessibilityService], and [RemoteImeService.commitDirectText] together (R6-21..R9-12).
 */
class RemoteSessionController(
    private val context: Context,
    asrEngine: VoiceAsrEngine? = null,
    configStore: AsrConfigStore? = null,
    private val maxVoiceDurationMs: Long = MAX_VOICE_DURATION_MS,
) {
    internal companion object {
        const val MAX_VOICE_DURATION_MS = 60_000L

        val DEFAULT_INTERCEPTED_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        )

        /**
         * Sanitizes USB product strings so firmware with garbled non-UTF8 encoding (e.g. "???????? ????")
         * or vendor strings always displays a crisp, friendly Chinese name.
         */
        internal fun sanitizeUsbProductName(raw: String?, vendorId: Int, productId: Int): String {
            if (vendorId == UsbOtgBridge.VENDOR_0416 && productId == UsbOtgBridge.PRODUCT_0602) {
                return "2.4G USB 遥控器接收器"
            }
            val cleaned = raw?.trim().orEmpty()
            if (cleaned.isEmpty()) return "2.4G USB 遥控器接收器"
            val nonWs = cleaned.filterNot { it.isWhitespace() }
            val badCount = nonWs.count { it == '?' || it == '\uFFFD' || it.code < 0x20 }
            if (nonWs.isEmpty() || badCount * 2 >= nonWs.length) {
                return "2.4G USB 遥控器接收器"
            }
            return cleaned
        }

        internal fun hidTriggerToCursorKeyCode(trigger: String): Int = when (trigger) {
            "hid:7:82", "hid:12:66" -> KeyEvent.KEYCODE_DPAD_UP
            "hid:7:81", "hid:12:67" -> KeyEvent.KEYCODE_DPAD_DOWN
            "hid:7:80", "hid:12:68" -> KeyEvent.KEYCODE_DPAD_LEFT
            "hid:7:79", "hid:12:69" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "hid:7:40", "hid:12:65" -> KeyEvent.KEYCODE_DPAD_CENTER
            "hid:12:548", "hid:7:41" -> KeyEvent.KEYCODE_BACK
            else -> 0
        }

        internal fun hidTriggerToNineKeyKeyCode(trigger: String): Int = when (trigger) {
            "hid:7:30", "hid:7:89" -> KeyEvent.KEYCODE_1
            "hid:7:31", "hid:7:90" -> KeyEvent.KEYCODE_2
            "hid:7:32", "hid:7:91" -> KeyEvent.KEYCODE_3
            "hid:7:33", "hid:7:92" -> KeyEvent.KEYCODE_4
            "hid:7:34", "hid:7:93" -> KeyEvent.KEYCODE_5
            "hid:7:35", "hid:7:94" -> KeyEvent.KEYCODE_6
            "hid:7:36", "hid:7:95" -> KeyEvent.KEYCODE_7
            "hid:7:37", "hid:7:96" -> KeyEvent.KEYCODE_8
            "hid:7:38", "hid:7:97" -> KeyEvent.KEYCODE_9
            "hid:7:39", "hid:7:98" -> KeyEvent.KEYCODE_0
            "hid:7:85" -> KeyEvent.KEYCODE_STAR
            "hid:7:204" -> KeyEvent.KEYCODE_POUND
            "hid:7:42" -> KeyEvent.KEYCODE_DEL
            "hid:7:82", "hid:12:66" -> KeyEvent.KEYCODE_DPAD_UP
            "hid:7:81", "hid:12:67" -> KeyEvent.KEYCODE_DPAD_DOWN
            "hid:7:80", "hid:12:68" -> KeyEvent.KEYCODE_DPAD_LEFT
            "hid:7:79", "hid:12:69" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "hid:7:40", "hid:12:65" -> KeyEvent.KEYCODE_DPAD_CENTER
            "hid:12:548", "hid:7:41" -> KeyEvent.KEYCODE_BACK
            else -> 0
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val core = LocalMobileCoreBridge()
    private val usbCore: MobileCoreBridge =
        if (NativeBridge.nativeLoaded) JniMobileCoreBridge() else core
    private val usbManager: UsbManager? =
        context.applicationContext.getSystemService(Context.USB_SERVICE) as? UsbManager
    private val usbBridge: UsbOtgBridge? = usbManager?.let { mgr ->
        UsbOtgBridge(
            usbManager = mgr,
            core = usbCore,
            scope = scope,
            onKey = { edge ->
                handleCoreOutput(CoreFrameOutput(keys = listOf(edge)))
            },
            onVoiceFrame = ::handleCoreOutput,
            onHealthChanged = { kReady, vReady ->
                _uiState.update {
                    it.copy(
                        usbConnected = kReady || vReady,
                        keyReady = it.keyReady || kReady,
                        voiceReady = it.voiceReady || vReady,
                        statusMessage = if (kReady || vReady) {
                            "已独占连接 USB 遥控器接收器（按键${if (kReady) "就绪" else "待机"} / 语音${if (vReady) "就绪" else "未启用"}）。"
                        } else {
                            it.statusMessage
                        },
                    )
                }
            },
        )
    }
    private val usbPermissionAction = "org.remotehub.android.USB_OTG_PERMISSION"
    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != usbPermissionAction) return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            val dev: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
            if (granted && dev != null) {
                usbBridge?.attach(dev)
            } else {
                _uiState.update { it.copy(statusMessage = "未获得 USB 接收器权限，请重新点击连接并允许。") }
            }
        }
    }
    private var usbReceiverRegistered = false
    private val voiceCapture = VoiceCaptureBuffer()
    private val voiceTimerLock = Any()
    private var voiceWatchdogJob: Job? = null
    private var voiceSessionSeq: Long = 0L

    private val gestureLock = Any()
    private val pendingSingleJobs = mutableMapOf<String, Job>()
    private val pendingLongJobs = mutableMapOf<String, Job>()
    private val longPressFired = mutableSetOf<String>()
    private val doubleTapFired = mutableSetOf<String>()
    private val awaitingSecondTap = mutableSetOf<String>()
    private val holdReleaseSwallowUp = mutableSetOf<String>()

    private val asrLock = Any()
    private val bindingStore = runCatching { AndroidKeyBindingStore(context.applicationContext) }.getOrNull()
    private val activeConfigStore: AsrConfigStore = configStore ?: AndroidKeystoreAsrConfigStore(context)
    private var asrConfig: AsrConfig = runCatching { activeConfigStore.load() }.getOrDefault(AsrConfig())
    private val activeAsrEngine: VoiceAsrEngine = asrEngine
        ?: OpenAiCompatibleAsrEngine(configProvider = { synchronized(asrLock) { asrConfig } })

    private val _uiState = run {
        val loadedRemotes = bindingStore?.loadRemotes() ?: emptyList()
        val savedActiveId = bindingStore?.loadActiveRemoteId()
        val resolvedActive = loadedRemotes.firstOrNull { it.id == savedActiveId } ?: loadedRemotes.firstOrNull()
        MutableStateFlow(
            AndroidSessionUiState(
                asrApiBaseUrl = asrConfig.apiBaseUrl,
                asrApiKey = asrConfig.apiKey,
                asrModel = asrConfig.model,
                nativeCoreReady = NativeBridge.nativeLoaded,
                accessibilityEnabled = RemoteAccessibilityService.instance != null,
                remappingEnabled = bindingStore?.loadRemappingEnabled() ?: true,
                remotes = loadedRemotes,
                activeRemoteId = resolvedActive?.id,
                bindings = resolvedActive?.bindings ?: emptyList(),
                cursorModeActive = RemoteAccessibilityService.cursorModeActive,
                boxNavModeActive = RemoteAccessibilityService.boxNavModeActive,
                cursorSpeedLevel = bindingStore?.loadCursorSpeedLevel() ?: 1,
                nineKeyActive = RemoteAccessibilityService.nineKeyActive,
            )
        )
    }
    val uiState: StateFlow<AndroidSessionUiState> = _uiState.asStateFlow()

    private val bleBridge = BleGattBridge(
        context = context.applicationContext,
        core = core,
        onOutput = ::handleCoreOutput,
        onConnectionState = ::handleBleState,
        onSessionReset = ::resetLiveCaptureAndCore,
        onPermissionDenied = ::handleBlePermissionDenied,
    )

    init {
        RemoteAccessibilityService.activeRemoteName = ""
        RemoteAccessibilityService.onInterceptedKey = ::handleAccessibilityKey
        RemoteAccessibilityService.onLearningKey = { keyCode, scanCode, down ->
            if (down) {
                handleLearnedPhysicalKey(
                    keyCode = keyCode,
                    scanCode = scanCode,
                    trigger = AndroidKeyCatalog.makeTrigger(keyCode, scanCode),
                )
            }
        }
        RemoteAccessibilityService.onForegroundPackageChanged = { pkg ->
            _uiState.update { it.copy(foregroundPackage = pkg) }
            syncAccessibilityIntercept()
        }
        RemoteAccessibilityService.onServiceStateChanged = { active ->
            _uiState.update { it.copy(accessibilityEnabled = active) }
            syncAccessibilityIntercept()
        }
        RemoteAccessibilityService.cursorSpeedScale = cursorScaleForLevel(_uiState.value.cursorSpeedLevel)
        RemoteAccessibilityService.onCursorModeChanged = { active ->
            _uiState.update {
                it.copy(
                    cursorModeActive = active,
                    statusMessage = if (active) {
                        "已开启虚拟鼠标：方向键移动，确定键点击，返回键退出。"
                    } else {
                        "已关闭虚拟鼠标，恢复正常按键映射。"
                    },
                )
            }
        }
        RemoteAccessibilityService.onBoxNavModeChanged = { active ->
            _uiState.update {
                it.copy(
                    boxNavModeActive = active,
                    statusMessage = if (active) {
                        "已开启框选导航：方向键在卡片框间跳格，确定点开，返回退出。"
                    } else {
                        "已关闭框选导航，恢复正常按键映射。"
                    },
                )
            }
        }
        RemoteAccessibilityService.onNineKeyModeChanged = { active ->
            _uiState.update {
                it.copy(
                    nineKeyActive = active,
                    statusMessage = if (active) {
                        "已开启九键输入法：数字 2–9 拼拼音，方向键选词，确定上屏，返回退格/退出。"
                    } else {
                        "已关闭九键输入法，恢复正常按键映射。"
                    },
                )
            }
        }
        runCatching { NineKeyDictionary.preloadAsync(context.applicationContext) }
        syncAccessibilityIntercept()
        refreshSystemStates()
        refreshInstalledApps()
        runCatching {
            val filter = IntentFilter(usbPermissionAction)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.applicationContext.registerReceiver(
                    usbPermissionReceiver,
                    filter,
                    Context.RECEIVER_NOT_EXPORTED,
                )
            } else {
                context.applicationContext.registerReceiver(usbPermissionReceiver, filter)
            }
            usbReceiverRegistered = true
        }
    }

    private fun activeLayerForForeground(st: AndroidSessionUiState): AndroidAppLayer? {
        val remote = st.activeRemote ?: return null
        if (!remote.appLayersEnabled) return null
        val livePkg = RemoteAccessibilityService.instance?.resolveLiveForegroundPackage()
            ?.takeIf { it.isNotBlank() }
            ?: st.foregroundPackage
        if (livePkg.isBlank()) return null
        return remote.appLayers.firstOrNull { it.enabled && it.packageName == livePkg }
    }

    private fun resolveEffectiveSpec(
        st: AndroidSessionUiState,
        binding: AndroidKeyBinding,
        slot: AndroidGestureSlot,
    ): AndroidActionSpec {
        val layer = activeLayerForForeground(st)
        val overridden = layer?.overrides?.get(binding.id)?.specFor(slot)
        return overridden ?: binding.specFor(slot)
    }

    /**
     * Once a remote button is learned into the active remote (and remapping is enabled), it is
     * IMMEDIATELY taken over & suppressed so it never leaks into Android's default behavior —
     * unless the user explicitly sets its single action to [AndroidKeyAction.PASSTHROUGH].
     */
    private fun shouldSuppressBinding(st: AndroidSessionUiState, binding: AndroidKeyBinding): Boolean {
        val single = resolveEffectiveSpec(st, binding, AndroidGestureSlot.SINGLE)
        val dbl = resolveEffectiveSpec(st, binding, AndroidGestureSlot.DOUBLE)
        val lng = resolveEffectiveSpec(st, binding, AndroidGestureSlot.LONG_PRESS)
        if (single.action == AndroidKeyAction.PASSTHROUGH && !dbl.isAssigned && !lng.isAssigned) {
            return false
        }
        return true
    }

    private fun syncAccessibilityIntercept() {
        val st = _uiState.value
        val activeBindings = st.bindings.filter { shouldSuppressBinding(st, it) }
        RemoteAccessibilityService.suppressedKeyCodes = activeBindings
            .filter { it.keyCode > 0 }
            .map { it.keyCode }
            .toSet()
        RemoteAccessibilityService.suppressedScanCodes = activeBindings
            .filter { it.scanCode > 0 }
            .map { it.scanCode }
            .toSet()
        // Keep full interception on for the ENTIRE photoLearningMode / probeMode so keys NEVER leak out!
        RemoteAccessibilityService.learningMode = st.probeMode || st.learningMode || st.photoLearningMode
        RemoteAccessibilityService.interceptEnabled =
            (st.remappingEnabled && RemoteAccessibilityService.instance != null) || st.bleConnected
    }

    fun refreshSystemStates() {
        val a11yReady = RemoteAccessibilityService.instance != null
        val batteryIgnored = runCatching {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        }.getOrDefault(false)
        val overlayGranted = runCatching {
            Settings.canDrawOverlays(context.applicationContext)
        }.getOrDefault(false)
        val notifEnabled = runCatching {
            val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.areNotificationsEnabled() ?: true
        }.getOrDefault(true)
        val imeReady = runCatching {
            val imm = context.applicationContext.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.enabledInputMethodList?.any { it.packageName == context.packageName } ?: false
        }.getOrDefault(false)
        _uiState.update {
            it.copy(
                accessibilityEnabled = a11yReady,
                batteryOptimizationIgnored = batteryIgnored,
                overlayPermissionGranted = overlayGranted,
                notificationsEnabled = notifEnabled,
                imeEnabled = imeReady,
            )
        }
        syncAccessibilityIntercept()
        refreshUsbDetection()
        if (hasBluetoothConnectPermission()) {
            refreshBondedDevices()
        }
        scope.launch {
            val hasRoot = RootEvdevBridge.isRootAvailable()
            _uiState.update { it.copy(rootAvailable = hasRoot) }
        }
    }

    fun setRemappingEnabled(enabled: Boolean) {
        bindingStore?.saveRemappingEnabled(enabled)
        _uiState.update {
            it.copy(
                remappingEnabled = enabled,
                statusMessage = if (enabled) "已开启遥控器改键接管。" else "已暂停遥控器改键，按键恢复手机默认行为。",
            )
        }
        syncAccessibilityIntercept()
    }

    private fun persistRemotes(remotes: List<AndroidRemoteProfile>, activeId: String?) {
        val resolvedActive = remotes.firstOrNull { it.id == activeId } ?: remotes.firstOrNull()
        bindingStore?.saveRemotes(remotes, resolvedActive?.id)
        _uiState.update {
            it.copy(
                remotes = remotes,
                activeRemoteId = resolvedActive?.id,
                bindings = resolvedActive?.bindings ?: emptyList(),
            )
        }
        syncAccessibilityIntercept()
    }

    fun createRemote(
        name: String,
        photoPath: String?,
        transport: String = "bluetooth",
        deviceName: String = "",
        deviceAddress: String = "",
        startPhotoLearning: Boolean = true,
    ): AndroidRemoteProfile {
        val cleanName = name.trim().ifEmpty { deviceName.trim().ifEmpty { "我的遥控器" } }
        val profile = AndroidRemoteProfile(
            name = cleanName,
            transport = transport,
            deviceName = deviceName.trim(),
            deviceAddress = deviceAddress.trim(),
            photoPath = photoPath,
            bindings = emptyList(),
        )
        val next = _uiState.value.remotes + profile
        persistRemotes(next, profile.id)
        _uiState.update {
            it.copy(
                probeMode = false,
                probeKeyName = "",
                photoLearningMode = startPhotoLearning && photoPath != null,
                learningMode = false,
                pendingPhotoX = null,
                pendingPhotoY = null,
                learnedKeyCode = null,
                learnedTrigger = null,
                statusMessage = if (photoPath != null) {
                    "已添加「$cleanName」：点一下照片上的按键，再按手里对应的实体键。"
                } else {
                    "已添加「$cleanName」：点击录键开始配置。"
                },
            )
        }
        syncAccessibilityIntercept()
        if (transport == "bluetooth" && deviceAddress.isNotBlank()) {
            connectByAddress(deviceAddress)
        }
        return profile
    }

    fun setProbeMode(enabled: Boolean) {
        _uiState.update {
            it.copy(
                probeMode = enabled,
                probeKeyName = if (enabled) "" else it.probeKeyName,
                probeKeyAtMs = if (enabled) 0L else it.probeKeyAtMs,
            )
        }
        syncAccessibilityIntercept()
    }

    fun refreshUsbDetection() {
        val mgr = usbManager ?: return
        val target = mgr.deviceList.values.firstOrNull {
            it.vendorId == UsbOtgBridge.VENDOR_0416 && it.productId == UsbOtgBridge.PRODUCT_0602
        } ?: mgr.deviceList.values.firstOrNull { d ->
            (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_HID }
        }
        val label = target?.let { d ->
            sanitizeUsbProductName(d.productName, d.vendorId, d.productId)
        }.orEmpty()
        _uiState.update { it.copy(detectedUsbName = label) }
    }

    fun selectRemote(remoteId: String) {
        val target = _uiState.value.remotes.firstOrNull { it.id == remoteId } ?: return
        persistRemotes(_uiState.value.remotes, target.id)
        _uiState.update {
            it.copy(
                photoLearningMode = false,
                learningMode = false,
                pendingPhotoX = null,
                pendingPhotoY = null,
                statusMessage = "已切换到「${target.name}」。",
            )
        }
        syncAccessibilityIntercept()
    }

    fun renameActiveRemote(newName: String) {
        val active = _uiState.value.activeRemote ?: return
        val clean = newName.trim().ifEmpty { return }
        val next = _uiState.value.remotes.map { if (it.id == active.id) it.copy(name = clean) else it }
        persistRemotes(next, active.id)
        _uiState.update { it.copy(statusMessage = "已重命名为「$clean」。") }
    }

    fun updateActiveRemotePhoto(photoPath: String) {
        val active = _uiState.value.activeRemote ?: return
        val oldPath = active.photoPath
        val next = _uiState.value.remotes.map {
            if (it.id == active.id) it.copy(photoPath = photoPath) else it
        }
        persistRemotes(next, active.id)
        if (oldPath != null && oldPath != photoPath) {
            AndroidRemotePhotoStore.deletePhotoFile(oldPath)
        }
        _uiState.update {
            it.copy(
                photoLearningMode = true,
                pendingPhotoX = null,
                pendingPhotoY = null,
                statusMessage = "已更新遥控器照片，点照片上的按键即可学键。",
            )
        }
        syncAccessibilityIntercept()
    }

    fun deleteRemote(remoteId: String) {
        val target = _uiState.value.remotes.firstOrNull { it.id == remoteId } ?: return
        val next = _uiState.value.remotes.filterNot { it.id == remoteId }
        AndroidRemotePhotoStore.deletePhotoFile(target.photoPath)
        val nextActive = if (_uiState.value.activeRemoteId == remoteId) next.firstOrNull()?.id else _uiState.value.activeRemoteId
        persistRemotes(next, nextActive)
        _uiState.update {
            it.copy(
                photoLearningMode = false,
                learningMode = false,
                pendingPhotoX = null,
                pendingPhotoY = null,
                statusMessage = "已删除遥控器「${target.name}」。",
            )
        }
        syncAccessibilityIntercept()
    }

    fun setPhotoLearningMode(enabled: Boolean) {
        _uiState.update {
            it.copy(
                photoLearningMode = enabled,
                learningMode = false,
                pendingPhotoX = null,
                pendingPhotoY = null,
                learnedKeyCode = null,
                learnedTrigger = null,
                statusMessage = if (enabled) {
                    "学键模式：先点一下照片上的按键，再按手里遥控器上对应的键。"
                } else {
                    "已退出学键模式，点击照片上的键位即可设置动作。"
                },
            )
        }
        syncAccessibilityIntercept()
    }

    fun selectPhotoSpot(normX: Float, normY: Float) {
        val cx = normX.coerceIn(0.03f, 0.97f)
        val cy = normY.coerceIn(0.03f, 0.97f)
        _uiState.update {
            it.copy(
                photoLearningMode = true,
                learningMode = true,
                pendingPhotoX = cx,
                pendingPhotoY = cy,
                learnedKeyCode = null,
                learnedTrigger = null,
                statusMessage = "已选中位置，请按一下手里遥控器上对应的实体键…",
            )
        }
        syncAccessibilityIntercept()
    }

    fun cancelPendingPhotoSpot() {
        _uiState.update {
            it.copy(
                learningMode = false,
                pendingPhotoX = null,
                pendingPhotoY = null,
            )
        }
        syncAccessibilityIntercept()
    }

    fun moveBindingPosition(bindingId: String, normX: Float, normY: Float) {
        val active = _uiState.value.activeRemote ?: return
        val cx = normX.coerceIn(0.03f, 0.97f)
        val cy = normY.coerceIn(0.03f, 0.97f)
        val updatedBindings = active.bindings.map {
            if (it.id == bindingId) it.copy(posX = cx, posY = cy) else it
        }
        val next = _uiState.value.remotes.map {
            if (it.id == active.id) it.copy(bindings = updatedBindings) else it
        }
        persistRemotes(next, active.id)
    }

    fun cropActiveRemotePhoto(leftNorm: Float, topNorm: Float, rightNorm: Float, bottomNorm: Float): Boolean {
        val active = _uiState.value.activeRemote ?: return false
        val srcPath = active.photoPath ?: return false
        val l = leftNorm.coerceIn(0f, 0.9f)
        val t = topNorm.coerceIn(0f, 0.9f)
        val r = rightNorm.coerceIn(l + 0.08f, 1f)
        val b = bottomNorm.coerceIn(t + 0.08f, 1f)
        val newPath = AndroidRemotePhotoStore.cropPhoto(context, srcPath, active.id, l, t, r, b) ?: return false
        val w = (r - l).coerceAtLeast(0.08f)
        val h = (b - t).coerceAtLeast(0.08f)
        // Remap existing dots cleanly into the cropped frame so learned keys stay aligned!
        val remappedBindings = active.bindings.map { kb ->
            if (kb.posX != null && kb.posY != null) {
                kb.copy(
                    posX = ((kb.posX - l) / w).coerceIn(0.03f, 0.97f),
                    posY = ((kb.posY - t) / h).coerceIn(0.03f, 0.97f),
                )
            } else kb
        }
        val next = _uiState.value.remotes.map {
            if (it.id == active.id) it.copy(photoPath = newPath, bindings = remappedBindings) else it
        }
        persistRemotes(next, active.id)
        if (srcPath != newPath) AndroidRemotePhotoStore.deletePhotoFile(srcPath)
        _uiState.update { it.copy(statusMessage = "已裁剪遥控器照片，按钮更大更好点。") }
        return true
    }

    fun refreshInstalledApps() {
        scope.launch {
            val pm = context.applicationContext.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(intent, 0)
                }
            }.getOrDefault(emptyList())
            val apps = resolved
                .mapNotNull { ri ->
                    val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                    if (pkg == context.packageName) return@mapNotNull null
                    val label = runCatching { ri.loadLabel(pm).toString().trim() }.getOrDefault(pkg).ifBlank { pkg }
                    InstalledAppInfo(packageName = pkg, label = label)
                }
                .distinctBy { it.packageName }
                .sortedBy { it.label.lowercase() }
            _uiState.update { it.copy(installedApps = apps) }
        }
    }

    fun setEditingLayer(layerId: String?) {
        _uiState.update { it.copy(editingLayerId = layerId) }
    }

    fun addAppLayer(packageName: String, appName: String) {
        val active = _uiState.value.activeRemote ?: return
        val existing = active.appLayers.firstOrNull { it.packageName == packageName }
        if (existing != null) {
            _uiState.update { it.copy(editingLayerId = existing.id) }
            return
        }
        val layer = AndroidAppLayer(packageName = packageName, appName = appName)
        val next = _uiState.value.remotes.map {
            if (it.id == active.id) it.copy(appLayers = it.appLayers + layer) else it
        }
        persistRemotes(next, active.id)
        _uiState.update {
            it.copy(
                editingLayerId = layer.id,
                statusMessage = "已添加「$appName」专属按键层。",
            )
        }
    }

    fun toggleAppLayerEnabled(layerId: String, enabled: Boolean) {
        val active = _uiState.value.activeRemote ?: return
        val next = _uiState.value.remotes.map { remote ->
            if (remote.id == active.id) {
                remote.copy(
                    appLayers = remote.appLayers.map { if (it.id == layerId) it.copy(enabled = enabled) else it },
                )
            } else remote
        }
        persistRemotes(next, active.id)
    }

    fun deleteAppLayer(layerId: String) {
        val active = _uiState.value.activeRemote ?: return
        val next = _uiState.value.remotes.map { remote ->
            if (remote.id == active.id) {
                remote.copy(appLayers = remote.appLayers.filterNot { it.id == layerId })
            } else remote
        }
        persistRemotes(next, active.id)
        _uiState.update {
            it.copy(
                editingLayerId = if (it.editingLayerId == layerId) null else it.editingLayerId,
                statusMessage = "已删除该应用层。",
            )
        }
    }

    fun setAppLayersEnabled(enabled: Boolean) {
        val active = _uiState.value.activeRemote ?: return
        val next = _uiState.value.remotes.map {
            if (it.id == active.id) it.copy(appLayersEnabled = enabled) else it
        }
        persistRemotes(next, active.id)
    }

    fun upsertLayerOverride(
        layerId: String,
        bindingId: String,
        single: AndroidActionSpec?,
        doubleTap: AndroidActionSpec?,
        longPress: AndroidActionSpec?,
    ) {
        val active = _uiState.value.activeRemote ?: return
        val ov = AndroidLayerOverride(single = single, doubleTap = doubleTap, longPress = longPress)
        val next = _uiState.value.remotes.map { remote ->
            if (remote.id == active.id) {
                remote.copy(
                    appLayers = remote.appLayers.map { layer ->
                        if (layer.id == layerId) {
                            val map = layer.overrides.toMutableMap()
                            if (ov.isEmpty) map.remove(bindingId) else map[bindingId] = ov
                            layer.copy(overrides = map)
                        } else layer
                    }
                )
            } else remote
        }
        persistRemotes(next, active.id)
    }

    /**
     * Called from MainActivity.dispatchKeyEvent so Bluetooth HID remotes can be learned and
     * live-highlighted while inside the app even BEFORE Accessibility Service is turned on.
     */
    fun onForegroundKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val scanCode = event.scanCode
        if (keyCode == KeyEvent.KEYCODE_POWER) return false
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN && scanCode <= 0) return false
        val isExternal = (event.device?.isExternal == true) ||
            (keyCode != KeyEvent.KEYCODE_BACK && keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN)
        val st = _uiState.value
        val inLearnOrProbe = st.probeMode || st.learningMode || st.photoLearningMode
        if (inLearnOrProbe) {
            if (!isExternal && keyCode == KeyEvent.KEYCODE_BACK) return false
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                handleLearnedPhysicalKey(
                    keyCode = keyCode,
                    scanCode = scanCode,
                    trigger = AndroidKeyCatalog.makeTrigger(keyCode, scanCode),
                )
            }
            return true
        }
        // Outside learning mode, highlight AND swallow any learned external remote key while inside the app
        val trig = AndroidKeyCatalog.makeTrigger(keyCode, scanCode)
        val match = st.bindings.firstOrNull { it.matchesKey(keyCode, scanCode, trig) }
        if (match != null && st.remappingEnabled && shouldSuppressBinding(st, match)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val spec = resolveEffectiveSpec(st, match, AndroidGestureSlot.SINGLE)
                _uiState.update {
                    it.copy(
                        keyReady = true,
                        lastTriggeredKeyCode = match.keyCode,
                        lastTriggeredScanCode = match.scanCode,
                        lastTriggeredTrigger = match.trigger,
                        lastTriggeredAtMs = System.currentTimeMillis(),
                        lastKeyAction = "${match.keyName} → ${spec.summaryText()}",
                    )
                }
            }
            return true
        }
        return false
    }

    private fun handleLearnedPhysicalKey(keyCode: Int, scanCode: Int, trigger: String) {
        val st = _uiState.value
        val friendly = AndroidKeyCatalog.friendlyKeyName(keyCode, scanCode, trigger)
        if (st.probeMode) {
            _uiState.update {
                it.copy(
                    keyReady = true,
                    probeKeyName = friendly,
                    probeKeyAtMs = System.currentTimeMillis(),
                )
            }
            return
        }
        val active = st.activeRemote
        if (st.photoLearningMode && st.pendingPhotoX != null && st.pendingPhotoY != null && active != null) {
            val existing = active.bindings.firstOrNull { it.matchesKey(keyCode, scanCode, trigger) }
            val isVoiceBtn = trigger == "atv:voice" || trigger == "hid:7:62"
            val newBinding = AndroidKeyBinding(
                id = existing?.id ?: java.util.UUID.randomUUID().toString(),
                keyCode = keyCode,
                scanCode = scanCode,
                trigger = trigger,
                keyName = existing?.keyName ?: friendly,
                single = existing?.single ?: if (isVoiceBtn) AndroidActionSpec(AndroidKeyAction.VOICE_HOLD) else AndroidActionSpec(),
                doubleTap = existing?.doubleTap ?: AndroidActionSpec(),
                longPress = existing?.longPress ?: AndroidActionSpec(),
                posX = st.pendingPhotoX,
                posY = st.pendingPhotoY,
            )
            val updatedBindings = active.bindings.filterNot { it.id == newBinding.id } + newBinding
            val updatedRemotes = st.remotes.map {
                if (it.id == active.id) it.copy(bindings = updatedBindings) else it
            }
            persistRemotes(updatedRemotes, active.id)
            _uiState.update {
                it.copy(
                    keyReady = true,
                    learningMode = false,
                    pendingPhotoX = null,
                    pendingPhotoY = null,
                    learnedKeyCode = keyCode,
                    learnedScanCode = scanCode,
                    learnedTrigger = trigger,
                    lastTriggeredKeyCode = keyCode,
                    lastTriggeredScanCode = scanCode,
                    lastTriggeredTrigger = trigger,
                    lastTriggeredAtMs = System.currentTimeMillis(),
                    statusMessage = "已录入「${newBinding.keyName}」！继续点下一个按键，或拖动圆点微调位置。",
                )
            }
            syncAccessibilityIntercept()
            return
        }
        if (st.photoLearningMode) {
            // User pressed a physical key while in photoLearningMode before picking a spot: swallow safely & tell them
            _uiState.update {
                it.copy(
                    keyReady = true,
                    lastTriggeredKeyCode = keyCode,
                    lastTriggeredScanCode = scanCode,
                    lastTriggeredTrigger = trigger,
                    lastTriggeredAtMs = System.currentTimeMillis(),
                    statusMessage = "收到「$friendly」：请先点一下照片上的按键位置，再按此键即可录入。",
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                keyReady = true,
                learnedKeyCode = keyCode,
                learnedScanCode = scanCode,
                learnedTrigger = trigger,
                lastTriggeredKeyCode = keyCode,
                lastTriggeredScanCode = scanCode,
                lastTriggeredTrigger = trigger,
                lastTriggeredAtMs = System.currentTimeMillis(),
                statusMessage = "已识别到遥控器按键「$friendly」，请选择要绑定的动作。",
            )
        }
    }

    private fun cursorScaleForLevel(level: Int): Float = when (level) {
        0 -> 0.65f
        2 -> 1.45f
        else -> 1.0f
    }

    fun setCursorSpeedLevel(level: Int) {
        val clamped = level.coerceIn(0, 2)
        bindingStore?.saveCursorSpeedLevel(clamped)
        RemoteAccessibilityService.cursorSpeedScale = cursorScaleForLevel(clamped)
        _uiState.update { it.copy(cursorSpeedLevel = clamped) }
    }

    fun toggleCursorModeFromUi(): Boolean {
        val svc = RemoteAccessibilityService.instance
        if (svc == null) {
            _uiState.update { it.copy(statusMessage = "请先开启「无障碍服务」，才能使用虚拟鼠标。") }
            return false
        }
        return svc.toggleCursorMode()
    }

    fun toggleBoxNavModeFromUi(): Boolean {
        val svc = RemoteAccessibilityService.instance
        if (svc == null) {
            _uiState.update { it.copy(statusMessage = "请先开启「无障碍服务」，才能使用框选导航。") }
            return false
        }
        return svc.toggleBoxNavMode()
    }

    fun toggleHudFromUi(): Boolean {
        val svc = RemoteAccessibilityService.instance
        if (svc == null) {
            _uiState.update { it.copy(statusMessage = "请先开启「无障碍服务」，才能显示按键速查浮层。") }
            return false
        }
        return triggerHudToggle()
    }

    private fun triggerHudToggle(): Boolean {
        val svc = RemoteAccessibilityService.instance ?: return false
        val st = _uiState.value
        val remote = st.activeRemote ?: return false
        val layer = activeLayerForForeground(st)

        fun formatSlotSummary(single: AndroidActionSpec, dbl: AndroidActionSpec, lng: AndroidActionSpec): String {
            if (single.action == AndroidKeyAction.HOLD_POINT) {
                val tag = if (single.sendEnter) "点按开关" else "按住"
                return "$tag·${single.paramLabel.ifBlank { "豆包语音" }}"
            }
            val parts = mutableListOf<String>()
            if (single.isAssigned) parts.add("单:${single.summaryText()}")
            if (dbl.isAssigned) parts.add("双:${dbl.summaryText()}")
            if (lng.isAssigned) parts.add("长:${lng.summaryText()}")
            return parts.joinToString("  ")
        }

        fun conciseCalloutLabel(spec: AndroidActionSpec): String = when (spec.action) {
            AndroidKeyAction.LAUNCH_APP -> spec.paramLabel.ifBlank { "应用" }
            AndroidKeyAction.OPEN_FILE -> spec.paramLabel.ifBlank { "文件" }
            AndroidKeyAction.OPEN_URL -> "网页"
            AndroidKeyAction.TAP_POINT -> spec.paramLabel.ifBlank { "定点" }
            AndroidKeyAction.CLICK_UI_ELEMENT -> spec.paramLabel.ifBlank { "点按钮" }
            AndroidKeyAction.HOLD_POINT -> spec.paramLabel.ifBlank { "豆包语音" }
            AndroidKeyAction.BOX_NAV_TOGGLE -> "框选导航"
            AndroidKeyAction.MACRO -> {
                val steps = AndroidKeyCatalog.deserializeMacroSteps(spec.param)
                if (steps.isNotEmpty()) steps.joinToString("+") { it.action.shortLabel } else "动作链"
            }
            AndroidKeyAction.CURSOR_TOGGLE -> "虚拟鼠标"
            AndroidKeyAction.HUD_TOGGLE -> "速查浮层"
            else -> spec.action.shortLabel
        }

        val photoCallouts = mutableListOf<RemoteAccessibilityService.Companion.HudPhotoCallout>()
        val appRows = mutableListOf<RemoteAccessibilityService.Companion.HudRow>()
        val globalRows = mutableListOf<RemoteAccessibilityService.Companion.HudRow>()

        remote.bindings.forEach { kb ->
            val ov = layer?.overrides?.get(kb.id)
            val effSingle = ov?.single ?: kb.single
            val effDouble = ov?.doubleTap ?: kb.doubleTap
            val effLong = ov?.longPress ?: kb.longPress
            val hasAppOverride = ov != null && !ov.isEmpty

            // Build concise photo callout lines (1-3 short lines per pin, zero button-name jargon!)
            if (kb.posX != null && kb.posY != null) {
                val lines = mutableListOf<String>()
                if (effSingle.action == AndroidKeyAction.HOLD_POINT) {
                    val prefix = if (effSingle.sendEnter) "按/停 " else "按住 "
                    lines.add(prefix + conciseCalloutLabel(effSingle))
                } else {
                    if (effSingle.isAssigned) lines.add("单 ${conciseCalloutLabel(effSingle)}")
                    if (effDouble.isAssigned) lines.add("双 ${conciseCalloutLabel(effDouble)}")
                    if (effLong.isAssigned) lines.add("长 ${conciseCalloutLabel(effLong)}")
                }
                if (lines.isNotEmpty()) {
                    photoCallouts.add(
                        RemoteAccessibilityService.Companion.HudPhotoCallout(
                            posX = kb.posX,
                            posY = kb.posY,
                            lines = lines,
                            isAppLayer = hasAppOverride,
                        )
                    )
                }
            }

            if (hasAppOverride && ov != null) {
                val ovSummary = formatSlotSummary(
                    ov.single ?: AndroidActionSpec(),
                    ov.doubleTap ?: AndroidActionSpec(),
                    ov.longPress ?: AndroidActionSpec(),
                )
                if (ovSummary.isNotBlank()) {
                    appRows.add(
                        RemoteAccessibilityService.Companion.HudRow(
                            keyName = kb.keyName,
                            summary = ovSummary,
                            isAppLayer = true,
                        )
                    )
                }
                val inheritedSingle = if (ov.single == null) kb.single else AndroidActionSpec()
                val inheritedDouble = if (ov.doubleTap == null) kb.doubleTap else AndroidActionSpec()
                val inheritedLong = if (ov.longPress == null) kb.longPress else AndroidActionSpec()
                val inheritedSummary = formatSlotSummary(inheritedSingle, inheritedDouble, inheritedLong)
                if (inheritedSummary.isNotBlank()) {
                    globalRows.add(
                        RemoteAccessibilityService.Companion.HudRow(
                            keyName = kb.keyName,
                            summary = inheritedSummary,
                            isAppLayer = false,
                        )
                    )
                }
            } else {
                val gSummary = formatSlotSummary(effSingle, effDouble, effLong)
                if (gSummary.isNotBlank()) {
                    globalRows.add(
                        RemoteAccessibilityService.Companion.HudRow(
                            keyName = kb.keyName,
                            summary = gSummary,
                            isAppLayer = false,
                        )
                    )
                }
            }
        }

        return svc.toggleHudOverlay(
            remoteName = remote.name,
            activeLayerName = layer?.appName,
            photoPath = remote.photoPath,
            photoCallouts = photoCallouts,
            appRows = appRows,
            globalRows = globalRows,
        )
    }

    fun setLearningMode(enabled: Boolean) {
        _uiState.update {
            it.copy(
                learningMode = enabled,
                learnedKeyCode = null,
                learnedScanCode = 0,
                learnedTrigger = null,
                statusMessage = if (enabled) "录键中：请按一下遥控器上想自定义的按键…" else "已退出录键模式。",
            )
        }
        syncAccessibilityIntercept()
    }

    fun upsertBinding(binding: AndroidKeyBinding) {
        val currentRemotes = _uiState.value.remotes
        val active = _uiState.value.activeRemote ?: createRemote("我的遥控器", photoPath = null, startPhotoLearning = false)
        val updatedBindings = active.bindings.filterNot {
            it.id == binding.id || it.matchesKey(binding.keyCode, binding.scanCode, binding.trigger)
        } + binding
        val baseRemotes = if (currentRemotes.any { it.id == active.id }) currentRemotes else _uiState.value.remotes
        val updatedRemotes = baseRemotes.map {
            if (it.id == active.id) it.copy(bindings = updatedBindings) else it
        }
        persistRemotes(updatedRemotes, active.id)
        _uiState.update {
            it.copy(
                learningMode = false,
                learnedKeyCode = null,
                learnedScanCode = 0,
                learnedTrigger = null,
                statusMessage = "已保存「${binding.keyName}」的动作设置。",
            )
        }
        syncAccessibilityIntercept()
    }

    fun removeBinding(binding: AndroidKeyBinding) {
        val active = _uiState.value.activeRemote ?: return
        val updatedBindings = active.bindings.filterNot {
            it.id == binding.id || (it.trigger == binding.trigger && it.keyCode == binding.keyCode)
        }
        val updatedRemotes = _uiState.value.remotes.map {
            if (it.id == active.id) it.copy(bindings = updatedBindings) else it
        }
        persistRemotes(updatedRemotes, active.id)
        _uiState.update {
            it.copy(
                statusMessage = "已移除「${binding.keyName}」。",
            )
        }
        syncAccessibilityIntercept()
    }

    fun scanAndConnectUsbOtg() {
        val mgr = usbManager ?: run {
            _uiState.update { it.copy(statusMessage = "当前设备不支持 USB OTG 主机模式。") }
            return
        }
        val list = mgr.deviceList.values
        val target = list.firstOrNull {
            it.vendorId == UsbOtgBridge.VENDOR_0416 && it.productId == UsbOtgBridge.PRODUCT_0602
        } ?: list.firstOrNull { d ->
            (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_HID }
        }
        if (target == null) {
            _uiState.update { it.copy(statusMessage = "未检测到 USB OTG 遥控器接收器，请检查转接头。") }
            return
        }
        if (!mgr.hasPermission(target)) {
            val pi = PendingIntent.getBroadcast(
                context.applicationContext,
                0,
                Intent(usbPermissionAction).setPackage(context.packageName),
                PendingIntent.FLAG_MUTABLE,
            )
            mgr.requestPermission(target, pi)
            _uiState.update { it.copy(statusMessage = "请在系统弹窗中允许访问 USB 遥控器接收器…") }
        } else {
            usbBridge?.attach(target)
        }
    }

    fun toggleRootEnhancedMode(enable: Boolean) {
        if (!enable) {
            RootEvdevBridge.stop()
            _uiState.update { it.copy(rootRunning = false, statusMessage = "已关闭 Root 增强模式。") }
            return
        }
        scope.launch {
            val hasRoot = RootEvdevBridge.isRootAvailable()
            if (!hasRoot) {
                _uiState.update {
                    it.copy(
                        rootAvailable = false,
                        rootRunning = false,
                        statusMessage = "未检测到 Root 权限，将继续使用非 Root 模式。",
                    )
                }
                return@launch
            }
            val started = RootEvdevBridge.start(
                context = context.applicationContext,
                onKey = { trigger, down, _, _ ->
                    if (down) handleCoreOutput(CoreFrameOutput(keys = listOf(KeyEdge(trigger, true))))
                },
                onDevices = { devs ->
                    devs.firstOrNull()?.let { d ->
                        RootEvdevBridge.watch(d.vendor, d.product, grab = true)
                    }
                },
                onError = { msg ->
                    _uiState.update { it.copy(statusMessage = "Root 增强提示：$msg") }
                },
            )
            _uiState.update {
                it.copy(
                    rootAvailable = true,
                    rootRunning = started,
                    statusMessage = if (started) "已启用 Root 内核级全键抓取与硬件注入。" else it.statusMessage,
                )
            }
        }
    }

    private fun cancelVoiceWatchdog(): Long = synchronized(voiceTimerLock) {
        voiceWatchdogJob?.cancel()
        voiceWatchdogJob = null
        voiceSessionSeq += 1L
        voiceSessionSeq
    }

    private fun armVoiceWatchdog() {
        val seq = cancelVoiceWatchdog()
        val job = scope.launch {
            delay(maxVoiceDurationMs)
            val stillCurrent = synchronized(voiceTimerLock) { voiceSessionSeq == seq }
            if (!stillCurrent) return@launch
            // Enforce strict 60-second monotonic deadline even on pure silence (R9-10)!
            val stopOut = core.stopVoiceCapture()
            for (cmd in stopOut.outboundCommands) {
                bleBridge.sendAtvCommand(cmd)
            }
            val captured = voiceCapture.takeAndReset()
            finalizeCapturedAudio(captured, autoStoppedByLimit = true)
        }
        synchronized(voiceTimerLock) {
            if (voiceSessionSeq == seq) {
                voiceWatchdogJob = job
            } else {
                job.cancel()
            }
        }
    }

    private fun resetLiveCaptureAndCore() {
        cancelVoiceWatchdog()
        voiceCapture.reset()
        core.resetSession()
        RemoteAccessibilityService.interceptEnabled = false
        _uiState.update { it.copy(recordingActive = false) }
    }

    private fun handleBlePermissionDenied() {
        cancelVoiceWatchdog()
        RemoteAccessibilityService.interceptEnabled = false
        RemoteAccessibilityService.activeRemoteName = ""
        _uiState.update {
            it.copy(
                bleConnected = false,
                keyReady = false,
                voiceReady = false,
                recordingActive = false,
                statusMessage = "系统拒绝了蓝牙访问权限，请在系统设置中允许蓝牙权限后重试。",
            )
        }
    }

    fun hasBluetoothConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH,
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    @SuppressLint("MissingPermission")
    fun refreshBondedDevices() {
        if (!hasBluetoothConnectPermission()) {
            _uiState.update {
                it.copy(
                    bondedDevices = emptyList(),
                    statusMessage = "请先授予蓝牙连接权限后再连接蓝牙遥控器。",
                )
            }
            return
        }
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = manager?.adapter
        try {
            if (adapter == null || !adapter.isEnabled) {
                _uiState.update {
                    it.copy(
                        bondedDevices = emptyList(),
                        statusMessage = "请先开启手机蓝牙并配对遥控器。",
                    )
                }
                return
            }
            val rawSet = adapter.bondedDevices ?: emptySet()
            val items = rawSet.map { dev ->
                val name = dev.name?.takeIf(String::isNotBlank) ?: dev.address
                val major = runCatching { dev.bluetoothClass?.majorDeviceClass }.getOrNull()
                val lower = name.lowercase()
                val nameLooksRemote = lower.contains("remote") || lower.contains("rc") ||
                    lower.contains("tv") || lower.contains("hid") || lower.contains("control") ||
                    lower.contains("遥控") || lower.contains("keyboard") || lower.contains("mouse")
                val isAudioOrWearable = major == BluetoothClass.Device.Major.AUDIO_VIDEO ||
                    major == BluetoothClass.Device.Major.WEARABLE ||
                    major == BluetoothClass.Device.Major.PHONE ||
                    major == BluetoothClass.Device.Major.HEALTH
                val isLikely = nameLooksRemote ||
                    major == BluetoothClass.Device.Major.PERIPHERAL ||
                    (!isAudioOrWearable && major == BluetoothClass.Device.Major.UNCATEGORIZED)
                val hint = when {
                    isLikely -> "遥控器 / 输入设备"
                    major == BluetoothClass.Device.Major.AUDIO_VIDEO -> "音频设备"
                    major == BluetoothClass.Device.Major.WEARABLE -> "穿戴设备"
                    major == BluetoothClass.Device.Major.COMPUTER -> "电脑"
                    else -> "蓝牙设备"
                }
                BondedBtItem(
                    address = dev.address,
                    name = name,
                    isLikelyRemote = isLikely,
                    categoryHint = hint,
                )
            }.sortedWith(compareByDescending<BondedBtItem> { it.isLikelyRemote }.thenBy { it.name })
            val devices = items.map { it.address to it.name }
            refreshUsbDetection()
            _uiState.update {
                it.copy(
                    bondedDevices = devices,
                    bondedBtItems = items,
                    statusMessage = if (devices.isEmpty()) {
                        "系统蓝牙中暂无已配对设备，请先在系统蓝牙中配对遥控器。"
                    } else {
                        "已找到 ${devices.size} 个已配对蓝牙设备。"
                    },
                )
            }
        } catch (_: SecurityException) {
            _uiState.update {
                it.copy(
                    bondedDevices = emptyList(),
                    statusMessage = "系统拒绝了蓝牙访问权限，请在系统设置中开启蓝牙权限后重试。",
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun connectByAddress(address: String) {
        if (!hasBluetoothConnectPermission()) {
            _uiState.update { it.copy(statusMessage = "缺少蓝牙连接权限，请先允许蓝牙权限。") }
            return
        }
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter ?: return
        try {
            val device: BluetoothDevice = adapter.getRemoteDevice(address)
            val label = device.name?.takeIf(String::isNotBlank) ?: address
            RemoteAccessibilityService.activeRemoteName = label
            _uiState.update {
                it.copy(
                    connectedDeviceName = label,
                    statusMessage = "正在连接「$label」…",
                )
            }
            if (!bleBridge.connect(device)) {
                RemoteAccessibilityService.activeRemoteName = ""
                _uiState.update {
                    it.copy(
                        bleConnected = false,
                        keyReady = false,
                        voiceReady = false,
                        recordingActive = false,
                        statusMessage = "无法发起蓝牙连接「$label」，请确认遥控器已唤醒并在范围内后重试。",
                    )
                }
            }
        } catch (_: IllegalArgumentException) {
            _uiState.update { it.copy(statusMessage = "蓝牙设备地址无效，请刷新列表后重试。") }
        } catch (_: SecurityException) {
            _uiState.update {
                it.copy(statusMessage = "系统拒绝了蓝牙连接权限，请在系统设置中允许蓝牙权限后重试。")
            }
        }
    }

    fun disconnect() {
        cancelVoiceWatchdog()
        RemoteAccessibilityService.activeRemoteName = ""
        bleBridge.disconnect()
        _uiState.update {
            it.copy(
                bleConnected = false,
                keyReady = it.remappingEnabled && it.accessibilityEnabled,
                voiceReady = false,
                recordingActive = false,
                connectedDeviceName = "",
                statusMessage = "已断开遥控器语音直连。",
            )
        }
        syncAccessibilityIntercept()
    }

    fun setUseRemoteMic(enabled: Boolean) {
        val out = core.setUseRemoteMic(enabled)
        if (!enabled) {
            cancelVoiceWatchdog()
            voiceCapture.reset()
            // Forward `MIC_CLOSE` to the active BLE peer when disabling remote mic mid-session (R9-10)!
            for (cmd in out.outboundCommands) {
                bleBridge.sendAtvCommand(cmd)
            }
        }
        _uiState.update {
            it.copy(
                useRemoteMic = enabled,
                recordingActive = if (!enabled) false else it.recordingActive,
            )
        }
        if (enabled && !_uiState.value.bleConnected) {
            refreshBondedDevices()
        }
    }

    /**
     * Atomically persist ASR config (encrypting API key BEFORE updating any field) and acknowledge
     * success ONLY after persistence succeeds (R9-11)!
     */
    fun updateAsrConfig(apiBaseUrl: String, apiKey: String, model: String): Boolean {
        val next = AsrConfig(
            apiBaseUrl = apiBaseUrl.trim(),
            apiKey = apiKey.trim(),
            model = model.trim().ifEmpty { "whisper-1" },
        )
        val saveRes = runCatching { activeConfigStore.save(next) }.fold(
            onSuccess = { it },
            onFailure = { Result.failure(it) },
        )
        return saveRes.fold(
            onSuccess = {
                synchronized(asrLock) {
                    asrConfig = next
                }
                _uiState.update {
                    it.copy(
                        asrApiBaseUrl = next.apiBaseUrl,
                        asrApiKey = next.apiKey,
                        asrModel = next.model,
                        statusMessage = "已保存语音转写接口配置。",
                    )
                }
                true
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(
                        statusMessage = "保存语音转写接口配置失败：${err.message ?: "存储不可用"}",
                    )
                }
                false
            },
        )
    }

    private fun handleBleState(connected: Boolean, bleKeyReady: Boolean, voiceReady: Boolean) {
        if (!connected) {
            cancelVoiceWatchdog()
        }
        val accessibilityActive = RemoteAccessibilityService.instance != null
        val effectiveKeyReady = (connected && bleKeyReady) || (_uiState.value.remappingEnabled && accessibilityActive)
        _uiState.update { prev ->
            val msg = when {
                connected && voiceReady && effectiveKeyReady ->
                    "已连接「${prev.connectedDeviceName}」，按键与语音通道均已就绪。"
                connected && voiceReady ->
                    "已连接「${prev.connectedDeviceName}」，遥控器语音通道已就绪。"
                connected && bleKeyReady ->
                    "已连接「${prev.connectedDeviceName}」，蓝牙按键通道已就绪。"
                connected && accessibilityActive ->
                    "已连接「${prev.connectedDeviceName}」，已通过无障碍接管遥控器按键。"
                connected ->
                    "已连接「${prev.connectedDeviceName}」，开启上方「按键接管权限」即可自定义按键。"
                else -> "遥控器直连已断开。"
            }
            prev.copy(
                bleConnected = connected,
                keyReady = effectiveKeyReady,
                voiceReady = voiceReady,
                recordingActive = if (!connected) false else prev.recordingActive,
                statusMessage = msg,
            )
        }
        syncAccessibilityIntercept()
    }

    private fun executeSingleActionPrimitive(spec: AndroidActionSpec) {
        val svc = RemoteAccessibilityService.instance
        val ctx = context.applicationContext
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        when (spec.action) {
            AndroidKeyAction.NONE, AndroidKeyAction.PASSTHROUGH, AndroidKeyAction.VOICE_HOLD, AndroidKeyAction.HOLD_POINT -> Unit
            AndroidKeyAction.SCROLL_UP -> svc?.performScroll(up = true)
            AndroidKeyAction.SCROLL_DOWN -> svc?.performScroll(up = false)
            AndroidKeyAction.SWIPE_LEFT -> svc?.performSwipeHorizontal(toLeft = true)
            AndroidKeyAction.SWIPE_RIGHT -> svc?.performSwipeHorizontal(toLeft = false)
            AndroidKeyAction.DOUBLE_TAP_LIKE -> svc?.performDoubleTapCenter()
            AndroidKeyAction.TAP_CENTER -> svc?.performTapCenter()
            AndroidKeyAction.TAP_POINT -> {
                val parts = spec.param.split(",")
                val nx = parts.getOrNull(0)?.trim()?.toFloatOrNull() ?: 0.5f
                val ny = parts.getOrNull(1)?.trim()?.toFloatOrNull() ?: 0.5f
                svc?.performTapNormalized(nx, ny)
            }
            AndroidKeyAction.CLICK_UI_ELEMENT -> {
                svc?.performClickUiElement(spec.param)
            }
            AndroidKeyAction.BOX_NAV_TOGGLE -> {
                svc?.toggleBoxNavMode()
            }
            AndroidKeyAction.CURSOR_TOGGLE -> {
                svc?.toggleCursorMode()
            }
            AndroidKeyAction.BACK -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            AndroidKeyAction.HOME -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            AndroidKeyAction.RECENTS -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
            AndroidKeyAction.NOTIFICATIONS -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            AndroidKeyAction.QUICK_SETTINGS -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
            AndroidKeyAction.SCREENSHOT -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
                }
            }
            AndroidKeyAction.LOCK_SCREEN -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
                }
            }
            AndroidKeyAction.HUD_TOGGLE -> {
                triggerHudToggle()
            }
            AndroidKeyAction.VOLUME_UP ->
                am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            AndroidKeyAction.VOLUME_DOWN ->
                am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            AndroidKeyAction.MUTE ->
                am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
            AndroidKeyAction.PLAY_PAUSE -> {
                am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
                am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
            }
            AndroidKeyAction.NEXT_TRACK -> {
                am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT))
                am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_NEXT))
            }
            AndroidKeyAction.PREVIOUS_TRACK -> {
                am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS))
                am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS))
            }
            AndroidKeyAction.NINE_KEY_TOGGLE -> {
                svc?.toggleNineKeyMode()
            }
            AndroidKeyAction.TYPE_TEXT -> {
                if (spec.param.isNotBlank()) {
                    val committed = svc?.commitTextToFocusedInput(spec.param, sendEnter = spec.sendEnter) == true
                    if (!committed) {
                        RemoteImeService.commitDirectText(spec.param, sendEnter = spec.sendEnter)
                    }
                }
            }
            AndroidKeyAction.LAUNCH_APP -> {
                if (spec.param.isNotBlank()) {
                    val launchCtx: Context = svc ?: ctx
                    runCatching {
                        ctx.packageManager.getLaunchIntentForPackage(spec.param.trim())?.let { intent ->
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                            launchCtx.startActivity(intent)
                        }
                    }
                }
            }
            AndroidKeyAction.OPEN_FILE -> {
                if (spec.param.isNotBlank()) {
                    val launchCtx: Context = svc ?: ctx
                    runCatching {
                        val uri = Uri.parse(spec.param.trim())
                        val mime = ctx.contentResolver.getType(uri) ?: "*/*"
                        val intent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, mime)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        launchCtx.startActivity(intent)
                    }
                }
            }
            AndroidKeyAction.OPEN_URL -> {
                if (spec.param.isNotBlank()) {
                    val launchCtx: Context = svc ?: ctx
                    runCatching {
                        val raw = spec.param.trim()
                        val full = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "https://$raw"
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(full)).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        launchCtx.startActivity(intent)
                    }
                }
            }
            AndroidKeyAction.MACRO -> {
                val steps = AndroidKeyCatalog.deserializeMacroSteps(spec.param)
                if (steps.isNotEmpty()) {
                    scope.launch(Dispatchers.Main) {
                        for ((idx, step) in steps.withIndex()) {
                            executeSingleActionPrimitive(AndroidActionSpec(action = step.action, param = step.param))
                            if (idx < steps.lastIndex && step.delayMs > 0) {
                                delay(step.delayMs.toLong())
                            }
                        }
                    }
                }
            }
        }
    }

    private fun startToggleHoldPoint(binding: AndroidKeyBinding, spec: AndroidActionSpec) {
        val parts = spec.param.split(",")
        val nx = parts.getOrNull(0)?.trim()?.toFloatOrNull() ?: 0.50f
        val ny = parts.getOrNull(1)?.trim()?.toFloatOrNull() ?: 0.92f
        RemoteAccessibilityService.instance?.startHoldPoint(nx, ny)
        _uiState.update {
            it.copy(
                keyReady = true,
                lastKeyAction = "已锁定按住 ${spec.paramLabel.ifBlank { spec.param }}",
                lastTriggeredKeyCode = binding.keyCode,
                lastTriggeredScanCode = binding.scanCode,
                lastTriggeredTrigger = binding.trigger,
                lastTriggeredAtMs = System.currentTimeMillis(),
                statusMessage = "已开始按住屏幕指定位置，再按一次键即可松手…",
            )
        }
    }

    private fun fireResolvedSpec(binding: AndroidKeyBinding, slot: AndroidGestureSlot, spec: AndroidActionSpec) {
        if (!spec.isAssigned) return
        if (spec.action == AndroidKeyAction.HOLD_POINT && spec.sendEnter) {
            startToggleHoldPoint(binding, spec)
            return
        }
        executeSingleActionPrimitive(spec)
        val slotPrefix = if (slot == AndroidGestureSlot.SINGLE) "" else "${slot.label}·"
        val summary = "${slotPrefix}${binding.keyName} → ${spec.summaryText()}"
        _uiState.update {
            it.copy(
                keyReady = true,
                lastKeyAction = summary,
                lastTriggeredKeyCode = binding.keyCode,
                lastTriggeredScanCode = binding.scanCode,
                lastTriggeredTrigger = binding.trigger,
                lastTriggeredAtMs = System.currentTimeMillis(),
                statusMessage = "已触发：$summary",
            )
        }
    }

    private fun handleGestureEdge(binding: AndroidKeyBinding, down: Boolean) {
        val st = _uiState.value
        val singleSpec = resolveEffectiveSpec(st, binding, AndroidGestureSlot.SINGLE)
        val doubleSpec = resolveEffectiveSpec(st, binding, AndroidGestureSlot.DOUBLE)
        val longSpec = resolveEffectiveSpec(st, binding, AndroidGestureSlot.LONG_PRESS)
        val id = binding.id

        // Dedicated hold-to-talk voice key
        if (singleSpec.action == AndroidKeyAction.VOICE_HOLD) {
            if (down) {
                voiceCapture.reset()
                armVoiceWatchdog()
                _uiState.update { it.copy(recordingActive = true, statusMessage = "正在按住语音键收音…") }
            } else {
                cancelVoiceWatchdog()
                val captured = voiceCapture.takeAndReset()
                finalizeCapturedAudio(captured, autoStoppedByLimit = false)
            }
            return
        }

        // Dedicated hold-point touch gesture (e.g., hold Doubao 9-key spacebar to dictate!)
        // Supports BOTH real hold-and-release (`sendEnter == false`) AND toggle-hold (`sendEnter == true`,
        // press once to hold, press again to release — essential for pulse-only keys like Input #426!).
        if (singleSpec.action == AndroidKeyAction.HOLD_POINT) {
            val svc = RemoteAccessibilityService.instance
            val toggleMode = singleSpec.sendEnter
            if (toggleMode) {
                // While holding, any press releases at once and its key-up is swallowed.
                if (svc?.isHoldingPoint() == true) {
                    if (down) {
                        svc.stopHoldPoint()
                        synchronized(gestureLock) { holdReleaseSwallowUp.add(id) }
                        _uiState.update { it.copy(statusMessage = "已松开屏幕按住手势。") }
                    } else {
                        synchronized(gestureLock) { holdReleaseSwallowUp.remove(id) }
                    }
                    return
                }
                if (!down && synchronized(gestureLock) { holdReleaseSwallowUp.remove(id) }) return
                // Without inherited double/long actions start immediately; otherwise fall through to the
                // normal single/double/long detection and let the SINGLE slot start the hold.
                if (!doubleSpec.isAssigned && !longSpec.isAssigned) {
                    if (down) startToggleHoldPoint(binding, singleSpec)
                    return
                }
            } else {
                if (down) {
                    val parts = singleSpec.param.split(",")
                    val nx = parts.getOrNull(0)?.trim()?.toFloatOrNull() ?: 0.50f
                    val ny = parts.getOrNull(1)?.trim()?.toFloatOrNull() ?: 0.92f
                    svc?.startHoldPoint(nx, ny)
                    _uiState.update {
                        it.copy(
                            keyReady = true,
                            lastKeyAction = "按住 ${singleSpec.paramLabel.ifBlank { singleSpec.param }}",
                            lastTriggeredKeyCode = binding.keyCode,
                            lastTriggeredScanCode = binding.scanCode,
                            lastTriggeredTrigger = binding.trigger,
                            lastTriggeredAtMs = System.currentTimeMillis(),
                            statusMessage = "正在按住屏幕指定位置，松开遥控器键自动抬手…",
                        )
                    }
                } else {
                    svc?.stopHoldPoint()
                    _uiState.update { it.copy(statusMessage = "已松开屏幕按住手势。") }
                }
                return
            }
        }

        if (down) {
            val isSecondTap: Boolean
            synchronized(gestureLock) {
                isSecondTap = awaitingSecondTap.remove(id)
                pendingSingleJobs.remove(id)?.cancel()
                pendingLongJobs.remove(id)?.cancel()
                longPressFired.remove(id)
                doubleTapFired.remove(id)
                if (isSecondTap && doubleSpec.isAssigned) {
                    doubleTapFired.add(id)
                }
            }
            if (isSecondTap && doubleSpec.isAssigned) {
                fireResolvedSpec(binding, AndroidGestureSlot.DOUBLE, doubleSpec)
                return
            }
            if (longSpec.isAssigned) {
                val job = scope.launch {
                    delay(450L)
                    synchronized(gestureLock) {
                        longPressFired.add(id)
                        pendingLongJobs.remove(id)
                    }
                    fireResolvedSpec(binding, AndroidGestureSlot.LONG_PRESS, longSpec)
                }
                synchronized(gestureLock) { pendingLongJobs[id] = job }
            }
        } else {
            val wasLong: Boolean
            val wasDouble: Boolean
            synchronized(gestureLock) {
                pendingLongJobs.remove(id)?.cancel()
                wasLong = longPressFired.remove(id)
                wasDouble = doubleTapFired.remove(id)
            }
            if (wasLong || wasDouble) return
            if (!doubleSpec.isAssigned) {
                // Zero-latency immediate fire when no double-tap action is configured!
                if (singleSpec.isAssigned && singleSpec.action != AndroidKeyAction.PASSTHROUGH) {
                    fireResolvedSpec(binding, AndroidGestureSlot.SINGLE, singleSpec)
                } else {
                    // Still highlight the learned key on the photo even when no action is assigned yet!
                    _uiState.update {
                        it.copy(
                            keyReady = true,
                            lastKeyAction = "${binding.keyName}（已拦截，点照片圆点可设动作）",
                            lastTriggeredKeyCode = binding.keyCode,
                            lastTriggeredScanCode = binding.scanCode,
                            lastTriggeredTrigger = binding.trigger,
                            lastTriggeredAtMs = System.currentTimeMillis(),
                        )
                    }
                }
            } else {
                synchronized(gestureLock) { awaitingSecondTap.add(id) }
                val job = scope.launch {
                    delay(260L)
                    val stillWaiting = synchronized(gestureLock) {
                        pendingSingleJobs.remove(id)
                        awaitingSecondTap.remove(id)
                    }
                    if (stillWaiting && singleSpec.isAssigned) {
                        fireResolvedSpec(binding, AndroidGestureSlot.SINGLE, singleSpec)
                    }
                }
                synchronized(gestureLock) { pendingSingleJobs[id] = job }
            }
        }
    }

    private fun handleAccessibilityKey(keyCode: Int, scanCode: Int, down: Boolean): Boolean {
        val st = _uiState.value
        val trig = AndroidKeyCatalog.makeTrigger(keyCode, scanCode)
        val binding = st.bindings.firstOrNull {
            it.matchesKey(keyCode, scanCode, trig) && shouldSuppressBinding(st, it)
        } ?: return false
        handleGestureEdge(binding, down)
        return true
    }

    private fun handleBleHidKeys(keys: List<KeyEdge>) {
        val svc = RemoteAccessibilityService.instance
        for (edge in keys) {
            val st = _uiState.value
            if (st.probeMode || st.learningMode || st.photoLearningMode) {
                if (edge.down) {
                    handleLearnedPhysicalKey(keyCode = 0, scanCode = 0, trigger = edge.trigger)
                }
                continue
            }
            val cursorKc = hidTriggerToCursorKeyCode(edge.trigger)
            if (cursorKc == KeyEvent.KEYCODE_BACK && svc?.isHudVisible() == true) {
                if (edge.down) svc.hideHudOverlay()
                continue
            }
            val nineKc = hidTriggerToNineKeyKeyCode(edge.trigger)
            if (nineKc != 0 && svc != null && svc.handleSyntheticNineKey(nineKc, edge.down)) {
                continue
            }
            if (cursorKc != 0 && svc != null && svc.handleSyntheticBoxNavKey(cursorKc, edge.down)) {
                continue
            }
            if (cursorKc != 0 && svc != null && svc.handleSyntheticCursorKey(cursorKc, edge.down)) {
                continue
            }
            val binding = st.bindings.firstOrNull { it.trigger == edge.trigger }
            if (binding != null && shouldSuppressBinding(st, binding)) {
                handleGestureEdge(binding, edge.down)
            } else if (edge.down) {
                val name = AndroidKeyCatalog.friendlyKeyName(0, 0, edge.trigger)
                _uiState.update {
                    it.copy(
                        keyReady = true,
                        lastKeyAction = "未录入按键：$name",
                        statusMessage = "收到按键「$name」（可在照片学键模式中录入）",
                    )
                }
            }
        }
    }

    /** Debug-only entry point for automated ADB end-to-end verification (never exposed in release). */
    fun injectSyntheticHidEdge(trigger: String, down: Boolean) {
        if ((context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) return
        handleCoreOutput(CoreFrameOutput(keys = listOf(KeyEdge(trigger, down))))
    }

    /** Debug-only entry point to trigger a named action directly during automated ADB testing. */
    fun triggerActionForDebug(actionId: String) {
        if ((context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) return
        val act = AndroidKeyAction.fromId(actionId)
        if (act != AndroidKeyAction.NONE) {
            executeSingleActionPrimitive(AndroidActionSpec(action = act))
        }
    }

    private fun handleCoreOutput(output: CoreFrameOutput) {
        if (output.keys.isNotEmpty()) {
            handleBleHidKeys(output.keys)
        }
        if (output.voiceEdge == true) {
            voiceCapture.reset()
            armVoiceWatchdog()
            _uiState.update { it.copy(recordingActive = true, statusMessage = "正在接收遥控器语音…") }
        }
        var hitCap = false
        if (output.pcm16k.isNotEmpty()) {
            hitCap = voiceCapture.append(output.pcm16k)
        }
        if (output.voiceEdge == false || hitCap) {
            cancelVoiceWatchdog()
            if (hitCap) {
                // Stop ONLY the audio stream at the 60s cap (preserving peer codec & frameSize, R8-15)
                // AND forward `MIC_CLOSE` to the active BLE peer (R9-10)!
                val stopOut = core.stopVoiceCapture()
                for (cmd in stopOut.outboundCommands) {
                    bleBridge.sendAtvCommand(cmd)
                }
            }
            val captured = voiceCapture.takeAndReset()
            finalizeCapturedAudio(captured, autoStoppedByLimit = hitCap)
        }
    }

    private fun finalizeCapturedAudio(captured: ByteArray, autoStoppedByLimit: Boolean) {
        if (captured.isEmpty()) {
            _uiState.update {
                it.copy(
                    recordingActive = false,
                    statusMessage = if (autoStoppedByLimit) {
                        "遥控器语音已超时（60 秒无有效音频），已自动停止录音。"
                    } else {
                        "未采集到有效语音，请按住遥控器语音键重试。"
                    },
                )
            }
            return
        }
        val prefix = if (autoStoppedByLimit) "已达单次 60 秒上限，" else ""
        _uiState.update {
            it.copy(
                recordingActive = false,
                statusMessage = "${prefix}遥控器语音采集结束，正在转写…",
            )
        }
        scope.launch {
            val res = activeAsrEngine.transcribePcm16k(captured)
            res.onSuccess { text ->
                val trimmed = text.trim()
                if (trimmed.isEmpty()) {
                    _uiState.update {
                        it.copy(statusMessage = "未识别到有效文字，请靠近遥控器重试。")
                    }
                } else {
                    val committed = RemoteImeService.commitDirectText(trimmed, sendEnter = false)
                    _uiState.update {
                        it.copy(
                            lastCommittedText = trimmed,
                            statusMessage = if (committed) {
                                "已通过输入法上屏：$trimmed"
                            } else {
                                "识别完成，但当前输入焦点未接受写入（请切换至 10RemoteHub 输入法并聚焦输入框）：$trimmed"
                            },
                        )
                    }
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(statusMessage = "语音转文字失败：${err.message ?: "未知错误"}")
                }
            }
        }
    }

    fun close() {
        cancelVoiceWatchdog()
        RemoteAccessibilityService.interceptEnabled = false
        RemoteAccessibilityService.learningMode = false
        RemoteAccessibilityService.activeRemoteName = ""
        RemoteAccessibilityService.onInterceptedKey = null
        RemoteAccessibilityService.onLearningKey = null
        RemoteAccessibilityService.onServiceStateChanged = null
        RemoteAccessibilityService.suppressedKeyCodes = emptySet()
        bleBridge.disconnect()
        usbBridge?.detach()
        RootEvdevBridge.stop()
        if (usbReceiverRegistered) {
            runCatching { context.applicationContext.unregisterReceiver(usbPermissionReceiver) }
            usbReceiverRegistered = false
        }
        scope.cancel()
    }
}
