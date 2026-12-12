package com.mooddiary.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart
import java.time.LocalTime

enum class ThemeMode { SYSTEM, LIGHT, DARK }

enum class WeekStart { SUNDAY, MONDAY }

/** 主题强调色预设 */
enum class AccentColor {
    AMBER, BLUE, GREEN, PURPLE, PINK,
    CYAN, RED, INDIGO, TEAL, ORANGE, SLATE;

    fun label() = when (this) {
        AMBER -> "琥珀"; BLUE -> "静蓝"; GREEN -> "青绿"
        PURPLE -> "紫罗兰"; PINK -> "樱粉"
        CYAN -> "青碧"; RED -> "赤霞"; INDIGO -> "靛青"
        TEAL -> "松绿"; ORANGE -> "暖橙"; SLATE -> "雾灰"
    }
}

/** 光效强度 */
enum class GlowLevel { SOFT, NORMAL, STRONG;
    fun label() = when (this) { SOFT -> "柔和"; NORMAL -> "标准"; STRONG -> "明亮" }
    fun factor() = when (this) { SOFT -> 0.65f; NORMAL -> 1f; STRONG -> 1.45f }
}

/** 卡片圆角 */
enum class CornerLevel { SMALL, NORMAL, LARGE;
    fun label() = when (this) { SMALL -> "小"; NORMAL -> "标准"; LARGE -> "大" }
    fun dp() = when (this) { SMALL -> 12; NORMAL -> 22; LARGE -> 30 }
}

/** 界面字号 */
enum class FontLevel { SMALL, NORMAL, LARGE;
    fun label() = when (this) { SMALL -> "小"; NORMAL -> "标准"; LARGE -> "大" }
    fun scale() = when (this) { SMALL -> 0.88f; NORMAL -> 1f; LARGE -> 1.18f }
}

/** 启动默认页 */
enum class StartTab { CALENDAR, RECORDS, STATS, SETTINGS;

    fun label() = when (this) {
        CALENDAR -> "日历"; RECORDS -> "记录"; STATS -> "统计"; SETTINGS -> "设置"
    }
    fun index() = ordinal
}

/** 点击日历某天时的行为 */
enum class CalendarTapAction { OPEN_DAY_BOARD, QUICK_LOG_NOW }

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val accentColor: AccentColor = AccentColor.AMBER,
    val useDynamicColor: Boolean = false,   // Android 12+ 从壁纸取色
    val startTab: StartTab = StartTab.CALENDAR,
    val calendarShowNote: Boolean = false,  // 日历格子显示备注摘要
    val calendarTapAction: CalendarTapAction = CalendarTapAction.OPEN_DAY_BOARD,
    /** 长按按钮时的沉浸光感（发光并照亮邻近元素的轮廓） */
    val immersiveGlow: Boolean = true,
    val reminderEnabled: Boolean = false,
    val quietHoursEnabled: Boolean = false,
    val quietStart: Int = 22,
    val quietEnd: Int = 8,
    val defaultMoodId: Int = 5,
    val weekStart: WeekStart = WeekStart.SUNDAY,
    /**
     * 通知里显示的心情 id（按显示顺序）。为空表示「自动」：
     * 取全部分值最高的若干个（受通知槽位上限约束）。
     */
    val notifyMoodIds: List<Int> = emptyList(),
    /** 光效强度 */
    val glowLevel: GlowLevel = GlowLevel.NORMAL,
    /** 卡片圆角大小 */
    val cornerLevel: CornerLevel = CornerLevel.NORMAL,
    /** 界面字号 */
    val fontLevel: FontLevel = FontLevel.NORMAL,
    /** 深色模式下使用纯黑背景（OLED 更省电） */
    val pureBlack: Boolean = false,
    /** 日历格子上显示心情表情 */
    val calendarShowEmoji: Boolean = true,
    /**
     * 提醒暂停截止时刻（epoch 毫秒）。0 = 未暂停。
     * 暂停期间闹钟照常续排、开关状态不变，只是整点不发通知；
     * 到期自动恢复。用绝对时间戳存（而不是「剩余天数」），
     * 重启后也不用重新计算。
     */
    val reminderPausedUntil: Long = 0,
    /**
     * 每周固定的静默区间，精确到小时，可跨周（例如周一 05:00 → 周五 17:00）。
     * null = 不启用。与 [reminderPausedUntil] 相互独立：
     * 一个是「连续一段时间静音」，一个是「每周固定时段静音」。
     *
     * 注意不是「按整天跳过」——整天跳过表达不了「周一早上到周五下午」这种
     * 跨越多天的连续区间，所以统一用「周内起止点」建模。
     */
    val reminderQuietRange: WeeklyQuietRange? = null,
    /**
     * 暂停功能里快捷按钮显示的天数（如 1/3/7），用户可自定义。
     * 存成逗号分隔字符串；空则回退默认值。
     */
    val pauseQuickDays: List<Int> = DEFAULT_PAUSE_QUICK_DAYS
) {
    companion object {
        val DEFAULT_PAUSE_QUICK_DAYS = listOf(1, 3, 7)
    }
}

