package org.remotehub.android.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.view.KeyEvent
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Full set of actions supported natively on Android (aligned with Desktop where Android OS permits).
 */
enum class AndroidKeyAction(val id: String, val label: String, val shortLabel: String, val group: String) {
    NONE("none", "不执行动作（仅拦截原键）", "拦截", "其他"),
    PASSTHROUGH("passthrough", "放行原按键（保持手机默认）", "放行", "其他"),

    // 刷屏与触控手势
    SCROLL_DOWN("scroll_down", "下滑翻页 / 下一条", "下滑", "刷屏与触控"),
    SCROLL_UP("scroll_up", "上滑翻页 / 上一条", "上滑", "刷屏与触控"),
    SWIPE_LEFT("swipe_left", "向左滑屏（下一张）", "左滑", "刷屏与触控"),
    SWIPE_RIGHT("swipe_right", "向右滑屏（上一张）", "右滑", "刷屏与触控"),
    DOUBLE_TAP_LIKE("double_tap_like", "双击屏幕中心（点赞）", "点赞", "刷屏与触控"),
    TAP_CENTER("tap_center", "单击屏幕中心（播停）", "点屏", "刷屏与触控"),
    CLICK_UI_ELEMENT("click_ui_element", "点击界面按钮（自动认控件）", "点按钮", "刷屏与触控"),
    TAP_POINT("tap_point", "点击屏幕指定位置", "定点", "刷屏与触控"),
    HOLD_POINT("hold_point", "按住屏幕指定位置（如豆包语音）", "按住", "刷屏与触控"),
    BOX_NAV_TOGGLE("box_nav_toggle", "开关框选导航（方向键跳格子）", "框选", "刷屏与触控"),
    CURSOR_TOGGLE("cursor_toggle", "开关虚拟鼠标（光标模式）", "鼠标", "刷屏与触控"),

    // 系统控制 (Android Accessibility GLOBAL_ACTION_*)
    BACK("back", "返回上一页", "返回", "系统控制"),
    HOME("home", "回到桌面", "桌面", "系统控制"),
    RECENTS("recents", "切换最近任务", "多任务", "系统控制"),
    NOTIFICATIONS("notifications", "下拉通知栏", "通知", "系统控制"),
    QUICK_SETTINGS("quick_settings", "下拉控制中心", "控中心", "系统控制"),
    SCREENSHOT("screenshot", "系统截屏", "截屏", "系统控制"),
    LOCK_SCREEN("lock_screen", "立即锁屏", "锁屏", "系统控制"),
    HUD_TOGGLE("hud_toggle", "开关按键速查浮层", "速查", "系统控制"),

    // 媒体与音量
    VOLUME_UP("volume_up", "音量 +", "音+", "媒体控制"),
    VOLUME_DOWN("volume_down", "音量 −", "音−", "媒体控制"),
    MUTE("mute", "静音", "静音", "媒体控制"),
    PLAY_PAUSE("play_pause", "播放 / 暂停", "播停", "媒体控制"),
    NEXT_TRACK("next_track", "下一首", "下首", "媒体控制"),
    PREVIOUS_TRACK("previous_track", "上一首", "上首", "媒体控制"),

    // 应用、文件与网址
    LAUNCH_APP("launch_app", "打开指定应用", "应用", "应用与文件"),
    OPEN_FILE("open_file", "打开指定文件", "文件", "应用与文件"),
    OPEN_URL("open_url", "打开指定网页", "网页", "应用与文件"),

    // 文本、语音与动作链
    NINE_KEY_TOGGLE("nine_key_toggle", "开关九键输入法（T9 拼音）", "九键", "进阶动作"),
    TYPE_TEXT("type_text", "输入固定文本", "文本", "进阶动作"),
    VOICE_HOLD("voice_hold", "语音键（按住说话转文字）", "语音", "进阶动作"),
    MACRO("macro", "动作链（连续执行多步）", "宏", "进阶动作");

    companion object {
        fun fromId(id: String): AndroidKeyAction =
            entries.firstOrNull { it.id == id } ?: NONE
    }
}

enum class AndroidGestureSlot(val id: String, val label: String) {
    SINGLE("single", "单击"),
    DOUBLE("double", "双击"),
    LONG_PRESS("long_press", "长按"),
}

