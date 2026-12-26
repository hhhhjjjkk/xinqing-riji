package com.mooddiary.app

import android.Manifest
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.material3.Slider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsPage(
    store: SettingsStore,
    recordCount: Int,
    onClearAll: () -> Unit
) {
    val context = LocalContext.current
    // 直接从 store collect，确保任何修改立刻反映到 UI
    // initialValue 必须用当前真实值（store.current()），不能用 AppSettings()。
    // 用全默认值会让开关先渲染成"关闭"，等 Flow 发出真实值再跳到"开启"，
    // 表现为每次进入设置页开关都重新动画一遍。
    val settings by store.settings.collectAsStateWithLifecycle(initialValue = store.current())

    // 进入页面时刷新一次：用户从系统设置返回后状态会变
    var ignoringBattery by remember { mutableStateOf(Reminder.isIgnoringBatteryOptimizations(context)) }
    // 精确闹钟权限也要用状态承接：直接在组合里调 canScheduleExactAlarms()
    // 没有状态订阅，用户授权后从系统设置返回时不会重组，
    // 红色警告会一直挂在页面上（反之被撤销后也不出现）。
    var exactAlarmsGranted by remember { mutableStateOf(Reminder.canScheduleExactAlarms(context)) }
    // 通知权限同理：从系统设置返回后要立即反映到状态面板上
    var notifGranted by remember { mutableStateOf(Reminder.hasNotificationPermission(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                ignoringBattery = Reminder.isIgnoringBatteryOptimizations(context)
                exactAlarmsGranted = Reminder.canScheduleExactAlarms(context)
                notifGranted = Reminder.hasNotificationPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var clearConfirm by remember { mutableStateOf(false) }
    var moodEditorOpen by remember { mutableStateOf(false) }
    var hourPicker by remember { mutableStateOf<Pair<String, Int>?>(null) }
    // 自启动跳转结果：null = 还没点过；跳转失败时在页面上展开手动路径指引
    var autoStartResult by remember { mutableStateOf<Reminder.AutoStartResult?>(null) }
    // 「自定义暂停天数」对话框是否打开
    var pauseCustomOpen by remember { mutableStateOf(false) }
    // 「编辑快捷天数」对话框是否打开
    var quickDaysEditOpen by remember { mutableStateOf(false) }
    // 「每周固定静默区间」编辑对话框是否打开
    var weeklyQuietOpen by remember { mutableStateOf(false) }

    // 通知权限请求器：提醒开关与权限状态面板都要用，因此提到最外层。
    // 授予后才真正把提醒打开——否则闹钟排了、每小时却静默不发。
    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notifGranted = granted
        if (granted) {
            store.setReminderEnabled(true)
        } else {
            android.widget.Toast.makeText(
                context,
                "没有通知权限，提醒发了你也看不到。请到系统设置里允许本应用发送通知。",
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        // 外观：常用的主题模式/主题色常显，细节收进「更多外观」
        SettingsSection("外观", cornerDp = settings.cornerLevel.dp()) {
            SettingLabel("主题模式")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ThemeMode.entries.forEach { mode ->
                    FilterChip(
                        selected = settings.themeMode == mode,
                        onClick = { store.setThemeMode(mode); android.widget.Toast.makeText(context, "已切换主题", android.widget.Toast.LENGTH_SHORT).show() },
                        label = {
                            Text(
                                when (mode) {
                                    ThemeMode.SYSTEM -> "跟随系统"
                                    ThemeMode.LIGHT -> "浅色"
                                    ThemeMode.DARK -> "深色"
                                }
                            )
                        },
                    modifier = Modifier.pressBounce(pressedScale = 0.94f)
                    )
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            SettingLabel("主题色")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AccentColor.entries.forEach { c ->
                    FilterChip(
                        selected = settings.accentColor == c,
                        onClick = {
                            store.setAccentColor(c)
                            android.widget.Toast.makeText(context, "主题色：${c.label()}", android.widget.Toast.LENGTH_SHORT).show()
                        },
                        label = { Text(c.label()) },
                    modifier = Modifier.pressBounce(pressedScale = 0.94f)
                    )
                }
            }
            var moreAppearance by remember { mutableStateOf(false) }
            Spacer(Modifier.height(10.dp))
            TextButton(
                onClick = { moreAppearance = !moreAppearance },
                modifier = Modifier.pressBounce(pressedScale = 0.94f)
            ) {
                Text(if (moreAppearance) "收起更多外观 ▲" else "更多外观 ▼")
            }
            if (moreAppearance) {
                if (android.os.Build.VERSION.SDK_INT >= 31) {
                    SwitchRow(
                        title = "跟随壁纸取色",
                        subtitle = "Android 12+ 用系统壁纸颜色，会覆盖上面的主题色",
                        checked = settings.useDynamicColor,
                        onCheckedChange = { store.setUseDynamicColor(it) }
                    )
                } else {
                    Text(
                        "跟随壁纸取色需要 Android 12 及以上",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                SwitchRow(
                    title = "沉浸光感",
                    subtitle = "长按按钮时发光，并照亮旁边元素的轮廓",
                    checked = settings.immersiveGlow,
                    onCheckedChange = { store.setImmersiveGlow(it) }
                )

                // 光效强度：仅在开启光感时可用
                if (settings.immersiveGlow) {
                    Spacer(Modifier.height(10.dp))
                    SettingLabel("光效强度")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        GlowLevel.entries.forEach { lv ->
                            FilterChip(
                                selected = settings.glowLevel == lv,
                                onClick = { store.setGlowLevel(lv) },
                                label = { Text(lv.label()) },
                                modifier = Modifier.pressBounce(pressedScale = 0.94f)
                            )
                        }
                    }
                }

                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                SettingLabel("卡片圆角")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CornerLevel.entries.forEach { lv ->
                        FilterChip(
                            selected = settings.cornerLevel == lv,
                            onClick = { store.setCornerLevel(lv) },
                            label = { Text(lv.label()) },
                            modifier = Modifier.pressBounce(pressedScale = 0.94f)
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                SettingLabel("界面字号")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FontLevel.entries.forEach { lv ->
                        FilterChip(
                            selected = settings.fontLevel == lv,
                            onClick = { store.setFontLevel(lv) },
                            label = { Text(lv.label()) },
                            modifier = Modifier.pressBounce(pressedScale = 0.94f)
                        )
                    }
                }

                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                SwitchRow(
                    title = "纯黑背景",
                    subtitle = "深色模式下使用纯黑，OLED 屏幕更省电",
                    checked = settings.pureBlack,
                    onCheckedChange = { store.setPureBlack(it) }
                )
            }
        }

        // 提醒：日常设置（开关 / 免打扰 / 暂停 / 通知内容 / 测试）
        SettingsSection("提醒", cornerDp = settings.cornerLevel.dp()) {
            SwitchRow(
                title = "每小时提醒",
                subtitle = "整点提醒你记录当下的心情",
                checked = settings.reminderEnabled,
                onCheckedChange = { want ->
                    if (want && Reminder.needsNotificationPermission(context)) {
                        // 未授予通知权限：先弹系统权限框，授予后再真正开启
                        notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        store.setReminderEnabled(want)
                    }
                }
            )
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            SwitchRow(
                title = "免打扰时段",
                subtitle = "设定一个安静时段，期间不再提醒",
                checked = settings.quietHoursEnabled,
                onCheckedChange = { store.setQuietHoursEnabled(it) }
            )
            if (settings.quietHoursEnabled) {
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HourButton("开始", settings.quietStart, Modifier.weight(1f)) {
                        hourPicker = "start" to settings.quietStart
                    }
                    Text("→")
                    HourButton("结束", settings.quietEnd, Modifier.weight(1f)) {
                        hourPicker = "end" to settings.quietEnd
                    }
                }
                Text(
                    "当前：${hourText(settings.quietStart)} 至 ${hourText(settings.quietEnd)} 之间不提醒",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // —— 暂停提醒（连续几天不通知） ——
            // 适用于「这几天不想被打扰，但不想关掉提醒」的场景：
            // 暂停期间闹钟照常续排，到期自动恢复，开关状态保持不变。
            // 提醒本身没开时没有暂停的意义，整块不显示。
            if (settings.reminderEnabled) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                val pausedUntil = settings.reminderPausedUntil
                val paused = pausedUntil > System.currentTimeMillis()
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("暂停几天", fontWeight = FontWeight.Medium)
                        Text(
                            if (paused) {
                                val remainMs = pausedUntil - System.currentTimeMillis()
                                val remainDays = ((remainMs + 86_399_999L) / 86_400_000L).toInt().coerceAtLeast(1)
                                "已暂停，还剩约 $remainDays 天（到 " +
                                    java.time.Instant.ofEpochMilli(pausedUntil)
                                        .atZone(java.time.ZoneId.systemDefault())
                                        .toLocalDate() + "）"
                            } else {
                                "连续几天不通知，到期自动恢复"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (paused) {
                        TextButton(
                            onClick = { store.resumeReminder() },
                            modifier = Modifier.pressBounce(pressedScale = 0.94f)
                        ) { Text("立即恢复") }
                    }
                }
                if (!paused) {
                    Spacer(Modifier.height(6.dp))
                    // 快捷天数由用户配置（默认 1/3/7），末尾「自定义…」选任意天数，
                    // 「编辑」可增删快捷按钮本身。
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        settings.pauseQuickDays.forEach { d ->
                            OutlinedButton(
                                onClick = { store.pauseReminder(d) },
                                modifier = Modifier.pressBounce(pressedScale = 0.94f)
                            ) { Text("$d 天") }
                        }
                        OutlinedButton(
                            onClick = { pauseCustomOpen = true },
                            modifier = Modifier.pressBounce(pressedScale = 0.94f)
                        ) { Text("自定义…") }
                    }
                    Spacer(Modifier.height(6.dp))
                    TextButton(
                        onClick = { quickDaysEditOpen = true },
                        modifier = Modifier.pressBounce(pressedScale = 0.94f)
                    ) { Text("编辑快捷天数") }
                }
                if (paused) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "暂停期间整点不发通知，记录与提醒开关不受影响；到期自动恢复。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // —— 每周固定静默区间（精确到小时，可跨周） ——
                // 与「暂停几天」相互独立：一个是连续静音一段时间，
                // 一个是每周固定时段静音（例如周一早上到周五下午）。
                // 注意：旧的「按整天跳过」表达不了跨天连续区间，已整体替换。
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("每周固定不提醒时段", fontWeight = FontWeight.Medium)
                val range = settings.reminderQuietRange
                Text(
                    if (range == null) "未设置（每周全天都提醒）"
                    else "${range.describe()} 不提醒",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { weeklyQuietOpen = true },
                        modifier = Modifier.pressBounce(pressedScale = 0.94f)
                    ) { Text(if (range == null) "设置时段…" else "修改时段…") }
                    if (range != null) {
                        TextButton(
                            onClick = { store.setReminderQuietRange(null) },
                            modifier = Modifier.pressBounce(pressedScale = 0.94f)
                        ) { Text("清除") }
                    }
                }
                if (range != null && range.crossesWeek) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "注意：结束时间在开始时间之前，表示跨越周末（该区间会覆盖本周大部分时间）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            // —— 通知里显示哪些心情 ——
            if (settings.reminderEnabled) {
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                SettingLabel("通知里显示的心情")
                Text(
                    "最多 ${SettingsStore.NOTIFY_MOOD_MAX} 个。不选则自动使用分值最高的几个。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    moods.forEach { m ->
                        val checked = settings.notifyMoodIds.contains(m.id)
                        FilterChip(
                            selected = checked,
                            onClick = {
                                val cur = settings.notifyMoodIds.toMutableList()
                                if (checked) {
                                    cur.remove(m.id)
                                } else {
                                    // 已达上限：先移除最早选的那个，再加入新的
                                    if (cur.size >= SettingsStore.NOTIFY_MOOD_MAX) {
                                        cur.removeAt(0)
                                    }
                                    cur.add(m.id)
                                }
                                store.setNotifyMoodIds(cur)
                            },
                            // 标注无法渲染的表情，便于定位「某个心情不显示」
                            label = {
                                Text("${m.emoji}${m.label}${if (!isEmojiRenderable(m.emoji)) " ⚠" else ""}")
                            },
                            modifier = Modifier.pressBounce(pressedScale = 0.94f)
                        )
                    }
                }
                if (settings.notifyMoodIds.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { store.setNotifyMoodIds(emptyList()) }) {
                        Text("恢复自动")
                    }
                }
            }

            // —— 测试通知 ——
            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            Text(
                "立即弹出一条测试通知，上面有表情可以直接点。\n点完会自动记录此刻的心情，通知随即消失。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    android.widget.Toast.makeText(context, "已发送测试通知", android.widget.Toast.LENGTH_SHORT).show()
                    Reminder.sendNotification(context, java.time.LocalTime.now().hour)
                },
                modifier = Modifier.pressBounce(pressedScale = 0.94f)
            ) {
                Text("弹出测试通知")
            }
        }

        // 提醒可靠性：权限与排查（提醒不响时看这里），默认折叠以简化首屏
        if (settings.reminderEnabled) {
            CollapsibleSection(
                title = "提醒可靠性与排查",
                subtitle = "权限、自启动与整点触发诊断",
                cornerDp = settings.cornerLevel.dp()
            ) {
                // —— 权限状态面板 ——
                // 这三项是系统里真实存在、应用可以主动请求的权限。
                // 之前页面只展示文案、从不发起任何请求，用户看到的就是
                // 「软件没有请求任何权限」——提醒因此静默失效也毫无提示。
                SettingLabel("权限状态")
                PermissionRow(
                    name = "通知权限",
                    granted = notifGranted,
                    why = "没有它，整点提醒发了也不会显示",
                    actionText = "去开启",
                    onAction = {
                        if (android.os.Build.VERSION.SDK_INT >= 33) {
                            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            // 低于 13 没有运行时权限，只能去系统通知设置页
                            runCatching {
                                context.startActivity(
                                    Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                        .putExtra(
                                            android.provider.Settings.EXTRA_APP_PACKAGE,
                                            context.packageName
                                        )
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    }
                )
                Spacer(Modifier.height(8.dp))
                PermissionRow(
                    name = "精确闹钟权限",
                    granted = exactAlarmsGranted,
                    why = "没有它，闹钟可能被系统推迟甚至不触发",
                    actionText = "去开启",
                    onAction = { Reminder.requestExactAlarmPermission(context) }
                )
                Spacer(Modifier.height(8.dp))
                PermissionRow(
                    name = "电池优化白名单",
                    granted = ignoringBattery,
                    why = "没有它，深度休眠时会清掉闹钟和后台进程",
                    actionText = "去设置",
                    onAction = { Reminder.openBatteryOptimizationSettings(context) }
                )

                // —— 自启动 ——
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                SettingLabel("自启动")
                Text(
                    "「自启动」不是一个 Android 权限，系统里没有可申请的开关，应用无法像申请" +
                        "通知权限那样向你弹出授权框。它是手机厂商在「手机管家 / 安全中心」里" +
                        "额外加的管控项，只能由你在那个页面里手动打开。\n\n" +
                        "不打开的影响：在最近任务里划掉本应用、或用系统管家清理后台后，" +
                        "系统会清除已注册的闹钟并禁止后台启动，整点提醒就不再响，" +
                        "直到你重新打开本应用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { autoStartResult = Reminder.openAutoStartSettings(context) },
                    modifier = Modifier.fillMaxWidth().pressBounce(pressedScale = 0.94f)
                ) {
                    Text("打开系统的自启动设置")
                }
                // 跳转结果反馈。之前是静默的，用户点了没反应会以为功能坏了。
                when (autoStartResult) {
                    Reminder.AutoStartResult.ENABLED_DIRECTLY -> {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "已通过系统接口直接为你开启自启动 ✓（华为/荣耀机型支持）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Reminder.AutoStartResult.VENDOR_PAGE -> {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "已进入本机的自启动管理页。请在本应用的开关处打开自启动" +
                                "（有的机型还需要把「省电策略 / 后台运行」一并放开）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Reminder.AutoStartResult.APP_DETAIL -> {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "本机没能直达自启动管理页，已改为打开应用详情页。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Reminder.AutoStartResult.FAILED -> {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "无法自动跳转系统设置。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    null -> Unit
                }
                // 手动路径始终显示：即使成功跳到厂商页，用户也常常在那一堆开关里
                // 找不到「自启动」到底在哪（尤其是把自启动藏在「应用启动管理」
                // 或「耗电管理」里的 ROM）。
                Spacer(Modifier.height(8.dp))
                Text(
                    "手动路径：${Reminder.autoStartManualHint()}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // —— 诊断提醒 ——
                // 不用等到整点：直接走一遍完整的触发逻辑（含续排），
                // 把「做了什么/为什么没发」显示出来，一眼看出断在哪一环。
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                SettingLabel("诊断提醒")
                Text(
                    "不用等到整点，立即按真实流程走一遍：会检查开关、权限、" +
                        "免打扰、暂停与当日记录，并把结果与下一步排程显示出来。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                var diagResult by remember { mutableStateOf<String?>(null) }
                OutlinedButton(
                    onClick = {
                        val r = Reminder.onTick(context)
                        diagResult = r
                        // 顺手刷新几项会变化的状态
                        ignoringBattery = Reminder.isIgnoringBatteryOptimizations(context)
                        exactAlarmsGranted = Reminder.canScheduleExactAlarms(context)
                        notifGranted = Reminder.hasNotificationPermission(context)
                    },
                    modifier = Modifier.pressBounce(pressedScale = 0.94f)
                ) { Text("模拟一次整点触发") }
                diagResult?.let { r ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "结果：$r",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // 记录
        SettingsSection("记录", cornerDp = settings.cornerLevel.dp()) {
            SettingLabel("心情标签")
            Text(
                "可增删改：名称、表情、颜色与分值",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { moodEditorOpen = true },
                modifier = Modifier.pressBounce(pressedScale = 0.94f)
            ) {
                Icon(Icons.Default.Edit, null)
                Spacer(Modifier.width(6.dp))
                Text("管理心情标签（${moods.size} 个）")
            }

            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            SettingLabel("默认心情")
            Text(
                "打开记录弹窗时预先选中的心情",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            // 用 FlowRow：心情标签较多时自动换行，避免固定单行被挤扁或溢出
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                moods.forEach { m ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .widthIn(min = 58.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .then(
                                if (settings.defaultMoodId == m.id)
                                    Modifier.background(m.color.copy(alpha = .25f))
                                else Modifier
                            )
                            .pressBounce(pressedScale = 0.9f)
                            .clickable { store.setDefaultMood(m.id); android.widget.Toast.makeText(context, "默认心情：${m.label}", android.widget.Toast.LENGTH_SHORT).show() }
                            .padding(6.dp)
                    ) {
                        Text(m.emoji, fontSize = 25.sp)
                        Text(m.label, fontSize = 10.sp)
                    }
                }
            }
        }

        // 日历
        SettingsSection("日历与启动", cornerDp = settings.cornerLevel.dp()) {
            SwitchRow(
                title = "格子里显示心情表情",
                subtitle = "关闭后日历只显示日期，界面更清爽",
                checked = settings.calendarShowEmoji,
                onCheckedChange = { store.setCalendarShowEmoji(it) }
            )
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            SwitchRow(
                title = "格子里显示备注",
                subtitle = "有备注时在日历格子里显示一行摘要",
                checked = settings.calendarShowNote,
                onCheckedChange = { store.setCalendarShowNote(it) }
            )
            var moreCalendar by remember { mutableStateOf(false) }
            Spacer(Modifier.height(8.dp))
            TextButton(
                onClick = { moreCalendar = !moreCalendar },
                modifier = Modifier.pressBounce(pressedScale = 0.94f)
            ) {
                Text(if (moreCalendar) "收起更多日历设置 ▲" else "更多日历设置 ▼")
            }
            if (moreCalendar) {
                SettingLabel("每周起始日")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = settings.weekStart == WeekStart.SUNDAY,
                        onClick = { store.setWeekStart(WeekStart.SUNDAY); android.widget.Toast.makeText(context, "已设为周日起始", android.widget.Toast.LENGTH_SHORT).show() },
                        label = { Text("周日") },
                        modifier = Modifier.pressBounce(pressedScale = 0.94f)
                    )
                    FilterChip(
                        selected = settings.weekStart == WeekStart.MONDAY,
                        onClick = { store.setWeekStart(WeekStart.MONDAY); android.widget.Toast.makeText(context, "已设为周一起始", android.widget.Toast.LENGTH_SHORT).show() },
                        label = { Text("周一") },
                        modifier = Modifier.pressBounce(pressedScale = 0.94f)
                    )
                }

                // —— 点日历某天时 ——
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                SettingLabel("点日历某天时")
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = settings.calendarTapAction == CalendarTapAction.OPEN_DAY_BOARD,
                        onClick = { store.setCalendarTapAction(CalendarTapAction.OPEN_DAY_BOARD) },
                        label = { Text("展开 24 小时") },
                        modifier = Modifier.pressBounce(pressedScale = 0.94f)
                    )
                    FilterChip(
                        selected = settings.calendarTapAction == CalendarTapAction.QUICK_LOG_NOW,
                        onClick = { store.setCalendarTapAction(CalendarTapAction.QUICK_LOG_NOW) },
                        label = { Text("直接记录此刻") },
                        modifier = Modifier.pressBounce(pressedScale = 0.94f)
                    )
                }

                // —— 启动时打开 ——
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                SettingLabel("启动时打开")
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StartTab.entries.forEach { t ->
                        FilterChip(
                            selected = settings.startTab == t,
                            onClick = {
                                store.setStartTab(t)
                                android.widget.Toast.makeText(context, "启动时打开：${t.label()}", android.widget.Toast.LENGTH_SHORT).show()
                            },
                            label = { Text(t.label()) },
                            modifier = Modifier.pressBounce(pressedScale = 0.94f)
                        )
                    }
                }
            }
        }

        // 数据
        SettingsSection("数据", cornerDp = settings.cornerLevel.dp()) {
            Text("共 $recordCount 条心情记录")
            Text(
                "数据只保存在本机，未开启云备份",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { clearConfirm = true },
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                ),
                modifier = Modifier.pressBounce(pressedScale = 0.94f)
            ) {
                Icon(com.mooddiary.app.icons.ExtraIcons.DeleteForever, null)
                Spacer(Modifier.width(6.dp))
                Text("清空所有记录")
            }
        }

        // 关于
        SettingsSection("关于", cornerDp = settings.cornerLevel.dp()) {
            Text("心情日记", fontWeight = FontWeight.Bold)
            Text(
                "版本 ${BuildConfig.VERSION_NAME}（versionCode ${BuildConfig.VERSION_CODE}）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "按小时记录心情，数据全部留在本机。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    hourPicker?.let { (which, value) ->
        HourPickerDialog(
            title = if (which == "start") "免打扰开始时间" else "免打扰结束时间",
            initial = value,
            onDismiss = { hourPicker = null },
            onPick = { h ->
                hourPicker = null
                if (which == "start") store.setQuietRange(h, settings.quietEnd)
                else store.setQuietRange(settings.quietStart, h)
            }
        )
    }

    if (pauseCustomOpen) {
        PauseDurationDialog(
            onDismiss = { pauseCustomOpen = false },
            onPick = { days ->
                pauseCustomOpen = false
                store.pauseReminder(days)
                android.widget.Toast.makeText(
                    context, "已暂停提醒 $days 天", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        )
    }

    if (quickDaysEditOpen) {
        QuickDaysEditDialog(
            current = settings.pauseQuickDays,
            onDismiss = { quickDaysEditOpen = false },
            onSave = { days ->
                quickDaysEditOpen = false
                store.setPauseQuickDays(days)
            }
        )
    }

    if (weeklyQuietOpen) {
        WeeklyQuietRangeDialog(
            initial = settings.reminderQuietRange,
            onDismiss = { weeklyQuietOpen = false },
            onSave = { range ->
                weeklyQuietOpen = false
                store.setReminderQuietRange(range)
            }
        )
    }

    if (moodEditorOpen) {
        MoodEditorDialog(onClose = { moodEditorOpen = false })
    }

    if (clearConfirm) {
        AlertDialog(
            onDismissRequest = { clearConfirm = false },
            title = { Text("清空所有记录？") },
            text = { Text("将删除全部 $recordCount 条心情记录，且无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    clearConfirm = false
                    onClearAll()
                }) { Text("确认清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { clearConfirm = false }) { Text("取消") } }
        )
    }
}

private fun hourText(hour: Int) = String.format(Locale.CHINA, "%02d:00", hour)

/**
 * 玻璃拟态面板。
 *
 * 关键：面板必须比页面背景**更亮或更暗、且带一点强调色染色**，
 * 否则同色半透明叠在同色上等于没有效果（上一版就是这样，完全看不出来）。
 * 这里用「强调色轻染 + 白色高光」制造与背景的差异，
 * 再配受光描边和顶部反光，形成磨砂玻璃观感。
 *
 * 注：真正的背景模糊需 API 31+，此处用渐变与描边模拟，全版本观感一致。
 */
@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    /** 圆角大小（dp）。由设置决定，默认 22dp */
    cornerDp: Int = 22,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerDp.dp)
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    val accent = scheme.primary
    // 纯黑模式判定：surface 几乎无亮度时，页面背景是纯黑，面板必须靠自身
    // 的明度台阶而不是「比背景深色一点」来区分，否则会和背景糊成一片。
    val pureBlack = dark && scheme.surface.luminance() < 0.005f

    // 玻璃基底。
    // 深色下不能用 surface（纯黑模式下是 #000000）当基底——强调色 16% 叠在纯黑上
    // 只比页面渐变亮 1.05 倍，肉眼分不出面板边界。改用 surfaceContainer，
    // 它本身就是「比背景高一阶的容器面」，再叠强调色就有清晰的悬浮感。
    val base = if (dark) scheme.surfaceContainer else scheme.surface

    // 玻璃主体：强调色轻染 + 白/黑偏移，确保与页面背景有可见差异
    val glassTop = if (dark) {
        accent.copy(alpha = if (pureBlack) 0.20f else 0.16f).compositeOver(base)
    } else {
        Color.White.copy(alpha = 0.90f).compositeOver(accent.copy(alpha = 0.10f))
    }
    val glassBottom = if (dark) {
        accent.copy(alpha = if (pureBlack) 0.08f else 0.06f).compositeOver(base)
    } else {
        Color.White.copy(alpha = 0.62f).compositeOver(accent.copy(alpha = 0.05f))
    }

    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    listOf(glassTop, glassBottom)
                ),
                shape
            )
            // 顶部反光：一条极窄的亮带，模拟玻璃上缘受光
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    0.0f to Color.White.copy(alpha = if (dark) 0.10f else 0.55f),
                    0.06f to Color.Transparent
                ),
                shape
            )
            .border(
                1.dp,
                androidx.compose.ui.graphics.Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = if (dark) 0.26f else 0.95f),
                        accent.copy(alpha = 0.28f),
                        Color.White.copy(alpha = if (dark) 0.10f else 0.45f)
                    )
                ),
                shape
            )
    ) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable
private fun SettingsSection(
    title: String,
    cornerDp: Int = 22,
    content: @Composable ColumnScope.() -> Unit
) {
    GlassPanel(
        modifier = Modifier.padding(bottom = 16.dp),
        cornerDp = cornerDp
    ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(12.dp))
            content()
    }
}

/**
 * 可折叠的分区：标题行始终可见，点击展开/收起细节内容。
 * 用于把低频设置（高级外观、提醒排查、日历细节）从首屏收起，
 * 功能一个不删，只是默认不占屏幕。
 */
@Composable
private fun CollapsibleSection(
    title: String,
    subtitle: String? = null,
    initiallyExpanded: Boolean = false,
    cornerDp: Int = 22,
    content: @Composable ColumnScope.() -> Unit
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    GlassPanel(
        modifier = Modifier.padding(bottom = 16.dp),
        cornerDp = cornerDp
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .pressBounce(pressedScale = 0.98f)
                .clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Icon(
                imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = if (expanded) "收起" else "展开",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (expanded) {
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun SettingLabel(text: String) {
    Text(text, fontWeight = FontWeight.Medium)
}

/**
 * 一行权限状态：左侧名称 + 说明 + 已授予/待开启标记，右侧「去开启」按钮。
 * 已授予时按钮收起、只留一个绿色对勾，避免用户反复点已经开好的权限。
 */
@Composable
private fun PermissionRow(
    name: String,
    granted: Boolean,
    why: String,
    actionText: String,
    onAction: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                if (granted) "$name ✓" else name,
                fontWeight = FontWeight.Medium,
                color = if (granted) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface
            )
            Text(
                if (granted) "已开启" else why,
                style = MaterialTheme.typography.bodySmall,
                color = if (granted) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (!granted) {
            Spacer(Modifier.width(10.dp))
            TextButton(
                onClick = onAction,
                modifier = Modifier.pressBounce(pressedScale = 0.94f)
            ) { Text(actionText) }
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .pressBounce(pressedScale = 0.97f),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun HourButton(
    label: String,
    hour: Int,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.pressBounce(pressedScale = 0.94f)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(hourText(hour), fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * 编辑快捷暂停天数：勾选要显示为按钮的天数（1-30，最多 5 个）。
 * 用户点快捷按钮直接暂停对应天数，不用每次都开滑杆。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickDaysEditDialog(
    current: List<Int>,
    onDismiss: () -> Unit,
    onSave: (List<Int>) -> Unit
) {
    val selected = remember { mutableStateListOf<Int>().apply { addAll(current) } }
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("快捷天数") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "勾选要显示为快捷按钮的天数（最多 5 个）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    (1..30).forEach { d ->
                        val checked = d in selected
                        FilterChip(
                            selected = checked,
                            onClick = {
                                if (checked) {
                                    selected.remove(d)
                                } else if (selected.size < 5) {
                                    selected.add(d)
                                } else {
                                    android.widget.Toast.makeText(
                                        ctx, "最多选 5 个",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            label = { Text("$d") },
                            modifier = Modifier.pressBounce(pressedScale = 0.94f)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    // 空选择退回默认，避免快捷区变成一片空白
                    onSave(
                        selected.sorted().ifEmpty { AppSettings.DEFAULT_PAUSE_QUICK_DAYS }
                    )
                }
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

/**
 * 自定义暂停天数：1-30 天。
 *
 * 用滑杆而不是输入框：天数是个连续的小范围值，滑杆一划就到、
 * 不用弹键盘，误输入也不可能（输入框要额外处理空值/超范围/非数字）。
 */
@Composable
private fun PauseDurationDialog(
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit
) {
    var days by remember { mutableIntStateOf(3) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("暂停几天") },
        text = {
            Column {
                Text(
                    "暂停期间整点不发通知，到期自动恢复。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
                Text("$days 天", fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Spacer(Modifier.height(8.dp))
                Slider(
                    value = days.toFloat(),
                    onValueChange = { days = it.roundToInt().coerceIn(1, 30) },
                    valueRange = 1f..30f,
                    steps = 28    // 1..30 之间有 28 个中间刻度，保证只能落在整数天
                )
                Text(
                    "1 到 30 天",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onPick(days) }) { Text("暂停 $days 天") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

/**
 * 编辑「每周固定静默区间」：选起始星期+小时、结束星期+小时。
 *
 * 这是一个跨周连续区间，不是「按整天跳过」——后者表达不了
 * 「周一 05:00 到周五 17:00」这种跨越多天的场景。
 * 保存前会做合理性提示：起止完全相同等于没设，直接禁用保存。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WeeklyQuietRangeDialog(
    initial: WeeklyQuietRange?,
    onDismiss: () -> Unit,
    onSave: (WeeklyQuietRange) -> Unit
) {
    var startDow by remember { mutableStateOf(initial?.startDow ?: 1) }
    var startHour by remember { mutableStateOf(initial?.startHour ?: 5) }
    var endDow by remember { mutableStateOf(initial?.endDow ?: 5) }
    var endHour by remember { mutableStateOf(initial?.endHour ?: 17) }
    // 二级选择器：null=关闭；否则说明在选哪一项
    var picking by remember { mutableStateOf<String?>(null) }

    val draft = WeeklyQuietRange(startDow, startHour, endDow, endHour)
    val samePoint = draft.isEmpty

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("每周固定不提醒时段") },
        text = {
            Column {
                Text(
                    "设置一段每周重复的静默时间，精确到小时，可跨越周末。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                // 起始
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("从", fontWeight = FontWeight.Medium)
                    DOWButton(startDow, Modifier.weight(1f)) { picking = "startDow" }
                    HourButton("", startHour, Modifier.weight(1f)) { picking = "startHour" }
                }
                Spacer(Modifier.height(8.dp))
                // 结束
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("到", fontWeight = FontWeight.Medium)
                    DOWButton(endDow, Modifier.weight(1f)) { picking = "endDow" }
                    HourButton("", endHour, Modifier.weight(1f)) { picking = "endHour" }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "即 ${draft.describe()} 之间不提醒",
                    style = MaterialTheme.typography.bodySmall
                )
                when {
                    samePoint -> {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "起止完全相同，等于没有设置。请调整后再保存。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    draft.crossesWeek -> {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "结束在开始之前，表示跨越周末：这段区间会覆盖本周大部分时间，请确认。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(draft) },
                enabled = !samePoint
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )

    // 星期选择
    val dowTarget = when (picking) {
        "startDow" -> true
        "endDow" -> false
        else -> null
    }
    if (dowTarget != null) {
        DowPickerDialog(
            title = if (dowTarget) "起始星期" else "结束星期",
            initial = if (dowTarget) startDow else endDow,
            onDismiss = { picking = null },
            onPick = { d ->
                picking = null
                if (dowTarget) startDow = d else endDow = d
            }
        )
    }

    // 小时选择
    when (picking) {
        "startHour" -> HourPickerDialog(
            title = "起始小时",
            initial = startHour,
            onDismiss = { picking = null },
            onPick = { h -> picking = null; startHour = h }
        )
        "endHour" -> HourPickerDialog(
            title = "结束小时",
            initial = endHour,
            onDismiss = { picking = null },
            onPick = { h -> picking = null; endHour = h }
        )
    }
}

/** 星期按钮：显示「周X」并触发选择 */
@Composable
private fun DOWButton(dow: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.pressBounce(pressedScale = 0.94f)
    ) {
        Text(WeeklyQuietRange.dowLabel(dow), fontWeight = FontWeight.Bold)
    }
}

/** 星期选择对话框 */
@Composable
private fun DowPickerDialog(
    title: String,
    initial: Int,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                (1..7).forEach { d ->
                    val selected = d == initial
                    TextButton(
                        onClick = { onPick(d) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.textButtonColors(
                            containerColor = if (selected) MaterialTheme.colorScheme.primary
                            else Color.Transparent,
                            contentColor = if (selected) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurface
                        )
                    ) { Text(WeeklyQuietRange.dowLabel(d)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun HourPickerDialog(
    title: String,
    initial: Int,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.height(300.dp)
            ) {
                items((0..23).toList()) { h ->
                    val selected = h == initial
                    TextButton(
                        onClick = { onPick(h) },
                        colors = ButtonDefaults.textButtonColors(
                            containerColor = if (selected) MaterialTheme.colorScheme.primary
                            else androidx.compose.ui.graphics.Color.Transparent,
                            contentColor = if (selected) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurface
                        )
                    ) { Text(hourText(h)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}


/**
 * 心情标签管理：增删改 + 长按拖动排序。
 *
 * 编辑的是一份本地副本，点「保存」才写回并持久化，
 * 避免边改边写导致历史记录引用的 id 中途失效。
 *
 * 排序交互：长按任意一行可拖动换位（点按仍是编辑、右侧按钮仍是删除）。
 * 静止行的让位使用 LazyColumn 的 animateItemPlacement，根据每行真实测量的
 * 位置与高度平滑移动；被拖行通过 viewport 绝对目标中心跟手。
 * 不再手工估算行高、累加相邻行偏移或在换位后重置坐标基准，
 * 避免不同高度、快速跨行和布局动画期间产生瞬移、过冲或逐次漂移。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MoodEditorDialog(
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var draft by remember { mutableStateOf(moods.toList()) }
    var editing by remember { mutableStateOf<Mood?>(null) }
    // 在 composable 上下文里先取出，供 onClick 等非 composable 闭包使用
    val accentColor = MaterialTheme.colorScheme.primary
    val haptic = LocalHapticFeedback.current

    val listState = rememberLazyListState()
    var draggingId by remember { mutableStateOf<Int?>(null) }
    // 被拖行的目标中心（LazyColumn viewport 绝对坐标）。
    // 行换槽位时不重置它；由当前 LazyListItemInfo.offset 计算相对槽位偏移，
    // 因此 placement animation 期间被拖行仍稳定跟手，不会重算基准而跳动。
    var dragTargetCenter by remember { mutableFloatStateOf(0f) }
    // 松手回弹：拖动中的 translation 直接从非零跳回 0 会「闪一下」，
    // 用 Animatable 把它平滑滑回 0，与静止行的 placement 动画观感一致。
    // 注意必须记录「哪一行」在回弹：若只用一个 Boolean，松手瞬间所有行
    // 都会套用同一个 translationY，整列会一起跳。
    val settleAnim = remember { Animatable(0f) }
    var settlingId by remember { mutableStateOf<Int?>(null) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("心情标签") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    "点按编辑，长按拖动可调整顺序（保存后生效）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                // LazyColumn + 稳定 key 让 Compose 按每行的真实测量高度处理位置动画，
                // 不再手工估计行高或补偿偏移（手写补偿正是先前动画错位/过冲的根源）。
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    items(items = draft, key = { it.id }) { m ->
                    val isDragging = draggingId == m.id
                    val draggedInfo = if (isDragging) {
                        listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == m.id }
                    } else null
                    // 拖动目标保持为 viewport 绝对坐标；每次 LazyColumn 布局更新后，
                    // 被拖行的 translation 由「目标中心 - 当前槽位中心」推导。
                    // 静止行由 animateItemPlacement 处理，二者不叠加。
                    val draggedTranslationY = when {
                        isDragging -> draggedInfo?.let { info ->
                            dragTargetCenter - (info.offset + info.size / 2f)
                        } ?: 0f
                        // 只有松手的那一行参与回弹，避免整列一起位移
                        settlingId == m.id -> settleAnim.value
                        else -> 0f
                    }
                    // 让位动画只作用于相邻静止项。被拖项本身直接跟手；若也套
                    // animateItemPlacement，它会同时被布局动画和 translationY 移动，
                    // 两套位移叠加会造成拖动时抖动/跳位。
                    val placementModifier = if (isDragging) Modifier else Modifier.animateItemPlacement(
                        animationSpec = tween(
                            durationMillis = 220,
                            easing = FastOutSlowInEasing
                        )
                    )
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .then(placementModifier)
                            .graphicsLayer {
                                // 被拖行始终处于「按下位置 + 手指累计移动」；
                                // 预先按当前 LazyList 槽位计算偏移，避免手写高度补偿。
                                // 其他行的移动完全交由 animateItemPlacement。
                                translationY = draggedTranslationY
                                if (isDragging) {
                                    scaleX = 1.02f
                                    scaleY = 1.02f
                                    alpha = 0.92f
                                }
                            }
                            .zIndex(if (isDragging) 1f else 0f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (isDragging) accentColor.copy(alpha = 0.10f)
                                else Color.Transparent
                            )
                            .pointerInput(m.id) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        draggingId = m.id
                                        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == m.id }
                                        dragTargetCenter = item?.let { it.offset + it.size / 2f } ?: 0f
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    onDrag = { change, amount ->
                                        change.consume()
                                        dragTargetCenter += amount.y
                                        val index = draft.indexOfFirst { it.id == m.id }
                                        val infos = listState.layoutInfo.visibleItemsInfo
                                        if (index >= 0) {
                                            // 目标中心是 viewport 绝对坐标；从当前可见项中找
                                            // 指针已经越过的最远项。能快速跨多行，且每行边界
                                            // 使用 LazyList 实测 offset/size，不估算高度。
                                            val indexById = draft.withIndex().associate { it.value.id to it.index }
                                            val crossed = infos.mapNotNull { info ->
                                                val itemIndex = indexById[info.key] ?: return@mapNotNull null
                                                if (itemIndex == index) return@mapNotNull null
                                                val midpoint = info.offset + info.size / 2f
                                                val passed = if (amount.y > 0f) {
                                                    itemIndex > index && dragTargetCenter > midpoint
                                                } else {
                                                    amount.y < 0f && itemIndex < index && dragTargetCenter < midpoint
                                                }
                                                if (passed) itemIndex else null
                                            }
                                            val targetIndex = if (crossed.isEmpty()) index else if (amount.y > 0f) {
                                                crossed.maxOrNull() ?: index
                                            } else {
                                                crossed.minOrNull() ?: index
                                            }
                                            if (targetIndex != index) {
                                                draft = draft.toMutableList().apply {
                                                    add(targetIndex, removeAt(index))
                                                }
                                            }
                                        }
                                    },
                                    onDragEnd = {
                                        // 记录松手瞬间的偏移，交给 Animatable 平滑归零，
                                        // 避免被拖行从手指位置瞬间跳回槽位。
                                        // 只标记这一行 id，其他行不参与回弹。
                                        val info = listState.layoutInfo.visibleItemsInfo
                                            .firstOrNull { it.key == m.id }
                                        val residual = if (info != null) {
                                            dragTargetCenter - (info.offset + info.size / 2f)
                                        } else 0f
                                        settleJob?.cancel()
                                        settleJob = scope.launch {
                                            // 必须先把回弹起点对齐到当前手指位置，再切出拖动态：
                                            // 若先清 draggingId，中间可能有一帧 translationY=0，
                                            // 被拖行会先闪回槽位再弹一次。
                                            settleAnim.snapTo(residual)
                                            draggingId = null
                                            settlingId = m.id
                                            settleAnim.animateTo(
                                                0f,
                                                tween(220, easing = FastOutSlowInEasing)
                                            )
                                            settlingId = null
                                        }
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    onDragCancel = {
                                        val info = listState.layoutInfo.visibleItemsInfo
                                            .firstOrNull { it.key == m.id }
                                        val residual = if (info != null) {
                                            dragTargetCenter - (info.offset + info.size / 2f)
                                        } else 0f
                                        settleJob?.cancel()
                                        settleJob = scope.launch {
                                            settleAnim.snapTo(residual)
                                            draggingId = null
                                            settlingId = m.id
                                            settleAnim.animateTo(
                                                0f,
                                                tween(220, easing = FastOutSlowInEasing)
                                            )
                                            settlingId = null
                                        }
                                    }
                                )
                            }
                            .clickable {
                                val cur = editing
                                if (cur != null && draft.none { it.id == cur.id }) {
                                    draft = draft + cur
                                }
                                editing = m
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(m.color),
                            contentAlignment = Alignment.Center
                        ) { Text(m.emoji, fontSize = 16.sp) }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.label, fontWeight = FontWeight.Medium)
                            Text(
                                "分值 ${m.score}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = {
                            if (draft.size <= 2) {
                                android.widget.Toast.makeText(
                                    context, "至少保留 2 个心情",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                draft = draft.filter { it.id != m.id }
                                if (editing?.id == m.id) editing = null
                            }
                        }) {
                            Icon(Icons.Default.Delete, "删除", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                    HorizontalDivider()
                    }
                }

                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        // 先把正在编辑的心情落进 draft（若它还没在列表里，
                        // 说明是刚添加、尚未保存的新心情——直接切换 editing
                        // 会把它整个丢掉）。
                        val cur = editing
                        if (cur != null && draft.none { it.id == cur.id }) {
                            draft = draft + cur
                        }
                        // 传 Context：id 计数器持久化。max+1 会在
                        // 「删掉最大 id 的心情后再新增」时复用旧 id，
                        // 导致历史记录被重新归属到新心情（详见 nextMoodId 注释）。
                        editing = Mood(
                            id = nextMoodId(context),
                            label = "新心情",
                            emoji = "🙂",
                            color = accentColor,
                            score = 3
                        )
                    },
                    modifier = Modifier.fillMaxWidth().pressBounce(pressedScale = 0.96f)
                ) {
                    Icon(Icons.Default.Add, null)
                    Spacer(Modifier.width(6.dp))
                    Text("添加心情")
                }

                if (editing != null) {
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(12.dp))
                    MoodEditForm(
                        mood = editing!!,
                        onChange = { editing = it }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val merged = draft.map { d ->
                    editing?.takeIf { it.id == d.id } ?: d
                }.let { list ->
                    // 新添加的（id 不在 draft 中）需要并入
                    val e = editing
                    if (e != null && list.none { it.id == e.id }) list + e else list
                }
                applyMoods(merged)
                MoodCatalog.save(context, merged)
                android.widget.Toast.makeText(
                    context, "已保存", android.widget.Toast.LENGTH_SHORT
                ).show()
                onClose()
            }) { Text("保存") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    MoodCatalog.reset(context)
                    applyMoods(defaultMoods)
                    android.widget.Toast.makeText(
                        context, "已恢复默认", android.widget.Toast.LENGTH_SHORT
                    ).show()
                    onClose()
                }) { Text("恢复默认") }
                TextButton(onClick = onClose) { Text("取消") }
            }
        }
    )
}

/** 单个心情的编辑表单 */
/**
 * 检测某个表情能否被系统字体渲染。
 *
 * 通知里的表情由 SystemUI 渲染，若系统字体缺少对应字形会显示为
 * 空白或方框（例如 🫠 属 Emoji 14.0，需 Android 12L+ 才有字形）。
 * 用它可以在用户选择表情时提前告知风险，而不是等显示在通知里才发现。
 */
internal fun isEmojiRenderable(emoji: String): Boolean {
    if (emoji.isBlank()) return false
    return runCatching {
        android.graphics.Paint().hasGlyph(emoji)
    }.getOrDefault(true)   // 检测失败时按「可用」处理，避免误报
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MoodEditForm(
    mood: Mood,
    onChange: (Mood) -> Unit
) {
    val presets = listOf(
        // 仅使用 Emoji 4.0（Android 7.0）及更早就有的码点。
        // 本项目 minSdk = 24，更新的 emoji 在老设备上没有字形，
        // 会被渲染成空白或豆腐块（例如 🫠 属 Emoji 14.0，需 Android 12L+）。
        "😄", "😌", "😐", "😔", "😡", "😴", "🤔", "😢",
        "😰", "😤", "😶", "🙃", "😊", "😍", "😭", "😅"
    )
    val colors = listOf(
        0xFFFFB300, 0xFF43A047, 0xFF78909C, 0xFF42A5F5, 0xFFEF5350,
        0xFFAB47BC, 0xFF26A69A, 0xFFEC407A, 0xFF7E57C2, 0xFF8D6E63
    )

    // 名称含换行或 \u0001（存储分隔符）会破坏 MoodCatalog 的行/字段结构：
    // 解析时该行会被丢弃，用户的心情在重启后消失。在输入处直接剔除。
    // （singleLine=true 只挡住键盘回车，粘贴进来的换行仍会进文本。）
    fun sanitizeLabel(raw: String) = raw.replace("\n", " ").replace("\r", " ").replace("\u0001", " ")

    Column {
        OutlinedTextField(
            value = mood.label,
            onValueChange = { onChange(mood.copy(label = sanitizeLabel(it))) },
            label = { Text("名称") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        Text("表情", style = MaterialTheme.typography.bodySmall)
        // 当前表情若无法被系统字体渲染则明确提示，
        // 避免用户选了一个自己手机上显示不出来的表情（通知里会更明显）
        if (!isEmojiRenderable(mood.emoji)) {
            Spacer(Modifier.height(6.dp))
            Text(
                "当前表情（${mood.emoji}）在本设备上无法显示为图形，" +
                    "可能显示为空白或方框，建议从下方另选一个。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            presets.forEach { e ->
                FilterChip(
                    selected = mood.emoji == e,
                    onClick = { onChange(mood.copy(emoji = e)) },
                    label = { Text(e, fontSize = 16.sp) },
                    modifier = Modifier.pressBounce(pressedScale = 0.9f)
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("颜色", style = MaterialTheme.typography.bodySmall)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            colors.forEach { c ->
                val col = Color(c)
                Box(
                    Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(col)
                        .pressBounce(pressedScale = 0.85f)
                        .clickable { onChange(mood.copy(color = col)) }
                        .then(
                            if (mood.color.value == col.value)
                                Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                            else Modifier
                        )
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("分值 ${mood.score}（用于趋势统计）", style = MaterialTheme.typography.bodySmall)
        Slider(
            value = mood.score.toFloat(),
            onValueChange = { onChange(mood.copy(score = it.roundToInt().coerceIn(1, 5))) },
            valueRange = 1f..5f,
            steps = 3
        )
    }
}
