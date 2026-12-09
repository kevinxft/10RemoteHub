package org.remotehub.android.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Universal Android Accessibility UI-box representation (100% OS-protocol-generic, zero app hardcoding).
 * Works on pure coordinates so spatial navigation, de-duplication, and dynamic control matching
 * are deterministic and JVM-unit-testable.
 */
data class UiBoxCandidate(
    val id: Int,
    val packageName: String,
    val viewId: String,
    val className: String,
    val rawLabel: String,
    val semanticLabel: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val clickable: Boolean,
    val scrollable: Boolean = false,
    val insideScrollable: Boolean = false,
) {
    val width: Int get() = (right - left).coerceAtLeast(1)
    val height: Int get() = (bottom - top).coerceAtLeast(1)
    val area: Long get() = width.toLong() * height.toLong()
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    fun normalizedCenterX(screenW: Int): Float =
        (centerX / screenW.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)

    fun normalizedCenterY(screenH: Int): Float =
        (centerY / screenH.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)

    fun displayTitle(): String {
        if (semanticLabel.isNotBlank()) return semanticLabel.take(14)
        if (rawLabel.isNotBlank()) return rawLabel.take(14)
        val idTail = viewId.substringAfterLast('/', "").substringAfterLast(':', "")
        if (idTail.isNotBlank()) return idTail.take(16)
        return "图标按钮"
    }
}

/**
 * Persisted universal selector captured when a user picks an on-screen control in any Android app.
 */
data class UiElementSelector(
    val packageName: String = "",
    val viewId: String = "",
    val semanticLabel: String = "",
    val rawLabel: String = "",
    val className: String = "",
    val anchorNx: Float = 0.5f,
    val anchorNy: Float = 0.5f,
    val widthNorm: Float = 0.1f,
    val heightNorm: Float = 0.05f,
) {
    fun toJsonString(): String = buildString {
        append('{')
        append("\"pkg\":\"").append(escapeJson(packageName)).append("\",")
        append("\"viewId\":\"").append(escapeJson(viewId)).append("\",")
        append("\"sem\":\"").append(escapeJson(semanticLabel)).append("\",")
        append("\"raw\":\"").append(escapeJson(rawLabel)).append("\",")
        append("\"cls\":\"").append(escapeJson(className)).append("\",")
        append("\"nx\":").append("%.4f".format(java.util.Locale.US, anchorNx)).append(',')
        append("\"ny\":").append("%.4f".format(java.util.Locale.US, anchorNy)).append(',')
        append("\"wn\":").append("%.4f".format(java.util.Locale.US, widthNorm)).append(',')
        append("\"hn\":").append("%.4f".format(java.util.Locale.US, heightNorm))
        append('}')
    }

    fun friendlySummaryLabel(): String {
        val core = semanticLabel.ifBlank {
            rawLabel.ifBlank {
                viewId.substringAfterLast('/', "").substringAfterLast(':', "")
            }
        }.trim().take(10)
        return if (core.isNotBlank()) "点「$core」" else "点界面按钮"
    }

    companion object {
        private val JSON_STR_FIELD = Regex(""""([a-zA-Z0-9_]+)"\s*:\s*"((?:\\.|[^"\\])*)"""")
        private val JSON_NUM_FIELD = Regex(""""([a-zA-Z0-9_]+)"\s*:\s*(-?\d+(?:\.\d+)?)""")

        private fun escapeJson(s: String): String = buildString(s.length) {
            for (ch in s) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch.code >= 0x20) append(ch)
                }
            }
        }

        private fun unescapeJson(s: String): String = buildString(s.length) {
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    when (val n = s[i + 1]) {
                        '\\' -> append('\\')
                        '"' -> append('"')
                        'n' -> append('\n')
                        'r' -> append('\r')
                        't' -> append('\t')
                        else -> append(n)
                    }
                    i += 2
                } else {
                    append(c)
                    i += 1
                }
            }
        }

        fun fromJsonOrNull(raw: String): UiElementSelector? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
            return runCatching {
                val strMap = HashMap<String, String>()
                for (m in JSON_STR_FIELD.findAll(trimmed)) {
                    strMap[m.groupValues[1]] = unescapeJson(m.groupValues[2])
                }
                val numMap = HashMap<String, Float>()
                for (m in JSON_NUM_FIELD.findAll(trimmed)) {
                    m.groupValues[2].toFloatOrNull()?.let { numMap[m.groupValues[1]] = it }
                }
                if (strMap.isEmpty() && numMap.isEmpty()) return null
                UiElementSelector(
                    packageName = strMap["pkg"].orEmpty(),
                    viewId = strMap["viewId"].orEmpty(),
                    semanticLabel = strMap["sem"].orEmpty(),
                    rawLabel = strMap["raw"].orEmpty(),
                    className = strMap["cls"].orEmpty(),
                    anchorNx = (numMap["nx"] ?: 0.5f).coerceIn(0f, 1f),
                    anchorNy = (numMap["ny"] ?: 0.5f).coerceIn(0f, 1f),
                    widthNorm = (numMap["wn"] ?: 0.1f).coerceIn(0.005f, 1f),
                    heightNorm = (numMap["hn"] ?: 0.05f).coerceIn(0.005f, 1f),
                )
            }.getOrNull()
        }

        fun fromCandidate(box: UiBoxCandidate, screenW: Int, screenH: Int): UiElementSelector {
            val sw = screenW.coerceAtLeast(1).toFloat()
            val sh = screenH.coerceAtLeast(1).toFloat()
            return UiElementSelector(
                packageName = box.packageName,
                viewId = box.viewId,
                semanticLabel = box.semanticLabel,
                rawLabel = box.rawLabel.take(40),
                className = box.className,
                anchorNx = (box.centerX / sw).coerceIn(0.01f, 0.99f),
                anchorNy = (box.centerY / sh).coerceIn(0.01f, 0.99f),
                widthNorm = (box.width / sw).coerceIn(0.01f, 1f),
                heightNorm = (box.height / sh).coerceIn(0.01f, 1f),
            )
        }
    }
}