data class AndroidMacroStep(
    val action: AndroidKeyAction,
    val param: String = "",
    val delayMs: Int = 180,
)

data class AndroidActionSpec(
    val action: AndroidKeyAction = AndroidKeyAction.NONE,
    /** Primary payload: packageName, file URI, URL, fixed text, "x,y" normalized point, or JSON macro steps. */
    val param: String = "",
    /** Human-readable display label for param (e.g., app name or file name). */
    val paramLabel: String = "",
    /** Optional flag (e.g., auto-send Enter after TYPE_TEXT). */
    val sendEnter: Boolean = false,
) {
    val isAssigned: Boolean get() = action != AndroidKeyAction.NONE && action != AndroidKeyAction.PASSTHROUGH

    fun summaryText(): String = when (action) {
        AndroidKeyAction.NONE -> "已拦截（未设动作）"
        AndroidKeyAction.PASSTHROUGH -> "放行原按键"
        AndroidKeyAction.LAUNCH_APP -> "打开 ${paramLabel.ifBlank { param.ifBlank { "应用" } }}"
        AndroidKeyAction.OPEN_FILE -> "打开 ${paramLabel.ifBlank { "文件" }}"
        AndroidKeyAction.OPEN_URL -> "网页 ${paramLabel.ifBlank { param.take(20) }}"
        AndroidKeyAction.TYPE_TEXT -> "输入「${param.take(12)}」${if (sendEnter) "+回车" else ""}"
        AndroidKeyAction.CLICK_UI_ELEMENT -> paramLabel.ifBlank {
            UiElementSelector.fromJsonOrNull(param)?.friendlySummaryLabel() ?: "点击界面按钮"
        }
        AndroidKeyAction.TAP_POINT -> "点击屏幕 (${param.ifBlank { "0.50,0.50" }})"
        AndroidKeyAction.HOLD_POINT -> "按住 ${paramLabel.ifBlank { param.ifBlank { "0.50,0.93" } }}"
        AndroidKeyAction.BOX_NAV_TOGGLE -> "开关框选导航"
        AndroidKeyAction.CURSOR_TOGGLE -> "开关虚拟鼠标"
        AndroidKeyAction.HUD_TOGGLE -> "开关按键速查浮层"
        AndroidKeyAction.NINE_KEY_TOGGLE -> "开关九键输入法"
        AndroidKeyAction.MACRO -> {
            val count = AndroidKeyCatalog.deserializeMacroSteps(param).size
            "动作链（${count} 步）"
        }
        else -> action.label
    }
}

data class AndroidKeyBinding(
    val id: String = UUID.randomUUID().toString(),
    /** Android `KeyEvent.KEYCODE_*` (>0 for standard keys, 0 for vendor/unmapped keys like YouTube/Netflix). */
    val keyCode: Int,
    /** Hardware Linux evdev `KeyEvent.scanCode` — distinguishes vendor keys whose `keyCode` is 0! */
    val scanCode: Int = 0,
    /** Canonical trigger (`hid:7:82`, `scan:190`, `android:24`, etc.). */
    val trigger: String,
    /** Plain-language key label shown in UI. */
    val keyName: String,
    val single: AndroidActionSpec = AndroidActionSpec(),
    val doubleTap: AndroidActionSpec = AndroidActionSpec(),
    val longPress: AndroidActionSpec = AndroidActionSpec(),
    /** Normalized hotspot position on the remote photograph (0..1), null if learned without photo. */
    val posX: Float? = null,
    val posY: Float? = null,
) {
    val hasAnyAction: Boolean
        get() = single.isAssigned || doubleTap.isAssigned || longPress.isAssigned

    fun specFor(slot: AndroidGestureSlot): AndroidActionSpec = when (slot) {
        AndroidGestureSlot.SINGLE -> single
        AndroidGestureSlot.DOUBLE -> doubleTap
        AndroidGestureSlot.LONG_PRESS -> longPress
    }

    fun withSpec(slot: AndroidGestureSlot, spec: AndroidActionSpec): AndroidKeyBinding = when (slot) {
        AndroidGestureSlot.SINGLE -> copy(single = spec)
        AndroidGestureSlot.DOUBLE -> copy(doubleTap = spec)
        AndroidGestureSlot.LONG_PRESS -> copy(longPress = spec)
    }

    fun matchesKey(kc: Int, sc: Int, trig: String = ""): Boolean {
        if (sc > 0 && scanCode > 0 && kc == 0 && keyCode == 0) {
            return scanCode == sc
        }
        if (sc > 0 && scanCode > 0 && kc == keyCode) {
            return scanCode == sc
        }
        if (kc > 0 && keyCode > 0 && kc == keyCode) {
            return true
        }
        if (trig.isNotBlank() && trigger.isNotBlank() && trig == trigger) {
            return true
        }
        return false
    }
}

