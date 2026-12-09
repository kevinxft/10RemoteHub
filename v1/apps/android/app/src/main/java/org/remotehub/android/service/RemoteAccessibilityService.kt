package org.remotehub.android.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.animation.DecelerateInterpolator
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.remotehub.android.core.AndroidUiElementEngine
import org.remotehub.android.core.NavDirection
import org.remotehub.android.core.NineKeyComposition
import org.remotehub.android.core.NineKeyDictionary
import org.remotehub.android.core.NineKeyMode
import org.remotehub.android.core.UiBoxCandidate
import org.remotehub.android.core.UiElementSelector
import java.io.File

/**
 * Non-Root global key interceptor, original-key suppressor, foreground-app observer,
 * and gesture/system-action runner.
 *
 * Key identity tracks BOTH `keyCode` and hardware `scanCode` so vendor-specific remote keys
 * (e.g. YouTube / Netflix buttons mapped to `KEYCODE_UNKNOWN = 0` by Generic.kl) remain
 * 100% distinct and independently mappable!
 */
class RemoteAccessibilityService : AccessibilityService() {

    companion object {
        /** Length of each continuable segment while holding a point; bounds the release latency. */
        private const val HOLD_SEGMENT_MS = 200L

        data class HudRow(
            val keyName: String,
            val summary: String,
            val isAppLayer: Boolean,
        )

        /** Positioned callout item anchored to a button `(posX, posY)` on the remote photograph. */
        data class HudPhotoCallout(
            val posX: Float,
            val posY: Float,
            val lines: List<String>,
            val isAppLayer: Boolean,
        )

        /** Pure collision-free vertical stack layout for HUD callout pills (unit-testable). */
        internal fun layoutCalloutVerticalPositions(
            desiredCenters: List<Float>,
            heights: List<Float>,
            minY: Float,
            maxY: Float,
            gap: Float,
        ): List<Float> {
            val n = desiredCenters.size
            if (n == 0) return emptyList()
            val tops = FloatArray(n)
            for (i in 0 until n) {
                val h = heights[i]
                val wanted = (desiredCenters[i] - h / 2f).coerceIn(minY, (maxY - h).coerceAtLeast(minY))
                tops[i] = if (i == 0) wanted else maxOf(wanted, tops[i - 1] + heights[i - 1] + gap)
            }
            val overflow = (tops[n - 1] + heights[n - 1]) - maxY
            if (overflow > 0f) {
                tops[n - 1] -= overflow
                for (i in n - 2 downTo 0) {
                    val limit = tops[i + 1] - gap - heights[i]
                    if (tops[i] > limit) tops[i] = limit
                }
                if (tops[0] < minY) {
                    val shift = minY - tops[0]
                    for (i in 0 until n) tops[i] += shift
                }
            }
            return tops.toList()
        }

        internal fun isTransientOverlayPackage(pkg: String): Boolean {
            if (pkg.isBlank()) return true
            return pkg == "com.android.systemui" ||
                pkg == "android" ||
                pkg == "com.miui.screenshot" ||
                pkg == "com.miui.securitycenter" ||
                pkg == "com.lbe.security.miui" ||
                pkg == "com.xiaomi.aiasst.vision" ||
                pkg.contains("inputmethod") ||
                pkg.contains("ime")
        }

        @Volatile
        var instance: RemoteAccessibilityService? = null
            private set

        @Volatile
        var interceptEnabled: Boolean = false
            set(value) {
                field = value
                if (!value) {
                    instance?.clearAcceptedKeys()
                }
            }

        @Volatile
        var activeRemoteName: String = ""

        @Volatile
        var suppressedKeyCodes: Set<Int> = emptySet()

        /** Hardware scanCodes to suppress even when `keyCode == 0` (vendor keys like YouTube/Netflix). */
        @Volatile
        var suppressedScanCodes: Set<Int> = emptySet()

        /** Returns `true` ONLY when the key has an actual bound action and should be consumed. */
        @Volatile
        var onInterceptedKey: ((keyCode: Int, scanCode: Int, down: Boolean) -> Boolean)? = null

        /** When true, ANY external remote key press is captured for learning/probing without leaking to Android. */
        @Volatile
        var learningMode: Boolean = false

        @Volatile
        var onLearningKey: ((keyCode: Int, scanCode: Int, down: Boolean) -> Unit)? = null

        @Volatile
        var onServiceStateChanged: ((connected: Boolean) -> Unit)? = null

        /** Reports foreground app package name for automatic App Layer switching. */
        @Volatile
        var onForegroundPackageChanged: ((packageName: String) -> Unit)? = null

        @Volatile
        var currentForegroundPackage: String = ""
            private set

        @Volatile
        var cursorModeActive: Boolean = false
            private set

        /** Cursor movement speed multiplier: 0.65f (慢), 1.0f (标准), 1.45f (快). */
        @Volatile
        var cursorSpeedScale: Float = 1.0f

        @Volatile
        var onCursorModeChanged: ((active: Boolean) -> Unit)? = null

        @Volatile
        var boxNavModeActive: Boolean = false
            private set

        @Volatile
        var onBoxNavModeChanged: ((active: Boolean) -> Unit)? = null

        @Volatile
        var nineKeyActive: Boolean = false
            private set

        @Volatile
        var onNineKeyModeChanged: ((active: Boolean) -> Unit)? = null

        internal fun isNineKeyControlKey(keyCode: Int): Boolean = when (keyCode) {
            KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0,
            KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1,
            KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2,
            KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3,
            KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4,
            KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5,
            KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6,
            KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7,
            KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8,
            KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9,
            KeyEvent.KEYCODE_STAR,
            KeyEvent.KEYCODE_POUND,
            KeyEvent.KEYCODE_DEL,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BACK -> true
            else -> false
        }

        internal fun keyCodeToDigitChar(keyCode: Int): Char? = when (keyCode) {
            KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> '0'
            KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> '1'
            KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> '2'
            KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> '3'
            KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> '4'
            KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5 -> '5'
            KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6 -> '6'
            KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7 -> '7'
            KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8 -> '8'
            KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9 -> '9'
            else -> null
        }

        /** Pure text-splice helper used when committing into an EditText via `ACTION_SET_TEXT`. */
        internal fun spliceTextAtSelection(
            existing: String,
            selStart: Int,
            selEnd: Int,
            insert: String,
        ): Pair<String, Int> {
            return if (selStart in 0..existing.length && selEnd in selStart..existing.length) {
                val updated = existing.substring(0, selStart) + insert + existing.substring(selEnd)
                updated to (selStart + insert.length)
            } else {
                val updated = existing + insert
                updated to updated.length
            }
        }

        internal fun isCursorControlKey(keyCode: Int): Boolean = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BACK -> true
            else -> false
        }

        /** Smoothly accelerated per-frame cursor movement step (at ~60fps) based on hold duration. */
        internal fun computeCursorFrameStepPx(
            heldMs: Long,
            screenWidthPx: Int,
            speedScale: Float,
        ): Float {
            val baseW = screenWidthPx.coerceAtLeast(720).toFloat()
            val scale = speedScale.coerceIn(0.4f, 2.2f)
            val ramp = (heldMs.coerceAtLeast(0L).toFloat() / 650f).coerceIn(0f, 1f)
            // Smoothly accelerates from ~0.55% width/frame (~33% width/s) to ~2.1% width/frame (~125% width/s)
            val fracPerFrame = 0.0055f + (0.0155f * ramp * ramp)
            return baseW * fracPerFrame * scale
        }

        private val INTERNAL_KEYPAD_PATTERNS = listOf(
            "gpio", "pmic", "qpnp", "mtk-kpd", "sec_key", "sec_touchkey",
            "qwerty", "generic", "virtual", "built-in", "internal", "touchscreen", "power",
        )

        internal fun isVerifiedExternalRemote(
            apiLevel: Int,
            isExternal: Boolean,
            isVirtual: Boolean,
            deviceId: Int,
            deviceName: String?,
            connectedRemoteName: String,
        ): Boolean {
            if (deviceId <= 0 || isVirtual) return false
            if (apiLevel >= Build.VERSION_CODES.Q) {
                return isExternal
            }
            val clean = deviceName?.trim().orEmpty()
            if (clean.isEmpty()) return false
            val lower = clean.lowercase()
            if (INTERNAL_KEYPAD_PATTERNS.any { lower.contains(it) }) {
                return false
            }
            val expected = connectedRemoteName.trim()
            if (expected.isNotEmpty() && !expected.contains(":")) {
                return lower == expected.lowercase() || lower.contains(expected.lowercase())
            }
            return lower.contains("remote") || lower.contains("ble") || lower.contains("bt") || lower.contains("hid")
        }