object QuietHours {
    fun isQuiet(start: Int, end: Int, hour: Int): Boolean =
        if (start <= end) hour in start until end
        else hour >= start || hour < end

    fun isQuiet(settings: AppSettings, hour: Int = LocalTime.now().hour): Boolean =
        settings.quietHoursEnabled && isQuiet(settings.quietStart, settings.quietEnd, hour)
}

/**
 * 每周固定的静默区间：从「周 startDow 的 startHour 点」到「周 endDow 的 endHour 点」，
 * 连续覆盖中间所有天与小时。例如周一 05:00 → 周五 17:00。
 *
 * 语义细节（这几点最容易写错，全部有单测锁定）：
 * - 起止都包含「起点小时」，不含「终点小时」：周一 05:00 起、周五 17:00 止，
 *   即周五 17:00 那一小时**恢复提醒**，与既有 QuietHours 的 `until` 语义一致。
 * - 起点 == 终点（同一天且同小时）= 空区间，永远不静默（避免「以为设了却全天静音」）。
 * - startDow == endDow 但 endHour < startHour 视为跨周：例如周日 22:00 → 周日 06:00
 *   其实是「周日 22 点到下周日 6 点」，几乎整周静默——这种设置容易误触，
 *   由 UI 层给出提示，模型层仍按跨周如实计算。
 * - 起点 <= 终点（同一周内顺序）走「同周」判定；起点 > 终点走「跨周周末」判定。
 */
data class WeeklyQuietRange(
    /** 起始星期：1=周一 … 7=周日 */
    val startDow: Int,
    /** 起始小时 0..23，含 */
    val startHour: Int,
    /** 结束星期：1=周一 … 7=周日 */
    val endDow: Int,
    /** 结束小时 0..23，不含（该小时恢复提醒） */
    val endHour: Int
) {
    init {
        require(startDow in 1..7 && endDow in 1..7) { "dow must be 1..7" }
        require(startHour in 0..23 && endHour in 0..23) { "hour must be 0..23" }
    }

    /** 绝对周内位置（用于比较先后）：0..167 */
    private val startPos: Int get() = (startDow - 1) * 24 + startHour
    private val endPos: Int get() = (endDow - 1) * 24 + endHour

    /** 是否为空区间（同一天同一小时） */
    val isEmpty: Boolean get() = startPos == endPos

    /** 是否跨周（终点在起点之前） */
    val crossesWeek: Boolean get() = endPos < startPos

    /**
     * 判断某个「周几 + 几点」是否落在静默区间内。
     * @param dow 1=周一 … 7=周日
     * @param hour 0..23
     */
    fun contains(dow: Int, hour: Int): Boolean {
        if (isEmpty) return false
        val pos = (dow - 1) * 24 + hour
        return if (crossesWeek) {
            // 跨周：区间是 [startPos, 167] ∪ [0, endPos)
            pos >= startPos || pos < endPos
        } else {
            pos in startPos until endPos
        }
    }

    /** 面向用户的一句话描述，例如「周一 05:00 至周五 17:00 不提醒」 */
    fun describe(): String =
        "${dowLabel(startDow)} ${hourLabel(startHour)} 至 ${dowLabel(endDow)} ${hourLabel(endHour)}"

    companion object {
        private val DOW_LABELS = listOf("", "周一", "周二", "周三", "周四", "周五", "周六", "周日")

        fun dowLabel(dow: Int): String = DOW_LABELS.getOrElse(dow) { "" }

        fun hourLabel(hour: Int): String = String.format(java.util.Locale.CHINA, "%02d:00", hour)

        /** 从偏好字符串解析（`"1,5,5,17"` → 周一05:00→周五17:00）；非法返回 null */
        fun parse(raw: String?): WeeklyQuietRange? {
            val parts = raw?.split(',')?.mapNotNull { it.trim().toIntOrNull() } ?: return null
            if (parts.size != 4) return null
            return runCatching { WeeklyQuietRange(parts[0], parts[1], parts[2], parts[3]) }.getOrNull()
        }

        /** 序列化为偏好字符串 */
        fun encode(range: WeeklyQuietRange): String =
            "${range.startDow},${range.startHour},${range.endDow},${range.endHour}"
    }
}

