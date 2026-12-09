package org.remotehub.android.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * In-app updates from GitHub Releases, mirroring the desktop updater (`core/updater.rs`):
 * reads `/releases/latest`, compares SemVer with pre-release precedence, and only trusts the APK hash
 * listed in `SHA256SUMS.txt` whose RSA-SHA256 signature (`SHA256SUMS.txt.sig`) verifies against the
 * bundled publisher key. The verified APK is handed to the system installer, which additionally
 * refuses any APK not signed with the same app signing key.
 */
object AppUpdater {
    private const val TAG = "10RemoteHub-Update"
    const val LATEST_URL = "https://api.github.com/repos/yizhixiaoheigou/10RemoteHub/releases/latest"
    const val RELEASES_PAGE = "https://github.com/yizhixiaoheigou/10RemoteHub/releases"
    private const val PREFS = "remotehub_updater"
    private const val AUTO_CHECK_INTERVAL_MS = 12 * 60 * 60 * 1000L
    private const val MAX_APK_BYTES = 250L * 1024 * 1024

    /**
     * 国内直连 GitHub 下载常超时（12-09 小米 14 无代理实测 40 秒无响应），按顺序换这些代下载线路。
     * 线路只转发文件：清单签名与安装包哈希照常校验，被改过的内容一律拒装。同日实测可用且内容一致。
     */
    internal val DOWNLOAD_MIRRORS = listOf("https://gh-proxy.com/", "https://ghfast.top/", "https://ghproxy.net/")

    private data class Timeouts(val connectMs: Int, val readMs: Int)
    private val DIRECT = Timeouts(8_000, 10_000)
    private val MIRROR = Timeouts(15_000, 60_000)

    // Same publisher key as v1/crates/core/src/update-public.pem.
    private const val PUBLIC_KEY_PEM = """-----BEGIN PUBLIC KEY-----
MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEApi1de0ZZZxZSnCJQtPmY
PhWBadea/8iCxNU93z3aQYB0FTwpP6CO8FNiOqygDUF6RR6jSldSv0mULKdn7zwy
p3Xszd6zZ0qpwGtHSSsQq4aEQ7KvXGUCcMzC/NlpdPf/DC0or7dp3mmkuh4XfIay
fdkfshWzssQejoROQAxlpxYb7ObBQwp4w4yuMBa0w/raAvUkho45hSjUFN1efXd3
RtsPtFRgzSStMMd+hQglIY6uCz9rSY27z4QpXDI2EcOAcf2QGbq/pIAxDTkcbmsV
sZdamsAZEqPO3+cx/ZErNFpzXzghSNs2Bf3h5JAS5e1XMEEm4q/skAPtKcBnm14P
diEqX5fuMlKYHQt1lPBh8uhr6C/xVpwOMp3czSpzDZX0R9gXWBgrJLXnL7x6HQzr
Uyjat50WN5Bevb9YsQOdmr+B7P3xREmx498fvo889WUx1g6PCstEbevnHAPN4G5n
oaJ0WKWCkq9j5P55noQ+CgVzKGWy2z/0LKj4S0+XKNdrAgMBAAE=
-----END PUBLIC KEY-----"""

    /** Debug builds only (set by DebugHidTestReceiver): point the check at a local test feed over plain HTTP. */
    @Volatile
    internal var testFeedUrl: String? = null

    data class ReleaseInfo(
        val version: String,
        val pageUrl: String,
        val apkName: String,
        val apkUrl: String,
        val apkSize: Long,
        val sumsUrl: String?,
        val sigUrl: String?,
    )

    sealed class State {
        data object Idle : State()
        data object Checking : State()
        data class UpToDate(val current: String) : State()
        /** [prompt] is true when found by the background check and the user has not dismissed it yet. */
        data class Available(val info: ReleaseInfo, val prompt: Boolean) : State()
        data class Downloading(val info: ReleaseInfo, val percent: Int, val attempt: Int = 1) : State()
        data class ReadyToInstall(val info: ReleaseInfo, val apk: File) : State()
        data class Failed(val message: String, val info: ReleaseInfo? = null) : State()
    }