enum class NavDirection {
    UP, DOWN, LEFT, RIGHT
}

object AndroidUiElementEngine {

    private val STATE_PREFIX_REGEX = Regex(
        """^(?:(?:未选中|已选中|未点赞|已点赞|未收藏|已收藏|未关注|已关注|未开启|已开启|未勾选|已勾选|竖版视频|横版视频|selected|unselected|checked|unchecked)[，,:\s：·\-]+)+""",
        RegexOption.IGNORE_CASE,
    )

    private val ROLE_SUFFIX_REGEX = Regex(
        """(?:[，,\s·\-]*(?:按钮|图片按钮|图标|图片|标签页|标签|复选框|单选框|开关|未选中|已选中|双击激活|双击可激活|点按两次即可激活|button|image button|image|tab|selected|unselected))+$""",
        RegexOption.IGNORE_CASE,
    )

    private val TRAILING_COUNTER_REGEX = Regex(
        """^([\u4e00-\u9fa5A-Za-z]{1,16}?)\s*[:：\(（\[]?\s*(?:\d+(?:\.\d+)?\s*[万千亿wWkKmM\+]+|\d{1,8}\+?)\s*[\)）\]]?$"""
    )

    /**
     * Normalizes an accessibility text/contentDescription into a stable semantic control name by
     * stripping TalkBack state prefixes ("未点赞，"), role suffixes ("，按钮"), dynamic count badges
     * ("评论1.2万" -> "评论", "未读(12)" -> "未读"), and 0-count template duplications ("评论评论" -> "评论"),
     * while preserving real numeric/alphanumeric/reduplicated labels ("1080P", "第3集", "2", "看看").
     */
    fun extractSemanticLabel(raw: String?): String {
        val collapsed = raw.orEmpty()
            .replace('\n', ' ')
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (collapsed.isEmpty()) return ""
        val withoutRole = collapsed
            .replace(ROLE_SUFFIX_REGEX, "")
            .replace(STATE_PREFIX_REGEX, "")
            .replace(ROLE_SUFFIX_REGEX, "")
            .trim()
        val base = withoutRole.ifEmpty { collapsed }
        val stripped = TRAILING_COUNTER_REGEX.matchEntire(base)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: base
        // Collapse 2..4-char CJK template duplications like "评论评论" -> "评论", while keeping 2-char "看看"
        if (stripped.length in 4..8 && stripped.length % 2 == 0) {
            val half = stripped.length / 2
            val first = stripped.substring(0, half)
            if (first == stripped.substring(half) && first.all { it in '\u4e00'..'\u9fff' }) {
                return first
            }
        }
        return stripped.take(32)
    }

