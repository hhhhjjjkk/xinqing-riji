package com.mooddiary.app

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.util.Calendar
import java.util.Locale

/**
 * 每小时心情提醒的调度与发送。
 *
 * 通知直接内嵌 5 个表情按钮，点一下就记录当前小时心情，不跳转 app。
 */
object Reminder {

    const val CHANNEL_ID = "mood_hourly_reminder"
    private const val REQ_ALARM = 9001
    /** 无精确闹钟权限时的触发窗口（15 分钟） */
    private const val WINDOW_MS = 15 * 60 * 1000L
    /** 通知里的心情按钮槽位数（与布局中的槽位数量一致；引用统一常量，避免多处各写） */
    private val SLOT_COUNT = SettingsStore.NOTIFY_MOOD_MAX
    /** 通知快速记录 PendingIntent 的 requestCode 基址（与 REQ_ALARM 等拉开距离） */
    private const val RC_QUICK_MOOD_BASE = 10000

    /**
     * 通知 id。把「一年中的第几天」纳入，使每天的 id 都不相同。
     *
     * 原先直接用 hour 作为 id：跨天后同一个整点会复用相同 id，
     * 从而替换掉昨天那条还没被划掉的通知，导致旧提醒无声消失。
     *
     * date 必须传「发通知时」的日期，不能在点击/取消时重新取 now()：
     * 23:00 的通知拖到次日 00:05 才点，dayOfYear 已变化，
     * 用新日期算出的 id 取消不掉旧通知，通知可被反复点击、重复写库。
     */
    fun notificationId(date: LocalDate, hour: Int): Int =
        date.dayOfYear * 100 + hour

    /** 展开态槽位的编译期 id 表（顺序与布局 slot_0..9 一致，两行各 5 个） */
    private val SLOT_BTN_IDS = intArrayOf(
        R.id.btn_slot_0, R.id.btn_slot_1, R.id.btn_slot_2, R.id.btn_slot_3, R.id.btn_slot_4,
        R.id.btn_slot_5, R.id.btn_slot_6, R.id.btn_slot_7, R.id.btn_slot_8, R.id.btn_slot_9
    )
    private val SLOT_EMOJI_IDS = intArrayOf(
        R.id.emoji_slot_0, R.id.emoji_slot_1, R.id.emoji_slot_2, R.id.emoji_slot_3, R.id.emoji_slot_4,
        R.id.emoji_slot_5, R.id.emoji_slot_6, R.id.emoji_slot_7, R.id.emoji_slot_8, R.id.emoji_slot_9
    )
    private val SLOT_LABEL_IDS = intArrayOf(
        R.id.label_slot_0, R.id.label_slot_1, R.id.label_slot_2, R.id.label_slot_3, R.id.label_slot_4,
        R.id.label_slot_5, R.id.label_slot_6, R.id.label_slot_7, R.id.label_slot_8, R.id.label_slot_9
    )
    /** 折叠态槽位（只有 5 个，且只显示表情） */
    private val COMPACT_BTN_IDS = intArrayOf(
        R.id.c_btn_0, R.id.c_btn_1, R.id.c_btn_2, R.id.c_btn_3, R.id.c_btn_4
    )
    private val COMPACT_EMOJI_IDS = intArrayOf(
        R.id.c_emoji_0, R.id.c_emoji_1, R.id.c_emoji_2, R.id.c_emoji_3, R.id.c_emoji_4
    )
    /** 折叠态一行最多显示的表情数 */
    private val COMPACT_SLOT_COUNT = COMPACT_BTN_IDS.size

    /** 整点触发广播 */
    const val ACTION_TICK = "com.mooddiary.app.ACTION_REMINDER_TICK"
    /** 在通知里点表情的快速记录广播 */
    const val ACTION_QUICK_MOOD = "com.mooddiary.app.ACTION_QUICK_MOOD"
    const val EXTRA_MOOD_ID = "extra_mood_id"
    const val EXTRA_HOUR = "extra_hour"
    /**
     * 快速记录的目标日期（yyyy-MM-dd）。随 extras 在发通知时写入。
     * 点击时再取 now() 会把跨午夜点击的记录写到错误的一天（见 notificationId 注释）。
     */
    const val EXTRA_DATE = "extra_date"

