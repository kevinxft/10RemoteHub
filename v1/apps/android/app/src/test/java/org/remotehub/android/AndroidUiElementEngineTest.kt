package org.remotehub.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.remotehub.android.core.AndroidUiElementEngine
import org.remotehub.android.core.NavDirection
import org.remotehub.android.core.UiBoxCandidate
import org.remotehub.android.core.UiElementSelector

class AndroidUiElementEngineTest {

    @Test
    fun extractSemanticLabelStripsTalkBackRolesAndDynamicCountsSafely() {
        assertEquals("评论", AndroidUiElementEngine.extractSemanticLabel("评论1.2万，按钮"))
        assertEquals("评论", AndroidUiElementEngine.extractSemanticLabel("评论 358, button"))
        assertEquals("评论", AndroidUiElementEngine.extractSemanticLabel("评论评论，按钮"))
        assertEquals("喜欢", AndroidUiElementEngine.extractSemanticLabel("喜欢999+，未选中，按钮"))
        assertEquals("喜欢", AndroidUiElementEngine.extractSemanticLabel("未点赞，喜欢60，按钮"))
        assertEquals("喜欢", AndroidUiElementEngine.extractSemanticLabel("已点赞，喜欢61，按钮"))
        assertEquals("全球首发！也是第一个", AndroidUiElementEngine.extractSemanticLabel("竖版视频,全球首发！也是第一个"))
        assertEquals("未读消息", AndroidUiElementEngine.extractSemanticLabel("未读消息(12)"))
        assertEquals("收藏", AndroidUiElementEngine.extractSemanticLabel("收藏 4.5w"))
        // Preserves real alphanumeric/ordinal/2-char reduplicated labels
        assertEquals("1080P", AndroidUiElementEngine.extractSemanticLabel("1080P"))
        assertEquals("第3集", AndroidUiElementEngine.extractSemanticLabel("第3集"))
        assertEquals("2", AndroidUiElementEngine.extractSemanticLabel("2"))
        assertEquals("看看", AndroidUiElementEngine.extractSemanticLabel("看看"))
    }

    @Test
    fun dynamicElementMatcherTracksVerticallyShiftedButtonAndRejectsSiblingControls() {
        val screenW = 1200
        val screenH = 2670

        // Captured when comment icon sat at Y = 1480 with count "852"
        val capturedComment = UiBoxCandidate(
            id = 1,
            packageName = "com.example.video",
            viewId = "com.example.video:id/action_btn",
            className = "android.widget.FrameLayout",
            rawLabel = "评论852，按钮",
            semanticLabel = AndroidUiElementEngine.extractSemanticLabel("评论852，按钮"),
            left = 1040,
            top = 1420,
            right = 1160,
            bottom = 1540,
            clickable = true,
        )
        val selector = UiElementSelector.fromCandidate(capturedComment, screenW, screenH)
        val roundTrip = UiElementSelector.fromJsonOrNull(selector.toJsonString())
        assertNotNull(roundTrip)
        assertEquals("点「评论」", roundTrip!!.friendlySummaryLabel())

        // Next video has a bottom bar pushing the right-rail icons UP by 360px, and count changed to "3.6万"!
        // Note: all right-rail buttons even share the same generic viewId `action_btn`!
        val liveBoxes = listOf(
            UiBoxCandidate(
                id = 10,
                packageName = "com.example.video",
                viewId = "com.example.video:id/action_btn",
                className = "android.widget.FrameLayout",
                rawLabel = "喜欢12.8万，按钮",
                semanticLabel = "喜欢",
                left = 1040,
                top = 860,
                right = 1160,
                bottom = 980,
                clickable = true,
            ),
            UiBoxCandidate(
                id = 11,
                packageName = "com.example.video",
                viewId = "com.example.video:id/action_btn",
                className = "android.widget.FrameLayout",
                rawLabel = "评论3.6万，按钮",
                semanticLabel = "评论",
                left = 1040,
                top = 1060,
                right = 1160,
                bottom = 1180,
                clickable = true,
            ),
            UiBoxCandidate(
                id = 12,
                packageName = "com.example.video",
                viewId = "com.example.video:id/action_btn",
                className = "android.widget.FrameLayout",
                rawLabel = "收藏4102，按钮",
                semanticLabel = "收藏",
                left = 1040,
                top = 1420, // sits at the EXACT old Y coordinate where 评论 used to be!
                right = 1160,
                bottom = 1540,
                clickable = true,
            ),
        )

        val matched = AndroidUiElementEngine.findBestMatchingUiElement(roundTrip, liveBoxes, screenW, screenH)
        assertNotNull(matched)
        assertEquals(
            "Must follow the shifted '评论' control (id=11) instead of clicking '收藏' (id=12) at the old Y!",
            11,
            matched!!.id,
        )
    }

    @Test
    fun twoColumnGridSpatialBoxNavigationStepsCleanlyAcrossCards() {
        // Simulates a typical 2-column video card feed (top-left, top-right, bottom-left, bottom-right)
        val topLeft = UiBoxCandidate(1, "app", "card", "View", "视频A", "视频A", 24, 320, 588, 920, true)
        val topRight = UiBoxCandidate(2, "app", "card", "View", "视频B", "视频B", 612, 320, 1176, 920, true)
        val bottomLeft = UiBoxCandidate(3, "app", "card", "View", "视频C", "视频C", 24, 948, 588, 1548, true)
        val bottomRight = UiBoxCandidate(4, "app", "card", "View", "视频D", "视频D", 612, 948, 1176, 1548, true)
        val all = listOf(topLeft, topRight, bottomLeft, bottomRight)

        assertEquals(2, AndroidUiElementEngine.findNextBoxInDirection(topLeft, all, NavDirection.RIGHT)?.id)
        assertEquals(3, AndroidUiElementEngine.findNextBoxInDirection(topLeft, all, NavDirection.DOWN)?.id)
        assertEquals(4, AndroidUiElementEngine.findNextBoxInDirection(topRight, all, NavDirection.DOWN)?.id)
        assertEquals(3, AndroidUiElementEngine.findNextBoxInDirection(bottomRight, all, NavDirection.LEFT)?.id)
        assertEquals(1, AndroidUiElementEngine.findNextBoxInDirection(bottomLeft, all, NavDirection.UP)?.id)
    }

    @Test
    fun deduplicateInteractiveBoxesFiltersFullScreenBackdropAndMergesTightWrappers() {
        val raw = listOf(
            // Full-screen video player surface (should be excluded from box-nav)
            UiBoxCandidate(1, "app", "surface", "FrameLayout", "", "", 0, 0, 1200, 2670, true),
            // Outer clickable wrapper without text + inner clickable wrapper with label at identical rect
            UiBoxCandidate(2, "app", "app:id/btn_wrap", "FrameLayout", "", "", 1020, 1200, 1160, 1340, true),
            UiBoxCandidate(3, "app", "", "ImageView", "评论", "评论", 1024, 1204, 1156, 1336, true),
        )
        val dedup = AndroidUiElementEngine.deduplicateInteractiveBoxes(raw, 1200, 2670, 36)
        assertEquals(1, dedup.size)
        assertEquals("评论", dedup[0].semanticLabel)
        assertEquals("app:id/btn_wrap", dedup[0].viewId)
    }
}