data class AndroidLayerOverride(
    val single: AndroidActionSpec? = null,
    val doubleTap: AndroidActionSpec? = null,
    val longPress: AndroidActionSpec? = null,
) {
    val isEmpty: Boolean get() = single == null && doubleTap == null && longPress == null

    fun specFor(slot: AndroidGestureSlot): AndroidActionSpec? = when (slot) {
        AndroidGestureSlot.SINGLE -> single
        AndroidGestureSlot.DOUBLE -> doubleTap
        AndroidGestureSlot.LONG_PRESS -> longPress
    }

    fun withSpec(slot: AndroidGestureSlot, spec: AndroidActionSpec?): AndroidLayerOverride = when (slot) {
        AndroidGestureSlot.SINGLE -> copy(single = spec)
        AndroidGestureSlot.DOUBLE -> copy(doubleTap = spec)
        AndroidGestureSlot.LONG_PRESS -> copy(longPress = spec)
    }
}

data class AndroidAppLayer(
    val id: String = UUID.randomUUID().toString(),
    val packageName: String,
    val appName: String,
    val enabled: Boolean = true,
    /** Keyed by `AndroidKeyBinding.id`. */
    val overrides: Map<String, AndroidLayerOverride> = emptyMap(),
)

data class AndroidRemoteProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    /** "bluetooth" or "usb" */
    val transport: String = "bluetooth",
    val deviceName: String = "",
    val deviceAddress: String = "",
    val photoPath: String? = null,
    val bindings: List<AndroidKeyBinding> = emptyList(),
    val appLayers: List<AndroidAppLayer> = emptyList(),
    val appLayersEnabled: Boolean = true,
)

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
)

object AndroidKeyCatalog {
    fun makeTrigger(keyCode: Int, scanCode: Int): String {
        if (keyCode == 0 && scanCode > 0) {
            return "scan:$scanCode"
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> "hid:7:82"
            KeyEvent.KEYCODE_DPAD_DOWN -> "hid:7:81"
            KeyEvent.KEYCODE_DPAD_LEFT -> "hid:7:80"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "hid:7:79"
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> "hid:7:40"
            KeyEvent.KEYCODE_BACK -> "hid:12:548"
            KeyEvent.KEYCODE_FORWARD -> "hid:12:549"
            KeyEvent.KEYCODE_HOME -> "hid:12:547"
            KeyEvent.KEYCODE_MENU -> "hid:12:64"
            KeyEvent.KEYCODE_VOLUME_UP -> "hid:12:233"
            KeyEvent.KEYCODE_VOLUME_DOWN -> "hid:12:234"
            KeyEvent.KEYCODE_VOLUME_MUTE -> "hid:12:226"
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "hid:12:205"
            KeyEvent.KEYCODE_MEDIA_NEXT -> "hid:12:181"
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "hid:12:182"
            KeyEvent.KEYCODE_PAGE_UP -> "hid:7:75"
            KeyEvent.KEYCODE_PAGE_DOWN -> "hid:7:78"
            KeyEvent.KEYCODE_CHANNEL_UP -> "hid:12:156"
            KeyEvent.KEYCODE_CHANNEL_DOWN -> "hid:12:157"
            KeyEvent.KEYCODE_ESCAPE -> "hid:7:41"
            KeyEvent.KEYCODE_TV_INPUT -> "hid:12:192"
            KeyEvent.KEYCODE_ASSIST, KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_SEARCH -> "atv:voice"
            else -> if (scanCode > 0) "android:$keyCode:$scanCode" else "android:$keyCode"
        }
    }