/**
 * 设置的读写入口。
 *
 * 用 callbackFlow + SharedPreferences 监听器暴露设置流，
 * 这样任何地方改了偏好都能自动通知所有观察者——比手动 MutableStateFlow 更可靠。
 */
class SettingsStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val settings: Flow<AppSettings> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            trySend(read())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(read())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.onStart { emit(read()) }.distinctUntilChanged()

    fun current(): AppSettings = read()

    private fun read(): AppSettings = AppSettings(
        themeMode = ThemeMode.entries.getOrElse(prefs.getInt(KEY_THEME, 0)) { ThemeMode.SYSTEM },
        accentColor = AccentColor.entries.getOrElse(prefs.getInt(KEY_ACCENT, 0)) { AccentColor.AMBER },
        useDynamicColor = prefs.getBoolean(KEY_DYNAMIC, false),
        startTab = StartTab.entries.getOrElse(prefs.getInt(KEY_START_TAB, 0)) { StartTab.CALENDAR },
        calendarShowNote = prefs.getBoolean(KEY_CAL_NOTE, false),
        calendarTapAction = CalendarTapAction.entries
            .getOrElse(prefs.getInt(KEY_CAL_TAP, 0)) { CalendarTapAction.OPEN_DAY_BOARD },
        immersiveGlow = prefs.getBoolean(KEY_GLOW, true),
        glowLevel = GlowLevel.entries.getOrElse(prefs.getInt(KEY_GLOW_LEVEL, 1)) { GlowLevel.NORMAL },
        cornerLevel = CornerLevel.entries.getOrElse(prefs.getInt(KEY_CORNER, 1)) { CornerLevel.NORMAL },
        fontLevel = FontLevel.entries.getOrElse(prefs.getInt(KEY_FONT, 1)) { FontLevel.NORMAL },
        pureBlack = prefs.getBoolean(KEY_PURE_BLACK, false),
        calendarShowEmoji = prefs.getBoolean(KEY_CAL_EMOJI, true),
        reminderEnabled = prefs.getBoolean(KEY_REMINDER, false),
        reminderPausedUntil = prefs.getLong(KEY_REMINDER_PAUSED_UNTIL, 0L),
        reminderQuietRange = WeeklyQuietRange.parse(prefs.getString(KEY_REMINDER_QUIET_RANGE, null)),
        pauseQuickDays = (prefs.getString(KEY_PAUSE_QUICK_DAYS, null) ?: "")
            .split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 1..30 }
            .distinct()
            .sorted()
            .ifEmpty { AppSettings.DEFAULT_PAUSE_QUICK_DAYS },
        quietHoursEnabled = prefs.getBoolean(KEY_QUIET_ENABLED, false),
        quietStart = prefs.getInt(KEY_QUIET_START, 22),
        quietEnd = prefs.getInt(KEY_QUIET_END, 8),
        defaultMoodId = prefs.getInt(KEY_DEFAULT_MOOD, 5),
        weekStart = WeekStart.entries.getOrElse(prefs.getInt(KEY_WEEK_START, 0)) { WeekStart.SUNDAY },
        notifyMoodIds = (prefs.getString(KEY_NOTIFY_MOODS, null) ?: "")
            .split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .take(NOTIFY_MOOD_MAX)   // 与通知槽位上限保持一致，避免两处口径不一
    )

    private fun commit(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).commit()
    }

    fun setThemeMode(mode: ThemeMode) = commit { putInt(KEY_THEME, mode.ordinal) }
    fun setAccentColor(color: AccentColor) = commit { putInt(KEY_ACCENT, color.ordinal) }
    fun setUseDynamicColor(enabled: Boolean) = commit { putBoolean(KEY_DYNAMIC, enabled) }
    fun setStartTab(tab: StartTab) = commit { putInt(KEY_START_TAB, tab.ordinal) }
    fun setCalendarShowNote(enabled: Boolean) = commit { putBoolean(KEY_CAL_NOTE, enabled) }
    fun setCalendarTapAction(action: CalendarTapAction) = commit { putInt(KEY_CAL_TAP, action.ordinal) }
    fun setImmersiveGlow(enabled: Boolean) = commit { putBoolean(KEY_GLOW, enabled) }
    fun setGlowLevel(level: GlowLevel) = commit { putInt(KEY_GLOW_LEVEL, level.ordinal) }
    fun setCornerLevel(level: CornerLevel) = commit { putInt(KEY_CORNER, level.ordinal) }
    fun setFontLevel(level: FontLevel) = commit { putInt(KEY_FONT, level.ordinal) }
    fun setPureBlack(enabled: Boolean) = commit { putBoolean(KEY_PURE_BLACK, enabled) }
    fun setCalendarShowEmoji(enabled: Boolean) = commit { putBoolean(KEY_CAL_EMOJI, enabled) }
    fun setReminderEnabled(enabled: Boolean) {
        commit { putBoolean(KEY_REMINDER, enabled) }
        Reminder.setEnabled(appContext, enabled)
    }

    /**
     * 暂停提醒 [days] 天：从现在起，到 now + days 天后的整点为止不发通知。
     * 期间闹钟照常续排（链式不断），reminderEnabled 开关状态保持不变，
     * 到期自动恢复，无需用户操作。
     */
    fun pauseReminder(days: Int) {
        require(days in 1..30) { "pause days must be 1..30" }
        commit { putLong(KEY_REMINDER_PAUSED_UNTIL, System.currentTimeMillis() + days * 24L * 60 * 60 * 1000) }
    }

    /** 立即结束暂停，恢复整点提醒 */
    fun resumeReminder() {
        commit { putLong(KEY_REMINDER_PAUSED_UNTIL, 0L) }
    }

    /** 设置每周固定静默区间（精确到小时，可跨周）；传 null 表示不启用 */
    fun setReminderQuietRange(range: WeeklyQuietRange?) = commit {
        putString(KEY_REMINDER_QUIET_RANGE, range?.let { WeeklyQuietRange.encode(it) })
    }

    /** 设置暂停快捷天数按钮（1-30，去重排序，最多 5 个） */
    fun setPauseQuickDays(days: List<Int>) = commit {
        putString(
            KEY_PAUSE_QUICK_DAYS,
            days.filter { it in 1..30 }.distinct().sorted().take(5).joinToString(",")
        )
    }
    fun setQuietHoursEnabled(enabled: Boolean) = commit { putBoolean(KEY_QUIET_ENABLED, enabled) }
    fun setQuietRange(start: Int, end: Int) {
        require(start in 0..23 && end in 0..23) { "hour must be 0..23" }
        commit { putInt(KEY_QUIET_START, start); putInt(KEY_QUIET_END, end) }
    }
    fun setDefaultMood(moodId: Int) = commit { putInt(KEY_DEFAULT_MOOD, moodId) }
    fun setWeekStart(weekStart: WeekStart) = commit { putInt(KEY_WEEK_START, weekStart.ordinal) }
    /** 设置通知里显示哪些心情（按传入顺序）；传空列表表示恢复「自动」 */
    fun setNotifyMoodIds(ids: List<Int>) = commit {
        putString(KEY_NOTIFY_MOODS, ids.joinToString(","))
    }

    fun syncReminder() {
        Reminder.setEnabled(appContext, read().reminderEnabled)
    }

    companion object {
        const val PREFS = "app_settings"
        private const val KEY_THEME = "theme_mode"
        /** 提醒开关的存储键；Reminder 需读取同一真值，故公开 */
        const val KEY_REMINDER = "reminder_enabled"
        /** 提醒暂停截止时刻（epoch 毫秒，0=未暂停）；onTick 需读取，故公开 */
        const val KEY_REMINDER_PAUSED_UNTIL = "reminder_paused_until"
        /** 每周固定静默区间（"起DOW,起HOUR,止DOW,止HOUR"）；onTick 需读取，故公开 */
        const val KEY_REMINDER_QUIET_RANGE = "reminder_quiet_range"
        /** 暂停快捷天数按钮（逗号分隔） */
        private const val KEY_PAUSE_QUICK_DAYS = "pause_quick_days"
        private const val KEY_QUIET_ENABLED = "quiet_enabled"
        private const val KEY_QUIET_START = "quiet_start"
        private const val KEY_QUIET_END = "quiet_end"
        private const val KEY_DEFAULT_MOOD = "default_mood"
        private const val KEY_WEEK_START = "week_start"
        private const val KEY_NOTIFY_MOODS = "notify_mood_ids"

        /**
         * 通知里最多显示的心情数。
         *
         * 必须与「折叠态能显示的个数」一致：
         * 折叠通知的内容区只有约 64dp，单行已占约 46dp，
         * 两行（约 97dp）放不下。因此折叠态物理上只能显示一行 5 个。
         *
         * 若把上限设得比折叠态更多，多出来的心情在锁屏/通知栏
         * （那才是用户最常看到的形态）会完全不出现，
         * 表现为「有的心情图标不显示」。
         * 因此这里与折叠态槽位数对齐，保证所见即所得。
         */
        const val NOTIFY_MOOD_MAX = 5
        private const val KEY_ACCENT = "accent_color"
        private const val KEY_DYNAMIC = "dynamic_color"
        private const val KEY_START_TAB = "start_tab"
        private const val KEY_CAL_NOTE = "calendar_show_note"
        private const val KEY_CAL_TAP = "calendar_tap_action"
        private const val KEY_GLOW = "immersive_glow"
        private const val KEY_GLOW_LEVEL = "glow_level"
        private const val KEY_CORNER = "corner_level"
        private const val KEY_FONT = "font_level"
        private const val KEY_PURE_BLACK = "pure_black"
        private const val KEY_CAL_EMOJI = "calendar_show_emoji"
    }
}