    // Checks and downloads outlive the screen that started them.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun startCheck(ctx: Context) {
        scope.launch { checkNow(ctx.applicationContext) }
    }

    fun startDownload(ctx: Context, info: ReleaseInfo) {
        if (_state.value is State.Downloading) return
        scope.launch { downloadAndVerify(ctx.applicationContext, info) }
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    fun currentVersion(ctx: Context): String = runCatching {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
    }.getOrNull().orEmpty()

    /** Background check on app open, at most every 12 h, skipping a version the user chose to skip. */
    suspend fun maybeAutoCheck(ctx: Context) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("last_check_ms", 0L) < AUTO_CHECK_INTERVAL_MS) return
        if (_state.value != State.Idle) return
        prefs.edit().putLong("last_check_ms", now).apply()
        val info = runCatching { fetchLatest(ctx) }.getOrNull() ?: return
        val skipped = prefs.getString("skipped_version", "").orEmpty()
        if (isNewer(currentVersion(ctx), info.version) && !skipped.equals(info.version, ignoreCase = true)) {
            _state.value = State.Available(info, prompt = true)
        }
    }

    suspend fun checkNow(ctx: Context) {
        _state.value = State.Checking
        _state.value = try {
            val info = fetchLatest(ctx)
            val current = currentVersion(ctx)
            if (isNewer(current, info.version)) State.Available(info, prompt = false) else State.UpToDate(current)
        } catch (e: Exception) {
            Log.w(TAG, "check failed", e)
            State.Failed("检查更新失败：${e.message ?: "网络不可用"}")
        }
    }

    fun dismissPrompt(skipVersion: Boolean, ctx: Context) {
        val s = _state.value as? State.Available ?: return
        if (skipVersion) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("skipped_version", s.info.version).apply()
        }
        _state.value = s.copy(prompt = false)
    }

    /** Downloads the signed checksum list, then the APK, and only keeps the APK when its hash matches. */
    suspend fun downloadAndVerify(ctx: Context, info: ReleaseInfo) {
        _state.value = State.Downloading(info, 0)
        skipDirect = false
        _state.value = try {
            withContext(Dispatchers.IO) {
                val sumsUrl = info.sumsUrl ?: error("发布页缺少校验清单")
                val sigUrl = info.sigUrl ?: error("发布页缺少发布者签名")
                val sums = viaSources(info, sumsUrl) { url, t, _ -> httpBytes(ctx, url, 1_000_000, t) }
                val sig = viaSources(info, sigUrl) { url, t, _ -> httpBytes(ctx, url, 4_096, t) }
                if (!verifySignature(sums, sig, publisherKey())) error("发布者签名校验未通过，已取消")
                val expected = parseSha256Sums(String(sums, Charsets.UTF_8), info.apkName)
                    ?: error("校验清单里没有这个安装包")
                val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val apk = File(dir, info.apkName)
                val actual = viaSources(info, info.apkUrl) { url, t, line -> downloadWithHash(ctx, info, url, apk, line, t) }
                if (!actual.equals(expected, ignoreCase = true)) {
                    apk.delete()
                    error("安装包校验不一致，已删除，请稍后重试")
                }
                State.ReadyToInstall(info, apk)
            }
        } catch (e: Exception) {
            Log.w(TAG, "download failed", e)
            State.Failed(e.message ?: "下载失败", info)
        }
    }

    /**
     * Opens the system installer. Returns false (and opens the permission page) when this app is not
     * yet allowed to install apps; the user taps install again after allowing it.
     */
    fun install(ctx: Context, apk: File): Boolean {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apk)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return true
    }

    private suspend fun fetchLatest(ctx: Context): ReleaseInfo = withContext(Dispatchers.IO) {
        val feed = testFeedUrl ?: LATEST_URL
        val json = JSONObject(String(httpBytes(ctx, feed, 2_000_000), Charsets.UTF_8))
        val version = normalizeVersion(json.optString("tag_name").ifBlank { json.optString("name") })
        val assets = json.optJSONArray("assets") ?: error("发布页没有安装包")
        var apk: JSONObject? = null
        var sums: String? = null
        var sig: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.optString("name")
            val url = a.optString("browser_download_url")
            if (!url.startsWith("https://") && !(testFeedUrl != null && url.startsWith("http://127.0.0.1:"))) continue
            when {
                name.endsWith("-android-arm64.apk", ignoreCase = true) -> apk = a
                name.equals("SHA256SUMS.txt", ignoreCase = true) -> sums = url
                name.equals("SHA256SUMS.txt.sig", ignoreCase = true) -> sig = url
            }
        }
        val a = apk ?: error("这一版没有提供 Android 安装包")
        ReleaseInfo(
            version = version,
            pageUrl = json.optString("html_url").ifBlank { RELEASES_PAGE },
            apkName = a.optString("name"),
            apkUrl = a.optString("browser_download_url"),
            apkSize = a.optLong("size"),
            sumsUrl = sums,
            sigUrl = sig,
        )
    }

    private fun open(ctx: Context, url: String, t: Timeouts = Timeouts(20_000, 30_000)): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = t.connectMs
            readTimeout = t.readMs
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "10RemoteHub-Android/${currentVersion(ctx)}")
            setRequestProperty("Accept", if (url == LATEST_URL) "application/vnd.github+json" else "application/octet-stream")
        }

    private fun httpBytes(ctx: Context, url: String, limit: Int, t: Timeouts = Timeouts(20_000, 30_000)): ByteArray {
        val c = open(ctx, url, t)
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("服务器返回 ${c.responseCode}")
            val out = java.io.ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > limit) error("响应过大")
                }
            }
            return out.toByteArray()
        } finally {
            c.disconnect()
        }
    }

    /** 直连 GitHub 不通时依次换备用线路；第几条线路（1 = 直连）同步到界面。校验类失败不换线路。 */
    // 同一次更新里直连失败过，后面的文件就不再白等直连。
    @Volatile
    private var skipDirect = false

    private fun <T> viaSources(info: ReleaseInfo, url: String, block: (url: String, t: Timeouts, line: Int) -> T): T {
        var last: java.io.IOException? = null
        downloadSources(url).forEachIndexed { i, src ->
            val line = i + 1
            if (line == 1 && skipDirect && i < downloadSources(url).lastIndex) return@forEachIndexed
            if (line > 1) _state.value = State.Downloading(info, 0, line)
            try {
                return block(src, if (line == 1) DIRECT else MIRROR, line)
            } catch (e: java.io.IOException) {
                Log.w(TAG, "line $line failed (${URL(src).host}): ${e.message}")
                if (line == 1) skipDirect = true
                last = e
            }
        }
        throw java.io.IOException("直连和备用线路都没下载成功，请稍后再试（${last?.message ?: "超时"}）")
    }

    /** 只有 GitHub 的下载地址才走代下载线路；测试用的本机地址只直连。 */
    internal fun downloadSources(url: String): List<String> =
        if (url.startsWith("https://github.com/")) listOf(url) + DOWNLOAD_MIRRORS.map { it + url } else listOf(url)

    private fun downloadWithHash(ctx: Context, info: ReleaseInfo, url: String, dest: File, attempt: Int, t: Timeouts): String {
        val c = open(ctx, url, t)
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("服务器返回 ${c.responseCode}")
            val total = c.contentLengthLong.takeIf { it > 0 } ?: info.apkSize
            val md = MessageDigest.getInstance("SHA-256")
            var done = 0L
            var lastPercent = -1
            c.inputStream.use { input ->
                dest.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        if (done > MAX_APK_BYTES) error("安装包过大")
                        val p = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
                        if (p != lastPercent) {
                            lastPercent = p
                            _state.value = State.Downloading(info, p, attempt)
                        }
                    }
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        } finally {
            c.disconnect()
        }
    }

    private fun publisherKey(): PublicKey = parsePublicKeyPem(PUBLIC_KEY_PEM)

    // ---------- pure helpers (unit tested) ----------

    internal fun parsePublicKeyPem(pem: String): PublicKey {
        val body = pem.lines().filterNot { it.startsWith("-----") }.joinToString("").trim()
        return KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(body)))
    }

    internal fun verifySignature(data: ByteArray, signature: ByteArray, key: PublicKey): Boolean = runCatching {
        Signature.getInstance("SHA256withRSA").run {
            initVerify(key)
            update(data)
            verify(signature)
        }
    }.getOrDefault(false)

    /** Standard `shasum -a 256` lines: `<64 hex>  <name>` (also accepts the `*<name>` binary marker). */
    internal fun parseSha256Sums(text: String, assetName: String): String? =
        text.lineSequence().mapNotNull { line ->
            val m = Regex("""^([0-9a-fA-F]{64})\s+\*?(.+?)\s*$""").find(line) ?: return@mapNotNull null
            m.groupValues[1].lowercase().takeIf { m.groupValues[2] == assetName }
        }.firstOrNull()

    internal fun normalizeVersion(raw: String): String = raw.trim().removePrefix("v").removePrefix("V")

    internal fun isNewer(current: String, candidate: String): Boolean = compareVersions(candidate, current) > 0

    /** SemVer 2.0 precedence: a release beats its pre-releases (1.0.0 > 1.0.0-rc.1 > 1.0.0-alpha.62). */
    internal fun compareVersions(a: String, b: String): Int {
        fun split(v: String): Pair<List<Int>, List<String>> {
            val core = normalizeVersion(v).substringBefore('+')
            val main = core.substringBefore('-')
            val pre = if ('-' in core) core.substringAfter('-').split('.') else emptyList()
            return main.split('.').map { it.toIntOrNull() ?: 0 } to pre
        }
        val (am, ap) = split(a)
        val (bm, bp) = split(b)
        for (i in 0 until maxOf(am.size, bm.size)) {
            val d = am.getOrElse(i) { 0 }.compareTo(bm.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        if (ap.isEmpty() || bp.isEmpty()) return bp.size.coerceAtMost(1) - ap.size.coerceAtMost(1)
        for (i in 0 until minOf(ap.size, bp.size)) {
            val x = ap[i]
            val y = bp[i]
            val xn = x.toIntOrNull()
            val yn = y.toIntOrNull()
            val d = when {
                xn != null && yn != null -> xn.compareTo(yn)
                xn != null -> -1
                yn != null -> 1
                else -> x.lowercase().compareTo(y.lowercase())
            }
            if (d != 0) return d
        }
        return ap.size.compareTo(bp.size)
    }
}
