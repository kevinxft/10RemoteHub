package org.remotehub.android.root

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import kotlin.concurrent.thread

data class RootInputDevice(
    val vendor: Int,
    val product: Int,
    val name: String,
    val transport: String,
    val connected: Boolean,
)

/**
 * Optional Root / Shizuku enhanced mode bridge.
 *
 * When explicitly enabled on rooted Android devices, spawns the Linux-shared Rust `evdev`
 * (`EVIOCGRAB`) + `uinput` daemon (`libremotehub_rootd.so`, built from
 * `v1/crates/hal-linux/src/bin/remotehub_rootd.rs` for `aarch64-linux-android`)
 * for kernel-level exclusive capture and hardware-grade key/mouse injection.
 */
object RootEvdevBridge {
    const val DAEMON_NAME = "libremotehub_rootd.so"

    @Volatile
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    @Volatile
    var isRunning: Boolean = false
        private set
    @Volatile
    var uinputAvailable: Boolean = false
        private set

    fun isRootAvailable(): Boolean =
        runCatching {
            val proc = ProcessBuilder("su", "-c", "id").start()
            val out = proc.inputStream.bufferedReader().readText()
            proc.waitFor() == 0 && out.contains("uid=0")
        }.getOrDefault(false)

    fun start(
        context: Context,
        onKey: (trigger: String, down: Boolean, vendor: Int, product: Int) -> Unit,
        onDevices: (List<RootInputDevice>) -> Unit = {},
        onError: (String) -> Unit = {},
    ): Boolean {
        stop()
        val bin = File(context.applicationInfo.nativeLibraryDir, DAEMON_NAME)
        if (!bin.exists()) {
            onError("Root daemon binary not found: ${bin.absolutePath}")
            return false
        }
        return runCatching {
            val proc = ProcessBuilder("su", "-c", bin.absolutePath)
                .redirectErrorStream(true)
                .start()
            process = proc
            writer = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))
            isRunning = true

            thread(isDaemon = true, name = "rh-rootd-reader") {
                val reader = BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8))
                while (isRunning) {
                    val line = reader.readLine()?.trim() ?: break
                    if (!line.startsWith("{")) continue
                    runCatching {
                        val obj = JSONObject(line)
                        when (obj.optString("event")) {
                            "ready" -> uinputAvailable = obj.optBoolean("uinput_available")
                            "key" -> onKey(
                                obj.optString("trigger"),
                                obj.optBoolean("down"),
                                obj.optInt("vendor"),
                                obj.optInt("product"),
                            )
                            "devices" -> {
                                val arr = obj.optJSONArray("items") ?: JSONArray()
                                onDevices(
                                    List(arr.length()) { i ->
                                        val d = arr.getJSONObject(i)
                                        RootInputDevice(
                                            vendor = d.optInt("vendor"),
                                            product = d.optInt("product"),
                                            name = d.optString("name"),
                                            transport = d.optString("transport"),
                                            connected = d.optBoolean("connected"),
                                        )
                                    },
                                )
                            }
                            "error" -> onError(obj.optString("message"))
                        }
                    }
                }
                isRunning = false
                uinputAvailable = false
            }
            send(JSONObject().put("cmd", "list_devices"))
            true
        }.getOrElse { err ->
            onError(err.message ?: "Failed to start root daemon")
            false
        }
    }

    fun watch(vendor: Int, product: Int, grab: Boolean = true): Boolean = send(
        JSONObject()
            .put("cmd", "watch")
            .put("vendor", vendor)
            .put("product", product)
            .put("grab", grab),
    )

    fun tapKeys(keys: List<String>): Boolean = send(
        JSONObject().put("cmd", "tap_keys").put("keys", JSONArray(keys)),
    )

    fun stop() {
        isRunning = false
        uinputAvailable = false
        runCatching { send(JSONObject().put("cmd", "quit")) }
        runCatching { writer?.close() }
        runCatching { process?.destroy() }
        writer = null
        process = null
    }

    @Synchronized
    private fun send(obj: JSONObject): Boolean {
        val w = writer ?: return false
        return runCatching {
            w.write(obj.toString())
            w.newLine()
            w.flush()
            true
        }.getOrDefault(false)
    }
}