    fun intersectionOverUnion(a: UiBoxCandidate, b: UiBoxCandidate): Float {
        val ix0 = max(a.left, b.left)
        val iy0 = max(a.top, b.top)
        val ix1 = min(a.right, b.right)
        val iy1 = min(a.bottom, b.bottom)
        if (ix1 <= ix0 || iy1 <= iy0) return 0f
        val inter = (ix1 - ix0).toLong() * (iy1 - iy0).toLong()
        val union = a.area + b.area - inter
        if (union <= 0L) return 0f
        return inter.toFloat() / union.toFloat()
    }

    /**
     * Filters out full-screen backdrop containers and merges tightly-nested wrapper boxes (IoU > 0.84)
     * so D-pad box navigation never gets stuck stepping twice on the same visual card/button.
     */
    fun deduplicateInteractiveBoxes(
        rawBoxes: List<UiBoxCandidate>,
        screenW: Int,
        screenH: Int,
        minSizePx: Int,
    ): List<UiBoxCandidate> {
        val screenArea = screenW.coerceAtLeast(1).toLong() * screenH.coerceAtLeast(1).toLong()
        val valid = rawBoxes.filter { box ->
            box.clickable &&
                box.width >= minSizePx &&
                box.height >= minSizePx &&
                box.right > 4 &&
                box.bottom > 4 &&
                box.left < screenW - 4 &&
                box.top < screenH - 4 &&
                // Exclude full-screen tap-to-pause backdrops (> 78% of screen area or near-full width & height)
                box.area < (screenArea * 78L / 100L) &&
                !(box.width > screenW * 92 / 100 && box.height > screenH * 72 / 100)
        }

        val result = mutableListOf<UiBoxCandidate>()
        for (cand in valid) {
            val dupIdx = result.indexOfFirst { existing ->
                intersectionOverUnion(existing, cand) > 0.84f
            }
            if (dupIdx < 0) {
                result.add(cand)
            } else {
                val prev = result[dupIdx]
                // Keep the richer metadata (viewId + semanticLabel) and tighter inner bounds
                val mergedViewId = prev.viewId.ifBlank { cand.viewId }
                val mergedSem = prev.semanticLabel.ifBlank { cand.semanticLabel }
                val mergedRaw = prev.rawLabel.ifBlank { cand.rawLabel }
                val chosen = if (cand.semanticLabel.isNotBlank() && prev.semanticLabel.isBlank()) cand else prev
                result[dupIdx] = chosen.copy(
                    viewId = mergedViewId,
                    semanticLabel = mergedSem,
                    rawLabel = mergedRaw,
                )
            }
        }
        return result.sortedWith(compareBy<UiBoxCandidate>({ it.top / 24 }, { it.left }))
    }

    /**
     * Scores a live candidate control against a learned [UiElementSelector] across all universal signals:
     * viewId, semanticLabel (ignoring dynamic counts), className, size affinity, and spatial column/row affinity
     * (tolerant to vertical/horizontal layout shifts caused by dynamic banners or bottom bars!).
     */
    fun scoreUiElementCandidate(
        selector: UiElementSelector,
        cand: UiBoxCandidate,
        screenW: Int,
        screenH: Int,
    ): Float {
        if (!cand.clickable) return -999f
        var score = 0f

        val hasSelId = selector.viewId.isNotBlank()
        val hasSelSem = selector.semanticLabel.isNotBlank()

        if (hasSelId && cand.viewId == selector.viewId) {
            score += 62f
        } else if (hasSelId && cand.viewId.isNotBlank()) {
            val selTail = selector.viewId.substringAfterLast('/')
            val candTail = cand.viewId.substringAfterLast('/')
            if (selTail.isNotBlank() && selTail == candTail) {
                score += 48f
            }
        }

        if (hasSelSem) {
            val selSem = selector.semanticLabel.trim()
            val candSem = cand.semanticLabel.trim()
            val candRaw = cand.rawLabel.trim()
            when {
                candSem.equals(selSem, ignoreCase = true) -> score += 58f
                candSem.isNotBlank() && (
                    candSem.startsWith(selSem, ignoreCase = true) ||
                        selSem.startsWith(candSem, ignoreCase = true)
                    ) -> score += 40f
                candRaw.contains(selSem, ignoreCase = true) -> score += 28f
                candSem.isNotBlank() -> {
                    // Explicit semantic conflict (e.g. "收藏" vs "评论"): penalize heavily even if sharing a generic id!
                    score -= 52f
                }
            }
        }

        if (selector.className.isNotBlank() && cand.className == selector.className) {
            score += 10f
        }

        val sw = screenW.coerceAtLeast(1).toFloat()
        val sh = screenH.coerceAtLeast(1).toFloat()
        val cnx = cand.centerX / sw
        val cny = cand.centerY / sh
        val dx = abs(cnx - selector.anchorNx)
        val dy = abs(cny - selector.anchorNy)

        // Gentle Y penalty (14 pts full-screen) so vertical shifting of ±30% only costs ~4 pts,
        // while X column affinity (30 pts) keeps right-rail buttons distinct from left/center content!
        score -= (dx * 30f + dy * 14f)

        val cwNorm = cand.width / sw
        val chNorm = cand.height / sh
        val wRatio = max(cwNorm, selector.widthNorm) / max(0.005f, min(cwNorm, selector.widthNorm))
        val hRatio = max(chNorm, selector.heightNorm) / max(0.005f, min(chNorm, selector.heightNorm))
        if (wRatio <= 2.4f && hRatio <= 2.4f) {
            score += 10f
        } else if (wRatio > 4.5f || hRatio > 4.5f) {
            score -= 18f
        }

        // Pure unlabeled icon fallback: when neither viewId nor semanticLabel exists on the control,
        // match tightly by className + size + same column/region!
        if (!hasSelId && !hasSelSem && cand.viewId.isBlank() && cand.semanticLabel.isBlank()) {
            if (dx < 0.08f && dy < 0.22f && wRatio <= 1.8f && hRatio <= 1.8f) {
                score += 34f
            }
        }

        return score
    }

