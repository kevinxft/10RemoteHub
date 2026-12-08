package org.remotehub.android.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class AndroidOemBrand(
    val id: String,
    val displayName: String,
    val systemName: String,
    val specialPermTitle: String,
) {
    XIAOMI("xiaomi", "小米 / 红米", "澎湃 HyperOS / MIUI", "小米专属：直达「其他权限 / 后台弹出界面」"),
    HUAWEI_HONOR("huawei", "华为 / 荣耀", "HarmonyOS / MagicOS", "华为/荣耀专属：打开应用启动管理"),
    OPPO_FAMILY("oppo", "OPPO / 一加 / 真我", "ColorOS / realme UI", "ColorOS 专属：打开自启动与后台管理"),
    VIVO_FAMILY("vivo", "vivo / iQOO", "OriginOS / FuntouchOS", "OriginOS 专属：打开后台弹窗与高耗电"),
    SAMSUNG("samsung", "三星手机 / 平板", "One UI", "打开应用详情（电池设为不受限制）"),
    GENERIC_TABLET("generic", "原生 / 联想等平板", "标准 Android", "打开应用详情检查电池与权限"),
}

enum class OemJumpKind {
    ACCESSIBILITY,
    BATTERY_OPT,
    OVERLAY,
    NOTIFICATIONS,
    OEM_SPECIAL,
    APP_DETAILS,
}

data class OemPermStep(
    val title: String,
    val path: String,
    val actionLabel: String,
    val actionKind: OemJumpKind,
)

data class SymptomCheckItem(
    val id: String,
    val symptom: String,
    val likelyCause: String,
    val fixSteps: String,
    val primaryActionLabel: String,
    val primaryAction: OemJumpKind,
    val secondaryActionLabel: String? = null,
    val secondaryAction: OemJumpKind? = null,
)

object OemPermissionCatalog {
    fun detectBrand(
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        brand: String = Build.BRAND.orEmpty(),
    ): AndroidOemBrand {
        val hay = "${manufacturer.trim()} ${brand.trim()}".lowercase()
        return when {
            hay.contains("xiaomi") || hay.contains("redmi") || hay.contains("poco") || hay.contains("blackshark") ->
                AndroidOemBrand.XIAOMI
            hay.contains("huawei") || hay.contains("honor") ->
                AndroidOemBrand.HUAWEI_HONOR
            hay.contains("oppo") || hay.contains("oneplus") || hay.contains("realme") ->
                AndroidOemBrand.OPPO_FAMILY
            hay.contains("vivo") || hay.contains("iqoo") ->
                AndroidOemBrand.VIVO_FAMILY
            hay.contains("samsung") ->
                AndroidOemBrand.SAMSUNG
            else -> AndroidOemBrand.GENERIC_TABLET
        }
    }

