package org.remotehub.android

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.remotehub.android.asr.AsrConfig
import org.remotehub.android.asr.OpenAiCompatibleAsrEngine
import org.remotehub.android.asr.extractTranscriptText
import org.remotehub.android.asr.pcm16kToWav
import org.remotehub.android.core.CoreFrameOutput
import org.remotehub.android.core.LocalMobileCoreBridge
import org.remotehub.android.core.VoiceCaptureBuffer
import org.remotehub.android.service.RemoteAccessibilityService
import org.remotehub.android.transport.BleGattBridge
import org.remotehub.android.transport.BleGattEventDispatcher
import org.remotehub.android.transport.BleGattSessionState
import org.remotehub.android.transport.GattOperationQueue
import org.remotehub.android.ui.AndroidCopy

class CopyContractTest {
    @Test
    fun androidCopyContainsZeroJargonAndZeroBrandNames() {
        val all = listOf(
            AndroidCopy.title,
            AndroidCopy.onboardingTitle,
            AndroidCopy.onboardingAccessibility,
            AndroidCopy.voiceComputer,
            AndroidCopy.voiceRemote,
        ).joinToString(" ").lowercase()

        val bannedTerms = listOf(
            "winusb", "gatt", "hogp", "0416:0602", "fiber0d", "g.722.1", "evdev", "uinput",
            "\u4e2d\u56fd\u79fb\u52a8", "\u9b54\u767e\u76d2", "\u54aa\u5495", "\u7eff\u8054",
        )
        for (banned in bannedTerms) {
            assertFalse("Unexpected banned term: $banned", all.contains(banned))
        }
    }