    fun keyCodeToTrigger(keyCode: Int): String = makeTrigger(keyCode, 0)

    fun friendlyKeyName(keyCode: Int, scanCode: Int = 0, trigger: String = ""): String = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> "方向上"
        KeyEvent.KEYCODE_DPAD_DOWN -> "方向下"
        KeyEvent.KEYCODE_DPAD_LEFT -> "方向左"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "方向右"
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> "确认 / OK"
        KeyEvent.KEYCODE_BACK -> "返回键"
        KeyEvent.KEYCODE_HOME -> "主页键"
        KeyEvent.KEYCODE_MENU -> "菜单键"
        KeyEvent.KEYCODE_VOLUME_UP -> "音量 +"
        KeyEvent.KEYCODE_VOLUME_DOWN -> "音量 −"
        KeyEvent.KEYCODE_VOLUME_MUTE -> "静音键"
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "播放 / 暂停"
        KeyEvent.KEYCODE_MEDIA_NEXT -> "下一首"
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "上一首"
        KeyEvent.KEYCODE_PAGE_UP -> "上翻页"
        KeyEvent.KEYCODE_PAGE_DOWN -> "下翻页"
        KeyEvent.KEYCODE_CHANNEL_UP -> "频道 +"
        KeyEvent.KEYCODE_CHANNEL_DOWN -> "频道 −"
        KeyEvent.KEYCODE_ESCAPE -> "退出 / ESC"
        KeyEvent.KEYCODE_TV_INPUT -> "信号源键"
        KeyEvent.KEYCODE_ASSIST, KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_SEARCH -> "语音键"
        KeyEvent.KEYCODE_BUTTON_1 -> "专属键 1"
        KeyEvent.KEYCODE_BUTTON_2 -> "专属键 2"
        KeyEvent.KEYCODE_BUTTON_3 -> "专属键 3"
        KeyEvent.KEYCODE_BUTTON_4 -> "专属键 4"
        KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> "数字 0"
        KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> "数字 1"
        KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> "数字 2"
        KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> "数字 3"
        KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> "数字 4"
        KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5 -> "数字 5"
        KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6 -> "数字 6"
        KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7 -> "数字 7"
        KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8 -> "数字 8"
        KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9 -> "数字 9"
        KeyEvent.KEYCODE_STAR -> "* 键"
        KeyEvent.KEYCODE_POUND -> "# 键"
        KeyEvent.KEYCODE_DEL -> "删除键"
        else -> when (trigger) {
            "hid:7:82", "hid:12:66" -> "方向上"
            "hid:7:81", "hid:12:67" -> "方向下"
            "hid:7:80", "hid:12:68" -> "方向左"
            "hid:7:79", "hid:12:69" -> "方向右"
            "hid:7:40", "hid:12:65" -> "确认 / OK"
            "hid:12:548", "hid:7:41" -> "返回键"
            "hid:12:547" -> "主页键"
            "hid:12:64" -> "菜单键"
            "hid:12:233" -> "音量 +"
            "hid:12:234" -> "音量 −"
            "hid:12:226" -> "静音键"
            "hid:12:205" -> "播放 / 暂停"
            "hid:12:48" -> "电源键"
            "hid:12:156" -> "频道 +"
            "hid:12:157" -> "频道 −"
            "hid:7:62", "atv:voice" -> "语音键"
            "hid:7:204" -> "# 键"
            "hid:7:85" -> "* 键"
            "hid:7:30" -> "数字 1"
            "hid:7:31" -> "数字 2"
            "hid:7:32" -> "数字 3"
            "hid:7:33" -> "数字 4"
            "hid:7:34" -> "数字 5"
            "hid:7:35" -> "数字 6"
            "hid:7:36" -> "数字 7"
            "hid:7:37" -> "数字 8"
            "hid:7:38" -> "数字 9"
            "hid:7:39" -> "数字 0"
            else -> when {
                keyCode == 0 && scanCode > 0 -> "专属按键 #$scanCode"
                keyCode > 0 -> "按键 #$keyCode"
                else -> trigger.ifBlank { "未知按键" }
            }
        }
    }

    fun serializeMacroSteps(steps: List<AndroidMacroStep>): String {
        val arr = JSONArray()
        steps.forEach { s ->
            arr.put(
                JSONObject()
                    .put("action", s.action.id)
                    .put("param", s.param)
                    .put("delayMs", s.delayMs),
            )
        }
        return arr.toString()
    }

    fun deserializeMacroSteps(raw: String): List<AndroidMacroStep> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                AndroidMacroStep(
                    action = AndroidKeyAction.fromId(o.optString("action", "none")),
                    param = o.optString("param", ""),
                    delayMs = o.optInt("delayMs", 180).coerceIn(0, 5000),
                )
            }.filter { it.action != AndroidKeyAction.NONE && it.action != AndroidKeyAction.MACRO }
        }.getOrDefault(emptyList())
    }

    private fun specToJson(spec: AndroidActionSpec): JSONObject = JSONObject()
        .put("action", spec.action.id)
        .put("param", spec.param)
        .put("paramLabel", spec.paramLabel)
        .put("sendEnter", spec.sendEnter)

    private fun jsonToSpec(obj: JSONObject?): AndroidActionSpec {
        if (obj == null) return AndroidActionSpec()
        return AndroidActionSpec(
            action = AndroidKeyAction.fromId(obj.optString("action", "none")),
            param = obj.optString("param", ""),
            paramLabel = obj.optString("paramLabel", ""),
            sendEnter = obj.optBoolean("sendEnter", false),
        )
    }

    fun serializeRemotes(remotes: List<AndroidRemoteProfile>): String {
        val arr = JSONArray()
        remotes.forEach { remote ->
            val bArr = JSONArray()
            remote.bindings.forEach { b ->
                val obj = JSONObject()
                    .put("id", b.id)
                    .put("keyCode", b.keyCode)
                    .put("scanCode", b.scanCode)
                    .put("trigger", b.trigger)
                    .put("keyName", b.keyName)
                    .put("single", specToJson(b.single))
                    .put("doubleTap", specToJson(b.doubleTap))
                    .put("longPress", specToJson(b.longPress))
                if (b.posX != null && b.posY != null) {
                    obj.put("posX", b.posX.toDouble())
                    obj.put("posY", b.posY.toDouble())
                }
                bArr.put(obj)
            }
            val lArr = JSONArray()
            remote.appLayers.forEach { layer ->
                val ovObj = JSONObject()
                layer.overrides.forEach { (bindingId, ov) ->
                    val o = JSONObject()
                    ov.single?.let { o.put("single", specToJson(it)) }
                    ov.doubleTap?.let { o.put("doubleTap", specToJson(it)) }
                    ov.longPress?.let { o.put("longPress", specToJson(it)) }
                    ovObj.put(bindingId, o)
                }
                lArr.put(
                    JSONObject()
                        .put("id", layer.id)
                        .put("packageName", layer.packageName)
                        .put("appName", layer.appName)
                        .put("enabled", layer.enabled)
                        .put("overrides", ovObj),
                )
            }
            arr.put(
                JSONObject()
                    .put("id", remote.id)
                    .put("name", remote.name)
                    .put("transport", remote.transport)
                    .put("deviceName", remote.deviceName)
                    .put("deviceAddress", remote.deviceAddress)
                    .put("photoPath", remote.photoPath ?: JSONObject.NULL)
                    .put("bindings", bArr)
                    .put("appLayers", lArr)
                    .put("appLayersEnabled", remote.appLayersEnabled),
            )
        }
        return arr.toString()
    }

    fun deserializeRemotes(raw: String): List<AndroidRemoteProfile> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val ro = arr.getJSONObject(i)
                val bArr = ro.optJSONArray("bindings") ?: JSONArray()
                val bindings = List(bArr.length()) { j ->
                    val o = bArr.getJSONObject(j)
                    val kc = o.optInt("keyCode", 0)
                    val sc = o.optInt("scanCode", 0)
                    val trig = o.optString("trigger", makeTrigger(kc, sc))
                    val px = if (o.has("posX") && !o.isNull("posX")) o.optDouble("posX").toFloat() else null
                    val py = if (o.has("posY") && !o.isNull("posY")) o.optDouble("posY").toFloat() else null
                    // Backward compatible with earlier single-action schema
                    val singleSpec = if (o.has("single")) {
                        jsonToSpec(o.optJSONObject("single"))
                    } else {
                        AndroidActionSpec(
                            action = AndroidKeyAction.fromId(o.optString("action", "none")),
                            param = o.optString("param", ""),
                        )
                    }
                    AndroidKeyBinding(
                        id = o.optString("id", UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
                        keyCode = kc,
                        scanCode = sc,
                        trigger = trig,
                        keyName = o.optString("keyName", friendlyKeyName(kc, sc, trig)),
                        single = singleSpec,
                        doubleTap = jsonToSpec(o.optJSONObject("doubleTap")),
                        longPress = jsonToSpec(o.optJSONObject("longPress")),
                        posX = px,
                        posY = py,
                    )
                }
                val lArr = ro.optJSONArray("appLayers") ?: JSONArray()
                val layers = List(lArr.length()) { k ->
                    val lo = lArr.getJSONObject(k)
                    val ovJson = lo.optJSONObject("overrides") ?: JSONObject()
                    val ovMap = mutableMapOf<String, AndroidLayerOverride>()
                    val keys = ovJson.keys()
                    while (keys.hasNext()) {
                        val bId = keys.next()
                        val item = ovJson.optJSONObject(bId) ?: continue
                        ovMap[bId] = AndroidLayerOverride(
                            single = if (item.has("single")) jsonToSpec(item.optJSONObject("single")) else null,
                            doubleTap = if (item.has("doubleTap")) jsonToSpec(item.optJSONObject("doubleTap")) else null,
                            longPress = if (item.has("longPress")) jsonToSpec(item.optJSONObject("longPress")) else null,
                        )
                    }
                    AndroidAppLayer(
                        id = lo.optString("id", UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
                        packageName = lo.optString("packageName", ""),
                        appName = lo.optString("appName", ""),
                        enabled = lo.optBoolean("enabled", true),
                        overrides = ovMap,
                    )
                }
                val photoRaw = if (ro.has("photoPath") && !ro.isNull("photoPath")) {
                    ro.optString("photoPath", "").ifBlank { null }
                } else {
                    null
                }
                AndroidRemoteProfile(
                    id = ro.optString("id", UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
                    name = ro.optString("name", "我的遥控器").ifBlank { "我的遥控器" },
                    transport = ro.optString("transport", "bluetooth").ifBlank { "bluetooth" },
                    deviceName = ro.optString("deviceName", ""),
                    deviceAddress = ro.optString("deviceAddress", ""),
                    photoPath = photoRaw,
                    bindings = bindings,
                    appLayers = layers,
                    appLayersEnabled = ro.optBoolean("appLayersEnabled", true),
                )
            }
        }.getOrDefault(emptyList())
    }
}