@Composable
fun shouldUseDarkTheme(themeMode: ThemeMode): Boolean =
    when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }


/**
 * 心情目录的持久化。
 *
 * 用极简的文本格式存储，避免引入 JSON 依赖：
 *   每条一行，字段用 \u0001 分隔：id,label,emoji,colorArgb,score
 * 颜色以 ARGB 的 Long 文本保存。
 */
object MoodCatalog {

    private const val KEY = "mood_catalog_v1"
    private const val SEP = "\u0001"

    /** 读取自定义目录；未自定义过则返回 null（由调用方沿用内置默认） */
    fun load(context: Context): List<Mood>? {
        val prefs = context.applicationContext
            .getSharedPreferences(SettingsStore.PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY, null) ?: return null
        if (raw.isBlank()) return null
        val list = raw.lines().mapNotNull { line ->
            val f = line.split(SEP)
            if (f.size < 5) return@mapNotNull null
            val id = f[0].toIntOrNull() ?: return@mapNotNull null
            val score = f[4].toIntOrNull() ?: return@mapNotNull null

            // 颜色兼容两种历史格式：
            // 新版存 ARGB 的 Int 文本（可能为负）；旧版存 Color.value（ULong），
            // 其值最大可达 18446744073709551615，超出 Long 范围，
            // 直接 toLong 会溢出。旧格式取高 32 位即为原始 ARGB。
            // 颜色解析失败时退回该心情的分值色，而不是丢掉这一行——
            // 丢掉会导致整份目录为空、用户添加的心情全部消失
            val color = decodeColor(f[3]) ?: run {
                val fallback = ScoreColors.forScore(score)
                fallback
            }

            Mood(id = id, label = f[1], emoji = f[2], color = color, score = score)
        }
        return list.ifEmpty { null }
    }

