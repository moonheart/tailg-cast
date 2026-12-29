package com.tailg.cast

/**
 * 根据地图界面的可见文本判断导航是否已到达终点。
 *
 * 覆盖高德摩托车/驾车到达总结页（如“终点附近停车场”“找到目的地了吗”“用时25分钟”+“最高69km/h”等），
 * 以及百度地图等常见到达提示，同时避开路线规划页和导航进行中的界面。
 */
object NavArrivalDetector {

    data class Result(
        val arrived: Boolean,
        val reason: String = "",
    )

    private val STRONG_PHRASES = listOf(
        "终点附近停车场",
        "找到目的地了吗",
        "已到达目的地",
        "已到达终点",
        "到达目的地",
        "到达终点",
        "本次行程结束",
        "行程已结束",
        "您已到达",
    )

    private val ROUTE_PREVIEW_PHRASES = listOf(
        "开始导航",
        "开始骑行",
    )

    private val DURATION_REGEX = Regex("""用时\s*\d+\s*(?:小时|分钟|分|秒)""")
    private val MAX_SPEED_REGEX = Regex("""最高\s*\d+\s*km/h""", RegexOption.IGNORE_CASE)

    fun detect(rawTexts: Collection<String>): Result {
        if (rawTexts.isEmpty()) return Result(false)
        val texts = rawTexts.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        if (texts.isEmpty()) return Result(false)

        // 强特征：只会在到达页/结束页出现
        for (t in texts) {
            for (phrase in STRONG_PHRASES) {
                if (t.contains(phrase)) {
                    return Result(true, phrase)
                }
            }
        }

        // 路线规划页不判为已到达
        val isPreview = texts.any { t ->
            ROUTE_PREVIEW_PHRASES.any { p -> t == p || t.contains(p) }
        }
        if (isPreview) return Result(false)

        // 组合特征：找到了 + 没找到
        val hasFound = texts.any { it == "找到了" }
        val hasNotFound = texts.any { it == "没找到" }
        if (hasFound && hasNotFound) {
            return Result(true, "找到了/没找到")
        }

        // 组合特征：智能推荐最优停车场 + 去停车
        val hasBestPark = texts.any { it.contains("智能推荐最优停车场") }
        val hasGoPark = texts.any { it == "去停车" || it.contains("去停车") }
        if (hasBestPark && hasGoPark) {
            return Result(true, "推荐停车场/去停车")
        }

        // 组合特征：行程用时 + 最高车速/停车/找到目的地反馈
        val hasDuration = texts.any { DURATION_REGEX.containsMatchIn(it) }
        if (hasDuration) {
            val hasMaxSpeed = texts.any { MAX_SPEED_REGEX.containsMatchIn(it) }
            val hasNearbyPark = texts.any { it.contains("附近的停车场") }
            if (hasMaxSpeed) return Result(true, "行程用时+最高车速")
            if (hasGoPark) return Result(true, "行程用时+去停车")
            if (hasNearbyPark) return Result(true, "行程用时+附近的停车场")
            if (hasFound || hasNotFound) return Result(true, "行程用时+目的地确认")
        }

        return Result(false)
    }
}