    fun findBestMatchingUiElement(
        selector: UiElementSelector,
        candidates: List<UiBoxCandidate>,
        screenW: Int,
        screenH: Int,
        minScore: Float = 24f,
    ): UiBoxCandidate? {
        var best: UiBoxCandidate? = null
        var bestScore = minScore
        for (c in candidates) {
            val s = scoreUiElementCandidate(selector, c, screenW, screenH)
            if (s > bestScore) {
                bestScore = s
                best = c
            }
        }
        return best
    }

    /**
     * Hit-tests a finger tap `(tapX, tapY)` during interactive Element Picker mode:
     * prefers the smallest interactive box containing `(tapX, tapY)` so tapping an icon inside a card
     * selects the icon rather than the outer card; falls back to nearest center within `maxSnapPx`.
     */
    fun pickBoxAtPoint(
        boxes: List<UiBoxCandidate>,
        tapX: Float,
        tapY: Float,
        maxSnapPx: Float,
    ): UiBoxCandidate? {
        val ix = tapX.toInt()
        val iy = tapY.toInt()
        val containing = boxes.filter { b ->
            ix in b.left..b.right && iy in b.top..b.bottom
        }
        if (containing.isNotEmpty()) {
            return containing.minByOrNull { it.area }
        }
        return boxes
            .map { b -> b to hypot((b.centerX - tapX).toDouble(), (b.centerY - tapY).toDouble()).toFloat() }
            .filter { it.second <= maxSnapPx }
            .minByOrNull { it.second }
            ?.first
    }