    val symptoms: List<SymptomCheckItem> = listOf(
        SymptomCheckItem(
            id = "restricted_a11y",
            symptom = "无障碍开关灰掉 / 提示“受限设置”打不开",
            likelyCause = "安卓 13+ 禁止从文件管理器侧载安装的应用直接开无障碍。",
            fixSteps = "① 先点下方「打开应用详情」→ 点右上角 ⋮ → 选「允许受限设置」，再回来开无障碍。\n" +
                "② 如果小米澎湃等机型找不到右上角按钮：请先卸载当前安装包，改为通过电脑 USB 安装（adb install）或应用商店安装，即可正常开启。",
            primaryActionLabel = "打开应用详情",
            primaryAction = OemJumpKind.APP_DETAILS,
            secondaryActionLabel = "去开无障碍",
            secondaryAction = OemJumpKind.ACCESSIBILITY,
        ),
        SymptomCheckItem(
            id = "bg_freeze",
            symptom = "在 App 里好用，一切到抖音/微信/QQ 就失效（或按返回退回桌面）",
            likelyCause = "系统省电冻结（墓碑机制）把后台进程冻住了，或一键清理杀掉了后台。",
            fixSteps = "① 把省电策略改成「无限制」（同时建议关闭系统全局省电模式）。\n" +
                "② 打开多任务列表，下拉或长按 10RemoteHub 卡片「加锁」，防止一键清理清掉后台。\n" +
                "③ 开启「自启动 / 允许后台活动」。",
            primaryActionLabel = "一键允许后台无限制",
            primaryAction = OemJumpKind.BATTERY_OPT,
            secondaryActionLabel = "打开应用详情",
            secondaryAction = OemJumpKind.APP_DETAILS,
        ),
        SymptomCheckItem(
            id = "bg_launch_blocked",
            symptom = "在桌面或其他 App 里按快捷键打不开 Apple Music / 抖音 / 微信",
            likelyCause = "缺少「显示在其他应用上层」，或小米/vivo/OPPO 拦截了「后台弹出界面」。",
            fixSteps = "① 开启「显示在其他应用上层（悬浮窗）」。\n" +
                "② 小米/红米/vivo/OPPO 机型还必须进入「其他权限 / 权限管理」开启「后台弹出界面 → 始终允许」（顺手允许「链式启动 / 关联启动」）。",
            primaryActionLabel = "去开显示在其他应用上层",
            primaryAction = OemJumpKind.OVERLAY,
            secondaryActionLabel = "直达本机后台弹窗权限",
            secondaryAction = OemJumpKind.OEM_SPECIAL,
        ),
        SymptomCheckItem(
            id = "notif_killed",
            symptom = "切后台久了断连 / 通知栏看不到后台保活提示",
            likelyCause = "缺少「通知权限」，安卓 13+ 无法显示常驻保活通知导致进程权重降低被清理。",
            fixSteps = "① 打开 10RemoteHub 的「允许通知」（保活通知已设为静音不打扰）。\n" +
                "② 确认省电模式已关、多任务卡片已加锁。",
            primaryActionLabel = "去开通知权限",
            primaryAction = OemJumpKind.NOTIFICATIONS,
            secondaryActionLabel = "一键允许后台无限制",
            secondaryAction = OemJumpKind.BATTERY_OPT,
        ),
        SymptomCheckItem(
            id = "home_key_limit",
            symptom = "遥控器 Home 键改不了，或 YouTube / Netflix 两个键识别成同一个",
            likelyCause = "非 Root 安卓系统底层保留了 Home 键，部分遥控器的品牌键会被内核合并成同一键值。",
            fixSteps = "这是非 Root 安卓的系统限制，建议改用方向键、确定键、返回键、静音键、音量键或电源/信号源键来绑定动作（已 Root 机型可在设置开启「底层独占增强模式」）。",
            primaryActionLabel = "去开无障碍检查状态",
            primaryAction = OemJumpKind.ACCESSIBILITY,
        ),
    )