/**
 * Copies, EXIF-rotates, crops, and downscales remote photographs into app-private storage.
 */
object AndroidRemotePhotoStore {
    private const val MAX_DIM_PX = 1600

    fun createTempCaptureUri(context: Context): Pair<Uri, File> {
        val dir = File(context.cacheDir, "captures").apply { mkdirs() }
        val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return uri to file
    }

    fun importPhotoUri(context: Context, uri: Uri, remoteId: String): String? = runCatching {
        val resolver = context.contentResolver
        val orientation = resolver.openInputStream(uri)?.use { stream ->
            runCatching {
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        var sample = 1
        while (maxOf(rawW / sample, rawH / sample) > MAX_DIM_PX * 2) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: return null

        val oriented = applyExifOrientation(decoded, orientation)
        val finalBmp = scaleDownIfNeeded(oriented, MAX_DIM_PX)
        val outDir = File(context.filesDir, "remotes").apply { mkdirs() }
        val keepPng = finalBmp.hasAlpha()
        val ext = if (keepPng) "png" else "jpg"
        val outFile = File(outDir, "remote_${remoteId}_${System.currentTimeMillis()}.$ext")
        FileOutputStream(outFile).use { fos ->
            if (keepPng) {
                finalBmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
            } else {
                finalBmp.compress(Bitmap.CompressFormat.JPEG, 92, fos)
            }
        }
        if (finalBmp !== oriented) finalBmp.recycle()
        if (oriented !== decoded) oriented.recycle()
        decoded.recycle()
        outFile.absolutePath
    }.getOrNull()

    /**
     * Crops an existing saved remote photo using normalized rect `[left, top, right, bottom]` in `0..1`.
     * Returns the path to the new cropped JPEG file.
     */
    fun cropPhoto(
        context: Context,
        sourcePath: String,
        remoteId: String,
        leftNorm: Float,
        topNorm: Float,
        rightNorm: Float,
        bottomNorm: Float,
    ): String? = runCatching {
        val src = BitmapFactory.decodeFile(sourcePath) ?: return null
        val l = (leftNorm.coerceIn(0f, 0.9f) * src.width).toInt()
        val t = (topNorm.coerceIn(0f, 0.9f) * src.height).toInt()
        val r = (rightNorm.coerceIn(l.toFloat() / src.width + 0.08f, 1f) * src.width).toInt()
        val b = (bottomNorm.coerceIn(t.toFloat() / src.height + 0.08f, 1f) * src.height).toInt()
        val cropW = (r - l).coerceAtLeast(32).coerceAtMost(src.width - l)
        val cropH = (b - t).coerceAtLeast(32).coerceAtMost(src.height - t)
        val cropped = Bitmap.createBitmap(src, l, t, cropW, cropH)
        val finalBmp = scaleDownIfNeeded(cropped, MAX_DIM_PX)
        val outDir = File(context.filesDir, "remotes").apply { mkdirs() }
        val keepPng = finalBmp.hasAlpha() || sourcePath.endsWith(".png", ignoreCase = true)
        val ext = if (keepPng) "png" else "jpg"
        val outFile = File(outDir, "remote_${remoteId}_${System.currentTimeMillis()}.$ext")
        FileOutputStream(outFile).use { fos ->
            if (keepPng) {
                finalBmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
            } else {
                finalBmp.compress(Bitmap.CompressFormat.JPEG, 92, fos)
            }
        }
        if (finalBmp !== cropped) finalBmp.recycle()
        if (cropped !== src) cropped.recycle()
        src.recycle()
        outFile.absolutePath
    }.getOrNull()

    fun deletePhotoFile(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching { File(path).delete() }
    }

    private fun applyExifOrientation(bmp: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bmp
        }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
    }

    private fun scaleDownIfNeeded(bmp: Bitmap, maxDim: Int): Bitmap {
        val maxSide = maxOf(bmp.width, bmp.height)
        if (maxSide <= maxDim) return bmp
        val ratio = maxDim.toFloat() / maxSide.toFloat()
        val w = (bmp.width * ratio).toInt().coerceAtLeast(1)
        val h = (bmp.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bmp, w, h, true)
    }
}

class AndroidKeyBindingStore(context: Context) {
    private val prefs = context.getSharedPreferences("remotehub_remotes_v2", Context.MODE_PRIVATE)

    fun loadRemotes(): List<AndroidRemoteProfile> {
        val raw = prefs.getString("remotes_json", "") ?: ""
        return AndroidKeyCatalog.deserializeRemotes(raw)
    }

    fun loadActiveRemoteId(): String? =
        prefs.getString("active_remote_id", null)?.ifBlank { null }

    fun saveRemotes(remotes: List<AndroidRemoteProfile>, activeRemoteId: String?) {
        prefs.edit()
            .putString("remotes_json", AndroidKeyCatalog.serializeRemotes(remotes))
            .putString("active_remote_id", activeRemoteId ?: "")
            .apply()
    }

    fun loadRemappingEnabled(): Boolean = prefs.getBoolean("remapping_enabled", true)

    fun saveRemappingEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("remapping_enabled", enabled).apply()
    }

    /** 0 = 慢 (0.65x), 1 = 标准 (1.0x), 2 = 快 (1.45x). */
    fun loadCursorSpeedLevel(): Int = prefs.getInt("cursor_speed_level", 1).coerceIn(0, 2)

    fun saveCursorSpeedLevel(level: Int) {
        prefs.edit().putInt("cursor_speed_level", level.coerceIn(0, 2)).apply()
    }
}
