package org.remotehub.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.remotehub.android.core.RemoteSessionRuntime

/**
 * Debug-build-only ADB test receiver (`src/debug/`, completely excluded from release APKs).
 * Feeds synthetic HID key edges into the exact same pipeline as real USB OTG / BLE remotes:
 *   adb shell am broadcast -a org.remotehub.android.debug.SIMULATE_HID --es trigger hid:12:240
 *   adb shell am broadcast -a org.remotehub.android.debug.SIMULATE_HID --es seq "hid:7:35,hid:7:33,hid:7:33,hid:7:31,hid:7:35"
 *   adb shell am broadcast -a org.remotehub.android.debug.SIMULATE_HID --es action cursor_toggle
 *   adb shell am broadcast -a org.remotehub.android.debug.SIMULATE_HID --es update_feed http://127.0.0.1:8799/latest.json
 */
class DebugHidTestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if ((context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0) return
        val ctrl = RemoteSessionRuntime.get(context.applicationContext)
        val main = Handler(Looper.getMainLooper())

        val probe = intent.getStringExtra("probe_urls")?.trim().orEmpty()
        if (probe.isNotEmpty()) {
            Thread { probeUrls(probe.split(",").map { it.trim() }.filter { it.isNotEmpty() }) }.start()
            return
        }

        if (intent.hasExtra("update_feed")) {
            val feed = intent.getStringExtra("update_feed")?.trim().orEmpty()
            org.remotehub.android.core.AppUpdater.testFeedUrl = feed.ifEmpty { null }
            context.getSharedPreferences("remotehub_updater", Context.MODE_PRIVATE).edit().clear().apply()
            Log.d("10RemoteHub-Debug", "update test feed=${feed.ifEmpty { "<github>" }}")
            return
        }

        val directAction = intent.getStringExtra("action")?.trim().orEmpty()
        if (directAction.isNotEmpty()) {
            Log.d("10RemoteHub-Debug", "triggerAction=$directAction")
            ctrl.triggerActionForDebug(directAction)
            return
        }

        val seq = intent.getStringExtra("seq")?.trim().orEmpty()
        if (seq.isNotEmpty()) {
            val triggers = seq.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val stepMs = intent.getLongExtra("step_ms", 140L).coerceIn(40L, 1000L)
            Log.d("10RemoteHub-Debug", "injectSeq=$triggers stepMs=$stepMs")
            triggers.forEachIndexed { idx, trig ->
                val baseDelay = idx * stepMs
                main.postDelayed({ ctrl.injectSyntheticHidEdge(trig, true) }, baseDelay)
                main.postDelayed({ ctrl.injectSyntheticHidEdge(trig, false) }, baseDelay + 55L)
            }
            return
        }

        val trigger = intent.getStringExtra("trigger")?.trim().orEmpty()
        if (trigger.isEmpty()) return
        val hasDown = intent.hasExtra("down")
        if (hasDown) {
            val down = intent.getBooleanExtra("down", true)
            Log.d("10RemoteHub-Debug", "injectEdge trigger=$trigger down=$down")
            ctrl.injectSyntheticHidEdge(trigger, down)
        } else {
            val holdMs = intent.getLongExtra("hold_ms", 65L).coerceIn(20L, 3000L)
            Log.d("10RemoteHub-Debug", "injectTap trigger=$trigger holdMs=$holdMs")
            ctrl.injectSyntheticHidEdge(trigger, true)
            main.postDelayed({ ctrl.injectSyntheticHidEdge(trigger, false) }, holdMs)
        }
    }

    /** 在手机自己的网络上依次下载各地址，记录耗时、大小和内容哈希（测国内 GitHub / 镜像可用性）。 */
    private fun probeUrls(urls: List<String>) {
        for (u in urls) {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val line = runCatching {
                val c = (java.net.URL(u).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 40_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "10RemoteHub-Android-probe")
                }
                try {
                    val code = c.responseCode
                    val first = android.os.SystemClock.elapsedRealtime() - t0
                    val md = java.security.MessageDigest.getInstance("SHA-256")
                    var n = 0L
                    (if (code in 200..299) c.inputStream else c.errorStream)?.use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val r = input.read(buf)
                            if (r < 0) break
                            md.update(buf, 0, r)
                            n += r
                        }
                    }
                    val total = android.os.SystemClock.elapsedRealtime() - t0
                    val hash = md.digest().joinToString("") { "%02x".format(it) }.take(16)
                    "code=$code first=${first}ms total=${total}ms bytes=$n sha=$hash host=${c.url.host}"
                } finally {
                    c.disconnect()
                }
            }.getOrElse { "FAIL ${it.javaClass.simpleName}: ${it.message} after ${android.os.SystemClock.elapsedRealtime() - t0}ms" }
            Log.d("10RemoteHub-Probe", "$u -> $line")
        }
        Log.d("10RemoteHub-Probe", "PROBE_DONE")
    }
}