    fun stepsFor(brand: AndroidOemBrand): List<OemPermStep> = when (brand) {
        AndroidOemBrand.XIAOMI -> listOf(
            OemPermStep(
                title = "1. 无障碍服务（若灰掉需解除受限设置或 USB 安装）",
                path = "设置 → 更多设置 → 无障碍 → 已下载的应用 → 10RemoteHub 开启。若文件管理器安装被灰掉且无右上角按钮，请卸载后用电脑 USB 安装。",
                actionLabel = "去开无障碍",
                actionKind = OemJumpKind.ACCESSIBILITY,
            ),
            OemPermStep(
                title = "2. 省电策略「无限制」+ 多任务加锁防清理",
                path = "应用详情 → 电量消耗/省电策略 → 选「无限制」（同时关闭系统省电模式）；上滑进多任务长按 10RemoteHub 卡片点小锁，防后台被清。",
                actionLabel = "一键允许后台",
                actionKind = OemJumpKind.BATTERY_OPT,
            ),
            OemPermStep(
                title = "3. 显示在其他应用上层 + 后台弹出界面（必开！）",
                path = "先开「显示在其他应用上层」；再点下方按钮直达权限页 → 最下方「其他权限」→「后台弹出界面」选「始终允许」。",
                actionLabel = "直达小米权限页",
                actionKind = OemJumpKind.OEM_SPECIAL,
            ),
            OemPermStep(
                title = "4. 通知权限（静音常驻保活）",
                path = "应用详情 → 通知管理 → 打开「允许通知」（已静音，不弹窗不响铃，只用于防止澎湃系统杀后台）。",
                actionLabel = "去开通知权限",
                actionKind = OemJumpKind.NOTIFICATIONS,
            ),
        )

        AndroidOemBrand.HUAWEI_HONOR -> listOf(
            OemPermStep(
                title = "1. 无障碍服务",
                path = "设置 → 辅助功能 → 无障碍 → 已安装的服务 → 10RemoteHub 开启（侧载受限请先在应用信息右上角允许受限设置或 USB 安装）。",
                actionLabel = "去开无障碍",
                actionKind = OemJumpKind.ACCESSIBILITY,
            ),
            OemPermStep(
                title = "2. 应用启动管理改为「手动管理」（防被清后台）",
                path = "应用启动管理 → 找到 10RemoteHub → 关闭「自动管理」→ 把「允许自启动、允许关联启动、允许后台活动」全开；多任务里下拉卡片加锁。",
                actionLabel = "打开启动管理",
                actionKind = OemJumpKind.OEM_SPECIAL,
            ),
            OemPermStep(
                title = "3. 电池优化「不允许」+ 悬浮窗",
                path = "关闭电池优化并开启「悬浮窗（显示在其他应用上层）」，确保后台可一键启动应用。",
                actionLabel = "去开悬浮窗",
                actionKind = OemJumpKind.OVERLAY,
            ),
            OemPermStep(
                title = "4. 通知权限",
                path = "应用信息 → 通知管理 → 开启允许通知，保持前台保活服务稳定运行。",
                actionLabel = "去开通知权限",
                actionKind = OemJumpKind.NOTIFICATIONS,
            ),
        )

        AndroidOemBrand.OPPO_FAMILY -> listOf(
            OemPermStep(
                title = "1. 无障碍服务",
                path = "设置 → 其他设置 → 无障碍 → 已下载的应用 → 10RemoteHub 开启（侧载受限时先在应用详情右上角允许受限设置或 USB 安装）。",
                actionLabel = "去开无障碍",
                actionKind = OemJumpKind.ACCESSIBILITY,
            ),
            OemPermStep(
                title = "2. 耗电管理「允许完全后台行为」+ 多任务加锁",
                path = "应用详情 → 耗电管理 → 开启「允许完全后台行为」和「允许应用自启动」，多任务下拉卡片锁定。",
                actionLabel = "一键允许后台",
                actionKind = OemJumpKind.BATTERY_OPT,
            ),
            OemPermStep(
                title = "3. 悬浮窗 + 关联启动 / 后台弹窗",
                path = "应用详情 → 权限管理 → 开启「悬浮窗」及关联启动权限。",
                actionLabel = "打开自启动页",
                actionKind = OemJumpKind.OEM_SPECIAL,
            ),
            OemPermStep(
                title = "4. 通知权限",
                path = "应用详情 → 通知管理 → 允许通知（用于后台保活）。",
                actionLabel = "去开通知权限",
                actionKind = OemJumpKind.NOTIFICATIONS,
            ),
        )

        AndroidOemBrand.VIVO_FAMILY -> listOf(
            OemPermStep(
                title = "1. 无障碍服务",
                path = "设置 → 快捷与辅助 → 无障碍 → 已下载的服务 → 10RemoteHub 开启。",
                actionLabel = "去开无障碍",
                actionKind = OemJumpKind.ACCESSIBILITY,
            ),
            OemPermStep(
                title = "2. 电池「允许后台高耗电」+ 多任务加锁",
                path = "应用详情 → 耗电 → 后台耗电管理 → 选「允许后台高耗电」；多任务下拉卡片锁定防清理。",
                actionLabel = "一键允许后台",
                actionKind = OemJumpKind.BATTERY_OPT,
            ),
            OemPermStep(
                title = "3. 悬浮窗 + 后台弹出界面 + 自启动",
                path = "应用详情 → 权限 → 单项权限设置 → 同时打开「悬浮窗」、「后台弹出界面」和「自启动」。",
                actionLabel = "打开权限页",
                actionKind = OemJumpKind.OEM_SPECIAL,
            ),
            OemPermStep(
                title = "4. 通知权限",
                path = "应用详情 → 通知 → 允许通知（保持保活服务不断开）。",
                actionLabel = "去开通知权限",
                actionKind = OemJumpKind.NOTIFICATIONS,
            ),
        )

        AndroidOemBrand.SAMSUNG -> listOf(
            OemPermStep(
                title = "1. 无障碍服务",
                path = "设置 → 辅助功能 → 已安装的应用程序 → 10RemoteHub 开启（侧载受限时先在应用信息右上角允许受限设置）。",
                actionLabel = "去开无障碍",
                actionKind = OemJumpKind.ACCESSIBILITY,
            ),
            OemPermStep(
                title = "2. 电池「不受限制」+ 永不休眠 + 锁定任务",
                path = "应用详情 → 电池 → 选「不受限制」；在「永不自动休眠的应用」中加入 10RemoteHub；多任务点图标选「保持打开」。",
                actionLabel = "一键允许后台",
                actionKind = OemJumpKind.BATTERY_OPT,
            ),
            OemPermStep(
                title = "3. 出现在顶部（悬浮窗）+ 通知权限",
                path = "应用详情 → 开启「出现在顶部」与「通知」，三星手机与 Galaxy Tab 平板通用。",
                actionLabel = "去开悬浮窗",
                actionKind = OemJumpKind.OVERLAY,
            ),
        )

        AndroidOemBrand.GENERIC_TABLET -> listOf(
            OemPermStep(
                title = "1. 无障碍服务（侧载受限处理）",
                path = "设置 → 无障碍 → 10RemoteHub 开启。若提示受限设置，先到应用详情右上角 ⋮ 点「允许受限设置」，或用电脑 USB 安装。",
                actionLabel = "去开无障碍",
                actionKind = OemJumpKind.ACCESSIBILITY,
            ),
            OemPermStep(
                title = "2. 电池「不受限制」+ 平板多任务加锁",
                path = "应用详情 → 电池 → 选「不受限制」；在平板（联想 ZUI / 各类安卓平板）多任务列表里给 10RemoteHub 加锁防一键清理。",
                actionLabel = "一键允许后台",
                actionKind = OemJumpKind.BATTERY_OPT,
            ),
            OemPermStep(
                title = "3. 显示在其他应用上层 + 通知权限",
                path = "开启「允许显示在其他应用的上层」和「通知权限」，确保后台能一键启动 App 且不被回收。",
                actionLabel = "去开悬浮窗",
                actionKind = OemJumpKind.OVERLAY,
            ),
        )
    }