    /**
     * 通知里的表情按钮。按分值倒序，最多 5 个（RemoteViews 布局只有 5 个槽位）。
     * 跟随用户自定义的心情目录，而不是写死的 5 个内置心情。
     */
    /**
     * 通知里要显示的心情（最多 [SLOT_COUNT] 个，受通知布局槽位限制）。
     *
     * 优先级：
     * 1. 若用户在设置里指定了「通知显示的心情」，按指定顺序取
     * 2. 否则自动取分值最高的若干个
     *
     * 注意必须过滤掉当前目录中已不存在的心情，避免出现空白按钮。
     */
    private fun notificationMoods(context: Context): List<Mood> {
        // 关键：不能只依赖全局状态 moods。
        // moods 仅在 MainActivity.onCreate 里由 MoodCatalog.load 初始化，
        // 而本项目没有自定义 Application 类；开机 BOOT_COMPLETED、
        // 或进程被杀后的整点广播会新建进程且不经过 MainActivity，
        // 此时 moods 还是内置默认(1..5)，用户在设置里勾选的自定义心情
        // 会全部查不到，导致通知退回默认心情——本次修复也就失效了。
        // 因此这里自行从存储载入一次自定义目录。
        val custom = MoodCatalog.load(context)
        val source = (custom ?: moods).ifEmpty { defaultMoods }
        val byId = source.associateBy { it.id }

        val picked = SettingsStore(context).current().notifyMoodIds
            .mapNotNull { byId[it] }        // 过滤已删除的心情
            .take(SLOT_COUNT)

        return picked.ifEmpty {
            source.sortedByDescending { it.score }.take(SLOT_COUNT)
        }
    }

    /**
     * 开关状态的唯一真值在 SettingsStore 的 "app_settings"（key: reminder_enabled）。
     *
     * 此前这里另开一个 "settings" 文件存自己的 KEY_ENABLED，与设置页写入的
     * "app_settings" 是两份互不相干的真值：onTick 读到旧文件里的 false 就直接
     * return，于是无论是否加入电池优化白名单都不会响。现统一读取同一份配置。
     */
    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(SettingsStore.PREFS, Context.MODE_PRIVATE)
            .getBoolean(SettingsStore.KEY_REMINDER, false)

    /** 只负责排程/取消闹钟；开关状态本身由 SettingsStore 持有 */
    fun setEnabled(context: Context, enabled: Boolean) {
        if (enabled) {
            ensureChannel(context)
            schedule(context)
        } else {
            cancel(context)
        }
    }

    fun rescheduleIfEnabled(context: Context) {
        if (isEnabled(context)) {
            ensureChannel(context)
            schedule(context)
        }
    }

    
    /**
     * 跳转结果，供界面区分「已打开厂商自启动页」「已打开应用详情页」和「完全失败」，
     * 从而在失败时给出可照着做的手动路径，而不是点了没反应。
     */
    enum class AutoStartResult {
        /** 华为/荣耀：通过系统 provider 直接开启成功，无需用户再操作 */
        ENABLED_DIRECTLY,
        /** 已跳到厂商自启动管理页，需用户在列表里手动打开 */
        VENDOR_PAGE,
        /** 厂商页打不开，已退到应用详情页 */
        APP_DETAIL,
        /** 完全无法跳转，只能看文字路径 */
        FAILED
    }