        internal fun shouldInterceptKeyEvent(
            enabled: Boolean,
            isExternalDevice: Boolean,
            keyCode: Int,
            scanCode: Int = 0,
            boundKeys: Set<Int>,
            boundScanCodes: Set<Int> = emptySet(),
        ): Boolean {
            if (!enabled || !isExternalDevice) return false
            if (keyCode > 0 && keyCode in boundKeys) return true
            if (scanCode > 0 && scanCode in boundScanCodes) return true
            return false
        }
    }

    private val acceptedDownLock = Any()
    /** Stores `(keyCode.toLong() shl 32) or (scanCode.toLong() and 0xffffffffL)` for down-accepted keys. */
    private val acceptedDownKeys = HashSet<Long>()

    private val holdLock = Any()
    @Volatile
    private var holdActive: Boolean = false
    private var holdSessionId: Long = 0L
    private var holdStartedAtMs: Long = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pickerTargetView: View? = null
    private var pickerBarView: View? = null
    private var pickerTargetParams: WindowManager.LayoutParams? = null
    private var pickerCenterX: Float = 0f
    private var pickerCenterY: Float = 0f
    private var touchFeedbackView: View? = null

    // Virtual Mouse / Cursor Mode state
    private val cursorLock = Any()
    private val cursorHeldDirs = HashSet<Int>()
    private val cursorConsumedDownKeys = HashSet<Int>()
    private var cursorOverlayView: View? = null
    private var cursorOverlayParams: WindowManager.LayoutParams? = null
    private var cursorHintView: View? = null
    private var cursorX: Float = -1f
    private var cursorY: Float = -1f
    private var cursorMoveStartMs: Long = 0L
    private var cursorClickPulseUntilMs: Long = 0L
    private var cursorTickerRunning: Boolean = false

    // Universal Box-Navigation (TV-style spatial focus frame) & UI Element Picker state
    private val boxNavLock = Any()
    private val boxNavConsumedDownKeys = HashSet<Int>()
    private var boxNavOverlayView: View? = null
    private var boxNavHintView: TextView? = null
    private var boxNavCurrentBox: UiBoxCandidate? = null
    private var boxNavClickPulseUntilMs: Long = 0L
    private var boxNavLastContentRefreshMs: Long = 0L
    private var uiElementPickerCanvasView: View? = null
    private var uiElementPickerBarView: View? = null
    private var targetFlashOverlayView: View? = null

    // Floating Key Cheat-Sheet HUD Overlay state
    private val hudLock = Any()
    @Volatile
    private var hudVisible: Boolean = false
    private var hudConsumedBackDown: Boolean = false
    private var hudOverlayView: View? = null

    // Floating Nine-Key T9 Input Overlay state
    private val nineKeyLock = Any()
    private val nineKeyConsumedDownKeys = HashSet<Int>()
    private val nineKeyComposition = NineKeyComposition(
        dictionaryProvider = { NineKeyDictionary.getOrLoad(applicationContext) },
    )
    private var nineKeyOverlayView: View? = null
    private var nineKeyModeBadgeView: TextView? = null
    private var nineKeyDraftView: TextView? = null
    private var nineKeyNoticeView: TextView? = null
    private var nineKeyCandidateRow: LinearLayout? = null
    private var nineKeyPageBadgeView: TextView? = null
    private val nineKeyCellViews = HashMap<String, Pair<LinearLayout, Pair<TextView, TextView>>>()
    private val clearNineKeyHighlightRunnable = Runnable {
        synchronized(nineKeyLock) {
            nineKeyComposition.setHighlight("")
        }
        renderNineKeyOverlayInternal()
    }

    fun toggleHudOverlay(
        remoteName: String,
        activeLayerName: String?,
        photoPath: String?,
        photoCallouts: List<HudPhotoCallout>,
        appRows: List<HudRow>,
        globalRows: List<HudRow>,
    ): Boolean {
        return if (hudVisible) {
            hideHudOverlay()
            false
        } else {
            showHudOverlay(remoteName, activeLayerName, photoPath, photoCallouts, appRows, globalRows)
            true
        }
    }

    fun showHudOverlay(
        remoteName: String,
        activeLayerName: String?,
        photoPath: String?,
        photoCallouts: List<HudPhotoCallout>,
        appRows: List<HudRow>,
        globalRows: List<HudRow>,
    ) {
        hudVisible = true
        mainHandler.post {
            showHudOverlayInternal(remoteName, activeLayerName, photoPath, photoCallouts, appRows, globalRows)
        }
    }

    fun isHudVisible(): Boolean = hudVisible

    fun hideHudOverlay() {
        hudVisible = false
        mainHandler.post { hideHudOverlayInternal() }
    }

    private fun showHudOverlayInternal(
        remoteName: String,
        activeLayerName: String?,
        photoPath: String?,
        photoCallouts: List<HudPhotoCallout>,
        appRows: List<HudRow>,
        globalRows: List<HudRow>,
    ) {
        hideHudOverlayInternal()
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val (screenW, screenH) = getFullScreenSize()
        val photoBmp: Bitmap? = photoPath?.takeIf { it.isNotBlank() && File(it).exists() }?.let {
            runCatching { BitmapFactory.decodeFile(it) }.getOrNull()
        }
        val usePhotoHud = photoBmp != null && photoCallouts.isNotEmpty()

        val cardWidth = if (usePhotoHud) {
            (screenW * 0.92f).toInt().coerceAtMost(dpToPx(410f))
        } else {
            (screenW * 0.84f).toInt().coerceAtMost(dpToPx(360f))
        }
        val maxScrollHeight = (screenH * 0.46f).toInt().coerceAtLeast(dpToPx(220f))

        // Apple-style luminous light frosted-glass card (airy, crisp over both dark videos & white pages, never dark/heavy!)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(14f), dpToPx(13f), dpToPx(14f), dpToPx(11f))
            elevation = dpToPx(18f).toFloat()
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.argb(238, 255, 255, 255),
                    Color.argb(242, 244, 247, 252),
                ),
            ).apply {
                cornerRadius = dpToPx(24f).toFloat()
                setStroke(dpToPx(1f), Color.argb(38, 15, 23, 42))
            }
        }

        // Compact single-row floating header (clean Apple hierarchy, no heavy divider)
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpToPx(4f), 0, dpToPx(2f), dpToPx(8f))
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(
            TextView(this).apply {
                text = remoteName.ifBlank { "遥控器" }
                setTextColor(Color.rgb(17, 24, 39))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                letterSpacing = -0.01f
                setTypeface(typeface, Typeface.BOLD)
            }
        )
        val badgeText = if (!activeLayerName.isNullOrBlank()) {
            "蓝·$activeLayerName  灰·全局"
        } else {
            "全局默认"
        }
        titleCol.addView(
            TextView(this).apply {
                text = badgeText
                setTextColor(if (!activeLayerName.isNullOrBlank()) Color.rgb(10, 132, 255) else Color.rgb(91, 96, 106))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                letterSpacing = 0.02f
                setPadding(dpToPx(8f), dpToPx(3f), dpToPx(8f), dpToPx(3f))
                background = GradientDrawable().apply {
                    cornerRadius = dpToPx(99f).toFloat()
                    setColor(
                        if (!activeLayerName.isNullOrBlank()) Color.rgb(235, 244, 255)
                        else Color.rgb(238, 241, 246)
                    )
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dpToPx(8f) }
            }
        )
        val closeSize = dpToPx(28f)
        val closeBtn = TextView(this).apply {
            text = "×"
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(75, 85, 99))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            layoutParams = LinearLayout.LayoutParams(closeSize, closeSize)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(235, 238, 244))
            }
            setOnClickListener { hideHudOverlay() }
        }
        headerRow.addView(titleCol)
        headerRow.addView(closeBtn)
        card.addView(headerRow)

        if (usePhotoHud && photoBmp != null) {
            // Compute tight-fit height so there is ZERO wasted empty space above or below the remote!
            val innerW = (cardWidth - dpToPx(28f)).toFloat()
            val sideColW = innerW * 0.33f
            val centerGap = dpToPx(8f).toFloat()
            val photoAvailW = (innerW - sideColW * 2f - centerGap * 2f).coerceAtLeast(dpToPx(64f).toFloat())
            val bmpRatio = photoBmp.width.toFloat() / photoBmp.height.coerceAtLeast(1).toFloat()
            val photoNaturalH = (photoAvailW / bmpRatio).coerceAtMost(screenH * 0.44f)

            val sorted = photoCallouts.sortedBy { it.posY }
            val leftItems = mutableListOf<HudPhotoCallout>()
            val rightItems = mutableListOf<HudPhotoCallout>()
            sorted.forEach { item ->
                when {
                    item.posX < 0.44f -> leftItems.add(item)
                    item.posX > 0.56f -> rightItems.add(item)
                    else -> if (leftItems.size <= rightItems.size) leftItems.add(item) else rightItems.add(item)
                }
            }
            val lineH = dpToPx(13.5f).toFloat()
            val padV = dpToPx(4f).toFloat()
            val boxGap = dpToPx(4.5f).toFloat()
            fun stackH(list: List<HudPhotoCallout>): Float {
                if (list.isEmpty()) return 0f
                val boxes = list.sumOf { (it.lines.size.coerceAtLeast(1) * lineH + padV * 2f).toDouble() }.toFloat()
                return boxes + (list.size - 1) * boxGap
            }
            val neededH = maxOf(photoNaturalH, stackH(leftItems), stackH(rightItems)) + dpToPx(12f)
            val compactCanvasH = neededH.toInt().coerceIn(dpToPx(230f), (screenH * 0.48f).toInt())

            val diagramView = buildPhotoCalloutHudView(photoBmp, leftItems, rightItems).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, compactCanvasH)
            }
            card.addView(diagramView)
        } else {
            val contentList = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }

            fun addSection(title: String, rows: List<HudRow>, accentColor: Int) {
                if (rows.isEmpty()) return
                contentList.addView(
                    TextView(this).apply {
                        text = title
                        setTextColor(accentColor)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        setTypeface(typeface, Typeface.BOLD)
                        setPadding(0, dpToPx(4f), 0, dpToPx(6f))
                    }
                )
                rows.forEach { row ->
                    val rowView = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dpToPx(10f), dpToPx(6f), dpToPx(10f), dpToPx(6f))
                        background = GradientDrawable().apply {
                            cornerRadius = dpToPx(10f).toFloat()
                            setColor(if (row.isAppLayer) Color.rgb(235, 244, 255) else Color.rgb(241, 244, 249))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { bottomMargin = dpToPx(5f) }
                    }
                    rowView.addView(
                        TextView(this).apply {
                            text = row.keyName
                            setTextColor(Color.rgb(17, 24, 39))
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                            setTypeface(typeface, Typeface.BOLD)
                            layoutParams = LinearLayout.LayoutParams(dpToPx(88f), LinearLayout.LayoutParams.WRAP_CONTENT)
                        }
                    )
                    rowView.addView(
                        TextView(this).apply {
                            text = row.summary
                            setTextColor(if (row.isAppLayer) Color.rgb(10, 132, 255) else Color.rgb(75, 85, 99))
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        }
                    )
                    contentList.addView(rowView)
                }
            }

            if (!activeLayerName.isNullOrBlank() && appRows.isNotEmpty()) {
                addSection("「$activeLayerName」专属按键", appRows, Color.rgb(10, 132, 255))
            }
            addSection("全局通用按键", globalRows, Color.rgb(107, 114, 128))
            if (appRows.isEmpty() && globalRows.isEmpty()) {
                contentList.addView(
                    TextView(this).apply {
                        text = "当前还没有设置任何按键动作。"
                        setTextColor(Color.rgb(107, 114, 128))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        setPadding(0, dpToPx(10f), 0, dpToPx(10f))
                    }
                )
            }

            val scroll = ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                addView(contentList)
            }
            scroll.post {
                if (scroll.height > maxScrollHeight) {
                    scroll.layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        maxScrollHeight,
                    )
                }
            }
            card.addView(scroll)
        }

        card.addView(
            TextView(this).apply {
                text = "按返回键 / 再按一次关闭"
                setTextColor(Color.rgb(107, 114, 128))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                letterSpacing = 0.02f
                gravity = Gravity.CENTER
                setPadding(0, dpToPx(6f), 0, 0)
            }
        )

        var winFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            winFlags = winFlags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        }
        val params = WindowManager.LayoutParams(
            cardWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            winFlags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                blurBehindRadius = dpToPx(14f)
            }
            dimAmount = 0f
        }

        // Apple-style subtle materialize entrance (scale + opacity, no jarring jump)
        card.alpha = 0f
        card.scaleX = 0.94f
        card.scaleY = 0.94f

        runCatching {
            wm.addView(card, params)
            hudOverlayView = card
            hudVisible = true
            card.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(180L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }.onFailure {
            hudVisible = false
        }
    }

    /**
     * Apple-style compact Remote Photo + Leader-Line HUD diagram:
     * Floats the remote's real photo cleanly with zero boxy background and draws ultra-crisp
     * frosted callout micro-pills with hairline elbow leader lines to every active button.
     */
    private fun buildPhotoCalloutHudView(
        bitmap: Bitmap,
        leftItems: List<HudPhotoCallout>,
        rightItems: List<HudPhotoCallout>,
    ): View = object : View(this) {
        private val photoHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 226, 232, 240)
            style = Paint.Style.FILL
        }
        private val appLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(10, 132, 255)
            style = Paint.Style.STROKE
            strokeWidth = dpToPx(1.35f).toFloat()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val globalLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(175, 100, 116, 139)
            style = Paint.Style.STROKE
            strokeWidth = dpToPx(1.1f).toFloat()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val appPillFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(235, 244, 255)
            style = Paint.Style.FILL
        }
        private val appPillBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(147, 197, 253)
            style = Paint.Style.STROKE
            strokeWidth = dpToPx(1f).toFloat()
        }
        private val globalPillFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 241, 245, 249)
            style = Paint.Style.FILL
        }
        private val globalPillBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 203, 213, 225)
            style = Paint.Style.STROKE
            strokeWidth = dpToPx(0.8f).toFloat()
        }
        private val appDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(10, 132, 255)
            style = Paint.Style.FILL
        }
        private val globalDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(71, 85, 105)
            style = Paint.Style.FILL
        }
        private val dotCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        private val appTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(3, 105, 161)
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10.5f, resources.displayMetrics)
            letterSpacing = 0.02f
            typeface = Typeface.DEFAULT_BOLD
        }
        private val globalTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 41, 59)
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10.5f, resources.displayMetrics)
            letterSpacing = 0.02f
        }
        private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        override fun onDraw(canvas: Canvas) {
            val cw = width.toFloat()
            val ch = height.toFloat()
            if (cw <= 0f || ch <= 0f) return

            val sideColW = cw * 0.33f
            val centerGap = dpToPx(8f).toFloat()
            val photoAvailW = (cw - sideColW * 2f - centerGap * 2f).coerceAtLeast(dpToPx(64f).toFloat())
            val photoAvailH = (ch - dpToPx(8f)).coerceAtLeast(dpToPx(120f).toFloat())
            val bmpRatio = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1).toFloat()
            val drawW: Float
            val drawH: Float
            if (photoAvailW / photoAvailH > bmpRatio) {
                drawH = photoAvailH
                drawW = drawH * bmpRatio
            } else {
                drawW = photoAvailW
                drawH = drawW / bmpRatio
            }
            val photoLeft = (cw - drawW) / 2f
            val photoTop = (ch - drawH) / 2f
            val photoRect = RectF(photoLeft, photoTop, photoLeft + drawW, photoTop + drawH)

            // Subtle soft pill halo so white remotes stay crisply defined on light frosted glass
            val haloPad = dpToPx(4f).toFloat()
            canvas.drawRoundRect(
                RectF(photoRect.left - haloPad, photoRect.top - haloPad, photoRect.right + haloPad, photoRect.bottom + haloPad),
                drawW * 0.42f,
                drawW * 0.42f,
                photoHaloPaint,
            )
            canvas.drawBitmap(bitmap, null, photoRect, bmpPaint)

            val padH = dpToPx(7f).toFloat()
            val padV = dpToPx(4f).toFloat()
            val lineH = dpToPx(13.5f).toFloat()
            val boxGap = dpToPx(4.5f).toFloat()
            val cornerR = dpToPx(9f).toFloat()
            val maxTextW = (sideColW - padH * 2f - dpToPx(2f)).coerceAtLeast(dpToPx(40f).toFloat())

            fun drawSide(items: List<HudPhotoCallout>, isLeft: Boolean) {
                if (items.isEmpty()) return
                val desired = items.map { photoRect.top + it.posY.coerceIn(0.02f, 0.98f) * drawH }
                val heights = items.map { it.lines.size.coerceAtLeast(1) * lineH + padV * 2f }
                val tops = layoutCalloutVerticalPositions(
                    desiredCenters = desired,
                    heights = heights,
                    minY = dpToPx(2f).toFloat(),
                    maxY = ch - dpToPx(2f).toFloat(),
                    gap = boxGap,
                )

                items.forEachIndexed { idx, item ->
                    val pinX = photoRect.left + item.posX.coerceIn(0.02f, 0.98f) * drawW
                    val pinY = desired[idx]
                    val boxTop = tops[idx]
                    val boxH = heights[idx]
                    val boxMidY = boxTop + boxH / 2f

                    val boxLeft = if (isLeft) dpToPx(1f).toFloat() else (cw - sideColW)
                    val boxRight = if (isLeft) sideColW else (cw - dpToPx(1f).toFloat())
                    val boxRect = RectF(boxLeft, boxTop, boxRight, boxTop + boxH)

                    val attachX = if (isLeft) boxRect.right else boxRect.left
                    val elbowX = if (isLeft) {
                        minOf(photoRect.left - dpToPx(3f), (attachX + pinX) / 2f)
                    } else {
                        maxOf(photoRect.right + dpToPx(3f), (attachX + pinX) / 2f)
                    }
                    val linePath = Path().apply {
                        moveTo(pinX, pinY)
                        lineTo(elbowX, boxMidY)
                        lineTo(attachX, boxMidY)
                    }
                    canvas.drawPath(linePath, if (item.isAppLayer) appLinePaint else globalLinePaint)

                    canvas.drawCircle(pinX, pinY, dpToPx(3.5f).toFloat(), if (item.isAppLayer) appDotPaint else globalDotPaint)
                    canvas.drawCircle(pinX, pinY, dpToPx(1.5f).toFloat(), dotCorePaint)

                    canvas.drawRoundRect(boxRect, cornerR, cornerR, if (item.isAppLayer) appPillFill else globalPillFill)
                    canvas.drawRoundRect(boxRect, cornerR, cornerR, if (item.isAppLayer) appPillBorder else globalPillBorder)

                    val tp = if (item.isAppLayer) appTextPaint else globalTextPaint
                    val fm = tp.fontMetrics
                    val baselineOffset = (lineH - (fm.descent - fm.ascent)) / 2f - fm.ascent
                    item.lines.forEachIndexed { lineIdx, rawLine ->
                        val fitted = TextUtils.ellipsize(rawLine, tp, maxTextW, TextUtils.TruncateAt.END).toString()
                        val ty = boxTop + padV + lineIdx * lineH + baselineOffset
                        canvas.drawText(fitted, boxRect.left + padH, ty, tp)
                    }
                }
            }

            drawSide(leftItems, isLeft = true)
            drawSide(rightItems, isLeft = false)
        }
    }

    private fun hideHudOverlayInternal() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        hudOverlayView?.let { v -> runCatching { wm?.removeViewImmediate(v) } }
        hudOverlayView = null
        hudVisible = false
    }

    private fun handleHudBackKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK) return false
        if (event.action == KeyEvent.ACTION_UP) {
            val consumed = synchronized(hudLock) {
                val c = hudConsumedBackDown
                hudConsumedBackDown = false
                c
            }
            return consumed
        }
        if (!hudVisible || event.action != KeyEvent.ACTION_DOWN) return false
        synchronized(hudLock) { hudConsumedBackDown = true }
        if (event.repeatCount == 0) {
            hideHudOverlay()
        }
        return true
    }

    private val cursorMoveTicker = object : Runnable {
        override fun run() {
            val dirs: Set<Int>
            val startMs: Long
            synchronized(cursorLock) {
                if (!cursorModeActive || cursorHeldDirs.isEmpty()) {
                    cursorTickerRunning = false
                    return
                }
                dirs = cursorHeldDirs.toSet()
                startMs = cursorMoveStartMs
            }
            val heldMs = SystemClock.uptimeMillis() - startMs
            if (heldMs >= 130L) {
                val (w, h) = getFullScreenSize()
                val step = computeCursorFrameStepPx(heldMs - 130L, w, cursorSpeedScale)
                var dx = 0f
                var dy = 0f
                if (KeyEvent.KEYCODE_DPAD_LEFT in dirs) dx -= step
                if (KeyEvent.KEYCODE_DPAD_RIGHT in dirs) dx += step
                if (KeyEvent.KEYCODE_DPAD_UP in dirs) dy -= step
                if (KeyEvent.KEYCODE_DPAD_DOWN in dirs) dy += step
                if (dx != 0f && dy != 0f) {
                    dx *= 0.7071f
                    dy *= 0.7071f
                }
                if (dx != 0f || dy != 0f) {
                    moveCursorByInternal(dx, dy, w, h)
                }
            }
            mainHandler.postDelayed(this, 16L)
        }
    }

    fun toggleCursorMode(): Boolean {
        val next = !cursorModeActive
        setCursorMode(next)
        return next
    }

    fun setCursorMode(enabled: Boolean) {
        if (cursorModeActive == enabled) return
        if (enabled) {
            if (nineKeyActive) setNineKeyMode(false)
            if (boxNavModeActive) setBoxNavMode(false)
        }
        cursorModeActive = enabled
        Log.d("10RemoteHub", "setCursorMode enabled=$enabled")
        if (enabled) {
            mainHandler.post { showCursorOverlayInternal() }
        } else {
            synchronized(cursorLock) {
                cursorHeldDirs.clear()
                cursorTickerRunning = false
            }
            mainHandler.removeCallbacks(cursorMoveTicker)
            mainHandler.post { hideCursorOverlayInternal() }
        }
        onCursorModeChanged?.invoke(enabled)
    }

    private fun showCursorOverlayInternal() {
        hideCursorOverlayInternal()
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val (screenW, screenH) = getFullScreenSize()
        if (cursorX < 0f || cursorY < 0f) {
            cursorX = screenW * 0.5f
            cursorY = screenH * 0.5f
        } else {
            cursorX = cursorX.coerceIn(8f, (screenW - 8).toFloat())
            cursorY = cursorY.coerceIn(8f, (screenH - 8).toFloat())
        }

        val viewSize = dpToPx(44f)
        val tipOffset = dpToPx(10f).toFloat()
        val pointerView = object : View(this) {
            private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(17, 24, 39)
                style = Paint.Style.FILL
            }
            private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = dpToPx(2.4f).toFloat()
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
            }
            private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(65, 0, 0, 0)
                style = Paint.Style.FILL
            }
            private val pulseRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(210, 10, 132, 255)
                style = Paint.Style.STROKE
                strokeWidth = dpToPx(2.6f).toFloat()
            }
            private val pulseFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(72, 10, 132, 255)
                style = Paint.Style.FILL
            }

            override fun onDraw(canvas: Canvas) {
                val now = SystemClock.uptimeMillis()
                val tx = tipOffset
                val ty = tipOffset
                if (now < cursorClickPulseUntilMs) {
                    val progress = 1f - ((cursorClickPulseUntilMs - now).toFloat() / 240f).coerceIn(0f, 1f)
                    val radius = dpToPx(5f) + dpToPx(12f) * progress
                    val alpha = ((1f - progress) * 210f).toInt().coerceIn(0, 210)
                    pulseRingPaint.alpha = alpha
                    pulseFillPaint.alpha = (alpha * 0.35f).toInt()
                    canvas.drawCircle(tx, ty, radius, pulseFillPaint)
                    canvas.drawCircle(tx, ty, radius, pulseRingPaint)
                    postInvalidateOnAnimation()
                }
                val s = dpToPx(22f).toFloat()
                val arrow = Path().apply {
                    moveTo(tx, ty)
                    lineTo(tx, ty + s)
                    lineTo(tx + s * 0.28f, ty + s * 0.74f)
                    lineTo(tx + s * 0.48f, ty + s * 1.12f)
                    lineTo(tx + s * 0.64f, ty + s * 1.04f)
                    lineTo(tx + s * 0.44f, ty + s * 0.66f)
                    lineTo(tx + s * 0.78f, ty + s * 0.64f)
                    close()
                }
                canvas.save()
                canvas.translate(dpToPx(1.2f).toFloat(), dpToPx(2f).toFloat())
                canvas.drawPath(arrow, shadowPaint)
                canvas.restore()
                canvas.drawPath(arrow, borderPaint)
                canvas.drawPath(arrow, fillPaint)
            }
        }

        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        val params = WindowManager.LayoutParams(
            viewSize,
            viewSize,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).enableFullScreenCutoutLayout().apply {
            gravity = Gravity.TOP or Gravity.START
            x = (cursorX - tipOffset).toInt()
            y = (cursorY - tipOffset).toInt()
        }

        val hintPill = TextView(this).apply {
            text = "鼠标模式 · 方向键移 · 确定点 · 返回退出"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dpToPx(12f), dpToPx(5f), dpToPx(12f), dpToPx(5f))
            background = GradientDrawable().apply {
                cornerRadius = dpToPx(99f).toFloat()
                setColor(Color.argb(210, 17, 24, 39))
            }
        }
        val hintParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dpToPx(44f)
        }

        runCatching {
            wm.addView(hintPill, hintParams)
            wm.addView(pointerView, params)
            cursorHintView = hintPill
            cursorOverlayView = pointerView
            cursorOverlayParams = params
        }
    }

    private fun hideCursorOverlayInternal() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        cursorOverlayView?.let { v -> runCatching { wm?.removeViewImmediate(v) } }
        cursorHintView?.let { v -> runCatching { wm?.removeViewImmediate(v) } }
        cursorOverlayView = null
        cursorOverlayParams = null
        cursorHintView = null
    }

    private fun moveCursorByInternal(dx: Float, dy: Float, screenW: Int, screenH: Int) {
        cursorX = (cursorX + dx).coerceIn(6f, (screenW - 6).toFloat())
        cursorY = (cursorY + dy).coerceIn(6f, (screenH - 6).toFloat())
        val view = cursorOverlayView ?: return
        val params = cursorOverlayParams ?: return
        val tipOffset = dpToPx(10f).toFloat()
        params.x = (cursorX - tipOffset).toInt()
        params.y = (cursorY - tipOffset).toInt()
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        runCatching { wm.updateViewLayout(view, params) }
    }

    /** Entry point for exclusive USB OTG / BLE HID remotes to drive Virtual Mouse smoothly. */
    fun handleSyntheticCursorKey(keyCode: Int, down: Boolean): Boolean {
        if (!cursorModeActive && !down) {
            return synchronized(cursorLock) {
                cursorHeldDirs.remove(keyCode)
                cursorConsumedDownKeys.remove(keyCode)
            }
        }
        val action = if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
        return handleCursorModeKeyEvent(KeyEvent(action, keyCode))
    }

    private fun handleCursorModeKeyEvent(event: KeyEvent): Boolean {
        val kc = event.keyCode
        if (event.action == KeyEvent.ACTION_UP) {
            val wasConsumed = synchronized(cursorLock) {
                cursorHeldDirs.remove(kc)
                cursorConsumedDownKeys.remove(kc)
            }
            return wasConsumed
        }
        if (!cursorModeActive || !isCursorControlKey(kc)) return false
        if (event.action != KeyEvent.ACTION_DOWN) return false

        synchronized(cursorLock) { cursorConsumedDownKeys.add(kc) }

        when (kc) {
            KeyEvent.KEYCODE_BACK -> {
                if (event.repeatCount == 0) {
                    setCursorMode(false)
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (event.repeatCount == 0) {
                    val tx = cursorX
                    val ty = cursorY
                    Log.d("10RemoteHub", "cursor click at ($tx, $ty)")
                    cursorClickPulseUntilMs = SystemClock.uptimeMillis() + 240L
                    mainHandler.post { cursorOverlayView?.invalidate() }
                    performTapAtPixels(tx, ty)
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (event.repeatCount == 0) {
                    val shouldStartTicker: Boolean
                    synchronized(cursorLock) {
                        val wasEmpty = cursorHeldDirs.isEmpty()
                        cursorHeldDirs.add(kc)
                        if (wasEmpty) {
                            cursorMoveStartMs = SystemClock.uptimeMillis()
                        }
                        shouldStartTicker = !cursorTickerRunning
                        if (shouldStartTicker) {
                            cursorTickerRunning = true
                        }
                    }
                    // Immediate crisp micro-step on first press for pinpoint accuracy!
                    mainHandler.post {
                        val (w, h) = getFullScreenSize()
                        val nudge = (w * 0.022f * cursorSpeedScale.coerceIn(0.4f, 2.2f)).coerceIn(14f, 44f)
                        val dx = when (kc) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> -nudge
                            KeyEvent.KEYCODE_DPAD_RIGHT -> nudge
                            else -> 0f
                        }
                        val dy = when (kc) {
                            KeyEvent.KEYCODE_DPAD_UP -> -nudge
                            KeyEvent.KEYCODE_DPAD_DOWN -> nudge
                            else -> 0f
                        }
                        moveCursorByInternal(dx, dy, w, h)
                    }
                    if (shouldStartTicker) {
                        mainHandler.postDelayed(cursorMoveTicker, 16L)
                    }
                }
                return true
            }
            else -> return false
        }
    }

    // ── Floating Nine-Key (T9) Input Overlay & Smart Focus Text Commit ──

    fun isNineKeyActive(): Boolean = nineKeyActive

    fun toggleNineKeyMode(): Boolean {
        val next = !nineKeyActive
        setNineKeyMode(next)
        return next
    }

    fun setNineKeyMode(enabled: Boolean) {
        if (nineKeyActive == enabled) return
        if (enabled) {
            if (cursorModeActive) setCursorMode(false)
            if (boxNavModeActive) setBoxNavMode(false)
            if (hudVisible) hideHudOverlay()
            NineKeyDictionary.preloadAsync(applicationContext)
        }
        nineKeyActive = enabled
        Log.d("10RemoteHub", "setNineKeyMode enabled=$enabled")
        if (enabled) {
            synchronized(nineKeyLock) {
                nineKeyComposition.reset()
            }
            mainHandler.post {
                suppressSystemSoftKeyboard(true)
                showNineKeyOverlayInternal()
            }
        } else {
            mainHandler.removeCallbacks(clearNineKeyHighlightRunnable)
            mainHandler.post {
                hideNineKeyOverlayInternal()
                suppressSystemSoftKeyboard(false)
            }
        }
        onNineKeyModeChanged?.invoke(enabled)
    }

    /**
     * Suppresses the phone's own soft keyboard (Sogou / Doubao / Xiaomi / Gboard) while
     * Nine-Key mode is active so two keyboards never stack on screen, and restores normal
     * auto behavior immediately on exit (API 24+ `SoftKeyboardController`).
     */
    private fun suppressSystemSoftKeyboard(hide: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        runCatching {
            val mode = if (hide) SHOW_MODE_HIDDEN else SHOW_MODE_AUTO
            val ok = softKeyboardController.setShowMode(mode)
            Log.d("10RemoteHub", "softKeyboardController.setShowMode($mode) -> $ok")
        }
    }

    /** Entry point for exclusive USB OTG / BLE HID remotes to drive the Nine-Key overlay smoothly. */
    fun handleSyntheticNineKey(keyCode: Int, down: Boolean): Boolean {
        if (!nineKeyActive && !down) {
            return synchronized(nineKeyLock) { nineKeyConsumedDownKeys.remove(keyCode) }
        }
        val action = if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
        return handleNineKeyKeyEvent(KeyEvent(action, keyCode))
    }

    private fun handleNineKeyKeyEvent(event: KeyEvent): Boolean {
        val kc = event.keyCode
        if (event.action == KeyEvent.ACTION_UP) {
            return synchronized(nineKeyLock) { nineKeyConsumedDownKeys.remove(kc) }
        }
        if (!nineKeyActive || !isNineKeyControlKey(kc)) return false
        if (event.action != KeyEvent.ACTION_DOWN) return false

        synchronized(nineKeyLock) { nineKeyConsumedDownKeys.add(kc) }
        if (event.repeatCount > 0 && kc != KeyEvent.KEYCODE_DPAD_LEFT && kc != KeyEvent.KEYCODE_DPAD_RIGHT && kc != KeyEvent.KEYCODE_DEL) {
            return true
        }

        val digit = keyCodeToDigitChar(kc)
        if (digit != null) {
            val quickCommit = synchronized(nineKeyLock) { nineKeyComposition.enterDigit(digit) }
            if (quickCommit != null) {
                val ok = commitTextToFocusedInput(quickCommit, sendEnter = false)
                if (!ok) {
                    synchronized(nineKeyLock) { nineKeyComposition.setNotice("请先点中任意输入框后再上屏") }
                }
            }
            scheduleNineKeyRefresh(flashHighlight = true)
            return true
        }

        when (kc) {
            KeyEvent.KEYCODE_POUND -> {
                synchronized(nineKeyLock) { nineKeyComposition.cycleMode() }
                scheduleNineKeyRefresh(flashHighlight = true)
            }
            KeyEvent.KEYCODE_STAR -> {
                synchronized(nineKeyLock) { nineKeyComposition.openOrNextSymbol() }
                scheduleNineKeyRefresh(flashHighlight = true)
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                synchronized(nineKeyLock) { nineKeyComposition.move(-1) }
                scheduleNineKeyRefresh(flashHighlight = false)
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                synchronized(nineKeyLock) { nineKeyComposition.move(1) }
                scheduleNineKeyRefresh(flashHighlight = false)
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                synchronized(nineKeyLock) { nineKeyComposition.move(-6) }
                scheduleNineKeyRefresh(flashHighlight = false)
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                synchronized(nineKeyLock) { nineKeyComposition.move(6) }
                scheduleNineKeyRefresh(flashHighlight = false)
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                confirmActiveNineKeyCandidate()
            }
            KeyEvent.KEYCODE_DEL -> {
                val handledInDraft = synchronized(nineKeyLock) { nineKeyComposition.goBack() }
                if (!handledInDraft) {
                    deleteCharFromFocusedInput()
                }
                scheduleNineKeyRefresh(flashHighlight = false)
            }
            KeyEvent.KEYCODE_BACK -> {
                val handledInDraft = synchronized(nineKeyLock) { nineKeyComposition.goBack() }
                if (!handledInDraft) {
                    setNineKeyMode(false)
                } else {
                    scheduleNineKeyRefresh(flashHighlight = false)
                }
            }
        }
        return true
    }

    private fun confirmActiveNineKeyCandidate() {
        val candidate = synchronized(nineKeyLock) { nineKeyComposition.confirmation() }
        if (candidate == null) {
            // When draft is empty, OK triggers IME send/enter on focused input (if any).
            if (!RemoteImeService.commitDirectText("", sendEnter = true)) {
                sendImeEnterToFocusedInput()
            }
            return
        }
        val ok = commitTextToFocusedInput(candidate.text, sendEnter = false)
        synchronized(nineKeyLock) {
            if (ok) {
                nineKeyComposition.accept(candidate)
            } else {
                nineKeyComposition.setNotice("请先点中任意输入框后再按确定上屏")
            }
        }
        scheduleNineKeyRefresh(flashHighlight = false)
    }

    private fun scheduleNineKeyRefresh(flashHighlight: Boolean) {
        mainHandler.removeCallbacks(clearNineKeyHighlightRunnable)
        mainHandler.post { renderNineKeyOverlayInternal() }
        if (flashHighlight) {
            mainHandler.postDelayed(clearNineKeyHighlightRunnable, 180L)
        }
    }

    private fun findFocusedEditableNode(): AccessibilityNodeInfo? {
        runCatching {
            val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null && focused.isEditable) return focused
            focused?.recycle()
        }
        fun dfsEditable(node: AccessibilityNodeInfo?, requireFocus: Boolean): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isEditable && (!requireFocus || node.isFocused)) {
                return AccessibilityNodeInfo.obtain(node)
            }
            val count = node.childCount
            for (i in 0 until count) {
                val child = node.getChild(i) ?: continue
                val hit = dfsEditable(child, requireFocus)
                child.recycle()
                if (hit != null) return hit
            }
            return null
        }
        runCatching {
            rootInActiveWindow?.let { root ->
                val hit = dfsEditable(root, requireFocus = true)
                root.recycle()
                if (hit != null) return hit
            }
        }
        runCatching {
            for (win in windows) {
                if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val root = win.root ?: continue
                val hit = dfsEditable(root, requireFocus = true)
                root.recycle()
                if (hit != null) return hit
            }
        }
        return null
    }

    private fun sendImeEnterToFocusedInput(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val node = findFocusedEditableNode() ?: return false
        return try {
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        } finally {
            node.recycle()
        }
    }

    /**
     * Commits text into whichever input box currently has focus — works WITHOUT requiring the
     * user to switch away from their regular phone keyboard!
     * Priority: (1) RemoteImeService if active -> (2) Accessibility `ACTION_SET_TEXT` preserving
     * selection & ignoring hint text -> (3) Accessibility `ACTION_PASTE` fallback.
     */
    fun commitTextToFocusedInput(text: String, sendEnter: Boolean = false): Boolean {
        if (text.isEmpty() && !sendEnter) return false
        if (RemoteImeService.commitDirectText(text, sendEnter = sendEnter)) {
            return true
        }
        val node = findFocusedEditableNode() ?: return false
        try {
            val existing = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText) {
                ""
            } else {
                node.text?.toString().orEmpty()
            }
            val (newText, newCursor) = spliceTextAtSelection(
                existing = existing,
                selStart = node.textSelectionStart,
                selEnd = node.textSelectionEnd,
                insert = text,
            )
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
            }
            val setOk = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (setOk) {
                val selArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newCursor)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newCursor)
                }
                node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                if (sendEnter && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                }
                return true
            }
            // Fallback for WebView / custom editors that only support ACTION_PASTE
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
            val previousClip = runCatching { cm.primaryClip }.getOrNull()
            cm.setPrimaryClip(ClipData.newPlainText("10RemoteHub", text))
            val pasteOk = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            if (previousClip != null) {
                mainHandler.postDelayed({
                    runCatching { cm.setPrimaryClip(previousClip) }
                }, 260L)
            }
            if (pasteOk && sendEnter && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
            return pasteOk
        } finally {
            node.recycle()
        }
    }

    private fun deleteCharFromFocusedInput(): Boolean {
        val ime = RemoteImeService.activeInstance
        if (ime?.currentInputConnection?.deleteSurroundingText(1, 0) == true) {
            return true
        }
        val node = findFocusedEditableNode() ?: return false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText) return false
            val existing = node.text?.toString().orEmpty()
            if (existing.isEmpty()) return false
            val selStart = node.textSelectionStart
            val selEnd = node.textSelectionEnd
            val (newText, newCursor) = if (selStart in 0..existing.length && selEnd in selStart..existing.length) {
                if (selEnd > selStart) {
                    (existing.substring(0, selStart) + existing.substring(selEnd)) to selStart
                } else if (selStart > 0) {
                    (existing.substring(0, selStart - 1) + existing.substring(selStart)) to (selStart - 1)
                } else {
                    return false
                }
            } else {
                existing.dropLast(1) to (existing.length - 1)
            }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
            }
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (ok) {
                val selArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newCursor)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newCursor)
                }
                node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
            }
            return ok
        } finally {
            node.recycle()
        }
    }

    private fun showNineKeyOverlayInternal() {
        hideNineKeyOverlayInternal()
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val (screenW, _) = getFullScreenSize()
        val cardWidth = (screenW * 0.94f).toInt().coerceAtMost(dpToPx(416f))

        // Luminous Apple Light Frosted Glass card (matching our HUD aesthetic)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(13f), dpToPx(11f), dpToPx(13f), dpToPx(10f))
            elevation = dpToPx(18f).toFloat()
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.argb(242, 255, 255, 255),
                    Color.argb(246, 244, 247, 252),
                ),
            ).apply {
                cornerRadius = dpToPx(22f).toFloat()
                setStroke(dpToPx(1f), Color.argb(42, 15, 23, 42))
            }
        }

        // 1. Header: Title + Mode pill + Live Pinyin/Digits preview + Close button
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(this).apply {
            text = "九键输入"
            setTextColor(Color.rgb(15, 23, 42))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTypeface(null, Typeface.BOLD)
        }
        val modeBadge = TextView(this).apply {
            text = "拼音"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dpToPx(8f), dpToPx(2.5f), dpToPx(8f), dpToPx(2.5f))
            background = GradientDrawable().apply {
                cornerRadius = dpToPx(99f).toFloat()
                setColor(Color.rgb(10, 132, 255))
            }
            setOnClickListener {
                synchronized(nineKeyLock) { nineKeyComposition.cycleMode() }
                scheduleNineKeyRefresh(flashHighlight = true)
            }
        }
        val draftTv = TextView(this).apply {
            text = "按 2–9 输入拼音"
            setTextColor(Color.rgb(71, 85, 105))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            gravity = Gravity.END
        }
        val closeBtn = TextView(this).apply {
            text = "×"
            setTextColor(Color.rgb(71, 85, 105))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(24, 15, 23, 42))
            }
            setOnClickListener { setNineKeyMode(false) }
        }
        headerRow.addView(titleTv)
        headerRow.addView(
            modeBadge,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dpToPx(7f) },
        )
        headerRow.addView(
            draftTv,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dpToPx(8f)
                marginEnd = dpToPx(8f)
            },
        )
        headerRow.addView(closeBtn, LinearLayout.LayoutParams(dpToPx(24f), dpToPx(24f)))
        card.addView(headerRow)

        // Optional inline notice bar (only visible when input focus warning appears)
        val noticeTv = TextView(this).apply {
            visibility = View.GONE
            setTextColor(Color.rgb(180, 83, 9))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dpToPx(9f), dpToPx(4f), dpToPx(9f), dpToPx(4f))
            background = GradientDrawable().apply {
                cornerRadius = dpToPx(9f).toFloat()
                setColor(Color.rgb(254, 243, 199))
            }
        }
        card.addView(
            noticeTv,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dpToPx(6f) },
        )

        // 2. Candidate strip (paged 6 per row + page badge)
        val candOuter = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dpToPx(38f)
            setPadding(dpToPx(4f), dpToPx(5f), dpToPx(4f), dpToPx(5f))
            background = GradientDrawable().apply {
                cornerRadius = dpToPx(13f).toFloat()
                setColor(Color.argb(140, 226, 232, 240))
            }
        }
        val candScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
        }
        val candRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        candScroll.addView(
            candRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        val pageBadge = TextView(this).apply {
            visibility = View.GONE
            setTextColor(Color.rgb(100, 116, 139))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setPadding(dpToPx(4f), 0, dpToPx(4f), 0)
        }
        candOuter.addView(candScroll, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        candOuter.addView(pageBadge)
        card.addView(
            candOuter,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dpToPx(8f) },
        )

        // 3. Compact 4x3 T9 visual keypad (lights up live when physical remote keys are pressed!)
        nineKeyCellViews.clear()
        val keypadContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val rows = listOf(
            listOf("1" to "选词", "2" to "ABC", "3" to "DEF"),
            listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
            listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
            listOf("*" to "标点", "0" to "空格", "#" to "切模式"),
        )
        for ((rIdx, rowKeys) in rows.withIndex()) {
            val rView = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for ((cIdx, pair) in rowKeys.withIndex()) {
                val (keyId, subLabel) = pair
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(dpToPx(6f), dpToPx(5f), dpToPx(6f), dpToPx(5f))
                    background = GradientDrawable().apply {
                        cornerRadius = dpToPx(10f).toFloat()
                        setColor(Color.WHITE)
                        setStroke(dpToPx(0.8f), Color.argb(32, 15, 23, 42))
                    }
                    setOnClickListener {
                        when (keyId) {
                            "*" -> {
                                synchronized(nineKeyLock) { nineKeyComposition.openOrNextSymbol() }
                                scheduleNineKeyRefresh(flashHighlight = true)
                            }
                            "#" -> {
                                synchronized(nineKeyLock) { nineKeyComposition.cycleMode() }
                                scheduleNineKeyRefresh(flashHighlight = true)
                            }
                            else -> {
                                val quick = synchronized(nineKeyLock) { nineKeyComposition.enterDigit(keyId[0]) }
                                if (quick != null) commitTextToFocusedInput(quick, sendEnter = false)
                                scheduleNineKeyRefresh(flashHighlight = true)
                            }
                        }
                    }
                }
                val mainTv = TextView(this).apply {
                    text = keyId
                    setTextColor(Color.rgb(15, 23, 42))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    setTypeface(null, Typeface.BOLD)
                }
                val subTv = TextView(this).apply {
                    text = subLabel
                    setTextColor(Color.rgb(100, 116, 139))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                }
                cell.addView(mainTv)
                cell.addView(
                    subTv,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = dpToPx(5f) },
                )
                nineKeyCellViews[keyId] = cell to (mainTv to subTv)
                rView.addView(
                    cell,
                    LinearLayout.LayoutParams(0, dpToPx(31f), 1f).apply {
                        if (cIdx > 0) marginStart = dpToPx(5f)
                    },
                )
            }
            keypadContainer.addView(
                rView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (rIdx > 0) topMargin = dpToPx(5f)
                },
            )
        }
        card.addView(
            keypadContainer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dpToPx(8f) },
        )

        // 4. Clean 1-line footer
        val footerTv = TextView(this).apply {
            text = "◀ ▶ 选词 · ▲ ▼ 翻页 · 确定上屏 · 返回退格 / 退出"
            setTextColor(Color.rgb(100, 116, 139))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            gravity = Gravity.CENTER
        }
        card.addView(
            footerTv,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dpToPx(7f) },
        )

        val params = WindowManager.LayoutParams(
            cardWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dpToPx(24f)
        }

        card.alpha = 0f
        card.scaleX = 0.96f
        card.scaleY = 0.96f
        runCatching {
            wm.addView(card, params)
            nineKeyOverlayView = card
            nineKeyModeBadgeView = modeBadge
            nineKeyDraftView = draftTv
            nineKeyNoticeView = noticeTv
            nineKeyCandidateRow = candRow
            nineKeyPageBadgeView = pageBadge
            renderNineKeyOverlayInternal()
            card.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(170L)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        }
    }

    private fun renderNineKeyOverlayInternal() {
        if (nineKeyOverlayView == null) return
        val mode: NineKeyMode
        val draft: String
        val notice: String
        val highlight: String
        val selectedPinyin: String
        val isSymbols: Boolean
        val items: List<String>
        val selectedIdx: Int

        synchronized(nineKeyLock) {
            mode = nineKeyComposition.mode
            draft = nineKeyComposition.text
            notice = nineKeyComposition.notice
            highlight = nineKeyComposition.highlightKey
            selectedPinyin = nineKeyComposition.selectedCandidate?.pinyin.orEmpty()
            isSymbols = nineKeyComposition.symbolIndex != null
            val disp = nineKeyComposition.displayCandidates
            items = disp.first
            selectedIdx = disp.second
        }

        nineKeyModeBadgeView?.apply {
            text = if (isSymbols) "标点" else mode.label
            (background as? GradientDrawable)?.setColor(
                when {
                    isSymbols -> Color.rgb(124, 58, 237)
                    mode == NineKeyMode.PINYIN -> Color.rgb(10, 132, 255)
                    mode == NineKeyMode.ABC -> Color.rgb(16, 185, 129)
                    else -> Color.rgb(245, 158, 11)
                },
            )
        }

        nineKeyDraftView?.apply {
            text = when {
                isSymbols -> "标点符号（左右选 · 确定上屏）"
                draft.isNotEmpty() && mode == NineKeyMode.PINYIN && selectedPinyin.isNotBlank() ->
                    "$draft · $selectedPinyin"
                draft.isNotEmpty() -> draft
                mode == NineKeyMode.PINYIN -> "按 2–9 输入拼音"
                mode == NineKeyMode.ABC -> "按 2–9 连按选字母"
                else -> "按 0–9 输入数字"
            }
            setTextColor(
                if (draft.isNotEmpty() || isSymbols) Color.rgb(10, 132, 255) else Color.rgb(100, 116, 139),
            )
            setTypeface(null, if (draft.isNotEmpty()) Typeface.BOLD else Typeface.NORMAL)
        }

        nineKeyNoticeView?.apply {
            if (notice.isNotBlank()) {
                visibility = View.VISIBLE
                text = notice
            } else {
                visibility = View.GONE
            }
        }

        // Update keypad highlight cells
        for ((keyId, entry) in nineKeyCellViews) {
            val (cell, texts) = entry
            val (mainTv, subTv) = texts
            val active = keyId == highlight
            (cell.background as? GradientDrawable)?.apply {
                setColor(if (active) Color.rgb(10, 132, 255) else Color.WHITE)
                setStroke(
                    dpToPx(0.8f),
                    if (active) Color.rgb(10, 132, 255) else Color.argb(32, 15, 23, 42),
                )
            }
            mainTv.setTextColor(if (active) Color.WHITE else Color.rgb(15, 23, 42))
            subTv.setTextColor(if (active) Color.argb(230, 255, 255, 255) else Color.rgb(100, 116, 139))
        }

        // Update candidate strip (6 items per page)
        val candRow = nineKeyCandidateRow ?: return
        candRow.removeAllViews()
        val pageBadge = nineKeyPageBadgeView
        if (items.isEmpty()) {
            pageBadge?.visibility = View.GONE
            val emptyTv = TextView(this).apply {
                text = "已就绪 · 直接按数字键打字，* 选标点，# 切模式"
                setTextColor(Color.rgb(100, 116, 139))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dpToPx(6f), dpToPx(4f), dpToPx(6f), dpToPx(4f))
            }
            candRow.addView(emptyTv)
            return
        }

        val pageSize = 6
        val page = (selectedIdx / pageSize).coerceAtLeast(0)
        val totalPages = ((items.size + pageSize - 1) / pageSize).coerceAtLeast(1)
        val start = page * pageSize
        val end = minOf(start + pageSize, items.size)

        if (totalPages > 1) {
            pageBadge?.visibility = View.VISIBLE
            pageBadge?.text = "${page + 1}/$totalPages"
        } else {
            pageBadge?.visibility = View.GONE
        }

        for (i in start until end) {
            val isSel = i == selectedIdx
            val pill = TextView(this).apply {
                text = items[i]
                setTextColor(if (isSel) Color.WHITE else Color.rgb(15, 23, 42))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isSel) 14.5f else 13.5f)
                setTypeface(null, if (isSel) Typeface.BOLD else Typeface.NORMAL)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dpToPx(10f), dpToPx(5f), dpToPx(10f), dpToPx(5f))
                background = GradientDrawable().apply {
                    cornerRadius = dpToPx(10f).toFloat()
                    setColor(if (isSel) Color.rgb(10, 132, 255) else Color.WHITE)
                    if (!isSel) {
                        setStroke(dpToPx(0.8f), Color.argb(30, 15, 23, 42))
                    }
                }
                setOnClickListener {
                    synchronized(nineKeyLock) {
                        val delta = i - selectedIdx
                        if (delta != 0) nineKeyComposition.move(delta)
                    }
                    confirmActiveNineKeyCandidate()
                }
            }
            candRow.addView(
                pill,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (i > start) marginStart = dpToPx(5f)
                },
            )
        }
    }

    private fun hideNineKeyOverlayInternal() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        nineKeyOverlayView?.let { v -> runCatching { wm?.removeViewImmediate(v) } }
        nineKeyOverlayView = null
        nineKeyModeBadgeView = null
        nineKeyDraftView = null
        nineKeyNoticeView = null
        nineKeyCandidateRow = null
        nineKeyPageBadgeView = null
        nineKeyCellViews.clear()
    }

    private fun showTouchFeedbackDot(x: Float, y: Float) {
        mainHandler.post {
            hideTouchFeedbackDotInternal()
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
            val sz = dpToPx(36f)
            val dot = object : View(this) {
                private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(110, 10, 132, 255)
                    style = Paint.Style.FILL
                }
                private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(10, 132, 255)
                    style = Paint.Style.STROKE
                    strokeWidth = dpToPx(2.5f).toFloat()
                }
                override fun onDraw(canvas: Canvas) {
                    val r = (minOf(width, height) / 2f) - dpToPx(3f)
                    canvas.drawCircle(width / 2f, height / 2f, r, fill)
                    canvas.drawCircle(width / 2f, height / 2f, r, ring)
                }
            }
            val params = WindowManager.LayoutParams(
                sz,
                sz,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).enableFullScreenCutoutLayout().apply {
                gravity = Gravity.TOP or Gravity.START
                this.x = (x - sz / 2f).toInt()
                this.y = (y - sz / 2f).toInt()
            }
            runCatching {
                wm.addView(dot, params)
                touchFeedbackView = dot
            }
        }
    }

    private fun hideTouchFeedbackDot() {
        mainHandler.post { hideTouchFeedbackDotInternal() }
    }

    private fun hideTouchFeedbackDotInternal() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        touchFeedbackView?.let { v -> runCatching { wm?.removeViewImmediate(v) } }
        touchFeedbackView = null
    }

    private fun getFullScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val dm = resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
    }

    private fun WindowManager.LayoutParams.enableFullScreenCutoutLayout(): WindowManager.LayoutParams = apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun dpToPx(dp: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, resources.displayMetrics).toInt()

    /**
     * Two-mode screen coordinate learning overlay (`TYPE_ACCESSIBILITY_OVERLAY`):
     * - Cross-app live learning (`startInBrowseMode == true`):
     *   Stage 1 floats ONLY a compact top pill ("先翻到目标页面 -> [点此取点] [取消]") with ZERO touch blocking,
     *   so the user can freely browse Douyin / WeRead / WeChat to reach the exact screen first.
     *   Stage 2 activates a full-screen translucent viewfinder where a single tap ANYWHERE snaps the blue
     *   crosshair straight onto the tapped icon (e.g. Douyin comment button) without clicking the underlying app,
     *   and "[确定]" returns `(nx, ny)` and jumps straight back into 10RemoteHub!
     * - In-page keyboard mode (`startInBrowseMode == false`):
     *   Floats a non-blocking 64dp draggable crosshair above the soft keyboard (e.g. Doubao spacebar).
     */
    fun showPointPickerOverlay(
        initialNx: Float,
        initialNy: Float,
        startInBrowseMode: Boolean = false,
        onConfirm: (nx: Float, ny: Float) -> Unit,
        onCancel: () -> Unit,
    ) {
        mainHandler.post {
            hidePointPickerOverlayInternal()
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: run {
                onCancel()
                return@post
            }
            val (screenW, screenH) = getFullScreenSize()
            pickerCenterX = (initialNx.coerceIn(0.04f, 0.96f) * screenW)
            pickerCenterY = (initialNy.coerceIn(0.06f, 0.96f) * screenH)

            val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

            if (!startInBrowseMode) {
                val targetSize = dpToPx(64f)
                val targetView = object : View(this) {
                    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(64, 10, 132, 255)
                        style = Paint.Style.FILL
                    }
                    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.rgb(10, 132, 255)
                        style = Paint.Style.STROKE
                        strokeWidth = dpToPx(3f).toFloat()
                    }
                    private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.rgb(10, 132, 255)
                        style = Paint.Style.STROKE
                        strokeWidth = dpToPx(1.8f).toFloat()
                    }
                    private val centerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        style = Paint.Style.FILL
                    }

                    override fun onDraw(canvas: Canvas) {
                        val cx = width / 2f
                        val cy = height / 2f
                        val r = (minOf(width, height) / 2f) - dpToPx(4f)
                        canvas.drawCircle(cx, cy, r, fillPaint)
                        canvas.drawCircle(cx, cy, r, ringPaint)
                        canvas.drawLine(cx - r * 0.65f, cy, cx + r * 0.65f, cy, crossPaint)
                        canvas.drawLine(cx, cy - r * 0.65f, cx, cy + r * 0.65f, crossPaint)
                        canvas.drawCircle(cx, cy, dpToPx(4.5f).toFloat(), ringPaint)
                        canvas.drawCircle(cx, cy, dpToPx(3f).toFloat(), centerDotPaint)
                    }
                }

                val targetParams = WindowManager.LayoutParams(
                    targetSize,
                    targetSize,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    baseFlags,
                    PixelFormat.TRANSLUCENT,
                ).enableFullScreenCutoutLayout().apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = (pickerCenterX - targetSize / 2f).toInt()
                    y = (pickerCenterY - targetSize / 2f).toInt()
                }

                var touchOffsetX = 0f
                var touchOffsetY = 0f
                targetView.setOnTouchListener { _, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            touchOffsetX = pickerCenterX - ev.rawX
                            touchOffsetY = pickerCenterY - ev.rawY
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            pickerCenterX = (ev.rawX + touchOffsetX).coerceIn(dpToPx(16f).toFloat(), (screenW - dpToPx(16f)).toFloat())
                            pickerCenterY = (ev.rawY + touchOffsetY).coerceIn(dpToPx(24f).toFloat(), (screenH - dpToPx(12f)).toFloat())
                            targetParams.x = (pickerCenterX - targetSize / 2f).toInt()
                            targetParams.y = (pickerCenterY - targetSize / 2f).toInt()
                            runCatching { wm.updateViewLayout(targetView, targetParams) }
                            true
                        }
                        else -> true
                    }
                }

                val bar = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dpToPx(14f), dpToPx(8f), dpToPx(10f), dpToPx(8f))
                    background = GradientDrawable().apply {
                        setColor(Color.argb(242, 17, 24, 39))
                        cornerRadius = dpToPx(24f).toFloat()
                    }
                    elevation = dpToPx(8f).toFloat()
                }
                val tip = TextView(this).apply {
                    text = "把蓝圈拖到目标位置"
                    setTextColor(Color.WHITE)
                    textSize = 13f
                    setPadding(0, 0, dpToPx(12f), 0)
                }
                val cancelBtn = TextView(this).apply {
                    text = "取消"
                    setTextColor(Color.argb(210, 255, 255, 255))
                    textSize = 13f
                    setPadding(dpToPx(10f), dpToPx(6f), dpToPx(10f), dpToPx(6f))
                    setOnClickListener {
                        hidePointPickerOverlayInternal()
                        onCancel()
                    }
                }
                val okBtn = TextView(this).apply {
                    text = "确定"
                    setTextColor(Color.WHITE)
                    textSize = 13f
                    setPadding(dpToPx(14f), dpToPx(6f), dpToPx(14f), dpToPx(6f))
                    background = GradientDrawable().apply {
                        setColor(Color.rgb(10, 132, 255))
                        cornerRadius = dpToPx(16f).toFloat()
                    }
                    setOnClickListener {
                        val nx = (pickerCenterX / screenW.toFloat()).coerceIn(0.02f, 0.98f)
                        val ny = (pickerCenterY / screenH.toFloat()).coerceIn(0.02f, 0.98f)
                        hidePointPickerOverlayInternal()
                        onConfirm(nx, ny)
                    }
                }
                bar.addView(tip)
                bar.addView(cancelBtn)
                bar.addView(okBtn)

                val barParams = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    baseFlags,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = dpToPx(56f)
                }

                runCatching {
                    wm.addView(targetView, targetParams)
                    wm.addView(bar, barParams)
                    pickerTargetView = targetView
                    pickerBarView = bar
                    pickerTargetParams = targetParams
                }.onFailure {
                    hidePointPickerOverlayInternal()
                    onCancel()
                }
                return@post
            }

            // ── Cross-App 2-Stage Live Point Learning Mode ──
            var isCapturing = false
            var hasTappedOnce = false

            val captureCanvas = object : View(this) {
                private val tintPaint = Paint().apply {
                    color = Color.argb(26, 10, 132, 255)
                    style = Paint.Style.FILL
                }
                private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(170, 10, 132, 255)
                    style = Paint.Style.STROKE
                    strokeWidth = dpToPx(3f).toFloat()
                }
                private val guideLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(95, 10, 132, 255)
                    style = Paint.Style.STROKE
                    strokeWidth = dpToPx(1f).toFloat()
                }
                private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(72, 10, 132, 255)
                    style = Paint.Style.FILL
                }
                private val outerHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    style = Paint.Style.STROKE
                    strokeWidth = dpToPx(5f).toFloat()
                }
                private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(10, 132, 255)
                    style = Paint.Style.STROKE
                    strokeWidth = dpToPx(2.8f).toFloat()
                }
                private val centerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(10, 132, 255)
                    style = Paint.Style.FILL
                }
                private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(225, 15, 23, 42)
                    style = Paint.Style.FILL
                }
                private val badgeTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11.5f, resources.displayMetrics)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }

                override fun onDraw(canvas: Canvas) {
                    val winLoc = IntArray(2)
                    getLocationOnScreen(winLoc)
                    val ox = winLoc[0].toFloat()
                    val oy = winLoc[1].toFloat()

                    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), tintPaint)
                    val inset = dpToPx(2f).toFloat()
                    canvas.drawRect(inset, inset, width - inset, height - inset, framePaint)

                    val cx = pickerCenterX - ox
                    val cy = pickerCenterY - oy
                    val r = dpToPx(26f).toFloat()

                    // Subtle full-screen crosshair guide lines
                    canvas.drawLine(0f, cy, width.toFloat(), cy, guideLinePaint)
                    canvas.drawLine(cx, 0f, cx, height.toFloat(), guideLinePaint)

                    // Crisp target ring with white contrast halo (legible over both black & white UIs!)
                    canvas.drawCircle(cx, cy, r, fillPaint)
                    canvas.drawCircle(cx, cy, r, outerHaloPaint)
                    canvas.drawCircle(cx, cy, r, ringPaint)
                    canvas.drawLine(cx - r * 0.7f, cy, cx + r * 0.7f, cy, ringPaint)
                    canvas.drawLine(cx, cy - r * 0.7f, cx, cy + r * 0.7f, ringPaint)
                    canvas.drawCircle(cx, cy, dpToPx(5.5f).toFloat(), outerHaloPaint)
                    canvas.drawCircle(cx, cy, dpToPx(4f).toFloat(), centerDotPaint)

                    val nx = (pickerCenterX / screenW.toFloat()).coerceIn(0.01f, 0.99f)
                    val ny = (pickerCenterY / screenH.toFloat()).coerceIn(0.01f, 0.99f)
                    val label = if (hasTappedOnce) {
                        "已对准 (${String.format("%.2f, %.2f", nx, ny)}) · 点顶部「确定」"
                    } else {
                        "直接点一下你想按的图标"
                    }
                    val tw = badgeTextPaint.measureText(label)
                    val padH = dpToPx(10f).toFloat()
                    val bh = dpToPx(26f).toFloat()
                    val bx = (cx - tw / 2f - padH).coerceIn(dpToPx(12f).toFloat(), (width - tw - padH * 2 - dpToPx(12f)).coerceAtLeast(dpToPx(12f).toFloat()))
                    val by = if (cy > dpToPx(140f)) cy - r - bh - dpToPx(10f) else cy + r + dpToPx(10f)
                    canvas.drawRoundRect(RectF(bx, by, bx + tw + padH * 2, by + bh), dpToPx(99f).toFloat(), dpToPx(99f).toFloat(), badgePaint)
                    val fm = badgeTextPaint.fontMetrics
                    val textY = by + (bh - (fm.bottom - fm.top)) / 2f - fm.top
                    canvas.drawText(label, bx + padH, textY, badgeTextPaint)
                }
            }

            val canvasParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                baseFlags,
                PixelFormat.TRANSLUCENT,
            ).enableFullScreenCutoutLayout().apply {
                gravity = Gravity.TOP or Gravity.START
            }

            // Apple Light Frosted floating top bar
            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dpToPx(13f), dpToPx(8f), dpToPx(10f), dpToPx(8f))
                elevation = dpToPx(16f).toFloat()
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        Color.argb(246, 255, 255, 255),
                        Color.argb(248, 244, 247, 252),
                    ),
                ).apply {
                    cornerRadius = dpToPx(99f).toFloat()
                    setStroke(dpToPx(1f), Color.argb(45, 15, 23, 42))
                }
            }

            val barParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                baseFlags,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dpToPx(54f)
            }

            val tipTv = TextView(this).apply {
                setTextColor(Color.rgb(15, 23, 42))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, dpToPx(9f), 0)
            }
            val toggleModeBtn = TextView(this).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTypeface(null, Typeface.BOLD)
                setPadding(dpToPx(12f), dpToPx(6f), dpToPx(12f), dpToPx(6f))
            }
            val cancelBtn = TextView(this).apply {
                text = "取消"
                setTextColor(Color.rgb(100, 116, 139))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(dpToPx(9f), dpToPx(6f), dpToPx(9f), dpToPx(6f))
                setOnClickListener {
                    hidePointPickerOverlayInternal()
                    onCancel()
                }
            }
            val okBtn = TextView(this).apply {
                text = "确定"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTypeface(null, Typeface.BOLD)
                setPadding(dpToPx(13f), dpToPx(6f), dpToPx(13f), dpToPx(6f))
                background = GradientDrawable().apply {
                    setColor(Color.rgb(10, 132, 255))
                    cornerRadius = dpToPx(99f).toFloat()
                }
                setOnClickListener {
                    val nx = (pickerCenterX / screenW.toFloat()).coerceIn(0.01f, 0.99f)
                    val ny = (pickerCenterY / screenH.toFloat()).coerceIn(0.01f, 0.99f)
                    hidePointPickerOverlayInternal()
                    onConfirm(nx, ny)
                }
            }

            fun syncStageUi() {
                if (!isCapturing) {
                    tipTv.text = "① 先翻到目标页面"
                    toggleModeBtn.text = "点此取点"
                    toggleModeBtn.setTextColor(Color.WHITE)
                    toggleModeBtn.background = GradientDrawable().apply {
                        setColor(Color.rgb(10, 132, 255))
                        cornerRadius = dpToPx(99f).toFloat()
                    }
                    okBtn.visibility = View.GONE
                    if (pickerTargetView != null) {
                        runCatching { wm.removeViewImmediate(captureCanvas) }
                        pickerTargetView = null
                    }
                } else {
                    tipTv.text = "② 点一下目标图标"
                    toggleModeBtn.text = "继续翻页"
                    toggleModeBtn.setTextColor(Color.rgb(15, 23, 42))
                    toggleModeBtn.background = GradientDrawable().apply {
                        setColor(Color.argb(24, 15, 23, 42))
                        cornerRadius = dpToPx(99f).toFloat()
                    }
                    okBtn.visibility = View.VISIBLE
                    if (pickerTargetView == null) {
                        // Add captureCanvas FIRST, then re-attach bar on top so bar buttons always receive taps!
                        runCatching {
                            wm.removeViewImmediate(bar)
                            wm.addView(captureCanvas, canvasParams)
                            wm.addView(bar, barParams)
                            pickerTargetView = captureCanvas
                        }
                    }
                    captureCanvas.invalidate()
                }
            }

            captureCanvas.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        hasTappedOnce = true
                        pickerCenterX = ev.rawX.coerceIn(dpToPx(8f).toFloat(), (screenW - dpToPx(8f)).toFloat())
                        pickerCenterY = ev.rawY.coerceIn(dpToPx(8f).toFloat(), (screenH - dpToPx(8f)).toFloat())
                        captureCanvas.invalidate()
                        true
                    }
                    else -> true
                }
            }

            // Allow vertical dragging of the top bar by dragging `tipTv` so it never blocks a top icon!
            var dragBarStartY = 0
            var dragTouchStartRawY = 0f
            tipTv.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        dragBarStartY = barParams.y
                        dragTouchStartRawY = ev.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        barParams.y = (dragBarStartY + (ev.rawY - dragTouchStartRawY).toInt())
                            .coerceIn(dpToPx(32f), screenH - dpToPx(120f))
                        runCatching { wm.updateViewLayout(bar, barParams) }
                        true
                    }
                    else -> true
                }
            }

            toggleModeBtn.setOnClickListener {
                isCapturing = !isCapturing
                syncStageUi()
            }

            bar.addView(tipTv)
            bar.addView(toggleModeBtn)
            bar.addView(
                okBtn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dpToPx(6f) },
            )
            bar.addView(cancelBtn)

            runCatching {
                wm.addView(bar, barParams)
                pickerBarView = bar
                syncStageUi()
            }.onFailure {
                hidePointPickerOverlayInternal()
                onCancel()
            }
        }
    }

    fun hidePointPickerOverlay() {
        mainHandler.post { hidePointPickerOverlayInternal() }
    }

    private fun hidePointPickerOverlayInternal() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        pickerTargetView?.let { v -> runCatching { wm?.removeViewImmediate(v) } }
        pickerBarView?.let { v -> runCatching { wm?.removeViewImmediate(v) } }
        pickerTargetView = null
        pickerBarView = null
        pickerTargetParams = null
    }

    private fun edgeToken(keyCode: Int, scanCode: Int): Long =
        (keyCode.toLong() shl 32) or (scanCode.toLong() and 0xffffffffL)

    internal fun clearAcceptedKeys() {
        synchronized(acceptedDownLock) {
            acceptedDownKeys.clear()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // Defensively restore auto soft-keyboard mode on reconnect so the system IME can never stay stuck hidden.
        suppressSystemSoftKeyboard(false)
        // Ensure the process-wide controller is initialized and keep process unfrozen in background!
        runCatching { org.remotehub.android.core.RemoteSessionRuntime.get(applicationContext) }
        RemoteKeepAliveService.start(applicationContext)
        onServiceStateChanged?.invoke(true)
    }

    override fun onDestroy() {
        setNineKeyMode(false)
        suppressSystemSoftKeyboard(false)
        setCursorMode(false)
        setBoxNavMode(false)
        hideHudOverlayInternal()
        hidePointPickerOverlayInternal()
        hideUiElementPickerOverlayInternal()
        hideTargetFlashOverlayInternal()
        hideTouchFeedbackDotInternal()
        RemoteKeepAliveService.stop(applicationContext)
        clearAcceptedKeys()
        if (instance === this) instance = null
        onServiceStateChanged?.invoke(false)
        super.onDestroy()
    }

    fun resolveLiveForegroundPackage(): String {
        val fromRoot = runCatching {
            rootInActiveWindow?.packageName?.toString()?.trim().orEmpty()
        }.getOrDefault("")
        if (fromRoot.isNotEmpty() && !isTransientOverlayPackage(fromRoot) && fromRoot != applicationContext.packageName) {
            if (fromRoot != currentForegroundPackage) {
                currentForegroundPackage = fromRoot
                onForegroundPackageChanged?.invoke(fromRoot)
            }
            return fromRoot
        }
        return currentForegroundPackage
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            if (boxNavModeActive) {
                val now = SystemClock.uptimeMillis()
                if (now - boxNavLastContentRefreshMs >= 260L) {
                    boxNavLastContentRefreshMs = now
                    mainHandler.postDelayed({ if (boxNavModeActive) refreshBoxNavFocusInternal(keepCurrentRegion = true) }, 90L)
                }
            }
            return
        }
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()?.trim().orEmpty()
        if (pkg.isEmpty() || isTransientOverlayPackage(pkg)) return
        if (pkg == currentForegroundPackage) {
            // Same-app sub-window / dialog opened or closed (e.g. comment drawer, popup): re-anchor gently after transition settles
            if (boxNavModeActive) {
                mainHandler.postDelayed({ if (boxNavModeActive) refreshBoxNavFocusInternal(keepCurrentRegion = true) }, 380L)
            }
            return
        }
        currentForegroundPackage = pkg
        if (boxNavModeActive) {
            mainHandler.postDelayed({ if (boxNavModeActive) refreshBoxNavFocusInternal(keepCurrentRegion = false) }, 320L)
            mainHandler.postDelayed({ if (boxNavModeActive) refreshBoxNavFocusInternal(keepCurrentRegion = true) }, 620L)
        }
        onForegroundPackageChanged?.invoke(pkg)
    }

    override fun onInterrupt() {
        clearAcceptedKeys()
    }

    private fun isExternalRemoteDevice(event: KeyEvent): Boolean {
        if (event.deviceId <= 0) return false
        val device: InputDevice = event.device ?: return false
        val externalFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            device.isExternal
        } else {
            false
        }
        return isVerifiedExternalRemote(
            apiLevel = Build.VERSION.SDK_INT,
            isExternal = externalFlag,
            isVirtual = device.isVirtual,
            deviceId = event.deviceId,
            deviceName = device.name,
            connectedRemoteName = activeRemoteName,
        )
    }

    internal fun processKeyEdge(
        enabled: Boolean,
        isExternalDevice: Boolean,
        keyCode: Int,
        action: Int,
        repeatCount: Int,
        boundKeys: Set<Int>,
        handler: ((Int, Boolean) -> Boolean)?,
    ): Boolean = processKeyEdge(
        enabled = enabled,
        isExternalDevice = isExternalDevice,
        keyCode = keyCode,
        scanCode = 0,
        action = action,
        repeatCount = repeatCount,
        boundKeys = boundKeys,
        boundScanCodes = emptySet(),
        handler = handler?.let { h -> { kc, _, down -> h(kc, down) } },
    )

    internal fun processKeyEdge(
        enabled: Boolean,
        isExternalDevice: Boolean,
        keyCode: Int,
        scanCode: Int,
        action: Int,
        repeatCount: Int,
        boundKeys: Set<Int>,
        boundScanCodes: Set<Int>,
        handler: ((Int, Int, Boolean) -> Boolean)?,
    ): Boolean {
        val tok = edgeToken(keyCode, scanCode)
        if (action == KeyEvent.ACTION_UP) {
            val wasAccepted = synchronized(acceptedDownLock) { acceptedDownKeys.remove(tok) }
            if (!wasAccepted) return false
            handler?.invoke(keyCode, scanCode, false)
            return true
        }
        if (action != KeyEvent.ACTION_DOWN) return false
        if (!shouldInterceptKeyEvent(enabled, isExternalDevice, keyCode, scanCode, boundKeys, boundScanCodes)) {
            return false
        }
        val activeHandler = handler ?: return false
        if (repeatCount == 0) {
            val accepted = activeHandler.invoke(keyCode, scanCode, true)
            synchronized(acceptedDownLock) {
                if (accepted) {
                    acceptedDownKeys.add(tok)
                } else {
                    acceptedDownKeys.remove(tok)
                }
            }
            return accepted
        }
        return synchronized(acceptedDownLock) { tok in acceptedDownKeys }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val external = isExternalRemoteDevice(event)
        if (external && event.repeatCount == 0) {
            Log.d(
                "10RemoteHub",
                "a11y key action=${event.action} kc=${event.keyCode} sc=${event.scanCode} learn=$learningMode intercept=$interceptEnabled boundKc=$suppressedKeyCodes boundSc=$suppressedScanCodes",
            )
        }
        if (learningMode && external) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                onLearningKey?.invoke(event.keyCode, event.scanCode, true)
            } else if (event.action == KeyEvent.ACTION_UP) {
                onLearningKey?.invoke(event.keyCode, event.scanCode, false)
            }
            return true
        }
        // When Key Cheat-Sheet HUD is open, BACK cleanly dismisses it without backing out of current app!
        if (external && handleHudBackKeyEvent(event)) {
            return true
        }
        // When Nine-Key T9 overlay is active, capture keypad/D-pad/OK/Back cleanly without leaking!
        if (external && handleNineKeyKeyEvent(event)) {
            return true
        }
        // When Universal Box-Navigation mode is active, handle D-pad/OK/Back spatial focus jumps!
        if (external && handleBoxNavKeyEvent(event)) {
            return true
        }
        // When Virtual Mouse / Cursor Mode is active (or finishing a swallowed UP), handle D-pad/OK/Back first;
        // other keys (like Doubao HOLD_POINT or the CURSOR_TOGGLE key) still fall through cleanly!
        if (external && handleCursorModeKeyEvent(event)) {
            return true
        }
        return processKeyEdge(
            enabled = interceptEnabled,
            isExternalDevice = external,
            keyCode = event.keyCode,
            scanCode = event.scanCode,
            action = event.action,
            repeatCount = event.repeatCount,
            boundKeys = suppressedKeyCodes,
            boundScanCodes = suppressedScanCodes,
            handler = onInterceptedKey,
        )
    }

    fun performScroll(up: Boolean) {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.5f
        val startY = dm.heightPixels * if (up) 0.30f else 0.74f
        val endY = dm.heightPixels * if (up) 0.74f else 0.30f
        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 220)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun performSwipeHorizontal(toLeft: Boolean) {
        val dm = resources.displayMetrics
        val y = dm.heightPixels * 0.5f
        val startX = dm.widthPixels * if (toLeft) 0.80f else 0.20f
        val endX = dm.widthPixels * if (toLeft) 0.20f else 0.80f
        val path = Path().apply {
            moveTo(startX, y)
            lineTo(endX, y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 220)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun performTapCenter() = performTapNormalized(0.5f, 0.5f)

    fun performTapNormalized(nx: Float, ny: Float) {
        val (w, h) = getFullScreenSize()
        val x = (nx.coerceIn(0.02f, 0.98f) * w)
        val y = (ny.coerceIn(0.02f, 0.98f) * h)
        performTapAtPixels(x, y)
    }

    fun performTapAtPixels(px: Float, py: Float) {
        val (w, h) = getFullScreenSize()
        val x = px.coerceIn(2f, (w - 2).toFloat())
        val y = py.coerceIn(2f, (h - 2).toFloat())
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 45)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    /**
     * Press and continuously hold a finger at normalized screen coordinate `(nx, ny)` using Android's
     * continuable stroke API (API 26+) until [stopHoldPoint] is called (e.g., holding Doubao IME's
     * spacebar for voice dictation, or WeChat's hold-to-talk button).
     */
    fun isHoldingPoint(): Boolean = synchronized(holdLock) { holdActive }

    fun startHoldPoint(nx: Float, ny: Float) {
        val (w, h) = getFullScreenSize()
        val x = (nx.coerceIn(0.02f, 0.98f) * w)
        val y = (ny.coerceIn(0.02f, 0.98f) * h)
        Log.d("10RemoteHub", "startHoldPoint nx=$nx ny=$ny -> px=($x,$y) screen=($w,$h)")
        val sessionId: Long
        synchronized(holdLock) {
            holdSessionId += 1L
            sessionId = holdSessionId
            holdActive = true
            holdStartedAtMs = System.currentTimeMillis()
        }
        // NOTE: Do NOT add a new WindowManager overlay while dispatching a continuable stroke;
        // Android immediately cancels active dispatchGesture strokes when a new window appears!
        // A zero-length continuable stroke (moveTo only) is cancelled ~10 ms after ACTION_DOWN on
        // Android 16 / HyperOS without delivering ACTION_UP, leaving Doubao's "松手结束" stuck. Wobbling
        // 1 px between two points keeps the stroke alive and lets stopHoldPoint end it with a real UP.
        val initialStroke = GestureDescription.StrokeDescription(holdWobblePath(x, y, toRight = true), 0L, HOLD_SEGMENT_MS, true)
        dispatchContinuableHold(sessionId, x, y, initialStroke, atRight = true)
    }

    fun stopHoldPoint() {
        Log.d("10RemoteHub", "stopHoldPoint")
        synchronized(holdLock) {
            holdActive = false
        }
        hideTouchFeedbackDot()
    }

    private fun holdWobblePath(x: Float, y: Float, toRight: Boolean): Path = Path().apply {
        if (toRight) {
            moveTo(x, y)
            lineTo(x + 1f, y)
        } else {
            moveTo(x + 1f, y)
            lineTo(x, y)
        }
    }

    private fun dispatchContinuableHold(
        sessionId: Long,
        x: Float,
        y: Float,
        stroke: GestureDescription.StrokeDescription,
        atRight: Boolean,
    ) {
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (!stroke.willContinue()) return
                    val shouldContinue: Boolean
                    synchronized(holdLock) {
                        val withinCap = (System.currentTimeMillis() - holdStartedAtMs) < 60_000L
                        shouldContinue = holdActive && sessionId == holdSessionId && withinCap
                        if (!withinCap && sessionId == holdSessionId) {
                            holdActive = false
                        }
                    }
                    val nextPath = holdWobblePath(x, y, toRight = !atRight)
                    if (shouldContinue) {
                        val nextStroke = stroke.continueStroke(nextPath, 0L, HOLD_SEGMENT_MS, true)
                        dispatchContinuableHold(sessionId, x, y, nextStroke, !atRight)
                    } else if (sessionId == holdSessionId) {
                        hideTouchFeedbackDot()
                        val endStroke = stroke.continueStroke(nextPath, 0L, 40L, false)
                        dispatchContinuableHold(sessionId, x, y, endStroke, !atRight)
                    }
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    Log.w("10RemoteHub", "holdPoint gesture cancelled at ($x,$y)")
                    synchronized(holdLock) {
                        if (sessionId == holdSessionId) {
                            holdActive = false
                        }
                    }
                    hideTouchFeedbackDot()
                }
            },
            null,
        )
        if (!ok) {
            Log.w("10RemoteHub", "dispatchGesture returned false for holdPoint at ($x,$y)")
            synchronized(holdLock) {
                if (sessionId == holdSessionId) {
                    holdActive = false
                }
            }
            hideTouchFeedbackDot()
        }
    }

    fun performDoubleTapCenter() {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.5f
        val y = dm.heightPixels * 0.5f
        val p1 = Path().apply { moveTo(x, y) }
        val p2 = Path().apply { moveTo(x, y) }
        val s1 = GestureDescription.StrokeDescription(p1, 0, 40)
        val s2 = GestureDescription.StrokeDescription(p2, 90, 40)
        dispatchGesture(
            GestureDescription.Builder().addStroke(s1).addStroke(s2).build(),
            null,
            null,
        )
    }

    fun clickNodeByLabel(label: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val nodes = root.findAccessibilityNodeInfosByText(label)
        val target = nodes.firstOrNull { it.isClickable } ?: nodes.firstOrNull() ?: return false
        return target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    // ── Universal Android Accessibility UI-Box Extraction, Box-Nav Mode & Dynamic Element Picker ──

    private fun extractSubtreeTextSummary(node: AccessibilityNodeInfo, maxDepth: Int = 3): String {
        val ownDesc = node.contentDescription?.toString()?.trim().orEmpty()
        if (ownDesc.isNotBlank() && AndroidUiElementEngine.extractSemanticLabel(ownDesc).isNotBlank()) {
            return ownDesc.take(64)
        }
        val pieces = ArrayList<String>(4)
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || pieces.size >= 4) return
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            val txt = n.text?.toString()?.trim().orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                n.hintText?.toString()?.trim().orEmpty()
            } else ""
            val candidate = desc.ifBlank { txt.ifBlank { hint } }
            if (candidate.isNotBlank() && pieces.none { it.contains(candidate, ignoreCase = true) }) {
                pieces.add(candidate)
            }
            if (depth >= maxDepth) return
            val count = n.childCount.coerceAtMost(10)
            for (i in 0 until count) {
                walk(runCatching { n.getChild(i) }.getOrNull(), depth + 1)
                if (pieces.size >= 4) break
            }
        }
        walk(node, 0)
        return pieces.joinToString(" ").take(64)
    }

    private fun extractFirstViewId(node: AccessibilityNodeInfo, maxDepth: Int = 2): String {
        val own = runCatching { node.viewIdResourceName?.trim().orEmpty() }.getOrDefault("")
        if (own.isNotBlank()) return own
        if (maxDepth <= 0) return ""
        val count = node.childCount.coerceAtMost(6)
        for (i in 0 until count) {
            val ch = runCatching { node.getChild(i) }.getOrNull() ?: continue
            val sub = extractFirstViewId(ch, maxDepth - 1)
            if (sub.isNotBlank()) return sub
        }
        return ""
    }

    private fun hasClickableDescendant(node: AccessibilityNodeInfo, maxDepth: Int = 2): Boolean {
        if (maxDepth <= 0) return false
        val count = node.childCount.coerceAtMost(8)
        for (i in 0 until count) {
            val ch = runCatching { node.getChild(i) }.getOrNull() ?: continue
            if (!ch.isVisibleToUser) continue
            val directClick = ch.isClickable ||
                ch.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
            if (directClick || hasClickableDescendant(ch, maxDepth - 1)) return true
        }
        return false
    }

    private fun collectInteractiveWindowRoots(screenH: Int): List<AccessibilityNodeInfo> {
        val roots = ArrayList<AccessibilityNodeInfo>(4)
        val selfPkg = applicationContext.packageName
        runCatching {
            val winList = windows
            if (!winList.isNullOrEmpty()) {
                for (win in winList) {
                    if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                        win.type != AccessibilityWindowInfo.TYPE_SYSTEM &&
                        win.type != AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER
                    ) {
                        continue
                    }
                    val r = win.root ?: continue
                    val pkg = r.packageName?.toString()?.trim().orEmpty()
                    if (pkg == selfPkg) continue
                    // Skip thin top status-bar / bottom gesture-bar systemui strips unless notification shade is open
                    if (pkg == "com.android.systemui") {
                        val wb = Rect()
                        win.getBoundsInScreen(wb)
                        if (wb.height() < screenH * 0.35f) continue
                    }
                    roots.add(r)
                }
            }
        }
        if (roots.isEmpty()) {
            runCatching { rootInActiveWindow }
                .getOrNull()
                ?.takeIf { it.packageName?.toString() != selfPkg }
                ?.let { roots.add(it) }
        }
        return roots
    }

    /**
     * Walks all interactive Android windows via the universal `AccessibilityWindowInfo` /
     * `AccessibilityNodeInfo` protocol (zero app-specific rules) and returns de-duplicated
     * on-screen interactive boxes sorted top-to-bottom, left-to-right.
     */
    fun collectLiveInteractiveBoxes(): List<UiBoxCandidate> {
        val (screenW, screenH) = getFullScreenSize()
        val roots = collectInteractiveWindowRoots(screenH)
        if (roots.isEmpty()) return emptyList()

        val raw = ArrayList<UiBoxCandidate>(80)
        var nextId = 1
        var visited = 0
        val maxVisited = 1100
        val minItemW = dpToPx(44f)
        val minItemH = dpToPx(34f)

        fun traverse(
            node: AccessibilityNodeInfo?,
            depth: Int,
            parentIsList: Boolean,
            insideScrollable: Boolean,
        ) {
            if (node == null || visited >= maxVisited || depth > 36) return
            visited += 1
            if (!node.isVisibleToUser) return

            val rect = Rect()
            node.getBoundsInScreen(rect)
            // Prune completely off-screen containers/ViewPager pages immediately (saves hundreds of Binder IPCs!)
            if (rect.right <= 2 || rect.bottom <= 2 || rect.left >= screenW - 2 || rect.top >= screenH - 2) {
                return
            }

            val cls = node.className?.toString().orEmpty()
            val isListContainer = node.isScrollable ||
                cls.contains("RecyclerView", ignoreCase = true) ||
                cls.contains("ListView", ignoreCase = true) ||
                cls.contains("GridView", ignoreCase = true) ||
                cls.contains("ScrollView", ignoreCase = true)

            val explicitClickable = node.isEnabled && (
                node.isClickable ||
                    node.isCheckable ||
                    node.isEditable ||
                    node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
                )

            val clLeft = rect.left.coerceIn(0, screenW)
            val clTop = rect.top.coerceIn(0, screenH)
            val clRight = rect.right.coerceIn(0, screenW)
            val clBottom = rect.bottom.coerceIn(0, screenH)
            val w = clRight - clLeft
            val h = clBottom - clTop

            // Support AdapterView / RecyclerView item cards where OnItemClickListener sits on the list parent
            val implicitListCard = !explicitClickable &&
                parentIsList &&
                node.isEnabled &&
                w >= minItemW &&
                h >= minItemH &&
                !hasClickableDescendant(node, maxDepth = 2)

            // Skip wide cards inside scrollable lists that are >85% clipped off the bottom/top edge behind fixed bars
            val isClippedScrollSliver = insideScrollable &&
                w > screenW * 36 / 100 &&
                h < dpToPx(86f) &&
                (clBottom >= screenH - dpToPx(96f) || clTop <= dpToPx(88f))

            if ((explicitClickable || implicitListCard) &&
                !isClippedScrollSliver &&
                w >= dpToPx(16f) &&
                h >= dpToPx(16f)
            ) {
                val rawLabel = extractSubtreeTextSummary(node, maxDepth = 3)
                val sem = AndroidUiElementEngine.extractSemanticLabel(rawLabel)
                val vid = extractFirstViewId(node, maxDepth = 2)
                val pkg = node.packageName?.toString().orEmpty()
                raw.add(
                    UiBoxCandidate(
                        id = nextId++,
                        packageName = pkg,
                        viewId = vid,
                        className = cls,
                        rawLabel = rawLabel,
                        semanticLabel = sem,
                        left = clLeft,
                        top = clTop,
                        right = clRight,
                        bottom = clBottom,
                        clickable = true,
                        scrollable = node.isScrollable,
                        insideScrollable = insideScrollable,
                    )
                )
                // Once a self-contained button/card (< 55% width & < 36% height) is captured, skip recursing into its decorative children
                if (!isListContainer && w <= screenW * 55 / 100 && h <= screenH * 36 / 100) {
                    return
                }
            }

            val nextInsideScrollable = insideScrollable || isListContainer
            val count = node.childCount.coerceAtMost(96)
            for (i in 0 until count) {
                if (visited >= maxVisited) break
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                traverse(child, depth + 1, isListContainer, nextInsideScrollable)
            }
        }

        for (r in roots) {
            traverse(r, 0, parentIsList = false, insideScrollable = false)
        }
        return AndroidUiElementEngine.deduplicateInteractiveBoxes(
            rawBoxes = raw,
            screenW = screenW,
            screenH = screenH,
            minSizePx = dpToPx(18f),
        )
    }

    fun toggleBoxNavMode(): Boolean {
        val next = !boxNavModeActive
        setBoxNavMode(next)
        return next
    }

    fun setBoxNavMode(enabled: Boolean) {
        if (boxNavModeActive == enabled) return
        if (enabled) {
            if (cursorModeActive) setCursorMode(false)
            if (nineKeyActive) setNineKeyMode(false)
            if (hudVisible) hideHudOverlay()
        }
        boxNavModeActive = enabled
        Log.d("10RemoteHub", "setBoxNavMode enabled=$enabled")
        if (enabled) {
            mainHandler.post { showBoxNavOverlayInternal() }
        } else {
            synchronized(boxNavLock) {
                boxNavConsumedDownKeys.clear()
                boxNavCurrentBox = null
            }
            mainHandler.post { hideBoxNavOverlayInternal() }
        }
        onBoxNavModeChanged?.invoke(enabled)
    }

    private fun showBoxNavOverlayInternal() {
        hideBoxNavOverlayInternal()
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val (screenW, screenH) = getFullScreenSize()
        val boxes = collectLiveInteractiveBoxes()
        val initial = AndroidUiElementEngine.pickInitialFocusBox(boxes, screenW, screenH)
        synchronized(boxNavLock) {
            boxNavCurrentBox = initial
        }

        val frameView = object : View(this) {
            private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(230, 255, 255, 255)
                style = Paint.Style.STROKE
                strokeWidth = dpToPx(4.8f).toFloat()
            }
            private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(10, 132, 255)
                style = Paint.Style.STROKE
                strokeWidth = dpToPx(2.8f).toFloat()
            }
            private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(34, 10, 132, 255)
                style = Paint.Style.FILL
            }
            private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(180, 16, 185, 129)
                style = Paint.Style.STROKE
                strokeWidth = dpToPx(3.6f).toFloat()
            }

            override fun onDraw(canvas: Canvas) {
                val box = synchronized(boxNavLock) { boxNavCurrentBox } ?: return
                val winLoc = IntArray(2)
                getLocationOnScreen(winLoc)
                val ox = winLoc[0].toFloat()
                val oy = winLoc[1].toFloat()
                val pad = dpToPx(2f).toFloat()
                val rf = RectF(
                    (box.left - ox - pad).coerceAtLeast(2f),
                    (box.top - oy - pad).coerceAtLeast(2f),
                    (box.right - ox + pad).coerceAtMost(width - 2f),
                    (box.bottom - oy + pad).coerceAtMost(height - 2f),
                )
                val r = dpToPx(10f).toFloat()
                canvas.drawRoundRect(rf, r, r, fillPaint)
                canvas.drawRoundRect(rf, r, r, haloPaint)
                canvas.drawRoundRect(rf, r, r, borderPaint)

                val now = SystemClock.uptimeMillis()
                if (now < boxNavClickPulseUntilMs) {
                    val prog = 1f - ((boxNavClickPulseUntilMs - now).toFloat() / 220f).coerceIn(0f, 1f)
                    val grow = dpToPx(8f) * prog
                    pulsePaint.alpha = ((1f - prog) * 220f).toInt().coerceIn(0, 220)
                    val pf = RectF(rf.left - grow, rf.top - grow, rf.right + grow, rf.bottom + grow)
                    canvas.drawRoundRect(pf, r + grow * 0.5f, r + grow * 0.5f, pulsePaint)
                    postInvalidateOnAnimation()
                }
            }
        }

        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        val fullParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).enableFullScreenCutoutLayout().apply {
            gravity = Gravity.TOP or Gravity.START
        }

        val hintPill = TextView(this).apply {
            text = formatBoxNavHintText(initial, boxes.size)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dpToPx(12f), dpToPx(5f), dpToPx(12f), dpToPx(5f))
            background = GradientDrawable().apply {
                cornerRadius = dpToPx(99f).toFloat()
                setColor(Color.argb(215, 15, 23, 42))
                setStroke(dpToPx(1f), Color.argb(120, 10, 132, 255))
            }
        }
        val hintParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dpToPx(44f)
        }

        runCatching {
            wm.addView(frameView, fullParams)
            wm.addView(hintPill, hintParams)
            boxNavOverlayView = frameView
            boxNavHintView = hintPill
        }
    }

    private fun formatBoxNavHintText(box: UiBoxCandidate?, totalCount: Int): String {
        if (box == null || totalCount == 0) {
            return "框选模式 · 当前页未声明控件框 · 按返回退出"
        }
        return "框选：${box.displayTitle()} · 方向键跳格 · 确定点 · 返回退出"
    }

    private fun hideBoxNavOverlayInternal() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        boxNavOverlayView?.let { v -> runCatching { wm?.removeViewImmediate(v) } }
        boxNavHintView?.let { v -> runCatching { wm?.removeViewImmediate(v) } }
        boxNavOverlayView = null
        boxNavHintView = null
    }

    private fun refreshBoxNavFocusInternal(keepCurrentRegion: Boolean) {
        if (!boxNavModeActive) return
        val (screenW, screenH) = getFullScreenSize()
        val live = collectLiveInteractiveBoxes()
        val prev = synchronized(boxNavLock) { boxNavCurrentBox }
        if (keepCurrentRegion && live.isEmpty() && prev != null) {
            // Never wipe out active user focus on a transient empty accessibility snapshot during video/danmaku frames!
            return
        }
        val next = if (keepCurrentRegion && prev != null && live.isNotEmpty()) {
            // 1) If the currently focused control is still sitting in place, lock onto its exact settled bounds
            live.firstOrNull { AndroidUiElementEngine.intersectionOverUnion(prev, it) > 0.65f }
                // 2) Otherwise track it by semantic/viewId identity or nearest spatial neighbor
                ?: AndroidUiElementEngine.findBestMatchingUiElement(
                    UiElementSelector.fromCandidate(prev, screenW, screenH),
                    live,
                    screenW,
                    screenH,
                    minScore = 44f,
                )
                ?: AndroidUiElementEngine.pickInitialFocusBox(live, screenW, screenH, prev.centerX to prev.centerY)
        } else {
            AndroidUiElementEngine.pickInitialFocusBox(live, screenW, screenH)
        }
        synchronized(boxNavLock) {
            boxNavCurrentBox = next
        }
        boxNavHintView?.text = formatBoxNavHintText(next, live.size)
        boxNavOverlayView?.invalidate()
    }

    fun handleSyntheticBoxNavKey(keyCode: Int, down: Boolean): Boolean {
        if (!boxNavModeActive && !down) {
            return synchronized(boxNavLock) {
                boxNavConsumedDownKeys.remove(keyCode)
            }
        }
        val action = if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
        return handleBoxNavKeyEvent(KeyEvent(action, keyCode))
    }

    private fun handleBoxNavKeyEvent(event: KeyEvent): Boolean {
        val kc = event.keyCode
        if (event.action == KeyEvent.ACTION_UP) {
            return synchronized(boxNavLock) {
                boxNavConsumedDownKeys.remove(kc)
            }
        }
        if (!boxNavModeActive || !isCursorControlKey(kc)) return false
        if (event.action != KeyEvent.ACTION_DOWN) return false

        synchronized(boxNavLock) { boxNavConsumedDownKeys.add(kc) }

        when (kc) {
            KeyEvent.KEYCODE_BACK -> {
                if (event.repeatCount == 0) {
                    setBoxNavMode(false)
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (event.repeatCount == 0) {
                    mainHandler.post {
                        val (screenW, screenH) = getFullScreenSize()
                        val live = collectLiveInteractiveBoxes()
                        val cur = synchronized(boxNavLock) { boxNavCurrentBox }
                            ?: AndroidUiElementEngine.pickInitialFocusBox(live, screenW, screenH)
                        if (cur != null) {
                            synchronized(boxNavLock) { boxNavCurrentBox = cur }
                            boxNavClickPulseUntilMs = SystemClock.uptimeMillis() + 220L
                            boxNavOverlayView?.invalidate()
                            Log.d("10RemoteHub", "boxNav click '${cur.displayTitle()}' at (${cur.centerX}, ${cur.centerY})")
                            performTapAtPixels(cur.centerX, cur.centerY)
                            mainHandler.postDelayed({
                                if (boxNavModeActive) refreshBoxNavFocusInternal(keepCurrentRegion = false)
                            }, 360L)
                        }
                    }
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (event.repeatCount == 0 || event.repeatCount % 3 == 0) {
                    val dir = when (kc) {
                        KeyEvent.KEYCODE_DPAD_UP -> NavDirection.UP
                        KeyEvent.KEYCODE_DPAD_DOWN -> NavDirection.DOWN
                        KeyEvent.KEYCODE_DPAD_LEFT -> NavDirection.LEFT
                        else -> NavDirection.RIGHT
                    }
                    mainHandler.post {
                        stepBoxNavInDirectionInternal(dir)
                    }
                }
                return true
            }
            else -> return false
        }
    }

    private fun stepBoxNavInDirectionInternal(dir: NavDirection) {
        if (!boxNavModeActive) return
        val (screenW, screenH) = getFullScreenSize()
        val live = collectLiveInteractiveBoxes()
        if (live.isEmpty()) {
            boxNavHintView?.text = formatBoxNavHintText(null, 0)
            boxNavOverlayView?.invalidate()
            return
        }
        val prev = synchronized(boxNavLock) { boxNavCurrentBox }
        val anchoredCurrent = if (prev != null) {
            live.minByOrNull { b ->
                kotlin.math.hypot((b.centerX - prev.centerX).toDouble(), (b.centerY - prev.centerY).toDouble())
            } ?: live.first()
        } else {
            AndroidUiElementEngine.pickInitialFocusBox(live, screenW, screenH) ?: live.first()
        }

        val next = if (prev == null) {
            anchoredCurrent
        } else {
            AndroidUiElementEngine.findNextBoxInDirection(anchoredCurrent, live, dir)
        }

        val shouldScrollFeedFirst = (dir == NavDirection.DOWN || dir == NavDirection.UP) &&
            anchoredCurrent.insideScrollable &&
            (next == null || !next.insideScrollable)

        if (next != null && !shouldScrollFeedFirst) {
            Log.d("10RemoteHub", "boxNav step $dir from '${anchoredCurrent.displayTitle()}' -> '${next.displayTitle()}' total=${live.size}")
            synchronized(boxNavLock) { boxNavCurrentBox = next }
            boxNavHintView?.text = formatBoxNavHintText(next, live.size)
            boxNavOverlayView?.invalidate()
        } else if (dir == NavDirection.DOWN || dir == NavDirection.UP) {
            // Reached bottom/top edge of visible scrollable cards -> auto-scroll half a screen and snap to newly revealed card!
            val fallbackChromeBox = next
            val anchorX = anchoredCurrent.centerX
            val prevTitle = anchoredCurrent.displayTitle()
            val prevTop = anchoredCurrent.top
            val scrollUp = (dir == NavDirection.UP)
            val startY = screenH * if (scrollUp) 0.34f else 0.72f
            val endY = screenH * if (scrollUp) 0.72f else 0.34f
            Log.d("10RemoteHub", "boxNav edge-scroll $dir from '$prevTitle'")
            val path = Path().apply {
                moveTo(screenW * 0.5f, startY)
                lineTo(screenW * 0.5f, endY)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0, 190)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
            mainHandler.postDelayed({
                if (!boxNavModeActive) return@postDelayed
                val afterBoxes = collectLiveInteractiveBoxes()
                val afterScrollable = afterBoxes.filter { it.insideScrollable }
                val sameUnmoved = afterScrollable.any {
                    it.displayTitle() == prevTitle && kotlin.math.abs(it.top - prevTop) < dpToPx(18f)
                }
                val landed = if (sameUnmoved && fallbackChromeBox != null) {
                    // Feed was already at scroll limit -> step out into top/bottom chrome bar!
                    fallbackChromeBox
                } else if (afterScrollable.isNotEmpty()) {
                    val targetY = screenH * if (dir == NavDirection.DOWN) 0.56f else 0.38f
                    afterScrollable
                        .filterNot { it.displayTitle() == prevTitle }
                        .ifEmpty { afterScrollable }
                        .minByOrNull { b ->
                            kotlin.math.abs(b.centerX - anchorX) * 1.4f + kotlin.math.abs(b.centerY - targetY)
                        }
                } else {
                    fallbackChromeBox
                }
                if (landed != null) {
                    Log.d("10RemoteHub", "boxNav edge-scroll landed -> '${landed.displayTitle()}'")
                    synchronized(boxNavLock) { boxNavCurrentBox = landed }
                    boxNavHintView?.text = formatBoxNavHintText(landed, afterBoxes.size)
                    boxNavOverlayView?.invalidate()
                }
            }, 340L)
        }
    }

    /**
     * Ultra-low-latency (~10ms) in-target-process indexed lookup via `findAccessibilityNodeInfosByViewId`
     * and `findAccessibilityNodeInfosByText` so pressing a remote button never walks 1000+ unrelated views.
     */
    private fun collectFastIndexedCandidates(
        selector: UiElementSelector,
        screenW: Int,
        screenH: Int,
    ): List<UiBoxCandidate> {
        val hasViewId = selector.viewId.contains(":id/")
        val hasSem = selector.semanticLabel.isNotBlank()
        if (!hasViewId && !hasSem) return emptyList()

        val roots = collectInteractiveWindowRoots(screenH)
        if (roots.isEmpty()) return emptyList()

        val hitNodes = ArrayList<AccessibilityNodeInfo>(16)
        for (r in roots) {
            if (hasViewId) {
                runCatching { r.findAccessibilityNodeInfosByViewId(selector.viewId) }
                    .getOrNull()
                    ?.let { hitNodes.addAll(it) }
            }
            if (hasSem) {
                runCatching { r.findAccessibilityNodeInfosByText(selector.semanticLabel) }
                    .getOrNull()
                    ?.let { hitNodes.addAll(it) }
            }
        }
        if (hitNodes.isEmpty()) return emptyList()

        val raw = ArrayList<UiBoxCandidate>(hitNodes.size)
        var nextId = 1
        for (hit in hitNodes) {
            if (!hit.isVisibleToUser) continue
            // Walk up at most 3 parent hops if the matched text node sits inside a clickable parent wrapper
            var target: AccessibilityNodeInfo = hit
            var hops = 0
            while (hops < 3 && !(target.isClickable || target.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })) {
                val p = runCatching { target.parent }.getOrNull() ?: break
                target = p
                hops += 1
            }
            if (!target.isVisibleToUser) continue
            val rect = Rect()
            target.getBoundsInScreen(rect)
            if (rect.right <= 2 || rect.bottom <= 2 || rect.left >= screenW - 2 || rect.top >= screenH - 2) continue
            val clLeft = rect.left.coerceIn(0, screenW)
            val clTop = rect.top.coerceIn(0, screenH)
            val clRight = rect.right.coerceIn(0, screenW)
            val clBottom = rect.bottom.coerceIn(0, screenH)
            val rawLabel = extractSubtreeTextSummary(target, maxDepth = 2)
            val sem = AndroidUiElementEngine.extractSemanticLabel(rawLabel)
            val vid = extractFirstViewId(target, maxDepth = 1)
            raw.add(
                UiBoxCandidate(
                    id = nextId++,
                    packageName = target.packageName?.toString().orEmpty(),
                    viewId = vid,
                    className = target.className?.toString().orEmpty(),
                    rawLabel = rawLabel,
                    semanticLabel = sem,
                    left = clLeft,
                    top = clTop,
                    right = clRight,
                    bottom = clBottom,
                    clickable = true,
                )
            )
        }
        return AndroidUiElementEngine.deduplicateInteractiveBoxes(raw, screenW, screenH, dpToPx(16f))
    }

    /**
     * Dynamically locates a previously captured UI control in the current live accessibility tree
     * (even if dynamic layout elements shifted its Y/X position!) and clicks its live center.
     */
    fun performClickUiElement(selectorJson: String): Boolean {
        val t0 = SystemClock.uptimeMillis()
        val selector = UiElementSelector.fromJsonOrNull(selectorJson) ?: return false
        val (screenW, screenH) = getFullScreenSize()
        val fastCandidates = collectFastIndexedCandidates(selector, screenW, screenH)
        val matched = AndroidUiElementEngine.findBestMatchingUiElement(
            selector = selector,
            candidates = fastCandidates,
            screenW = screenW,
            screenH = screenH,
        ) ?: AndroidUiElementEngine.findBestMatchingUiElement(
            selector = selector,
            candidates = collectLiveInteractiveBoxes(),
            screenW = screenW,
            screenH = screenH,
        )
        val elapsedMs = SystemClock.uptimeMillis() - t0
        return if (matched != null) {
            Log.d(
                "10RemoteHub",
                "performClickUiElement(${elapsedMs}ms) matched '${matched.displayTitle()}' viewId=${matched.viewId} at (${matched.centerX}, ${matched.centerY}) vs anchor (${selector.anchorNx * screenW}, ${selector.anchorNy * screenH})",
            )
            showTransientTargetFlash(matched)
            performTapAtPixels(matched.centerX, matched.centerY)
            true
        } else {
            Log.w("10RemoteHub", "performClickUiElement(${elapsedMs}ms) fallback to anchor (${selector.anchorNx}, ${selector.anchorNy})")
            performTapNormalized(selector.anchorNx, selector.anchorNy)
            false
        }
    }

    private fun showTransientTargetFlash(box: UiBoxCandidate) {
        mainHandler.post {
            hideTargetFlashOverlayInternal()
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
            val v = object : View(this) {
                private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(16, 185, 129)
                    style = Paint.Style.STROKE
                    strokeWidth = dpToPx(3f).toFloat()
                }
                private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(45, 16, 185, 129)
                    style = Paint.Style.FILL
                }
                override fun onDraw(canvas: Canvas) {
                    val winLoc = IntArray(2)
                    getLocationOnScreen(winLoc)
                    val ox = winLoc[0].toFloat()
                    val oy = winLoc[1].toFloat()
                    val rf = RectF(
                        box.left - ox,
                        box.top - oy,
                        box.right - ox,
                        box.bottom - oy,
                    )
                    val r = dpToPx(10f).toFloat()
                    canvas.drawRoundRect(rf, r, r, fill)
                    canvas.drawRoundRect(rf, r, r, p)
                }
            }
            val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                flags,
                PixelFormat.TRANSLUCENT,
            ).enableFullScreenCutoutLayout()
            runCatching {
                wm.addView(v, params)
                targetFlashOverlayView = v
            }
            mainHandler.postDelayed({ hideTargetFlashOverlayInternal() }, 210L)
        }
    }

    private fun hideTargetFlashOverlayInternal() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        targetFlashOverlayView?.let { v -> runCatching { wm?.removeViewImmediate(v) } }
        targetFlashOverlayView = null
    }

    /**
     * Interactive cross-app UI Element Picker overlay:
     * Stage 1 (Browse): User navigates freely to any app/screen and taps "识别当前屏按钮".
     * Stage 2 (Pick): Highlights all detected universal accessibility controls as clickable boxes;
     * tapping any box locks onto its semantic identity + viewId + region so future clicks track it dynamically!
     */
    fun showUiElementPickerOverlay(
        startInBrowseMode: Boolean = true,
        onConfirm: (UiElementSelector) -> Unit,
        onCancel: () -> Unit,
    ) {
        mainHandler.post {
            hidePointPickerOverlayInternal()
            hideUiElementPickerOverlayInternal()
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: run {
                onCancel()
                return@post
            }
            val (screenW, screenH) = getFullScreenSize()
            var isCapturing = !startInBrowseMode
            var detectedBoxes: List<UiBoxCandidate> = emptyList()
            var selectedBox: UiBoxCandidate? = null

            val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

            val canvasParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                baseFlags,
                PixelFormat.TRANSLUCENT,
            ).enableFullScreenCutoutLayout().apply {
                gravity = Gravity.TOP or Gravity.START
            }

            val captureCanvas = object : View(this) {
                private val scrimPaint = Paint().apply {
                    color = Color.argb(38, 15, 23, 42)
                }
                private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(215, 10, 132, 255)
                    style = Paint.Style.STROKE
                    strokeWidth = dpToPx(1.8f).toFloat()
                    pathEffect = DashPathEffect(floatArrayOf(dpToPx(6f).toFloat(), dpToPx(4f).toFloat()), 0f)
                }
                private val boxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(22, 10, 132, 255)
                    style = Paint.Style.FILL
                }
                private val selectedBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(16, 185, 129)
                    style = Paint.Style.STROKE
                    strokeWidth = dpToPx(3.2f).toFloat()
                }
                private val selectedFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(54, 16, 185, 129)
                    style = Paint.Style.FILL
                }
                private val tagBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(228, 15, 23, 42)
                    style = Paint.Style.FILL
                }
                private val selectedTagBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(5, 150, 105)
                    style = Paint.Style.FILL
                }
                private val tagTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f, resources.displayMetrics)
                    typeface = Typeface.DEFAULT_BOLD
                }

                override fun onDraw(canvas: Canvas) {
                    val winLoc = IntArray(2)
                    getLocationOnScreen(winLoc)
                    val ox = winLoc[0].toFloat()
                    val oy = winLoc[1].toFloat()
                    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
                    val r = dpToPx(8f).toFloat()
                    for (b in detectedBoxes) {
                        val isSel = selectedBox?.id == b.id
                        val bl = b.left - ox
                        val bt = b.top - oy
                        val br = b.right - ox
                        val bb = b.bottom - oy
                        val rf = RectF(bl, bt, br, bb)
                        canvas.drawRoundRect(rf, r, r, if (isSel) selectedFillPaint else boxFillPaint)
                        canvas.drawRoundRect(rf, r, r, if (isSel) selectedBorderPaint else boxPaint)

                        val title = b.displayTitle()
                        if (isSel || (b.semanticLabel.isNotBlank() && b.width >= dpToPx(32f))) {
                            val tw = tagTextPaint.measureText(title)
                            val padH = dpToPx(5f).toFloat()
                            val tagH = dpToPx(16f).toFloat()
                            val tagLeft = bl.coerceIn(4f, (width - tw - padH * 2f - 4f).coerceAtLeast(4f))
                            val tagTop = (if (bt > tagH + 6f) bt - tagH - 2f else bt + 2f)
                            val tagRect = RectF(tagLeft, tagTop, tagLeft + tw + padH * 2f, tagTop + tagH)
                            canvas.drawRoundRect(tagRect, dpToPx(5f).toFloat(), dpToPx(5f).toFloat(), if (isSel) selectedTagBgPaint else tagBgPaint)
                            val fm = tagTextPaint.fontMetrics
                            val ty = tagTop + (tagH - (fm.descent - fm.ascent)) / 2f - fm.ascent
                            canvas.drawText(title, tagLeft + padH, ty, tagTextPaint)
                        }
                    }
                }
            }

            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dpToPx(13f), dpToPx(8f), dpToPx(10f), dpToPx(8f))
                elevation = dpToPx(16f).toFloat()
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        Color.argb(248, 255, 255, 255),
                        Color.argb(250, 244, 247, 252),
                    ),
                ).apply {
                    cornerRadius = dpToPx(99f).toFloat()
                    setStroke(dpToPx(1f), Color.argb(45, 15, 23, 42))
                }
            }

            val barParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                baseFlags,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dpToPx(54f)
            }

            val tipTv = TextView(this).apply {
                setTextColor(Color.rgb(15, 23, 42))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, dpToPx(8f), 0)
            }
            val toggleModeBtn = TextView(this).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(null, Typeface.BOLD)
                setPadding(dpToPx(11f), dpToPx(6f), dpToPx(11f), dpToPx(6f))
            }
            val cancelBtn = TextView(this).apply {
                text = "取消"
                setTextColor(Color.rgb(100, 116, 139))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dpToPx(8f), dpToPx(6f), dpToPx(8f), dpToPx(6f))
                setOnClickListener {
                    hideUiElementPickerOverlayInternal()
                    onCancel()
                }
            }
            val okBtn = TextView(this).apply {
                text = "确定"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(null, Typeface.BOLD)
                setPadding(dpToPx(12f), dpToPx(6f), dpToPx(12f), dpToPx(6f))
                background = GradientDrawable().apply {
                    setColor(Color.rgb(5, 150, 105))
                    cornerRadius = dpToPx(99f).toFloat()
                }
                setOnClickListener {
                    val chosen = selectedBox ?: return@setOnClickListener
                    val selector = UiElementSelector.fromCandidate(chosen, screenW, screenH)
                    hideUiElementPickerOverlayInternal()
                    onConfirm(selector)
                }
            }

            fun syncPickerUi() {
                if (!isCapturing) {
                    tipTv.text = "① 先打开目标界面"
                    toggleModeBtn.text = "框出屏幕按钮"
                    toggleModeBtn.setTextColor(Color.WHITE)
                    toggleModeBtn.background = GradientDrawable().apply {
                        setColor(Color.rgb(10, 132, 255))
                        cornerRadius = dpToPx(99f).toFloat()
                    }
                    okBtn.visibility = View.GONE
                    if (uiElementPickerCanvasView != null) {
                        runCatching { wm.removeViewImmediate(captureCanvas) }
                        uiElementPickerCanvasView = null
                    }
                } else {
                    if (uiElementPickerCanvasView != null) {
                        runCatching { wm.removeViewImmediate(captureCanvas) }
                        uiElementPickerCanvasView = null
                    }
                    // Scan live boxes BEFORE attaching the full-screen touch canvas so underlying windows are read cleanly!
                    detectedBoxes = collectLiveInteractiveBoxes()
                    selectedBox = null
                    tipTv.text = if (detectedBoxes.isEmpty()) "未检出控件框" else "② 点选蓝框(${detectedBoxes.size})"
                    toggleModeBtn.text = "继续翻页"
                    toggleModeBtn.setTextColor(Color.rgb(15, 23, 42))
                    toggleModeBtn.background = GradientDrawable().apply {
                        setColor(Color.argb(24, 15, 23, 42))
                        cornerRadius = dpToPx(99f).toFloat()
                    }
                    okBtn.visibility = View.GONE
                    runCatching {
                        wm.removeViewImmediate(bar)
                        wm.addView(captureCanvas, canvasParams)
                        wm.addView(bar, barParams)
                        uiElementPickerCanvasView = captureCanvas
                    }
                    captureCanvas.invalidate()
                }
            }

            captureCanvas.setOnTouchListener { _, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    val hit = AndroidUiElementEngine.pickBoxAtPoint(
                        boxes = detectedBoxes,
                        tapX = ev.rawX,
                        tapY = ev.rawY,
                        maxSnapPx = dpToPx(38f).toFloat(),
                    )
                    if (hit != null) {
                        selectedBox = hit
                        tipTv.text = "已选：${hit.displayTitle()}"
                        okBtn.visibility = View.VISIBLE
                        captureCanvas.invalidate()
                    }
                }
                true
            }

            var dragBarStartY = 0
            var dragTouchStartRawY = 0f
            tipTv.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        dragBarStartY = barParams.y
                        dragTouchStartRawY = ev.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        barParams.y = (dragBarStartY + (ev.rawY - dragTouchStartRawY).toInt())
                            .coerceIn(dpToPx(32f), screenH - dpToPx(120f))
                        runCatching { wm.updateViewLayout(bar, barParams) }
                        true
                    }
                    else -> true
                }
            }

            toggleModeBtn.setOnClickListener {
                isCapturing = !isCapturing
                syncPickerUi()
            }

            bar.addView(tipTv)
            bar.addView(toggleModeBtn)
            bar.addView(
                okBtn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dpToPx(6f) },
            )
            bar.addView(cancelBtn)

            runCatching {
                wm.addView(bar, barParams)
                uiElementPickerBarView = bar
                syncPickerUi()
            }.onFailure {
                hideUiElementPickerOverlayInternal()
                onCancel()
            }
        }
    }

    fun hideUiElementPickerOverlay() {
        mainHandler.post { hideUiElementPickerOverlayInternal() }
    }

    private fun hideUiElementPickerOverlayInternal() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        uiElementPickerCanvasView?.let { v -> runCatching { wm?.removeViewImmediate(v) } }
        uiElementPickerBarView?.let { v -> runCatching { wm?.removeViewImmediate(v) } }
        uiElementPickerCanvasView = null
        uiElementPickerBarView = null
    }
}