    @Test
    fun wavHeaderWrapsPcm16kAccurately() {
        val pcm = ByteArray(640)
        val wav = pcm16kToWav(pcm)
        assertEquals(684, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        assertEquals("data", String(wav, 36, 4))
    }

    @Test
    fun localCoreBridgeMatchesSharedAtvNegotiationFrameAccumulationCapPreserveAndMicGate() {
        val core = LocalMobileCoreBridge()
        assertEquals(5, core.bleAtvCapsCommand().size)

        // R7-19: Peer advertises 16 kHz ONLY (codecsSupported = 0x0002), frameSize = 134
        core.feedBleAtvCtl(
            byteArrayOf(0x0B, 0x01, 0x00, 0x00, 0x02, 0x00, 0x86.toByte(), 0x00, 0x14)
        )
        val openOut = core.feedBleAtvCtl(byteArrayOf(0x08))
        assertEquals(1, openOut.outboundCommands.size)
        assertEquals(
            "16kHz-only peer MUST be offered codec 2 (16kHz)",
            listOf(0x0C.toByte(), 0x00.toByte(), 0x02.toByte()),
            openOut.outboundCommands[0].toList(),
        )
        assertEquals(true, openOut.voiceEdge)

        val startAck = core.feedBleAtvCtl(byteArrayOf(0x04, 0x00, 0x00, 0x02))
        assertNull(startAck.voiceEdge)

        val twoFrames = ByteArray(268)
        val rxOut = core.feedBleAtvRx(twoFrames)
        assertEquals(1024, rxOut.pcm16k.size)

        val stopOut = core.feedBleAtvCtl(byteArrayOf(0x00))
        assertEquals(false, stopOut.voiceEdge)

        // R8-15 & R9-10: 8 kHz-only peer with 20-byte frames preserves negotiation across stopVoiceCapture()
        // and emits MIC_CLOSE (0x0D) for GATT transmission!
        core.feedBleAtvCtl(byteArrayOf(0x0B, 0x01, 0x00, 0x00, 0x01, 0x00, 0x14, 0x00, 0x14))
        val open8k = core.feedBleAtvCtl(byteArrayOf(0x08))
        assertEquals(listOf(0x0C.toByte(), 0x00.toByte(), 0x01.toByte()), open8k.outboundCommands[0].toList())
        val capStop = core.stopVoiceCapture()
        assertEquals(listOf(0x0D.toByte()), capStop.outboundCommands[0].toList())
        val reopen8k = core.feedBleAtvCtl(byteArrayOf(0x08))
        assertEquals(
            "stopVoiceCapture at cap must preserve negotiated 8 kHz codec",
            listOf(0x0C.toByte(), 0x00.toByte(), 0x01.toByte()),
            reopen8k.outboundCommands[0].toList(),
        )
        assertEquals(112, core.feedBleAtvRx(ByteArray(20)).pcm16k.size)

        // R7-19: Disabling remote mic MUST gate CTL_AUDIO_START and emit MIC_CLOSE
        val disableOut = core.setUseRemoteMic(false)
        assertEquals(listOf(0x0D.toByte()), disableOut.outboundCommands[0].toList())
        val gatedStart = core.feedBleAtvCtl(byteArrayOf(0x04, 0x00, 0x00, 0x02))
        assertNull(gatedStart.voiceEdge)
        val gatedRx = core.feedBleAtvRx(ByteArray(20))
        assertEquals(0, gatedRx.pcm16k.size)
    }

    @Test
    fun bleGattSessionStateDispatcherAndOpQueueIsolateCoreMutationDisconnectAndPermissionFailures() {
        val state = BleGattSessionState()
        val stateLock = Any()
        val publishedStates = mutableListOf<Triple<Boolean, Boolean, Boolean>>()
        val publishedOutputs = mutableListOf<CoreFrameOutput>()
        var resetCount = 0
        var permDenials = 0
        var coreInvocations = 0
        val dispatcher = BleGattEventDispatcher(
            stateLock = stateLock,
            session = state,
            onOutput = { publishedOutputs.add(it) },
            onConnectionState = { c, k, v -> publishedStates.add(Triple(c, k, v)) },
            onSessionReset = { resetCount += 1 },
            onPermissionDenied = { permDenials += 1 },
        )

        val conn1 = dispatcher.beginConnectionLocked(notifyDisconnected = true)
        assertEquals(1, resetCount)
        assertEquals(listOf(Triple(false, false, false)), publishedStates)
        assertTrue(state.onServicesReady(conn1))
        assertFalse(state.keyReady)
        assertFalse(state.voiceReady)

        assertTrue(state.onDescriptorWriteResult(conn1, BleGattBridge.UUID_ATV_CTL, true))
        assertFalse("voiceReady must stay false until BOTH CTL and RX CCCDs succeed", state.voiceReady)
        assertTrue(state.onDescriptorWriteResult(conn1, BleGattBridge.UUID_ATV_RX, true))
        assertTrue(state.voiceReady)
        assertFalse(state.keyReady)

        assertTrue(state.onDescriptorWriteResult(conn1, BleGattBridge.UUID_HID_REPORT, true))
        assertTrue(state.keyReady)

        // R8-11 & R9-06: Spontaneous disconnect invalidates conn1 token AND blocks core mutation!
        assertTrue(dispatcher.publishDisconnected(conn1))
        assertEquals(2, resetCount)
        val staleRes = dispatcher.dispatchNotificationIfCurrent(conn1) {
            coreInvocations += 1
            CoreFrameOutput(voiceEdge = true)
        }
        assertNull("Stale callback must NOT invoke core decoder after disconnect", staleRes)
        assertEquals(0, coreInvocations)
        assertTrue(publishedOutputs.isEmpty())

        // Peer replacement resets session & clears readiness immediately (R9-07)
        val conn2 = dispatcher.beginConnectionLocked(notifyDisconnected = true)
        assertEquals(3, resetCount)
        assertTrue(state.onServicesReady(conn2))
        assertTrue(dispatcher.publishConnectionState(conn2, true, false, false))
        // R9-06: Stale permission failure from conn1 MUST NOT publish denial against active conn2!
        assertFalse(dispatcher.publishPermissionFailure(conn1))
        assertEquals(0, permDenials)

        // R8-12: GattOperationQueue enforces strictly ONE in-flight write at a time
        val q = GattOperationQueue<String>()
        q.enqueue("cccd-ctl")
        q.enqueue("cccd-rx")
        q.enqueue("cccd-hid")
        assertEquals("cccd-ctl", q.pollNextIfIdle())
        assertNull("Second op MUST wait while first is in flight", q.pollNextIfIdle())
        assertEquals("cccd-rx", q.completeAndPollNext())
        q.enqueue("write-get-caps")
        assertEquals("cccd-hid", q.completeAndPollNext())
        assertEquals("write-get-caps", q.completeAndPollNext())
        assertNull(q.completeAndPollNext())
    }

    @Test
    fun voiceCaptureBufferEnforcesMaxByteLimitAndAsrEngineHandlesUnconfiguredAndJsonResponses() = runBlocking {
        val buf = VoiceCaptureBuffer(maxBytes = 100)
        assertFalse(buf.append(ByteArray(60)))
        assertEquals(60, buf.size())
        assertTrue(buf.append(ByteArray(80)))
        assertEquals(100, buf.size())
        val taken = buf.takeAndReset()
        assertEquals(100, taken.size)
        assertEquals(0, buf.size())

        val engine = OpenAiCompatibleAsrEngine(configProvider = { AsrConfig(apiBaseUrl = "") })
        val res = engine.transcribePcm16k(ByteArray(320))
        assertTrue(res.isFailure)
        assertEquals("你好，世界", extractTranscriptText("""{"text":"你好，世界"}"""))
        assertEquals("hello \"world\"", extractTranscriptText("""{"text": "hello \"world\""}"""))
    }

    @Test
    fun bleHidTracksHeldKeysPerSourceAndAccessibilityGatesLegacyDevicesAndRejectedRepeats() {
        val core = LocalMobileCoreBridge()
        val kbdDown = core.feedBleHidReport(byteArrayOf(0, 0, 82, 0, 0, 0, 0, 0), sourceKey = "hid:kbd")
        assertEquals(listOf("hid:7:82" to true), kbdDown.keys.map { it.trigger to it.down })

        val volDown = core.feedBleHidReport(byteArrayOf(0xE9.toByte(), 0x00), sourceKey = "hid:consumer")
        assertEquals(listOf("hid:12:233" to true), volDown.keys.map { it.trigger to it.down })

        val kbdStillHeld = core.feedBleHidReport(byteArrayOf(0, 0, 82, 0, 0, 0, 0, 0), sourceKey = "hid:kbd")
        assertTrue(kbdStillHeld.keys.isEmpty())

        val volUp = core.feedBleHidReport(byteArrayOf(0x00, 0x00), sourceKey = "hid:consumer")
        assertEquals(listOf("hid:12:233" to false), volUp.keys.map { it.trigger to it.down })

        val fDown = core.feedBleFiber0d(0xF8, byteArrayOf(0x82.toByte(), 0x03, 0x01))
        assertEquals(true, fDown.voiceEdge)
        assertEquals("hid:7:234", fDown.keys[0].trigger)

        // R8-14 & R9-09: Legacy API 28 internal keyboard excluded; verified BLE remote accepted
        assertFalse(
            RemoteAccessibilityService.isVerifiedExternalRemote(
                apiLevel = 28,
                isExternal = false,
                isVirtual = false,
                deviceId = 2,
                deviceName = "gpio-keys",
                connectedRemoteName = "BT Remote",
            )
        )
        assertFalse(
            RemoteAccessibilityService.isVerifiedExternalRemote(
                apiLevel = 28,
                isExternal = false,
                isVirtual = false,
                deviceId = 2,
                deviceName = "qwerty-keyboard",
                connectedRemoteName = "BT Remote",
            )
        )
        assertTrue(
            RemoteAccessibilityService.isVerifiedExternalRemote(
                apiLevel = 28,
                isExternal = false,
                isVirtual = false,
                deviceId = 5,
                deviceName = "BT Remote",
                connectedRemoteName = "BT Remote",
            )
        )
        // R9-09: Rejected initial press MUST NOT have its repeats consumed!
        val svc = RemoteAccessibilityService()
        val bound = setOf(19, 20)
        assertFalse(svc.processKeyEdge(true, true, 19, 0 /* ACTION_DOWN */, 0, bound) { _, _ -> false })
        assertFalse(svc.processKeyEdge(true, true, 19, 0 /* ACTION_DOWN */, 1, bound) { _, _ -> false })
        assertTrue(svc.processKeyEdge(true, true, 20, 0 /* ACTION_DOWN */, 0, bound) { _, _ -> true })
        assertTrue(svc.processKeyEdge(true, true, 20, 0 /* ACTION_DOWN */, 1, bound) { _, _ -> true })
        assertTrue(svc.processKeyEdge(true, true, 20, 1 /* ACTION_UP */, 0, bound) { _, _ -> true })
    }

    @Test
    fun vendorKeysWithZeroKeyCodeRemainDistinctByScanCode() {
        val youtube = org.remotehub.android.core.AndroidKeyBinding(
            keyCode = 0,
            scanCode = 190,
            trigger = org.remotehub.android.core.AndroidKeyCatalog.makeTrigger(0, 190),
            keyName = "YouTube",
        )
        val netflix = org.remotehub.android.core.AndroidKeyBinding(
            keyCode = 0,
            scanCode = 191,
            trigger = org.remotehub.android.core.AndroidKeyCatalog.makeTrigger(0, 191),
            keyName = "Netflix",
        )
        assertTrue(youtube.trigger != netflix.trigger)
        assertTrue(youtube.matchesKey(0, 190, youtube.trigger))
        assertFalse(youtube.matchesKey(0, 191, netflix.trigger))
        assertTrue(netflix.matchesKey(0, 191, netflix.trigger))
        val svc = RemoteAccessibilityService()
        assertTrue(
            svc.processKeyEdge(
                enabled = true,
                isExternalDevice = true,
                keyCode = 0,
                scanCode = 190,
                action = 0,
                repeatCount = 0,
                boundKeys = emptySet(),
                boundScanCodes = setOf(190),
            ) { _, sc, _ -> sc == 190 }
        )
        assertFalse(
            svc.processKeyEdge(
                enabled = true,
                isExternalDevice = true,
                keyCode = 0,
                scanCode = 191,
                action = 0,
                repeatCount = 0,
                boundKeys = emptySet(),
                boundScanCodes = setOf(190),
            ) { _, _, _ -> true }
        )
    }

    @Test
    fun cursorModeControlKeysAndAccelerationBehavePredictably() {
        assertTrue(RemoteAccessibilityService.isCursorControlKey(19 /* DPAD_UP */))
        assertTrue(RemoteAccessibilityService.isCursorControlKey(20 /* DPAD_DOWN */))
        assertTrue(RemoteAccessibilityService.isCursorControlKey(21 /* DPAD_LEFT */))
        assertTrue(RemoteAccessibilityService.isCursorControlKey(22 /* DPAD_RIGHT */))
        assertTrue(RemoteAccessibilityService.isCursorControlKey(23 /* DPAD_CENTER */))
        assertTrue(RemoteAccessibilityService.isCursorControlKey(66 /* ENTER */))
        assertTrue(RemoteAccessibilityService.isCursorControlKey(4 /* BACK */))
        // Volume / vendor keys must NOT be hijacked by cursor mode so Doubao HOLD_POINT keeps working!
        assertFalse(RemoteAccessibilityService.isCursorControlKey(24 /* VOLUME_UP */))
        assertFalse(RemoteAccessibilityService.isCursorControlKey(0 /* KEYCODE_UNKNOWN / #426 */))

        val startStep = RemoteAccessibilityService.computeCursorFrameStepPx(0L, 1200, 1.0f)
        val midStep = RemoteAccessibilityService.computeCursorFrameStepPx(325L, 1200, 1.0f)
        val fullStep = RemoteAccessibilityService.computeCursorFrameStepPx(800L, 1200, 1.0f)
        assertTrue("Cursor must accelerate smoothly while held", startStep < midStep && midStep < fullStep)

        val slowStep = RemoteAccessibilityService.computeCursorFrameStepPx(500L, 1200, 0.65f)
        val fastStep = RemoteAccessibilityService.computeCursorFrameStepPx(500L, 1200, 1.45f)
        assertTrue("Speed scale must adjust step proportionally", slowStep < fastStep)

        assertEquals(
            org.remotehub.android.core.AndroidKeyAction.CURSOR_TOGGLE,
            org.remotehub.android.core.AndroidKeyAction.fromId("cursor_toggle"),
        )
        assertEquals(
            org.remotehub.android.core.AndroidKeyAction.HUD_TOGGLE,
            org.remotehub.android.core.AndroidKeyAction.fromId("hud_toggle"),
        )

        // Photo HUD callout relaxation MUST eliminate overlaps and stay within canvas bounds
        val relaxed = RemoteAccessibilityService.layoutCalloutVerticalPositions(
            desiredCenters = listOf(100f, 105f, 110f, 390f),
            heights = listOf(40f, 40f, 40f, 40f),
            minY = 10f,
            maxY = 400f,
            gap = 8f,
        )
        assertEquals(4, relaxed.size)
        for (i in 1 until relaxed.size) {
            assertTrue(
                "Callout $i must not overlap callout ${i - 1}",
                relaxed[i] >= relaxed[i - 1] + 40f + 7.9f,
            )
        }
        assertTrue(relaxed.first() >= 10f)
        assertTrue(relaxed.last() + 40f <= 400.1f)

        // Transient system overlays must not clobber active App Layers
        assertTrue(RemoteAccessibilityService.isTransientOverlayPackage("com.miui.screenshot"))
        assertTrue(RemoteAccessibilityService.isTransientOverlayPackage("com.bytedance.android.doubaoime"))
        assertFalse(RemoteAccessibilityService.isTransientOverlayPackage("com.ss.android.ugc.aweme"))
        assertFalse(RemoteAccessibilityService.isTransientOverlayPackage("com.tencent.weread"))

        // Multi-brand OEM detection
        assertEquals(
            org.remotehub.android.ui.AndroidOemBrand.XIAOMI,
            org.remotehub.android.ui.OemPermissionCatalog.detectBrand("Xiaomi", "Xiaomi"),
        )
        assertEquals(
            org.remotehub.android.ui.AndroidOemBrand.HUAWEI_HONOR,
            org.remotehub.android.ui.OemPermissionCatalog.detectBrand("HUAWEI", "HONOR"),
        )
        assertEquals(
            org.remotehub.android.ui.AndroidOemBrand.OPPO_FAMILY,
            org.remotehub.android.ui.OemPermissionCatalog.detectBrand("OnePlus", "OnePlus"),
        )
        assertEquals(
            org.remotehub.android.ui.AndroidOemBrand.VIVO_FAMILY,
            org.remotehub.android.ui.OemPermissionCatalog.detectBrand("vivo", "iQOO"),
        )
        assertEquals(
            org.remotehub.android.ui.AndroidOemBrand.SAMSUNG,
            org.remotehub.android.ui.OemPermissionCatalog.detectBrand("samsung", "samsung"),
        )
        assertEquals(
            org.remotehub.android.ui.AndroidOemBrand.GENERIC_TABLET,
            org.remotehub.android.ui.OemPermissionCatalog.detectBrand("Lenovo", "Lenovo"),
        )

        // USB OTG garbled product name sanitization & HID friendly key names
        assertEquals(
            "2.4G USB 遥控器接收器",
            org.remotehub.android.core.RemoteSessionController.sanitizeUsbProductName("???????? ????", 0x0416, 0x0602),
        )
        assertEquals(
            "2.4G USB 遥控器接收器",
            org.remotehub.android.core.RemoteSessionController.sanitizeUsbProductName("?????", 0x1234, 0x5678),
        )
        assertEquals(
            "确认 / OK",
            org.remotehub.android.core.AndroidKeyCatalog.friendlyKeyName(0, 0, "hid:12:65"),
        )
        assertEquals(
            "# 键",
            org.remotehub.android.core.AndroidKeyCatalog.friendlyKeyName(0, 0, "hid:7:204"),
        )
    }

    @Test
    fun nineKeyDictionaryAndCompositionSupportPinyinAbcNumberSymbolsAndSmartSplice() {
        val dictFile = java.io.File("src/main/assets/pinyin-simp-dictionary.txt")
        assertTrue("Bundled Pinyin dictionary asset must exist", dictFile.exists())
        val dict = dictFile.inputStream().use { org.remotehub.android.core.NineKeyDictionary.loadFromStream(it) }

        val nihao = dict.lookup("64426")
        assertTrue("64426 must yield 你好", nihao.any { it.text == "你好" })

        var fakeClock = 1000L
        val comp = org.remotehub.android.core.NineKeyComposition(
            dictionaryProvider = { dict },
            clockMs = { fakeClock },
        )
        for (ch in "64426") {
            assertNull(comp.enterDigit(ch))
        }
        val picked = comp.confirmation()
        assertEquals("你好", picked?.text)
        comp.accept(picked!!)
        assertEquals("", comp.text)

        // Symbol picker via * and backspace/exit via goBack
        comp.openOrNextSymbol()
        assertEquals("，", comp.confirmation()?.text)
        assertTrue(comp.goBack())
        assertFalse(comp.goBack())

        // Mode cycle: PINYIN -> ABC -> NUMBER
        comp.cycleMode()
        assertEquals(org.remotehub.android.core.NineKeyMode.ABC, comp.mode)
        comp.enterDigit('2')
        fakeClock += 200L
        comp.enterDigit('2')
        assertEquals("b", comp.text)
        comp.cycleMode()
        assertEquals(org.remotehub.android.core.NineKeyMode.NUMBER, comp.mode)
        comp.enterDigit('9')
        comp.enterDigit('9')
        assertEquals("99", comp.text)

        // USB OTG 2.4G HID trigger -> Nine-Key KeyCode mapping
        assertEquals(
            android.view.KeyEvent.KEYCODE_2,
            org.remotehub.android.core.RemoteSessionController.hidTriggerToNineKeyKeyCode("hid:7:31"),
        )
        assertEquals(
            android.view.KeyEvent.KEYCODE_POUND,
            org.remotehub.android.core.RemoteSessionController.hidTriggerToNineKeyKeyCode("hid:7:204"),
        )
        assertEquals(
            android.view.KeyEvent.KEYCODE_STAR,
            org.remotehub.android.core.RemoteSessionController.hidTriggerToNineKeyKeyCode("hid:7:85"),
        )
        assertEquals(
            android.view.KeyEvent.KEYCODE_DPAD_CENTER,
            org.remotehub.android.core.RemoteSessionController.hidTriggerToNineKeyKeyCode("hid:12:65"),
        )

        // Smart EditText splice at cursor selection
        assertEquals(
            "你好世界" to 4,
            RemoteAccessibilityService.spliceTextAtSelection("你好", 2, 2, "世界"),
        )
        assertEquals(
            "你太棒了世界" to 4,
            RemoteAccessibilityService.spliceTextAtSelection("你好世界", 1, 2, "太棒了"),
        )
        assertEquals(
            "abc你好" to 5,
            RemoteAccessibilityService.spliceTextAtSelection("abc", -1, -1, "你好"),
        )
    }
}