    /**
     * 2D TV-style spatial directional focus navigation across arbitrary Android UI boxes.
     * Prioritizes candidates sharing perpendicular projection overlap (same column for UP/DOWN,
     * same row for LEFT/RIGHT) before falling back to cone neighbors.
     */
    fun findNextBoxInDirection(
        current: UiBoxCandidate,
        candidates: List<UiBoxCandidate>,
        direction: NavDirection,
    ): UiBoxCandidate? {
        val cx = current.centerX
        val cy = current.centerY
        val minStep = 8f

        var best: UiBoxCandidate? = null
        var bestCost = Float.MAX_VALUE

        for (cand in candidates) {
            if (cand.id == current.id) continue
            if (intersectionOverUnion(current, cand) > 0.80f) continue

            val dx = cand.centerX - cx
            val dy = cand.centerY - cy

            val primaryDist: Float
            val crossCenterDist: Float
            val overlapPx: Int
            val crossEdgeGap: Float

            when (direction) {
                NavDirection.DOWN -> {
                    if (dy <= minStep) continue
                    // Reject siblings sitting on essentially the same horizontal row
                    val vOverlap = min(current.bottom, cand.bottom) - max(current.top, cand.top)
                    if (vOverlap > min(current.height, cand.height) * 0.55f) continue
                    primaryDist = max(1f, cand.top - current.bottom.toFloat()).let { gap ->
                        if (cand.top >= current.bottom - 6) gap else dy * 0.85f
                    }
                    crossCenterDist = abs(dx)
                    overlapPx = min(current.right, cand.right) - max(current.left, cand.left)
                    crossEdgeGap = if (overlapPx >= 0) 0f else (-overlapPx).toFloat()
                }
                NavDirection.UP -> {
                    if (dy >= -minStep) continue
                    val vOverlap = min(current.bottom, cand.bottom) - max(current.top, cand.top)
                    if (vOverlap > min(current.height, cand.height) * 0.55f) continue
                    primaryDist = max(1f, current.top - cand.bottom.toFloat()).let { gap ->
                        if (cand.bottom <= current.top + 6) gap else (-dy) * 0.85f
                    }
                    crossCenterDist = abs(dx)
                    overlapPx = min(current.right, cand.right) - max(current.left, cand.left)
                    crossEdgeGap = if (overlapPx >= 0) 0f else (-overlapPx).toFloat()
                }
                NavDirection.RIGHT -> {
                    if (dx <= minStep) continue
                    val hOverlap = min(current.right, cand.right) - max(current.left, cand.left)
                    if (hOverlap > min(current.width, cand.width) * 0.55f) continue
                    primaryDist = max(1f, cand.left - current.right.toFloat()).let { gap ->
                        if (cand.left >= current.right - 6) gap else dx * 0.85f
                    }
                    crossCenterDist = abs(dy)
                    overlapPx = min(current.bottom, cand.bottom) - max(current.top, cand.top)
                    crossEdgeGap = if (overlapPx >= 0) 0f else (-overlapPx).toFloat()
                }
                NavDirection.LEFT -> {
                    if (dx >= -minStep) continue
                    val hOverlap = min(current.right, cand.right) - max(current.left, cand.left)
                    if (hOverlap > min(current.width, cand.width) * 0.55f) continue
                    primaryDist = max(1f, current.left - cand.right.toFloat()).let { gap ->
                        if (cand.right <= current.left + 6) gap else (-dx) * 0.85f
                    }
                    crossCenterDist = abs(dy)
                    overlapPx = min(current.bottom, cand.bottom) - max(current.top, cand.top)
                    crossEdgeGap = if (overlapPx >= 0) 0f else (-overlapPx).toFloat()
                }
            }

            // If completely outside a wide directional cone when no projection overlap exists, skip
            if (overlapPx <= 0 && crossEdgeGap > max(primaryDist * 2.4f, 220f)) {
                continue
            }

            val cost = if (overlapPx > 0) {
                // Direct beam alignment (e.g. card directly below in the same grid column!)
                primaryDist + crossCenterDist * 0.32f
            } else {
                // Off-beam penalty so an aligned card slightly further down beats a diagonal card in another column
                primaryDist * 1.15f + crossEdgeGap * 2.4f + crossCenterDist * 0.75f + 90f
            }

            if (cost < bestCost) {
                bestCost = cost
                best = cand
            }
        }
        return best
    }

    /**
     * Picks the best initial focus box when Box Navigation Mode is turned on (or after an app switch):
     * prefers a substantial card/control near the upper-middle content area rather than tiny status icons.
     */
    fun pickInitialFocusBox(
        boxes: List<UiBoxCandidate>,
        screenW: Int,
        screenH: Int,
        preferredAnchor: Pair<Float, Float>? = null,
    ): UiBoxCandidate? {
        if (boxes.isEmpty()) return null
        if (preferredAnchor != null) {
            val (ax, ay) = preferredAnchor
            return boxes.minByOrNull { b ->
                hypot((b.centerX - ax).toDouble(), (b.centerY - ay).toDouble()).toFloat()
            }
        }
        val targetX = screenW * 0.35f
        val targetY = screenH * 0.32f
        return boxes.minByOrNull { b ->
            val dist = hypot((b.centerX - targetX).toDouble(), (b.centerY - targetY).toDouble()).toFloat()
            // Slight bonus for medium/large content cards (like video thumbnails / list items)
            val cardBonus = if (b.width > screenW * 0.25 && b.height > screenH * 0.06) -120f else 0f
            dist + cardBonus
        }
    }
}
