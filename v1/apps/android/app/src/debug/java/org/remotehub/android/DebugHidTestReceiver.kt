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
}