    fun openOemSpecialPermissions(context: Context, brand: AndroidOemBrand) {
        val pkg = context.packageName
        val candidates: List<Intent> = when (brand) {
            AndroidOemBrand.XIAOMI -> listOf(
                Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                    putExtra("extra_pkgname", pkg)
                },
                Intent().setComponent(
                    ComponentName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                ).putExtra("extra_pkgname", pkg),
            )
            AndroidOemBrand.HUAWEI_HONOR -> listOf(
                Intent().setComponent(
                    ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
                ),
                Intent().setComponent(
                    ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
                ),
            )
            AndroidOemBrand.OPPO_FAMILY -> listOf(
                Intent().setComponent(
                    ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")
                ),
                Intent().setComponent(
                    ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity")
                ),
            )
            AndroidOemBrand.VIVO_FAMILY -> listOf(
                Intent().setComponent(
                    ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")
                ),
                Intent().setComponent(
                    ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager")
                ),
            )
            else -> emptyList()
        }

        for (intent in candidates) {
            val launched = runCatching {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (launched) return
        }
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$pkg")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OemPermissionGuideSheet(
    accessibilityEnabled: Boolean,
    batteryOptimizationIgnored: Boolean,
    overlayPermissionGranted: Boolean,
    notificationsEnabled: Boolean,
    onDismiss: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onRequestBatteryOpt: () -> Unit,
    onRequestOverlay: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenOemSpecial: (AndroidOemBrand) -> Unit,
    onOpenAppDetails: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val detected = remember { OemPermissionCatalog.detectBrand() }
    var expandedSymptomId by remember { mutableStateOf<String?>(null) }
    // Default: ONLY expand the user's own detected brand; all others stay collapsed until tapped!
    var expandedBrand by remember { mutableStateOf<AndroidOemBrand?>(detected) }

    fun dispatchJump(kind: OemJumpKind, brandForSpecial: AndroidOemBrand) {
        when (kind) {
            OemJumpKind.ACCESSIBILITY -> onOpenAccessibility()
            OemJumpKind.BATTERY_OPT -> onRequestBatteryOpt()
            OemJumpKind.OVERLAY -> onRequestOverlay()
            OemJumpKind.NOTIFICATIONS -> onOpenNotificationSettings()
            OemJumpKind.OEM_SPECIAL -> onOpenOemSpecial(brandForSpecial)
            OemJumpKind.APP_DETAILS -> onOpenAppDetails()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.White,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f),
        ) {
            // Pinned Header
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "权限排查与各机型指南",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF111827),
                )
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFFEBF4FF),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "本机识别：${detected.displayName}（${Build.MODEL} · Android ${Build.VERSION.RELEASE}）",
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFF0A84FF),
                    )
                }
            }

            HorizontalDivider(color = Color(0xFFE5E7EB), thickness = 0.75.dp)

            // Scrollable Accordion Content
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "遇到问题？点一下按症状排查（再点收起）",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF5B606A),
                )

                OemPermissionCatalog.symptoms.forEach { item ->
                    val open = expandedSymptomId == item.id
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (open) Color(0xFFF8FAFC) else Color.White,
                        border = BorderStroke(1.dp, if (open) Color(0xFFBFDBFE) else Color(0xFFE5E7EB)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { expandedSymptomId = if (open) null else item.id }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = item.symptom,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF111827),
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                )
                                Text(
                                    text = if (open) "收起 ▴" else "展开 ▾",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFF0A84FF),
                                )
                            }
                            AnimatedVisibility(
                                visible = open,
                                enter = expandVertically(),
                                exit = shrinkVertically(),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp)
                                        .padding(bottom = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    HorizontalDivider(color = Color(0xFFE5E7EB), thickness = 0.75.dp)
                                    Text(
                                        text = "原因：${item.likelyCause}",
                                        fontSize = 12.sp,
                                        color = Color(0xFFB45309),
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = item.fixSteps,
                                        fontSize = 12.5.sp,
                                        lineHeight = 18.sp,
                                        color = Color(0xFF1F2937),
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        OutlinedButton(
                                            onClick = { dispatchJump(item.primaryAction, detected) },
                                            shape = RoundedCornerShape(10.dp),
                                            border = BorderStroke(1.dp, Color(0xFF0A84FF)),
                                            modifier = Modifier.weight(1f).height(38.dp),
                                        ) {
                                            Text(item.primaryActionLabel, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF0A84FF), maxLines = 1)
                                        }
                                        if (item.secondaryActionLabel != null && item.secondaryAction != null) {
                                            OutlinedButton(
                                                onClick = { dispatchJump(item.secondaryAction, detected) },
                                                shape = RoundedCornerShape(10.dp),
                                                border = BorderStroke(1.dp, Color(0xFFD1D5DB)),
                                                modifier = Modifier.weight(1f).height(38.dp),
                                            ) {
                                                Text(item.secondaryActionLabel, fontSize = 12.sp, color = Color(0xFF374151), maxLines = 1)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Text(
                    text = "各品牌手机 / 平板开启路径（点一下展开，再点收起）",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF5B606A),
                    modifier = Modifier.padding(top = 8.dp),
                )

                // Order detected brand first, rest collapsed cleanly
                val orderedBrands = remember(detected) {
                    listOf(detected) + AndroidOemBrand.entries.filter { it != detected }
                }
                orderedBrands.forEach { brand ->
                    val open = expandedBrand == brand
                    val isCurrent = brand == detected
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (open) Color(0xFFF8FAFC) else Color.White,
                        border = BorderStroke(1.dp, if (open) Color(0xFF93C5FD) else Color(0xFFE5E7EB)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { expandedBrand = if (open) null else brand }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        text = "${brand.displayName}（${brand.systemName}）",
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFF111827),
                                    )
                                    if (isCurrent) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(99.dp))
                                                .background(Color(0xFFEBF4FF))
                                                .padding(horizontal = 7.dp, vertical = 2.dp),
                                        ) {
                                            Text("本机", fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF0A84FF))
                                        }
                                    }
                                }
                                Text(
                                    text = if (open) "收起 ▴" else "展开 ▾",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFF0A84FF),
                                )
                            }

                            AnimatedVisibility(
                                visible = open,
                                enter = expandVertically(),
                                exit = shrinkVertically(),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp)
                                        .padding(bottom = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    HorizontalDivider(color = Color(0xFFE5E7EB), thickness = 0.75.dp)
                                    OemPermissionCatalog.stepsFor(brand).forEach { step ->
                                        val done: Boolean? = if (isCurrent) when (step.actionKind) {
                                            OemJumpKind.ACCESSIBILITY -> accessibilityEnabled
                                            OemJumpKind.BATTERY_OPT -> batteryOptimizationIgnored
                                            OemJumpKind.OVERLAY -> overlayPermissionGranted
                                            OemJumpKind.NOTIFICATIONS -> notificationsEnabled
                                            else -> null
                                        } else null

                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    text = step.title,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = Color(0xFF111827),
                                                    modifier = Modifier.weight(1f).padding(end = 6.dp),
                                                )
                                                if (done != null) {
                                                    Text(
                                                        text = if (done) "已开启" else "待开启",
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = if (done) Color(0xFF15803D) else Color(0xFFB45309),
                                                    )
                                                }
                                            }
                                            Text(
                                                text = step.path,
                                                fontSize = 12.sp,
                                                lineHeight = 17.5.sp,
                                                color = Color(0xFF4B5563),
                                            )
                                            OutlinedButton(
                                                onClick = { dispatchJump(step.actionKind, brand) },
                                                shape = RoundedCornerShape(9.dp),
                                                border = BorderStroke(1.dp, Color(0xFF0A84FF)),
                                                modifier = Modifier.fillMaxWidth().height(36.dp),
                                            ) {
                                                Text("${step.actionLabel} ›", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF0A84FF))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = Color(0xFFE5E7EB), thickness = 0.75.dp)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Button(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF111827)),
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                ) {
                    Text("我知道了", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
