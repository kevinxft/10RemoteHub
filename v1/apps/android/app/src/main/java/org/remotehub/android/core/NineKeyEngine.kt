package org.remotehub.android.core

import android.content.Context
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Arrays
import java.util.PriorityQueue

data class NineKeyCandidate(
    val text: String,
    val pinyin: String,
    val consumed: Int,
    val weight: Int,
)

enum class NineKeyMode(val label: String) {
    PINYIN("拼音"),
    ABC("ABC"),
    NUMBER("123"),
}

/**
 * Offline T9 nine-key Pinyin / ABC / 123 dictionary and composition engine
 * (ported directly from Desktop `remotehub/nine_key.py` for 100% behavioral parity).
 */
class NineKeyDictionary private constructor(
    private val byCode: Map<String, List<NineKeyCandidate>>,
    private val codes: Array<String>,
) {
    companion object {
        const val CANDIDATE_LIMIT = 24
        const val ASSET_FILENAME = "pinyin-simp-dictionary.txt"

        private val PINYIN_CHAR_TO_DIGIT = IntArray(128) { -1 }.apply {
            val map = "22233344455566677778889999"
            for (i in 0 until 26) {
                val digit = map[i].code
                this['a'.code + i] = digit
                this['A'.code + i] = digit
            }
        }

        internal fun pinyinToDigits(pinyin: String): String {
            val sb = StringBuilder(pinyin.length)
            for (i in pinyin.indices) {
                val ch = pinyin[i]
                if (ch == ' ') continue
                if (ch == 'ü' || ch == 'Ü') {
                    sb.append('8')
                    continue
                }
                val code = ch.code
                if (code < 128) {
                    val d = PINYIN_CHAR_TO_DIGIT[code]
                    if (d >= 0) {
                        sb.append(d.toChar())
                    } else {
                        return ""
                    }
                } else {
                    return ""
                }
            }
            return sb.toString()
        }

        fun loadFromStream(stream: InputStream): NineKeyDictionary {
            val grouped = HashMap<String, ArrayList<NineKeyCandidate>>(16384)
            BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8), 32 * 1024).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val tab1 = line.indexOf('\t')
                    if (tab1 <= 0) continue
                    val tab2 = line.indexOf('\t', tab1 + 1)
                    if (tab2 <= tab1 + 1) continue
                    if (line.indexOf('\t', tab2 + 1) >= 0) continue
                    val weight = parsePositiveIntOrMinusOne(line, tab2 + 1, line.length)
                    if (weight < 0) continue
                    val word = line.substring(0, tab1)
                    val pinyin = line.substring(tab1 + 1, tab2)
                    val digits = pinyinToDigits(pinyin)
                    if (digits.isEmpty()) continue
                    val list = grouped.getOrPut(digits) { ArrayList(4) }
                    list.add(NineKeyCandidate(word, pinyin, digits.length, weight))
                }
            }
            require(grouped.isNotEmpty()) { "九键词库为空" }
            val trimmed = HashMap<String, List<NineKeyCandidate>>(grouped.size)
            for ((code, entries) in grouped) {
                entries.sortByDescending { it.weight }
                trimmed[code] = if (entries.size > CANDIDATE_LIMIT) {
                    entries.subList(0, CANDIDATE_LIMIT).toList()
                } else {
                    entries
                }
            }
            val sortedCodes = trimmed.keys.toTypedArray()
            Arrays.sort(sortedCodes)
            return NineKeyDictionary(trimmed, sortedCodes)
        }

        fun loadFromAssets(context: Context): NineKeyDictionary {
            return context.applicationContext.assets.open(ASSET_FILENAME).use { loadFromStream(it) }
        }

        private fun parsePositiveIntOrMinusOne(s: String, start: Int, end: Int): Int {
            if (start >= end) return -1
            var value = 0
            for (i in start until end) {
                val c = s[i]
                if (c < '0' || c > '9') return -1
                value = value * 10 + (c - '0')
            }
            return value
        }

        @Volatile
        private var cached: NineKeyDictionary? = null
        private val loadLock = Any()

        fun getOrLoad(context: Context): NineKeyDictionary? {
            cached?.let { return it }
            return synchronized(loadLock) {
                cached ?: runCatching { loadFromAssets(context) }.getOrNull()?.also { cached = it }
            }
        }

        fun preloadAsync(context: Context) {
            if (cached != null) return
            val appCtx = context.applicationContext
            Thread({
                getOrLoad(appCtx)
            }, "10RemoteHub-T9Dict").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun lookup(digits: String): List<NineKeyCandidate> {
        if (digits.isEmpty()) return emptyList()
        val exact = byCode[digits].orEmpty()

        // Binary search prefix range [digits, digits + ":") for longer completions.
        val first = lowerBound(codes, digits)
        val last = lowerBound(codes, "$digits:")
        val topCompletions = PriorityQueue<NineKeyCandidate>(CANDIDATE_LIMIT + 1, compareBy { it.weight })
        for (i in first until last) {
            val code = codes[i]
            if (code == digits) continue
            val list = byCode[code] ?: continue
            for (item in list) {
                if (topCompletions.size < CANDIDATE_LIMIT) {
                    topCompletions.add(item)
                } else if (item.weight > topCompletions.peek()!!.weight) {
                    topCompletions.poll()
                    topCompletions.add(item)
                }
            }
        }
        val completions = topCompletions.sortedByDescending { it.weight }

        // Partial fallback: longest prefix with candidates so users can commit step-by-step.
        var partial: List<NineKeyCandidate> = emptyList()
        for (end in digits.length - 1 downTo 1) {
            val part = byCode[digits.substring(0, end)]
            if (!part.isNullOrEmpty()) {
                partial = part.take(4)
                break
            }
        }

        val unique = LinkedHashMap<String, NineKeyCandidate>(CANDIDATE_LIMIT)
        fun addAll(items: List<NineKeyCandidate>) {
            for (item in items) {
                if (unique.size >= CANDIDATE_LIMIT) return
                if (!unique.containsKey(item.text)) {
                    unique[item.text] = NineKeyCandidate(
                        text = item.text,
                        pinyin = item.pinyin,
                        consumed = minOf(item.consumed, digits.length),
                        weight = item.weight,
                    )
                }
            }
        }

        addAll(exact.take(16))
        addAll(partial)
        addAll(completions)
        if (exact.size > 16) addAll(exact.drop(16))
        return unique.values.toList()
    }

    private fun lowerBound(arr: Array<String>, key: String): Int {
        var lo = 0
        var hi = arr.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (arr[mid] < key) lo = mid + 1 else hi = mid
        }
        return lo
    }
}

