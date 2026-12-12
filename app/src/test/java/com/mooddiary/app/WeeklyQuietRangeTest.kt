package com.mooddiary.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 每周固定静默区间（精确到小时、可跨周）的语义锁定。
 *
 * 这里是本次「周一到周五某时段不提醒」功能的核心判定逻辑，
 * 边界最容易写错：周界、终点小时是否包含、同点是否为空区间。
 */
class WeeklyQuietRangeTest {

    // —— 用户提出的真实场景：周一 05:00 到周五 17:00 ——
    private val mondayToFriday = WeeklyQuietRange(
        startDow = 1, startHour = 5, endDow = 5, endHour = 17
    )

    @Test
    fun `周一到周五 起点小时本身静默`() {
        assertTrue(mondayToFriday.contains(1, 5))
    }

    @Test
    fun `周一到周五 起点之前不静默`() {
        assertFalse(mondayToFriday.contains(1, 4))
    }

    @Test
    fun `周一到周五 中间整段静默`() {
        assertTrue(mondayToFriday.contains(1, 12))
        assertTrue(mondayToFriday.contains(2, 0))
        assertTrue(mondayToFriday.contains(3, 23))
        assertTrue(mondayToFriday.contains(4, 8))
        assertTrue(mondayToFriday.contains(5, 16))
    }

    @Test
    fun `周一到周五 终点小时本身恢复提醒`() {
        assertFalse(mondayToFriday.contains(5, 17))
        assertFalse(mondayToFriday.contains(5, 18))
    }

    @Test
    fun `周一到周五 周末不静默`() {
        assertFalse(mondayToFriday.contains(6, 12))
        assertFalse(mondayToFriday.contains(7, 12))
    }

    @Test
    fun `跨周 周六晚到周一早`() {
        val r = WeeklyQuietRange(startDow = 6, startHour = 22, endDow = 1, endHour = 6)
        assertTrue(r.crossesWeek)
        assertTrue(r.contains(6, 22))
        assertTrue(r.contains(6, 23))
        assertTrue(r.contains(7, 0))
        assertTrue(r.contains(7, 12))
        assertTrue(r.contains(1, 5))
        assertFalse(r.contains(1, 6))
        assertFalse(r.contains(3, 12))
    }

    @Test
    fun `起止完全相同视为空区间 永不静默`() {
        val r = WeeklyQuietRange(startDow = 3, startHour = 9, endDow = 3, endHour = 9)
        assertTrue(r.isEmpty)
        assertFalse(r.contains(3, 9))
        assertFalse(r.contains(3, 10))
        assertFalse(r.contains(4, 9))
    }

    @Test
    fun `同一天内的小区间`() {
        val r = WeeklyQuietRange(startDow = 2, startHour = 9, endDow = 2, endHour = 17)
        assertFalse(r.crossesWeek)
        assertTrue(r.contains(2, 9))
        assertTrue(r.contains(2, 16))
        assertFalse(r.contains(2, 17))
        assertFalse(r.contains(2, 8))
        assertFalse(r.contains(3, 12))
    }

    @Test
    fun `跨全周 周一到周日几乎整周静默`() {
        val r = WeeklyQuietRange(startDow = 1, startHour = 0, endDow = 7, endHour = 23)
        assertTrue(r.contains(1, 0))
        assertTrue(r.contains(4, 12))
        assertTrue(r.contains(7, 22))
        assertFalse(r.contains(7, 23))
    }

    @Test
    fun `编码解码可往返`() {
        val encoded = WeeklyQuietRange.encode(mondayToFriday)
        assertEquals("1,5,5,17", encoded)
        val decoded = WeeklyQuietRange.parse(encoded)
        assertEquals(mondayToFriday, decoded)
    }

    @Test
    fun `非法字符串解析为null`() {
        assertNull(WeeklyQuietRange.parse(null))
        assertNull(WeeklyQuietRange.parse(""))
        assertNull(WeeklyQuietRange.parse("1,5,5"))
        assertNull(WeeklyQuietRange.parse("1,5,5,17,2"))
        assertNull(WeeklyQuietRange.parse("0,5,5,17"))
        assertNull(WeeklyQuietRange.parse("1,24,5,17"))
        assertNull(WeeklyQuietRange.parse("a,b,c,d"))
    }

    @Test
    fun `描述文案包含起止星期与小时`() {
        val text = mondayToFriday.describe()
        assertTrue(text.contains("周一"))
        assertTrue(text.contains("05:00"))
        assertTrue(text.contains("周五"))
        assertTrue(text.contains("17:00"))
    }
}
