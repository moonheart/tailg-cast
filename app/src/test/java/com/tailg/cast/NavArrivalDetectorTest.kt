package com.tailg.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavArrivalDetectorTest {

    @Test
    fun detectsAmapArrivalScreenshot() {
        val texts = listOf(
            "附近的停车场",
            "2026年报",
            "你的年度报告已送达",
            "立即查收",
            "用时25分钟",
            "14.1km 最高69km/h",
            "去小屋",
            "终点附近停车场",
            "智能推荐最优停车场",
            "去停车",
            "找到目的地了吗",
            "找到了",
            "没找到",
        )
        val res = NavArrivalDetector.detect(texts)
        assertTrue(res.arrived)
        assertEquals("终点附近停车场", res.reason)
    }

    @Test
    fun detectsTripSummaryWithoutStrongPhrases() {
        val texts = listOf(
            "用时18分钟",
            "8.6km 最高52km/h",
            "返回",
        )
        val res = NavArrivalDetector.detect(texts)
        assertTrue(res.arrived)
        assertEquals("行程用时+最高车速", res.reason)
    }

    @Test
    fun detectsGenericArrivalPhrase() {
        assertTrue(NavArrivalDetector.detect(listOf("您已到达目的地附近")).arrived)
        assertTrue(NavArrivalDetector.detect(listOf("本次行程结束")).arrived)
        assertTrue(NavArrivalDetector.detect(listOf("已到达终点")).arrived)
    }

    @Test
    fun ignoresActiveNavigation() {
        val texts = listOf(
            "剩余 4.2公里 12分钟",
            "预计 21:52 到达",
            "前方300米右转",
            "学园路",
            "全览",
            "退出",
        )
        assertFalse(NavArrivalDetector.detect(texts).arrived)
    }

    @Test
    fun ignoresRoutePreview() {
        val texts = listOf(
            "摩托车",
            "25分钟 14.1公里",
            "开始导航",
        )
        assertFalse(NavArrivalDetector.detect(texts).arrived)
    }

    @Test
    fun ignoresEmptyAndBlank() {
        assertFalse(NavArrivalDetector.detect(emptyList()).arrived)
        assertFalse(NavArrivalDetector.detect(listOf("", "   ")).arrived)
    }
}