class NineKeyComposition(
    private val dictionaryProvider: () -> NineKeyDictionary?,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        val KEY_LABELS = listOf("选词", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ")
        val SYMBOLS = listOf(
            "，", "。", "？", "！", "、", "：", "；", "…", "（", "）", "「", "」",
            ",", ".", "?", "!", ":", "/", "-", "@", "#", "*",
        )
        const val MAX_DIGITS = 48
        const val MULTITAP_MS = 700L
    }

    var mode: NineKeyMode = NineKeyMode.PINYIN
        private set
    private val drafts = EnumMapCompat()
    var candidates: List<NineKeyCandidate> = emptyList()
        private set
    var selectedIndex: Int = 0
        private set
    var symbolIndex: Int? = null
        private set
    var notice: String = ""
        private set
    var highlightKey: String = ""
        private set

    private var lastDigit: Char = '\u0000'
    private var lastTapMs: Long = 0L

    val text: String get() = drafts[mode]

    val selectedCandidate: NineKeyCandidate?
        get() = candidates.getOrNull(selectedIndex)

    val displayCandidates: Pair<List<String>, Int>
        get() = symbolIndex?.let { SYMBOLS to it } ?: (candidates.map { it.text } to selectedIndex)

    fun reset() {
        mode = NineKeyMode.PINYIN
        drafts.clear()
        candidates = emptyList()
        selectedIndex = 0
        symbolIndex = null
        notice = ""
        highlightKey = ""
        lastDigit = '\u0000'
        lastTapMs = 0L
    }

    fun setNotice(msg: String) {
        notice = msg
    }

    fun setHighlight(key: String) {
        highlightKey = key
    }

    fun update(newText: String) {
        drafts[mode] = newText
        notice = ""
        selectedIndex = 0
        if (mode == NineKeyMode.PINYIN) {
            if (newText.isEmpty()) {
                candidates = emptyList()
            } else {
                val dict = dictionaryProvider()
                if (dict == null) {
                    candidates = emptyList()
                    notice = "正在加载九键词库…"
                } else {
                    candidates = dict.lookup(newText)
                }
            }
        } else {
            candidates = if (newText.isNotEmpty()) {
                listOf(NineKeyCandidate(newText, "", newText.length, 0))
            } else {
                emptyList()
            }
        }
    }

    fun cycleMode() {
        val entries = NineKeyMode.entries
        mode = entries[(entries.indexOf(mode) + 1) % entries.size]
        symbolIndex = null
        lastDigit = '\u0000'
        highlightKey = "#"
        update(text)
    }

    fun openOrNextSymbol() {
        highlightKey = "*"
        notice = ""
        symbolIndex = if (symbolIndex == null) 0 else (symbolIndex!! + 1) % SYMBOLS.size
    }

    fun move(offset: Int) {
        val sym = symbolIndex
        if (sym != null) {
            symbolIndex = Math.floorMod(sym + offset, SYMBOLS.size)
        } else if (candidates.isNotEmpty()) {
            selectedIndex = Math.floorMod(selectedIndex + offset, candidates.size)
        }
    }

    /**
     * Enters a digit `'0'..'9'`. Returns an immediately committable string only for quick space
     * (`'0'` pressed in empty Pinyin/ABC mode), otherwise returns null and updates draft/candidates.
     */
    fun enterDigit(digit: Char): String? {
        if (digit !in '0'..'9') return null
        highlightKey = digit.toString()
        symbolIndex = null
        return when (mode) {
            NineKeyMode.NUMBER -> {
                update((text + digit).take(MAX_DIGITS))
                null
            }
            NineKeyMode.ABC -> {
                if (digit == '0') {
                    lastDigit = '\u0000'
                    if (text.isEmpty()) return " "
                    update((text + " ").take(MAX_DIGITS))
                } else if (digit != '1') {
                    val letters = KEY_LABELS[digit - '1'].lowercase()
                    val now = clockMs()
                    val withinMultiTap = lastDigit == digit && (now - lastTapMs) < MULTITAP_MS
                    if (text.isNotEmpty() && withinMultiTap && text.last() in letters) {
                        val nextIdx = (letters.indexOf(text.last()) + 1) % letters.length
                        update(text.dropLast(1) + letters[nextIdx])
                    } else {
                        update((text + letters[0]).take(MAX_DIGITS))
                    }
                    lastDigit = digit
                    lastTapMs = now
                }
                null
            }
            NineKeyMode.PINYIN -> {
                when (digit) {
                    '1' -> {
                        move(1)
                        null
                    }
                    '0' -> {
                        if (text.isEmpty()) " " else null
                    }
                    else -> {
                        update((text + digit).take(MAX_DIGITS))
                        null
                    }
                }
            }
        }
    }

    fun confirmation(suffix: String = ""): NineKeyCandidate? {
        val candidate = selectedCandidate
        val effSuffix = symbolIndex?.let { SYMBOLS[it] } ?: suffix
        if (effSuffix.isEmpty()) return candidate
        if (candidate != null && candidate.consumed == text.length) {
            return NineKeyCandidate(
                text = candidate.text + effSuffix,
                pinyin = candidate.pinyin,
                consumed = candidate.consumed,
                weight = candidate.weight,
            )
        }
        return NineKeyCandidate(effSuffix, "", 0, 0)
    }

    fun accept(candidate: NineKeyCandidate) {
        symbolIndex = null
        lastDigit = '\u0000'
        val remaining = if (candidate.consumed in 0..text.length) {
            text.substring(candidate.consumed)
        } else {
            ""
        }
        update(remaining)
    }

    /** Returns `true` if handled internally (closed symbols or deleted a digit); `false` means caller should exit overlay. */
    fun goBack(): Boolean {
        highlightKey = ""
        if (symbolIndex != null) {
            symbolIndex = null
            return true
        }
        if (text.isNotEmpty()) {
            lastDigit = '\u0000'
            update(text.dropLast(1))
            return true
        }
        return false
    }

    private class EnumMapCompat {
        private val map = HashMap<NineKeyMode, String>(3)
        operator fun get(mode: NineKeyMode): String = map[mode].orEmpty()
        operator fun set(mode: NineKeyMode, value: String) {
            map[mode] = value
        }
        fun clear() = map.clear()
    }
}