    /**
     * 跳转到「自启动 / 后台运行」管理页。
     *
     * ⚠️ 先把最重要的事实说清楚（这也是用户反复困惑的点）：
     * **Android 根本没有「自启动权限」这种东西**，它不是 Android 权限模型的一部分，
     * 没有任何 <uses-permission> 能声明它，也没有任何 API 能申请它。
     * 它是国内厂商 ROM 在自家「手机管家」里加的一个开关，权限模型的归属是厂商自己，
     * 而不是 Android。所以在绝大多数机型上，应用唯一能做的是**跳转到那个设置页**，
     * 由用户手动打开——这不是本应用偷懒没做，是系统层面就没有这个接口。
     *
     * 唯一的例外是华为/荣耀：它的 systemmanager 暴露了一个 ContentProvider，
     * 可以真正读写本应用的自启动状态（见 [huaweiSetAutoStart]）。
     * 因此这里优先尝试「直接开启」，失败再退回跳转。
     *
     * 另外，清单里声明厂商私有 <uses-permission> 并不能让应用出现在自启动列表里——
     * 自启动列表只按「已安装的用户应用」列出，与清单声明无关（历史误区已纠正）。
     */
    fun openAutoStartSettings(context: Context): AutoStartResult {
        val pkg = context.packageName

        // ① 华为/荣耀：尝试通过 BootManagerProvider 直接开启，这是唯一能编程控制的通道
        huaweiSetAutoStart(context, true)?.let { ok ->
            if (ok) return AutoStartResult.ENABLED_DIRECTLY
            // provider 存在但拒绝写入（多见于 HarmonyOS/EMUI 10+）：继续走跳转
        }

        // 各厂商的自启动管理页（按常见程度排序，一个厂商给多个候选）
        val candidates = listOf(
            // 小米 / Redmi / POCO（HyperOS 仍是这个入口）
            "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
            "com.miui.securitycenter" to "com.miui.powercenter.PowerSettings",
            // 华为 / 荣耀
            "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
            "com.huawei.systemmanager" to "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity",
            "com.huawei.systemmanager" to "com.huawei.systemmanager.optimize.process.ProtectActivity",
            // OPPO / 一加 / realme
            "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
            "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity",
            "com.oppo.safe" to "com.oppo.safe.permission.startup.StartupAppListActivity",
            "com.oneplus.security" to "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity",
            // vivo / iQOO
            "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
            "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
            "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager",
            // 三星
            "com.samsung.android.lool" to "com.samsung.android.sm.ui.battery.BatteryActivity",
            "com.samsung.android.sm" to "com.samsung.android.sm.ui.battery.BatteryActivity",
            // 联想 / 魅族 / 中兴等
            "com.lenovo.security" to "com.lenovo.security.purebackground.PureBackgroundActivity",
            "com.zte.heartyservice" to "com.zte.heartyservice.setting.ClearMemoryActivity"
        )
        for ((p, cls) in candidates) {
            val intent = Intent().apply {
                setClassName(p, cls)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            // 先确认目标页在本机真实存在，且本应用被允许显式启动它，
            // 避免 setClassName 成功、startActivity 抛 SecurityException 的假成功。
            val resolvable = runCatching {
                context.packageManager.resolveActivity(intent, 0) != null
            }.getOrDefault(false)
            if (!resolvable) continue
            val ok = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) return AutoStartResult.VENDOR_PAGE
        }

        // 魅族用 action 而非组件名，单独试一次
        val meizu = runCatching {
            context.startActivity(
                Intent("com.meizu.safe.security.SHOW_APPSEC")
                    .addCategory(Intent.CATEGORY_DEFAULT)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        }.getOrDefault(false)
        if (meizu) return AutoStartResult.VENDOR_PAGE

        // 厂商页都不可达：退回应用详情页（部分 ROM 的自启动开关就在此处）
        val detail = runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.parse("package:$pkg"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        }.getOrDefault(false)
        return if (detail) AutoStartResult.APP_DETAIL else AutoStartResult.FAILED
    }

    /**
     * 华为 / 荣耀：读写本应用的自启动开关。
     *
     * EMUI 的 com.huawei.systemmanager 注册了一个 provider，
     * 外部应用可以通过 getStartupInfo / setStartupInfo 查询和修改自己的启动状态。
     * 这是整个 Android 生态里极少数**真的能由应用自己开启自启动**的通道，
     * 所以在华为设备上本应用确实做到了「请求自启动」，不只是跳转。
     *
     * @param setTo null = 只查询；true/false = 写入
     * @return 查询时返回当前状态；写入时返回是否成功；provider 不可用返回 null
     */
    fun huaweiSetAutoStart(context: Context, setTo: Boolean?): Boolean? {
        if (!isHuawei()) return null
        return runCatching {
            val uri = Uri.parse("content://com.huawei.systemmanager.provider.startup.syscfg")
            val bundle = android.os.Bundle().apply {
                putString("package", context.packageName)
                // 空字符串表示应用级（而非某个具体启动组件）
                putString("class", "")
                if (setTo != null) {
                    // 该 provider 同时接受 int 与 boolean 两种写法，都塞进去提高兼容性
                    putInt("bootStatus", if (setTo) 1 else 0)
                    putBoolean("BootStatus", setTo)
                }
            }
            val resolver = context.contentResolver
            if (setTo == null) {
                val res = resolver.call(uri, "getStartupInfo", null, bundle) ?: return null
                val status = res.getInt("bootStatus", res.getBoolean("BootStatus", false).let { if (it) 1 else 0 })
                status == 1
            } else {
                // 无返回值，调用不抛异常即视为成功
                resolver.call(uri, "setStartupInfo", null, bundle)
                true
            }
        }.getOrNull()
    }

    /** 当前设备是否为华为 / 荣耀（自启动 provider 只在这两个品牌上存在） */
    private fun isHuawei(): Boolean {
        val brand = (Build.MANUFACTURER + " " + Build.BRAND).lowercase(Locale.ROOT)
        return brand.contains("huawei") || brand.contains("honor")
    }

    /**
     * 当前 ROM 的自启动设置手动路径文案（厂商页打不开时展示给用户照着点）。
     * 依据 Build.MANUFACTURER 判断，认不出时给通用描述。
     */
    fun autoStartManualHint(): String {
        val brand = (Build.MANUFACTURER + " " + Build.BRAND).lowercase(Locale.ROOT)
        return when {
            brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco") ->
                "小米/Redmi：设置 → 应用设置 → 应用管理 → 心情日记 → 自启动（打开），" +
                    "并把「省电策略」改为「无限制」"
            brand.contains("huawei") || brand.contains("honor") ->
                "华为/荣耀：设置 → 应用 → 应用启动管理 → 心情日记 → 关闭「自动管理」，" +
                    "然后手动打开「自启动」「关联启动」「后台活动」三项"
            brand.contains("oppo") || brand.contains("oneplus") || brand.contains("realme") ->
                "OPPO/一加/realme：设置 → 电池 → 应用耗电管理 → 心情日记 → " +
                    "允许「自启动」「后台运行」「关联启动」"
            brand.contains("vivo") || brand.contains("iqoo") ->
                "vivo/iQOO：设置 → 电池 → 后台耗电管理 → 心情日记 → 允许后台高耗电；" +
                    "i管家 → 自启动管理 → 打开心情日记"
            brand.contains("samsung") ->
                "三星：设置 → 电池和设备维护 → 电池 → 后台使用限制 → " +
                    "把心情日记加入「永不休眠的应用」"
            brand.contains("meizu") ->
                "魅族：手机管家 → 权限管理 → 后台管理 → 心情日记 → 允许后台运行"
            else ->
                "请到系统设置的「应用管理 / 电池」中找到「心情日记」，" +
                    "允许其自启动与后台运行（不同品牌路径不同）"
        }
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID, "每小时心情提醒", NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "每小时提醒你记录当下的心情" }
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    fun hasNotificationPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

    // ---------- 调度 ----------

    private fun alarmIntent(context: Context): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).apply { action = ACTION_TICK }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, REQ_ALARM, intent, flags)
    }

    fun nextHourMillis(now: Calendar = Calendar.getInstance()): Long {
        val cal = now.clone() as Calendar
        cal.add(Calendar.HOUR_OF_DAY, 1)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    /**
     * 排下一次整点提醒。
     *
     * 关键修正（此前通知不响的根因）：
     * 1. 不能对同一个 PendingIntent 既设精确闹钟又设重复闹钟——
     *    后设的 setRepeating 会覆盖掉先设的 setExactAndAllowWhileIdle，
     *    而 setRepeating 自 Android 4.4 起是不精确的，在 Doze 下会被系统推迟到维护窗口，
     *    甚至整夜不触发。实际生效的其实是这个不可靠的重复闹钟，精确闹钟从未真正生效过。
     *
     * 2. 精确闹钟是一次性的，因此必须「链式」调度：本次触发后在 onTick 里再排下一次。
     *
     * 3. Android 12+ 若没有精确闹钟权限，改用 setWindow 的允许空闲触发（比 setRepeating 可靠得多），
     *    并暴露 canScheduleExactAlarms 供界面提示用户去授权。
     */
    fun schedule(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = alarmIntent(context)
        val triggerAt = nextHourMillis()

        am.cancel(pi)

        // 升级：使用 setAlarmClock 替代 setExactAndAllowWhileIdle。
        // setAlarmClock 是系统级最高优先级的唤醒 API，在国产 ROM 的深度休眠中
        // 触发概率远高于普通精确闹钟。
        // 系统可能会在状态栏显示一个闹钟图标，这是系统行为，无法通过代码隐藏。
        if (Build.VERSION.SDK_INT >= 21) {
            val showIntent = android.content.Intent(context, MainActivity::class.java)
            val info = AlarmManager.AlarmClockInfo(
                triggerAt, 
                PendingIntent.getActivity(context, 0, showIntent, PendingIntent.FLAG_IMMUTABLE)
            )
            try {
                am.setAlarmClock(info, pi)
                return
            } catch (e: SecurityException) {
                // 若 setAlarmClock 被限制，降级尝试 setExactAndAllowWhileIdle
            }
        }

        // 降级路径：API 31+ 且无精确闹钟权限时，走 setWindow 允许空闲触发
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
            am.setWindow(
                AlarmManager.RTC_WAKEUP,
                triggerAt,
                WINDOW_MS,
                pi
            )
        } else {
            // 有权限或 API < 31：用单次精确闹钟
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
    }

    /** Android 12+ 是否已获准使用精确闹钟；未获准时界面应引导用户开启 */
    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return am.canScheduleExactAlarms()
    }

    fun cancel(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(alarmIntent(context))
    }

    // ---------- 通知 ----------

    /**
     * 整点触发入口。返回值是本次触发「做了什么 / 为什么没发」的诊断说明，
     * 供设置页的「模拟整点触发」展示给用户。
     *
     * 关键修复（此前通知长期不响的真正根因之一）：
     * 精确闹钟是一次性的，靠触发后再排下一次（链式）。
     * 但原先「未授予通知权限」等分支直接 return 而**没有续排下一次**——
     * 只要某次触发时恰好不满足条件（例如 Android 13+ 的通知权限弹窗
     * 还没点掉闹钟就响了），链路就永久断裂，之后每个整点都静默，
     * 直到用户重新开关提醒。这就是反复修调度、修渠道都无效的原因。
     *
     * 现在除「开关已关闭」外，任何分支都会续上下一小时的闹钟。
     */
    fun onTick(context: Context): String {
        if (!isEnabled(context)) {
            // 开关已关：清掉闹钟。重新开启时 setEnabled 会重新排程。
            cancel(context)
            return "提醒开关当前是关闭的"
        }
        if (!hasNotificationPermission(context)) {
            // 修复链路断裂：即使本次发不出，也必须续上下一小时
            schedule(context)
            return "未授予通知权限（已续排下一次，请到系统设置开启通知权限）"
        }

        val hour = LocalTime.now().hour

        // 只读一次设置：下面几处判断都要用，重复构造 SettingsStore 会多读一次磁盘。
        val settings = SettingsStore(context).current()

        // 暂停期检查：用户选择「连续几天不通知」期间不发通知，
        // 但链式排程不能断——闹钟照常续上，到期自动恢复，无需任何干预。
        val pausedUntil = settings.reminderPausedUntil
        if (pausedUntil > System.currentTimeMillis()) {
            schedule(context)
            return "提醒已暂停（到 ${java.time.Instant.ofEpochMilli(pausedUntil)
                .atZone(java.time.ZoneId.systemDefault()).toLocalDate()}），本次不提醒（已续排下一次）"
        }

        // 每周固定静默区间（精确到小时，可跨周）：
        // 例如「周一 05:00 至周五 17:00 不提醒」。与「暂停几天」相互独立。
        val nowDow = LocalDate.now().dayOfWeek.value   // 1=周一 … 7=周日
        settings.reminderQuietRange?.let { range ->
            if (range.contains(nowDow, hour)) {
                schedule(context)
                return "当前处于每周固定静默区间（${range.describe()}），本次不提醒（已续排下一次）"
            }
        }

        if (QuietHours.isQuiet(settings, hour)) {
            schedule(context)
            return "当前处于免打扰时段，本次不提醒（已续排下一次）"
        }

        // 「已经记过了就别再提醒」——但判定粒度必须跟数据模型一致。
        // 原先按「本小时是否已有记录」判定，而 v3 起同一小时内可以有多条，
        // 那样会导致：14:00 记过一次后，14 点整点的提醒被永久跳过，
        // 用户在 14 点再也没法收到提醒（要等到 15 点）。
        // 现在只跳过「刚刚（同一分钟）已经记过」的情况——既避免刚记完就
        // 被同一条提醒骚扰，又不影响同一小时内后续的提醒与记录。
        val nowMinute = LocalTime.now().minute
        val recorded = runCatching {
            MoodDatabase.get(context).dao()
                .findByDateHourSync(LocalDate.now().toString(), hour) != null
        }.getOrDefault(false)
        if (recorded) {
            // 该小时已有记录：仅当记录就在同一分钟内才算「刚记过」
            val justRecorded = runCatching {
                MoodDatabase.get(context).dao()
                    .findMinutesByDateHourSync(LocalDate.now().toString(), hour)
                    .contains(nowMinute)
            }.getOrDefault(false)
            if (justRecorded) {
                schedule(context)
                return "刚刚已记录过（${hour} 点 ${String.format(Locale.CHINA, "%02d", nowMinute)} 分），本次不重复提醒（已续排下一次）"
            }
        }

        sendNotification(context, hour)
        schedule(context)
        return "已发送 $hour 点的提醒通知"
    }

    /**
     * 发送整点提醒。
     * 整体由外层 onTick 的 runCatching 保护；此处再加一层，
     * 确保任何偏好读取/资源异常都不会中断后续 schedule 链式排程。
     */
    fun sendNotification(context: Context, hour: Int) = runCatching {
        sendNotificationInternal(context, hour)
    }

    private fun sendNotificationInternal(context: Context, hour: Int) {
        ensureChannel(context)

        // 发通知时锁定日期：后续的快速记录、通知取消都以此为准，
        // 跨午夜点击也不会把记录写错天、或取消不到这条通知。
        val notifDate = LocalDate.now()

        // 点通知整体仍可跳转 app（打开记录弹窗），但不是必须的。
        // 把发通知时的日期一并传过去：点击发生在午夜后时，
        // app 端若用 LocalDate.now() 会把编辑器开到错误的一天。
        val openIntent = Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_HOUR, hour)
            putExtra(MainActivity.EXTRA_DATE, notifDate.toString())
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context, hour, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // 自定义布局：5 个表情按钮，点任意一个直接记录
        // 标题颜色跟随当前主题色
        val accentArgb = when (SettingsStore(context).current().accentColor) {
            AccentColor.AMBER -> 0xFFE48600.toInt()
            AccentColor.BLUE -> 0xFF2B54A8.toInt()
            AccentColor.GREEN -> 0xFF2E7D5B.toInt()
            AccentColor.PURPLE -> 0xFF7A4FA3.toInt()
            AccentColor.PINK -> 0xFFC2185B.toInt()
            AccentColor.CYAN -> 0xFF00707C.toInt()
            AccentColor.RED -> 0xFFB3261E.toInt()
            AccentColor.INDIGO -> 0xFF3F51B5.toInt()
            AccentColor.TEAL -> 0xFF00695C.toInt()
            AccentColor.ORANGE -> 0xFFBF5B00.toInt()
            AccentColor.SLATE -> 0xFF4A5C6A.toInt()
        }
        val views = RemoteViews(context.packageName, R.layout.notification_mood_chooser)
        val compact = RemoteViews(context.packageName, R.layout.notification_mood_compact)
        views.setTextColor(R.id.notification_title, accentArgb)
        views.setTextViewText(R.id.notification_title, "此刻心情怎么样？")
        // 副标题不显示发送整点：记录落在「点击时刻」而非发送时刻，
        // 若写着「14:00 · 记录此刻心情」，用户 14:23 点了表情看到记录是 14 点
        // 会以为记的是通知时间；写「点击时」直接把语义讲清楚。
        views.setTextViewText(
            R.id.notification_subtitle,
            "点一个表情，记到你点击的那一刻"
        )

        // 按当前心情目录填充槽位（不再是写死的 5 个内置心情）：
        // 表情、文字、点击目标全部在此绑定，因此自定义心情后
        // 通知显示的内容与实际记录的心情一致。
        //
        // 同时生成两个 RemoteViews：
        // - 折叠态（compact）：高度受限，只放一行表情
        // - 展开态（views）：标题 + 副标题 + 两行共 10 个表情
        // 若只设置内容视图而不设置大视图，折叠态会直接套用高布局并被系统裁掉，
        // 表现为「有的心情图标看不见」——这正是本次要修的问题。
        val moodsInNotif = notificationMoods(context)

        // 记录每个槽位对应的 moodId，供两种布局共用的点击绑定
        val slotMoodIds = arrayOfNulls<Int>(SLOT_COUNT)

        // —— 展开态：最多 10 个槽位 ——
        for (i in 0 until SLOT_COUNT) {
            val mood = moodsInNotif.getOrNull(i)
            if (mood == null) {
                // 心情不足：隐藏多余槽位（含其背景）
                views.setViewVisibility(SLOT_BTN_IDS[i], android.view.View.GONE)
            } else {
                views.setViewVisibility(SLOT_BTN_IDS[i], android.view.View.VISIBLE)
                views.setTextViewText(SLOT_EMOJI_IDS[i], mood.emoji)
                views.setTextViewText(SLOT_LABEL_IDS[i], mood.label)
                slotMoodIds[i] = mood.id
            }
        }

        // 第二行容器：当天数不超过 5 个时整体隐藏，
        // 否则容器本身仍占高度（6dp 间距 + 空行），展开通知会多出一条空白
        views.setViewVisibility(
            R.id.slot_row_2,
            if (moodsInNotif.size > 5) android.view.View.VISIBLE else android.view.View.GONE
        )

        // —— 折叠态：只有一行，取前几个（只显示表情） ——
        for (i in 0 until COMPACT_SLOT_COUNT) {
            val mood = moodsInNotif.getOrNull(i)
            if (mood == null) {
                compact.setViewVisibility(COMPACT_BTN_IDS[i], android.view.View.GONE)
            } else {
                compact.setViewVisibility(COMPACT_BTN_IDS[i], android.view.View.VISIBLE)
                compact.setTextViewText(COMPACT_EMOJI_IDS[i], mood.emoji)
            }
        }

        // —— 点击绑定：两种布局共用同一份 PendingIntent ——
        // 用「槽位下标」而非 moodId 编码 requestCode：
        // 原写法 moodId*100+hour 中，moodId=0 会退化为 hour（与通知整体的
        // 跳转 PendingIntent 相同），moodId=90&hour=1 则等于 9001
        // （与闹钟 REQ_ALARM 完全相同且同为广播，仅靠 action 不同勉强区分）。
        for (i in 0 until SLOT_COUNT) {
            val moodId = slotMoodIds[i] ?: continue
            val pending = PendingIntent.getBroadcast(
                context,
                RC_QUICK_MOOD_BASE + i * 100 + hour,
                Intent(context, ReminderReceiver::class.java).apply {
                    action = ACTION_QUICK_MOOD
                    putExtra(EXTRA_MOOD_ID, moodId)
                    putExtra(EXTRA_HOUR, hour)
                    putExtra(EXTRA_DATE, notifDate.toString())
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(SLOT_BTN_IDS[i], pending)
            if (i < COMPACT_SLOT_COUNT) {
                compact.setOnClickPendingIntent(COMPACT_BTN_IDS[i], pending)
            }
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_mood)
            // 折叠态用紧凑布局、展开态用完整布局。
            // 两者都必须设置，否则折叠态会套用高布局被裁切。
            .setCustomContentView(compact)
            .setCustomBigContentView(views)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .build()

        context.getSystemService(NotificationManager::class.java)
            .notify(notificationId(notifDate, hour), notification)
    }

    /**
     * 通知里点了表情：直接写库，不跳转 app。
     *
     * hour/dateStr 由调用方传入——接收器传的是**用户点击的时刻**，
     * 记录反映「用户什么时候点下的」，而非通知发送的整点。
     *
     * 原实现用 runBlocking + OnConflictStrategy.ABORT 有两个问题：
     * - runBlocking 挂在广播主线程上，磁盘慢时直接 ANR；
     * - 与编辑弹窗并发保存时唯一索引冲突会抛 SQLiteConstraintException
     *   且无人捕获，进程崩溃、通知也取消不掉。
     * 现改为：冲突时按「最后写入胜出」回退为 update（快速记录语义上就该覆盖），
     * 并把所有异常兜住——记录失败也不能崩掉接收器进程。
     *
     * 注：取消通知不在此方法内，由调用方用「发通知时刻」单独调用
     * [cancelQuickNotification]（通知 id 以发通知那天的 dayOfYear 计算）。
     */
    fun recordQuickMood(context: Context, hour: Int, minute: Int, moodId: Int, dateStr: String) {
        val db = MoodDatabase.get(context)
        val dao = db.dao()
        try {
            kotlinx.coroutines.runBlocking {
                db.withTransaction {
                    // v3 起同一小时内可以有多条记录，快速记录是**新增**而非覆盖：
                    // 覆盖会静默抹掉用户在同一小时里先前记下的心情与备注（数据损失）。
                    // 这里只在「同一分钟已有记录」时更新那一条——那才是重复记录。
                    val sameMinute = dao.findByDateHour(dateStr, hour)
                        .firstOrNull { it.minute == minute }
                    if (sameMinute != null) {
                        dao.update(
                            sameMinute.copy(moodId = moodId, updatedAt = System.currentTimeMillis())
                        )
                    } else {
                        dao.insert(
                            MoodEntry(
                                date = dateStr,
                                hour = hour,
                                minute = minute,
                                moodId = moodId
                            )
                        )
                    }
                }
            }
            // 落库成功的即时反馈：告诉用户记录到底记到了几点几分。
            // 此前点完表情毫无反馈，用户只能去翻日历核对，无法确认
            // 记的是点击时刻还是通知发送时刻——这正是「感觉记错时间」的
            // 一大来源。Toast 直接把落点写明白。
            val mood = moods.firstOrNull { it.id == moodId } ?: defaultMoods.firstOrNull()
            android.widget.Toast.makeText(
                context,
                "已记录 ${mood?.label ?: "心情"} · ${dateStr.substring(5)} ${String.format(
                    Locale.CHINA, "%02d:%02d", hour, minute
                )}",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        } catch (e: Exception) {
            android.util.Log.e(
                "MoodReminder",
                "快速记录失败（$dateStr ${String.format(Locale.CHINA, "%02d:%02d", hour, minute)}）",
                e
            )
        }
    }

    /**
     * 取消某条快速记录通知。date/hour 必须传「发通知时」的那个值
     * （来自 EXTRA_DATE/EXTRA_HOUR），而不是点击时刻——通知 id 是用
     * 发通知那天的 dayOfYear 算的，传错就取消不到。
     */
    fun cancelQuickNotification(context: Context, hour: Int, dateStr: String) {
        runCatching {
            val date = java.time.LocalDate.parse(dateStr)
            context.getSystemService(NotificationManager::class.java)
                .cancel(notificationId(date, hour))
        }
    }

    // ---------- 权限状态汇总 ----------

    /**
     * 后台可靠性相关权限的状态快照，供设置页逐项展示与请求。
     *
     * 说明：Android 并没有「自启动权限」这个可申请项——自启动是国产 ROM
     * 自带的管控开关，只能由用户在厂商设置页里手动打开，应用无法通过任何
     * API 请求。但通知权限、精确闹钟权限、电池优化白名单这三项是**真正的
     * 系统权限**，应用可以也必须主动请求，否则提醒会静默失效。
     * 此前设置页只展示文案、从不发起请求，用户看到的就是「没请求任何权限」。
     */
    data class PermissionStatus(
        val notifications: Boolean,
        val exactAlarm: Boolean,
        val ignoringBattery: Boolean
    )

    fun permissionStatus(context: Context): PermissionStatus = PermissionStatus(
        notifications = hasNotificationPermission(context),
        exactAlarm = canScheduleExactAlarms(context),
        ignoringBattery = isIgnoringBatteryOptimizations(context)
    )

    /** Android 13+ 才有 POST_NOTIFICATIONS 运行时权限；低于 33 视为已授予 */
    fun needsNotificationPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 33 && !hasNotificationPermission(context)

    /**
     * 跳转到「精确闹钟」授权页。
     * API 31+ 用 ACTION_REQUEST_SCHEDULE_EXACT_ALARM；
     * 部分 ROM 该 action 不可达，退回应用详情页。
     */
    fun requestExactAlarmPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        fun tryStart(intent: Intent) = runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (tryStart(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                    .setData(Uri.parse("package:${context.packageName}"))
            )
        ) return true
        return tryStart(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.parse("package:${context.packageName}"))
        )
    }

    // ---------- 电池优化 ----------

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 23) return true
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    /**
     * 跳转到系统的电池优化设置页。
     * 逐级降级并给出提示，避免点了没反应：
     * 1. 专属白名单授权页（需要 REQUEST_IGNORE_BATTERY_OPTIMIZATIONS 权限）
     * 2. 系统电池优化列表页
     * 3. 应用详情页兜底
     * 4. 都不行就提示用户手动设置
     */
    fun openBatteryOptimizationSettings(context: Context) {
        fun tryStart(intent: Intent): Boolean = try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: Exception) {
            false
        }

        val opened = if (Build.VERSION.SDK_INT < 23) {
            false
        } else {
            when {
                tryStart(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                ) -> true
                tryStart(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) -> true
                tryStart(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                ) -> true
                else -> false
            }
        }

        val msg = if (opened) "已打开系统设置，请允许后台运行"
        else "无法自动跳转，请手动在系统设置中找到本应用并允许后台运行"
        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
    }
}
