package org.remotehub.android.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.remotehub.android.core.AndroidActionSpec
import org.remotehub.android.core.AndroidAppLayer
import org.remotehub.android.core.AndroidGestureSlot
import org.remotehub.android.core.AndroidKeyAction
import org.remotehub.android.core.AndroidKeyBinding
import org.remotehub.android.core.AndroidKeyCatalog
import org.remotehub.android.core.AndroidLayerOverride
import org.remotehub.android.core.AndroidMacroStep
import org.remotehub.android.core.InstalledAppInfo
import kotlin.math.roundToInt

/**
 * Interactive 4-corner photo cropper so users can frame just the remote body
 * (removing table background and enlarging every button 2–3x for pinpoint tapping).
 */
@Composable
internal fun PhotoCropOverlayScreen(
    bitmap: Bitmap,
    onCancel: () -> Unit,
    onConfirmCrop: (left: Float, top: Float, right: Float, bottom: Float) -> Unit,
) {
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    val density = LocalDensity.current

    var left by remember { mutableFloatStateOf(0.20f) }
    var top by remember { mutableFloatStateOf(0.10f) }
    var right by remember { mutableFloatStateOf(0.80f) }
    var bottom by remember { mutableFloatStateOf(0.90f) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0F1115))
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton(onClick = onCancel) {
                Text("取消", color = Color.White.copy(alpha = 0.85f), fontSize = 15.sp)
            }
            Text("框出遥控器本体", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            TextButton(onClick = { onConfirmCrop(left, top, right, bottom) }) {
                Text("完成", color = Color(0xFF38BDF8), fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }

        Text(
            text = "拖动四个蓝色圆角框紧遥控器，裁掉桌面后按钮大一倍、更好点准",
            fontSize = 12.sp,
            color = Color.White.copy(alpha = 0.72f),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            val containerW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val containerH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
            val imgAspect = bitmap.width.toFloat() / bitmap.height.toFloat().coerceAtLeast(1f)
            val boxAspect = containerW / containerH
            val fittedW: Float
            val fittedH: Float
            if (imgAspect > boxAspect) {
                fittedW = containerW
                fittedH = containerW / imgAspect
            } else {
                fittedH = containerH
                fittedW = containerH * imgAspect
            }

            val cornerHitPx = with(density) { 40.dp.toPx() }
            Box(
                modifier = Modifier
                    .size(width = with(density) { fittedW.toDp() }, height = with(density) { fittedH.toDp() })
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFFE8EBF0))
                    .pointerInput(fittedW, fittedH) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            val h = size.height.toFloat().coerceAtLeast(1f)
                            val corners = listOf(
                                0 to Offset(left * w, top * h),
                                1 to Offset(right * w, top * h),
                                2 to Offset(left * w, bottom * h),
                                3 to Offset(right * w, bottom * h),
                            )
                            val activeCorner = corners
                                .minByOrNull { (_, p) -> kotlin.math.hypot(p.x - down.position.x, p.y - down.position.y) }
                                ?.takeIf { (_, p) -> kotlin.math.hypot(p.x - down.position.x, p.y - down.position.y) <= cornerHitPx }
                                ?.first ?: return@awaitEachGesture
                            down.consume()
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!ch.pressed) {
                                    ch.consume()
                                    break
                                }
                                val nx = (ch.position.x / w).coerceIn(0f, 1f)
                                val ny = (ch.position.y / h).coerceIn(0f, 1f)
                                when (activeCorner) {
                                    0 -> { left = nx.coerceAtMost(right - 0.14f); top = ny.coerceAtMost(bottom - 0.14f) }
                                    1 -> { right = nx.coerceAtLeast(left + 0.14f); top = ny.coerceAtMost(bottom - 0.14f) }
                                    2 -> { left = nx.coerceAtMost(right - 0.14f); bottom = ny.coerceAtLeast(top + 0.14f) }
                                    3 -> { right = nx.coerceAtLeast(left + 0.14f); bottom = ny.coerceAtLeast(top + 0.14f) }
                                }
                                ch.consume()
                            }
                        }
                    },
            ) {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = "待裁剪照片",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize(),
                )

                // Dark scrim outside crop box + crisp frame + 4 corner dots drawn right on canvas
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val lx = left * size.width
                    val ty = top * size.height
                    val rx = right * size.width
                    val by = bottom * size.height
                    val scrim = Color.Black.copy(alpha = 0.56f)
                    drawRect(scrim, Offset(0f, 0f), Size(size.width, ty))
                    drawRect(scrim, Offset(0f, by), Size(size.width, size.height - by))
                    drawRect(scrim, Offset(0f, ty), Size(lx, by - ty))
                    drawRect(scrim, Offset(rx, ty), Size(size.width - rx, by - ty))
                    drawRect(
                        color = Color(0xFF0A84FF),
                        topLeft = Offset(lx, ty),
                        size = Size(rx - lx, by - ty),
                        style = Stroke(width = 2.5.dp.toPx()),
                    )
                    listOf(Offset(lx, ty), Offset(rx, ty), Offset(lx, by), Offset(rx, by)).forEach { pt ->
                        drawCircle(color = Color(0xFF0A84FF), radius = 10.dp.toPx(), center = pt)
                        drawCircle(color = Color.White, radius = 6.dp.toPx(), center = pt)
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = {
                    left = 0f; top = 0f; right = 1f; bottom = 1f
                },
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                modifier = Modifier.weight(1f).height(48.dp),
            ) {
                Text("用原图", color = Color.White)
            }
            Button(
                onClick = { onConfirmCrop(left, top, right, bottom) },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0A84FF)),
                modifier = Modifier.weight(1.5f).height(48.dp),
            ) {
                Text("确认裁剪", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}


/**
 * Searchable sheet listing real installed apps on the user's Android phone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InstalledAppPickerSheet(
    title: String,
    apps: List<InstalledAppInfo>,
    onDismiss: () -> Unit,
    onSelectApp: (InstalledAppInfo) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    val filtered = remember(apps, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) apps
        else apps.filter { it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.White,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color(0xFF111827))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索应用名称，如 抖音、小红书、微信…", fontSize = 14.sp) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color(0xFF0A84FF),
                    unfocusedBorderColor = Color(0xFFE5E7EB),
                ),
            )
            if (filtered.isEmpty()) {
                Text(
                    text = if (apps.isEmpty()) "正在读取已安装应用列表…" else "没有找到匹配的应用",
                    fontSize = 13.sp,
                    color = Color(0xFF5B606A),
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                ) {
                    items(filtered, key = { it.packageName }) { app ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectApp(app) }
                                .padding(vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Text(
                                    text = app.label,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFF111827),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = app.packageName,
                                    fontSize = 11.sp,
                                    color = Color(0xFF5B606A),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text("选择 ›", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF0A84FF))
                        }
                        HorizontalDivider(color = Color(0xFFE5E7EB), thickness = 0.6.dp)
                    }
                }
            }
        }
    }
}

/**
 * Full 3-gesture (单击 / 双击 / 长按) action editor supporting Global Default OR App Layer overrides,
 * installed-app picker, system file picker, custom tap point, text+Enter, voice key, and macro chains!
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun GestureActionPickerSheet(
    binding: AndroidKeyBinding,
    editingLayer: AndroidAppLayer?,
    installedApps: List<InstalledAppInfo>,
    pickedFileResult: Pair<String, String>?,
    onConsumePickedFile: () -> Unit,
    onRequestPickFile: () -> Unit,
    onStartScreenPointPicker: (
        initialNx: Float,
        initialNy: Float,
        jumpPackage: String?,
        jumpHome: Boolean,
        onPicked: (Float, Float) -> Unit,
        onCancel: () -> Unit,
    ) -> Boolean,
    onStartUiElementPicker: (
        jumpPackage: String?,
        jumpHome: Boolean,
        onPicked: (org.remotehub.android.core.UiElementSelector) -> Unit,
        onCancel: () -> Unit,
    ) -> Boolean,
    onDismiss: () -> Unit,
    onSaveGlobal: (AndroidKeyBinding) -> Unit,
    onSaveLayerOverride: (layerId: String, single: AndroidActionSpec?, doubleTap: AndroidActionSpec?, longPress: AndroidActionSpec?) -> Unit,
    onDeleteBinding: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var activeSlot by remember(binding.id) { mutableStateOf(AndroidGestureSlot.SINGLE) }
    var keyName by remember(binding.id) { mutableStateOf(binding.keyName) }

    val existingOverride = editingLayer?.overrides?.get(binding.id)
    var singleSpec by remember(binding.id, editingLayer?.id) {
        mutableStateOf(existingOverride?.single ?: if (editingLayer == null) binding.single else AndroidActionSpec())
    }
    var doubleSpec by remember(binding.id, editingLayer?.id) {
        mutableStateOf(existingOverride?.doubleTap ?: if (editingLayer == null) binding.doubleTap else AndroidActionSpec())
    }
    var longSpec by remember(binding.id, editingLayer?.id) {
        mutableStateOf(existingOverride?.longPress ?: if (editingLayer == null) binding.longPress else AndroidActionSpec())
    }

    var showAppPicker by remember { mutableStateOf(false) }
    var showRenameField by remember { mutableStateOf(false) }
    var pickingPointActive by remember { mutableStateOf(false) }
    var testKeyboardText by remember { mutableStateOf("") }
    var pickerNotice by remember { mutableStateOf("") }
    val testInputFocus = remember { FocusRequester() }
    val scrollState = rememberScrollState()
    val coroutineScope = rememberCoroutineScope()

    val isHoldExclusive = singleSpec.action == AndroidKeyAction.HOLD_POINT
    LaunchedEffect(isHoldExclusive) {
        if (isHoldExclusive && activeSlot != AndroidGestureSlot.SINGLE) {
            activeSlot = AndroidGestureSlot.SINGLE
        }
    }

    LaunchedEffect(pickingPointActive) {
        if (pickingPointActive) {
            runCatching { testInputFocus.requestFocus() }
        }
    }

    fun currentSpec(): AndroidActionSpec = if (isHoldExclusive) {
        singleSpec
    } else when (activeSlot) {
        AndroidGestureSlot.SINGLE -> singleSpec
        AndroidGestureSlot.DOUBLE -> doubleSpec
        AndroidGestureSlot.LONG_PRESS -> longSpec
    }

    fun updateCurrentSpec(next: AndroidActionSpec) {
        if (next.action == AndroidKeyAction.HOLD_POINT) {
            activeSlot = AndroidGestureSlot.SINGLE
            singleSpec = next
            doubleSpec = AndroidActionSpec()
            longSpec = AndroidActionSpec()
            return
        }
        when (activeSlot) {
            AndroidGestureSlot.SINGLE -> singleSpec = next
            AndroidGestureSlot.DOUBLE -> doubleSpec = next
            AndroidGestureSlot.LONG_PRESS -> longSpec = next
        }
    }

    fun buildAssignedSummary(): String {
        if (isHoldExclusive) {
            val modeTag = if (singleSpec.sendEnter) "点按开关" else "按住说话"
            return "$modeTag · ${singleSpec.summaryText()}"
        }
        val parts = mutableListOf<String>()
        if (singleSpec.action == AndroidKeyAction.PASSTHROUGH) {
            parts.add("单击：放行原键")
        } else if (singleSpec.isAssigned) {
            parts.add("单击：${singleSpec.summaryText()}")
        }
        if (doubleSpec.isAssigned) parts.add("双击：${doubleSpec.summaryText()}")
        if (longSpec.isAssigned) parts.add("长按：${longSpec.summaryText()}")
        return if (parts.isEmpty()) "仅拦截原键（未设动作）" else parts.joinToString(" · ")
    }

    // Consume file picker result cleanly when user returns from Android SAF file chooser
    if (pickedFileResult != null) {
        val (uriStr, displayName) = pickedFileResult
        updateCurrentSpec(
            AndroidActionSpec(
                action = AndroidKeyAction.OPEN_FILE,
                param = uriStr,
                paramLabel = displayName,
            )
        )
        onConsumePickedFile()
    }

    val spec = currentSpec()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.White,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .imePadding(),
        ) {
            /* ── PINNED TOP HEADER: Key name + Gesture tabs (or Hold-Exclusive badge) ── */
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = keyName.ifBlank { binding.keyName },
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF111827),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (editingLayer != null) {
                                "「${editingLayer.appName}」专属层（不设则沿用全局）"
                            } else {
                                val codeHint = if (binding.scanCode > 0) "扫描码 ${binding.scanCode}" else binding.trigger
                                "全局默认 · $codeHint"
                            },
                            fontSize = 12.sp,
                            color = if (editingLayer != null) Color(0xFF0A84FF) else Color(0xFF5B606A),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (editingLayer == null) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (showRenameField) Color(0xFFEBF4FF) else Color(0xFFF3F4F6),
                                modifier = Modifier.clickable { showRenameField = !showRenameField },
                            ) {
                                Text(
                                    text = if (showRenameField) "完成" else "改名",
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (showRenameField) Color(0xFF0A84FF) else Color(0xFF374151),
                                )
                            }
                            TextButton(
                                onClick = onDeleteBinding,
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text("删除", color = Color(0xFFDC2626), fontSize = 13.sp)
                            }
                        }
                    }
                }

                if (editingLayer == null && showRenameField) {
                    OutlinedTextField(
                        value = keyName,
                        onValueChange = { keyName = it },
                        placeholder = { Text("输入自定义按键名") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color(0xFF0A84FF),
                            unfocusedBorderColor = Color(0xFFE5E7EB),
                        ),
                    )
                }

                if (isHoldExclusive) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFFEBF4FF),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF0A84FF)),
                            )
                            Text(
                                text = if (singleSpec.sendEnter) {
                                    "整键独占（点按开关）：按一下开始按住，再按一下松手结束"
                                } else {
                                    "整键独占（按住说话）：按住不放说话，松手自动结束（不与单击/双击混用）"
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color(0xFF0A84FF),
                                lineHeight = 16.sp,
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFFF3F4F6))
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        AndroidGestureSlot.entries.forEach { slot ->
                            val selected = activeSlot == slot
                            val hasAction = when (slot) {
                                AndroidGestureSlot.SINGLE -> singleSpec.isAssigned
                                AndroidGestureSlot.DOUBLE -> doubleSpec.isAssigned
                                AndroidGestureSlot.LONG_PRESS -> longSpec.isAssigned
                            }
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (selected) Color.White else Color.Transparent)
                                    .clickable { activeSlot = slot }
                                    .padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = slot.label,
                                    fontSize = 14.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) Color(0xFF111827) else Color(0xFF5B606A),
                                )
                                if (hasAction) {
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFF0A84FF)),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = Color(0xFFE5E7EB), thickness = 0.75.dp)

            /* ── SCROLLABLE MIDDLE: Active Action Settings + Categorized Action Picker ── */
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                when (spec.action) {
                    AndroidKeyAction.HUD_TOGGLE -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFFEBF4FF),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    "按键速查浮层（HUD）",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF0A84FF),
                                )
                                Text(
                                    "• 在任意 App（抖音、微信读书、微信、桌面）按下此键，屏幕上浮出当前生效的按键清单\n" +
                                        "• 在专属层 App 里会分「当前应用专属按键 + 全局通用按键」两栏展示\n" +
                                        "• 按「返回键」或再按一次此键立即关闭",
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                    color = Color(0xFF1F2937),
                                )
                            }
                        }
                    }

                    AndroidKeyAction.NINE_KEY_TOGGLE -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFFEBF4FF),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    "九键拼音输入法（无需切换系统键盘）",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF0A84FF),
                                )
                                Text(
                                    "• 按一下此键：自动收起手机自带软键盘，只显示精简九键拼音浮条（绝不叠两层键盘）\n" +
                                        "• 数字键 2–9 拼拼音，1 快速切换下一个候选词\n" +
                                        "• # 键切换「拼音 / ABC / 123」，* 键选标点符号\n" +
                                        "• 方向左/右选词、上/下翻页，确定键直接上屏到当前输入框\n" +
                                        "• 返回键有字时退格、无字时退出，并立刻恢复手机原本键盘",
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                    color = Color(0xFF1F2937),
                                )
                            }
                        }
                    }

                    AndroidKeyAction.BOX_NAV_TOGGLE -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFFEBF4FF),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    "框选导航模式（像电视盒子一样逛手机应用）",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF0A84FF),
                                )
                                Text(
                                    "• 按一下此键：自动识别当前屏幕上所有可点的视频卡片、列表和按钮并套上蓝框\n" +
                                        "• 方向上/下/左/右：在各个卡片框之间一格一格跳（跳到底部继续按下自动翻页）\n" +
                                        "• 确定键：直接点开当前蓝框选中的卡片或按钮\n" +
                                        "• 返回键或再按此键：立即退出框选模式",
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                    color = Color(0xFF1F2937),
                                )
                            }
                        }
                    }

                    AndroidKeyAction.CLICK_UI_ELEMENT -> {
                        val existingSelector = org.remotehub.android.core.UiElementSelector.fromJsonOrNull(spec.param)

                        fun launchElementPicker(jumpPkg: String?, jumpHome: Boolean) {
                            val started = onStartUiElementPicker(
                                jumpPkg,
                                jumpHome,
                                { selector ->
                                    val niceLabel = selector.friendlySummaryLabel()
                                    updateCurrentSpec(
                                        spec.copy(
                                            param = selector.toJsonString(),
                                            paramLabel = niceLabel,
                                        )
                                    )
                                    pickerNotice = "已精准采集控件「$niceLabel」（位置上下变化也能自动追踪），点右下角「保存」生效！"
                                },
                                {},
                            )
                            if (!started) {
                                pickerNotice = "请先在「设置」里开启无障碍服务，才能弹出跨软件控件框选浮窗。"
                            } else {
                                pickerNotice = ""
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFFF8FAFC),
                            border = BorderStroke(1.dp, Color(0xFFE5E7EB)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "通用控件采集：进入任意软件把当前屏所有按钮框出来，点一下目标蓝框即可记住控件特征；即使界面排版上下浮动也能自动追着点准。",
                                    fontSize = 12.sp,
                                    lineHeight = 17.5.sp,
                                    color = Color(0xFF334155),
                                )

                                if (existingSelector != null) {
                                    Surface(
                                        shape = RoundedCornerShape(9.dp),
                                        color = Color(0xFFECFDF5),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            text = buildString {
                                                append("当前已绑定：${spec.paramLabel.ifBlank { existingSelector.friendlySummaryLabel() }}")
                                                if (existingSelector.semanticLabel.isNotBlank()) {
                                                    append("（特征词：${existingSelector.semanticLabel}）")
                                                }
                                            },
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color(0xFF047857),
                                        )
                                    }
                                }

                                Button(
                                    onClick = {
                                        if (editingLayer != null) {
                                            launchElementPicker(jumpPkg = editingLayer.packageName, jumpHome = false)
                                        } else {
                                            launchElementPicker(jumpPkg = null, jumpHome = true)
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0A84FF)),
                                    modifier = Modifier.fillMaxWidth().height(44.dp),
                                ) {
                                    Text(
                                        text = if (editingLayer != null) {
                                            "去「${editingLayer.appName}」里框选采集按钮（推荐）"
                                        } else {
                                            "切去目标软件里框选采集按钮（推荐）"
                                        },
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }

                                if (editingLayer != null) {
                                    OutlinedButton(
                                        onClick = { launchElementPicker(jumpPkg = null, jumpHome = true) },
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth().height(38.dp),
                                    ) {
                                        Text("去桌面或其他软件采集", fontSize = 12.sp, color = Color(0xFF1F2937))
                                    }
                                }

                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("或直接填写按钮名称（如：评论、收藏、全屏、发送）", fontSize = 12.sp, color = Color(0xFF5B606A))
                                    OutlinedTextField(
                                        value = existingSelector?.semanticLabel.orEmpty(),
                                        onValueChange = { kw ->
                                            val clean = kw.trim()
                                            val updatedSel = (existingSelector ?: org.remotehub.android.core.UiElementSelector(
                                                packageName = editingLayer?.packageName.orEmpty(),
                                                anchorNx = 0.88f,
                                                anchorNy = 0.58f,
                                            )).copy(
                                                semanticLabel = clean,
                                                rawLabel = clean,
                                            )
                                            updateCurrentSpec(
                                                spec.copy(
                                                    param = updatedSel.toJsonString(),
                                                    paramLabel = if (clean.isNotBlank()) "点「$clean」" else "点界面按钮",
                                                )
                                            )
                                        },
                                        placeholder = { Text("例如：评论", fontSize = 13.sp) },
                                        singleLine = true,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedContainerColor = Color.White,
                                            unfocusedContainerColor = Color.White,
                                        ),
                                    )
                                }

                                if (pickerNotice.isNotBlank()) {
                                    Text(
                                        text = pickerNotice,
                                        fontSize = 12.sp,
                                        color = if (pickerNotice.startsWith("已精准")) Color(0xFF15803D) else Color(0xFFB45309),
                                    )
                                }
                            }
                        }
                    }

                    AndroidKeyAction.CURSOR_TOGGLE -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFFEBF4FF),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    "怎么用虚拟鼠标（比如点抖音评论区）",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF0A84FF),
                                )
                                Text(
                                    "• 按一下这个键：屏幕上出现鼠标箭头\n" +
                                        "• 方向键：移动鼠标（按住自动加速）\n" +
                                        "• 确定键：点击鼠标指到的地方（如评论按钮、输入框）\n" +
                                        "• 返回键或再按此键：退出鼠标模式\n" +
                                        "• 鼠标模式下，你设好的「豆包语音键」照常能直接按住说话！",
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                    color = Color(0xFF1F2937),
                                )
                            }
                        }
                    }

                    AndroidKeyAction.LAUNCH_APP -> {
                        OutlinedButton(
                            onClick = { showAppPicker = true },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, Color(0xFF0A84FF)),
                            modifier = Modifier.fillMaxWidth().height(46.dp),
                        ) {
                            Text(
                                text = if (spec.param.isNotBlank()) {
                                    "已选：${spec.paramLabel.ifBlank { spec.param }}（点此更换）"
                                } else {
                                    "从手机已安装应用中选择 ›"
                                },
                                color = Color(0xFF0A84FF),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    AndroidKeyAction.OPEN_FILE -> {
                        OutlinedButton(
                            onClick = onRequestPickFile,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, Color(0xFF0A84FF)),
                            modifier = Modifier.fillMaxWidth().height(46.dp),
                        ) {
                            Text(
                                text = if (spec.param.isNotBlank()) {
                                    "已选文件：${spec.paramLabel.ifBlank { "本地文件" }}（点此更换）"
                                } else {
                                    "从手机里选择要打开的文件 ›"
                                },
                                color = Color(0xFF0A84FF),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    AndroidKeyAction.OPEN_URL -> {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("网页地址", fontSize = 12.sp, color = Color(0xFF5B606A))
                            OutlinedTextField(
                                value = spec.param,
                                onValueChange = { updateCurrentSpec(spec.copy(param = it, paramLabel = it)) },
                                placeholder = { Text("https://example.com") },
                                singleLine = true,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    AndroidKeyAction.TYPE_TEXT -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("要输入的固定文字", fontSize = 12.sp, color = Color(0xFF5B606A))
                            OutlinedTextField(
                                value = spec.param,
                                onValueChange = { updateCurrentSpec(spec.copy(param = it)) },
                                placeholder = { Text("例如：收到，马上看") },
                                singleLine = true,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text("输入后自动回车 / 发送", fontSize = 14.sp, color = Color(0xFF111827))
                                Switch(
                                    checked = spec.sendEnter,
                                    onCheckedChange = { updateCurrentSpec(spec.copy(sendEnter = it)) },
                                    colors = SwitchDefaults.colors(checkedTrackColor = Color(0xFF0A84FF)),
                                )
                            }
                        }
                    }

                    AndroidKeyAction.TAP_POINT, AndroidKeyAction.HOLD_POINT -> {
                        val isHold = spec.action == AndroidKeyAction.HOLD_POINT
                        val parts = spec.param.split(",")
                        val curX = parts.getOrNull(0)?.trim()?.ifBlank { "0.50" } ?: "0.50"
                        val curY = parts.getOrNull(1)?.trim()?.ifBlank { if (isHold) "0.93" else "0.50" } ?: if (isHold) "0.93" else "0.50"
                        val curXf = curX.toFloatOrNull() ?: 0.50f
                        val curYf = curY.toFloatOrNull() ?: if (isHold) 0.93f else 0.50f

                        fun launchPicker(jumpPkg: String?, jumpHome: Boolean, inPageKeyboard: Boolean) {
                            val startX = if (curX == "0.50" && curY == "0.93") 0.50f else curXf
                            val startY = if (curX == "0.50" && curY == "0.93") 0.55f else curYf
                            val started = onStartScreenPointPicker(
                                startX,
                                startY,
                                jumpPkg,
                                jumpHome,
                                { nx, ny ->
                                    val coord = "${"%.3f".format(nx)},${"%.3f".format(ny)}"
                                    val defaultLabel = if (isHold) "按住点位" else "自定义点位"
                                    val keptLabel = spec.paramLabel.takeIf {
                                        it.isNotBlank() && it != "已选定点" && it != "已对准位置"
                                    } ?: defaultLabel
                                    updateCurrentSpec(
                                        spec.copy(
                                            param = coord,
                                            paramLabel = keptLabel,
                                        )
                                    )
                                    pickingPointActive = false
                                    pickerNotice = "已精准学到屏幕位置 ($coord)，点右下角「保存」即可生效！"
                                },
                                {
                                    pickingPointActive = false
                                },
                            )
                            if (started) {
                                pickingPointActive = inPageKeyboard
                                pickerNotice = ""
                            } else {
                                pickerNotice = "请先在「设置」里开启无障碍服务，才能弹出跨软件取点浮窗。"
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFFF8FAFC),
                            border = BorderStroke(1.dp, Color(0xFFE5E7EB)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "使用方法：点下方蓝按钮跳进目标软件 → 先正常翻到你要点的界面 → 点顶部浮窗「点此取点」→ 直接点一下那个图标（如抖音评论按钮）就自动录好跳回来了！",
                                    fontSize = 12.sp,
                                    lineHeight = 17.5.sp,
                                    color = Color(0xFF334155),
                                )

                                Button(
                                    onClick = {
                                        if (editingLayer != null) {
                                            launchPicker(jumpPkg = editingLayer.packageName, jumpHome = false, inPageKeyboard = false)
                                        } else {
                                            launchPicker(jumpPkg = null, jumpHome = true, inPageKeyboard = false)
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0A84FF)),
                                    modifier = Modifier.fillMaxWidth().height(44.dp),
                                ) {
                                    Text(
                                        text = if (editingLayer != null) {
                                            "去「${editingLayer.appName}」里实景学位置（推荐）"
                                        } else {
                                            "切去别的软件里实景学位置（推荐）"
                                        },
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (editingLayer != null) {
                                        OutlinedButton(
                                            onClick = { launchPicker(jumpPkg = null, jumpHome = true, inPageKeyboard = false) },
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier.weight(1f).height(40.dp),
                                        ) {
                                            Text("去桌面/其他软件", fontSize = 12.sp, color = Color(0xFF1F2937))
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = { launchPicker(jumpPkg = null, jumpHome = false, inPageKeyboard = true) },
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.weight(1f).height(40.dp),
                                    ) {
                                        Text(
                                            text = if (isHold) "在本页弹键盘取语音键" else "在本页弹键盘取点",
                                            fontSize = 12.sp,
                                            color = Color(0xFF1F2937),
                                        )
                                    }
                                }

                                if (pickingPointActive) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(Color(0xFFEBF4FF))
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = "点下方测试框弹开你的键盘，把浮在上面的蓝色准星拖到空格/目标键正中，点顶部「确定」即可。",
                                            fontSize = 12.sp,
                                            color = Color(0xFF0A84FF),
                                            lineHeight = 17.sp,
                                        )
                                        OutlinedTextField(
                                            value = testKeyboardText,
                                            onValueChange = { testKeyboardText = it },
                                            placeholder = { Text("点这里弹开你的手机键盘…", fontSize = 14.sp) },
                                            singleLine = true,
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .focusRequester(testInputFocus),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedContainerColor = Color.White,
                                                unfocusedContainerColor = Color.White,
                                                focusedBorderColor = Color(0xFF0A84FF),
                                                unfocusedBorderColor = Color(0xFFCBD5E1),
                                            ),
                                        )
                                    }
                                }

                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("位置备注名（显示在速查浮层引线上）", fontSize = 12.sp, color = Color(0xFF5B606A))
                                    OutlinedTextField(
                                        value = spec.paramLabel,
                                        onValueChange = { updateCurrentSpec(spec.copy(paramLabel = it)) },
                                        placeholder = { Text(if (isHold) "例如：豆包九键空格 / 微信按住说话" else "例如：评论区 / 收藏 / 听书", fontSize = 13.sp) },
                                        singleLine = true,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedContainerColor = Color.White,
                                            unfocusedContainerColor = Color.White,
                                        ),
                                    )
                                }

                                if (pickerNotice.isNotBlank()) {
                                    Text(
                                        text = pickerNotice,
                                        fontSize = 12.sp,
                                        color = if (pickerNotice.startsWith("已精准")) Color(0xFF15803D) else Color(0xFFB45309),
                                    )
                                }

                                Text(
                                    text = "当前记录坐标：$curX, $curY",
                                    fontSize = 12.sp,
                                    color = Color(0xFF5B606A),
                                )

                                if (isHold) {
                                    HorizontalDivider(color = Color(0xFFE5E7EB), thickness = 0.75.dp)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                            Text("点一下开始按住 / 再点一下松手", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = Color(0xFF111827))
                                            Text("适合信号源键这类无法物理长按的按钮，或免手累按住说话", fontSize = 11.5.sp, color = Color(0xFF5B606A))
                                        }
                                        Switch(
                                            checked = spec.sendEnter,
                                            onCheckedChange = { updateCurrentSpec(spec.copy(sendEnter = it)) },
                                            colors = SwitchDefaults.colors(checkedTrackColor = Color(0xFF0A84FF)),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    AndroidKeyAction.MACRO -> {
                        val steps = remember(spec.param) { AndroidKeyCatalog.deserializeMacroSteps(spec.param) }
                        val quickActions = listOf(
                            AndroidKeyAction.DOUBLE_TAP_LIKE,
                            AndroidKeyAction.SCROLL_DOWN,
                            AndroidKeyAction.SCROLL_UP,
                            AndroidKeyAction.TAP_CENTER,
                            AndroidKeyAction.BACK,
                            AndroidKeyAction.SCREENSHOT,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("连续执行的步骤（每步间隔 250ms）", fontSize = 12.sp, color = Color(0xFF5B606A))
                            steps.forEachIndexed { idx, st ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFFF3F4F6))
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text("${idx + 1}. ${st.action.label}", fontSize = 13.sp, color = Color(0xFF111827))
                                    Text(
                                        text = "移除",
                                        fontSize = 12.sp,
                                        color = Color(0xFFDC2626),
                                        modifier = Modifier.clickable {
                                            val next = steps.filterIndexed { i, _ -> i != idx }
                                            updateCurrentSpec(spec.copy(param = AndroidKeyCatalog.serializeMacroSteps(next)))
                                        },
                                    )
                                }
                            }
                            if (steps.size < 6) {
                                Text("点下方追加一步：", fontSize = 12.sp, color = Color(0xFF5B606A))
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    quickActions.forEach { qa ->
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = Color(0xFFEBF4FF),
                                            modifier = Modifier.clickable {
                                                val next = steps + AndroidMacroStep(qa, delayMs = 250)
                                                updateCurrentSpec(spec.copy(param = AndroidKeyCatalog.serializeMacroSteps(next)))
                                            },
                                        ) {
                                            Text("+ ${qa.shortLabel}", modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), fontSize = 12.sp, color = Color(0xFF0A84FF))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    else -> Unit
                }

                // Categorized action chips (HOLD_POINT selectable from both 单击 and 长按!)
                val groups = listOf("刷屏与触控", "系统控制", "媒体控制", "应用与文件", "进阶动作", "其他")
                groups.forEach { groupName ->
                    val items = AndroidKeyAction.entries.filter { act ->
                        act.group == groupName &&
                            (act != AndroidKeyAction.VOICE_HOLD || spec.action == AndroidKeyAction.VOICE_HOLD) &&
                            when {
                                activeSlot == AndroidGestureSlot.DOUBLE ->
                                    act != AndroidKeyAction.VOICE_HOLD && act != AndroidKeyAction.HOLD_POINT && act != AndroidKeyAction.PASSTHROUGH
                                activeSlot == AndroidGestureSlot.LONG_PRESS ->
                                    act != AndroidKeyAction.VOICE_HOLD && act != AndroidKeyAction.PASSTHROUGH
                                else -> true
                            }
                    }
                    if (items.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(groupName, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF5B606A))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items.forEach { act ->
                                    val selected = spec.action == act
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (selected) Color(0xFFEBF4FF) else Color(0xFFF3F4F6),
                                        border = if (selected) BorderStroke(1.5.dp, Color(0xFF0A84FF)) else null,
                                        modifier = Modifier.clickable {
                                            val next = if (spec.action == act) spec else AndroidActionSpec(
                                                action = act,
                                                param = when (act) {
                                                    AndroidKeyAction.TAP_POINT -> "0.50,0.50"
                                                    AndroidKeyAction.HOLD_POINT -> "0.50,0.93"
                                                    AndroidKeyAction.MACRO -> AndroidKeyCatalog.serializeMacroSteps(
                                                        listOf(
                                                            AndroidMacroStep(AndroidKeyAction.DOUBLE_TAP_LIKE, delayMs = 250),
                                                            AndroidMacroStep(AndroidKeyAction.SCROLL_DOWN, delayMs = 0),
                                                        )
                                                    )
                                                    else -> ""
                                                },
                                                paramLabel = when (act) {
                                                    AndroidKeyAction.HOLD_POINT -> "豆包九键空格"
                                                    else -> ""
                                                },
                                            )
                                            updateCurrentSpec(next)
                                            if (act in setOf(
                                                    AndroidKeyAction.HOLD_POINT,
                                                    AndroidKeyAction.TAP_POINT,
                                                    AndroidKeyAction.CURSOR_TOGGLE,
                                                    AndroidKeyAction.HUD_TOGGLE,
                                                    AndroidKeyAction.NINE_KEY_TOGGLE,
                                                    AndroidKeyAction.LAUNCH_APP,
                                                    AndroidKeyAction.OPEN_FILE,
                                                    AndroidKeyAction.OPEN_URL,
                                                    AndroidKeyAction.TYPE_TEXT,
                                                    AndroidKeyAction.MACRO,
                                                )
                                            ) {
                                                coroutineScope.launch { scrollState.animateScrollTo(0) }
                                            }
                                        },
                                    ) {
                                        Text(
                                            text = act.label,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            fontSize = 13.sp,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (selected) Color(0xFF0A84FF) else Color(0xFF111827),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            /* ── PINNED BOTTOM FOOTER: Always shows Current Selection + Save button! ── */
            HorizontalDivider(color = Color(0xFFE5E7EB), thickness = 0.75.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "当前已选功能",
                        fontSize = 11.sp,
                        color = Color(0xFF5B606A),
                    )
                    Text(
                        text = buildAssignedSummary(),
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF111827),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Button(
                    onClick = {
                        if (editingLayer != null) {
                            onSaveLayerOverride(
                                editingLayer.id,
                                singleSpec.takeIf { it.isAssigned },
                                doubleSpec.takeIf { it.isAssigned },
                                longSpec.takeIf { it.isAssigned },
                            )
                        } else {
                            onSaveGlobal(
                                binding.copy(
                                    keyName = keyName.trim().ifEmpty { binding.keyName },
                                    single = singleSpec,
                                    doubleTap = doubleSpec,
                                    longPress = longSpec,
                                )
                            )
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0A84FF)),
                    modifier = Modifier.height(46.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 24.dp),
                ) {
                    Text("保存", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    if (showAppPicker) {
        InstalledAppPickerSheet(
            title = "选择要打开的应用",
            apps = installedApps,
            onDismiss = { showAppPicker = false },
            onSelectApp = { app ->
                updateCurrentSpec(
                    AndroidActionSpec(
                        action = AndroidKeyAction.LAUNCH_APP,
                        param = app.packageName,
                        paramLabel = app.label,
                    )
                )
                showAppPicker = false
            },
        )
    }
}
