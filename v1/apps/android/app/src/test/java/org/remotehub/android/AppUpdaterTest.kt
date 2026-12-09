package org.remotehub.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.remotehub.android.core.AppUpdater
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

class AppUpdaterTest {
    @Test
    fun semverPrecedenceMatchesDesktopUpdater() {
        assertTrue(AppUpdater.isNewer("1.0.0-alpha.62", "1.0.0-rc.1"))
        assertTrue(AppUpdater.isNewer("1.0.0-rc.1", "1.0.0"))
        assertTrue(AppUpdater.isNewer("1.0.0-rc.1", "1.0.0-rc.2"))
        assertTrue(AppUpdater.isNewer("1.0.0-alpha.9", "1.0.0-alpha.10"))
        assertTrue(AppUpdater.isNewer("1.0.0", "1.0.1"))
        assertFalse(AppUpdater.isNewer("1.0.0", "1.0.0-rc.9"))
        assertFalse(AppUpdater.isNewer("1.0.0-rc.1", "1.0.0-rc.1"))
        assertFalse(AppUpdater.isNewer("1.0.0-rc.1", "v1.0.0-alpha.62"))
        assertEquals(0, AppUpdater.compareVersions("v1.0.0-rc.1", "1.0.0-rc.1"))
    }

    @Test
    fun sha256SumsPicksExactAssetLine() {
        val a = "a".repeat(64)
        val b = "B".repeat(64)
        val sums = "$a  10RemoteHub-1.0.0-rc.1-win-x64-Setup.exe\n$b *10RemoteHub-1.0.0-rc.1-android-arm64.apk\n"
        assertEquals("b".repeat(64), AppUpdater.parseSha256Sums(sums, "10RemoteHub-1.0.0-rc.1-android-arm64.apk"))
        assertNull(AppUpdater.parseSha256Sums(sums, "android-arm64.apk"))
    }

    @Test
    fun signatureMustMatchPublisherKey() {
        val gen = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val publisher = gen.generateKeyPair()
        val other = gen.generateKeyPair()
        val data = "sha256 list".toByteArray()
        val sig = Signature.getInstance("SHA256withRSA").run {
            initSign(publisher.private)
            update(data)
            sign()
        }
        val pem = "-----BEGIN PUBLIC KEY-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(publisher.public.encoded) +
            "\n-----END PUBLIC KEY-----"
        val key = AppUpdater.parsePublicKeyPem(pem)
        assertTrue(AppUpdater.verifySignature(data, sig, key))
        assertFalse(AppUpdater.verifySignature("tampered".toByteArray(), sig, key))
        assertFalse(AppUpdater.verifySignature(data, sig, other.public))
    }

    @Test
    fun githubDownloadsFallBackToMirrorsInOrder() {
        val u = "https://github.com/yizhixiaoheigou/10RemoteHub/releases/download/v1.0.0-rc.1/SHA256SUMS.txt"
        val sources = AppUpdater.downloadSources(u)
        assertEquals(u, sources.first())
        assertEquals(AppUpdater.DOWNLOAD_MIRRORS.map { it + u }, sources.drop(1))
        assertEquals(listOf("http://127.0.0.1:8799/x.apk"), AppUpdater.downloadSources("http://127.0.0.1:8799/x.apk"))
    }
}

