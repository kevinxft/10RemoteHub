package org.remotehub.android.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Direct JNI bridge to Rust `libremotehub_ffi.so` (`v1/crates/ffi-mobile/src/android_jni.rs`).
 */
object NativeBridge {
    @Volatile
    var nativeLoaded: Boolean = false
        private set

    init {
        nativeLoaded = try {
            System.loadLibrary("remotehub_ffi")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    external fun coreVersion(): String
    external fun registerUsbHidDescriptor(interfaceNum: Int, descriptor: ByteArray): String
    external fun feedUsbKeyReport(interfaceNum: Int, packet: ByteArray): String
    external fun usb0416ReadyFrame(): ByteArray
    external fun feedUsb0416Voice(packet: ByteArray, nowMs: Long): String
    external fun usb0416SetVoice(active: Boolean, nowMs: Long): String
    external fun tickUsb0416(nowMs: Long): String

    external fun initBleFiber0d(firmware: String, reportMap: ByteArray, useRemoteMic: Boolean): String
    external fun feedBleFiber0d(report: Int, data: ByteArray): String
    external fun initBleMsbc(reportMap: ByteArray, useRemoteMic: Boolean): String
    external fun feedBleMsbc(report: Int, data: ByteArray, nowMs: Long): String
    external fun bleAtvCapsCommand(): ByteArray
    external fun feedBleAtvCtl(data: ByteArray): String
    external fun feedBleAtvRx(data: ByteArray): String
    external fun initBleGeneric(reportMap: ByteArray): String
    external fun feedBleGeneric(report: Int, data: ByteArray): String

    external fun encodeWavPcm16k(pcm: ByteArray): ByteArray
    external fun loadPinyinDictionary(content: String): String
    external fun lookupNineKey(digits: String): String
    external fun migrateConfigJson(rawJson: String): String

    fun parseKeyEdges(json: String): List<KeyEdge> {
        if (json.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            List(arr.length()) { idx ->
                val obj = arr.getJSONObject(idx)
                KeyEdge(
                    trigger = obj.optString("trigger"),
                    down = obj.optBoolean("down"),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun parseCoreFrameOutput(json: String): CoreFrameOutput {
        if (json.isBlank()) return CoreFrameOutput()
        return runCatching {
            val obj = JSONObject(json)
            val keysArr = obj.optJSONArray("keys") ?: JSONArray()
            val keys = List(keysArr.length()) { idx ->
                val item = keysArr.getJSONObject(idx)
                KeyEdge(item.optString("trigger"), item.optBoolean("down"))
            }
            val voiceEdge = if (obj.isNull("voice_edge")) null else obj.optBoolean("voice_edge")
            val cmdArr = obj.optJSONArray("outbound_commands") ?: JSONArray()
            val cmds = List(cmdArr.length()) { idx ->
                val inner = cmdArr.getJSONArray(idx)
                ByteArray(inner.length()) { b -> inner.getInt(b).toByte() }
            }
            val pcmArr = obj.optJSONArray("pcm_16k") ?: JSONArray()
            val pcm = ByteArray(pcmArr.length()) { b -> pcmArr.getInt(b).toByte() }
            val warnArr = obj.optJSONArray("warnings") ?: JSONArray()
            val warnings = List(warnArr.length()) { idx -> warnArr.optString(idx) }
            CoreFrameOutput(keys, voiceEdge, cmds, pcm, warnings)
        }.getOrDefault(CoreFrameOutput())
    }

    fun parseStringList(json: String): List<String> {
        if (json.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            List(arr.length()) { idx -> arr.optString(idx) }
        }.getOrDefault(emptyList())
    }
}

/**
 * Production [MobileCoreBridge] delegating directly to the bundled Rust `libremotehub_ffi.so`
 * when loaded on Android (supporting G.722.1, IMA-ADPCM, HID mSBC, USB OTG, and BLE protocols).
 */
class JniMobileCoreBridge : MobileCoreBridge {
    override fun registerUsbHidDescriptor(interfaceNum: Int, descriptor: ByteArray) {
        NativeBridge.registerUsbHidDescriptor(interfaceNum, descriptor)
    }

    override fun feedUsbKeyReport(interfaceNum: Int, packet: ByteArray): List<KeyEdge> =
        NativeBridge.parseKeyEdges(NativeBridge.feedUsbKeyReport(interfaceNum, packet))

    override fun usb0416ReadyFrame(): ByteArray = NativeBridge.usb0416ReadyFrame()

    override fun feedUsb0416Voice(packet: ByteArray, nowMs: Long): CoreFrameOutput =
        NativeBridge.parseCoreFrameOutput(NativeBridge.feedUsb0416Voice(packet, nowMs))

    override fun usb0416SetVoice(active: Boolean, nowMs: Long): CoreFrameOutput =
        NativeBridge.parseCoreFrameOutput(NativeBridge.usb0416SetVoice(active, nowMs))

    override fun tickUsb0416(nowMs: Long): CoreFrameOutput =
        NativeBridge.parseCoreFrameOutput(NativeBridge.tickUsb0416(nowMs))

    override fun initBleFiber0d(firmware: String, reportMap: ByteArray, useRemoteMic: Boolean) {
        NativeBridge.initBleFiber0d(firmware, reportMap, useRemoteMic)
    }

    override fun feedBleFiber0d(reportId: Int, data: ByteArray): CoreFrameOutput =
        NativeBridge.parseCoreFrameOutput(NativeBridge.feedBleFiber0d(reportId, data))

    override fun feedBleAtvCtl(data: ByteArray): CoreFrameOutput =
        NativeBridge.parseCoreFrameOutput(NativeBridge.feedBleAtvCtl(data))

    override fun feedBleAtvRx(data: ByteArray): CoreFrameOutput =
        NativeBridge.parseCoreFrameOutput(NativeBridge.feedBleAtvRx(data))

    override fun bleAtvCapsCommand(): ByteArray = NativeBridge.bleAtvCapsCommand()

    override fun lookupNineKey(digits: String): List<String> =
        NativeBridge.parseStringList(NativeBridge.lookupNineKey(digits))

    override fun migrateConfigJson(rawJson: String): String =
        NativeBridge.migrateConfigJson(rawJson)

    fun initBleMsbc(reportMap: ByteArray, useRemoteMic: Boolean): Boolean =
        NativeBridge.initBleMsbc(reportMap, useRemoteMic).isEmpty()

    fun feedBleMsbc(reportId: Int, data: ByteArray, nowMs: Long): CoreFrameOutput =
        NativeBridge.parseCoreFrameOutput(NativeBridge.feedBleMsbc(reportId, data, nowMs))
}