    fun save(context: Context, list: List<Mood>) {
        val prefs = context.applicationContext
            .getSharedPreferences(SettingsStore.PREFS, Context.MODE_PRIVATE)
        val text = list.joinToString("\n") { m ->
            listOf(
                m.id.toString(), m.label, m.emoji,
                // 存 ARGB 的 Int 文本。
                // 不能存 Color.value：它是打包后的 ULong，数值可超出 Long 范围
                // （如 0xFFFFB300 打包后为 18446659411314212864），
                // 写入文本后读取时会溢出，导致整份目录解析失败、
                // 用户手动添加的心情在重启后全部消失。
                m.color.toArgb().toString(), m.score.toString()
            ).joinToString(SEP)
        }
        prefs.edit().putString(KEY, text).commit()
    }

    /** 解析颜色；无法解析时返回 null 由调用方跳过该行 */
    private fun decodeColor(raw: String): Color? {
        // 新格式：32 位 ARGB 的十进制（可能为负）
        raw.toIntOrNull()?.let { return Color(it) }
        // 旧格式：Color.value 的 ULong 文本，可能溢出 Long；
        // 用 BigInteger 兜住，再取高 32 位还原 ARGB
        return runCatching {
            val v = java.math.BigInteger(raw)
            val argb = v.shiftRight(32).toLong() and 0xFFFFFFFFL
            Color(argb.toInt())
        }.getOrNull()
    }

    /** 恢复为内置默认 */
    fun reset(context: Context) {
        val prefs = context.applicationContext
            .getSharedPreferences(SettingsStore.PREFS, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY).commit()
    }
}

/** 按分值给出兜底颜色：仅在旧数据颜色无法解析时使用 */
private object ScoreColors {
    fun forScore(score: Int): Color = when (score.coerceIn(1, 5)) {
        5 -> Color(0xFFFFB300)
        4 -> Color(0xFF43A047)
        3 -> Color(0xFF78909C)
        2 -> Color(0xFF42A5F5)
        else -> Color(0xFFEF5350)
    }
}
