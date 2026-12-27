package com.portfolioradar.app

import kotlin.math.abs

enum class WidgetSort(val key: String, val label: String) {
    AUTO("auto", "Smart (Auto)"),
    VALUE("value", "Value"),
    DAY_PCT("day_pct", "Day %"),
    TOTAL_PCT("total_pct", "Total %"),
    NAME("name", "Name");

    companion object {
        fun fromKey(key: String?): WidgetSort =
            entries.firstOrNull { it.key == key } ?: AUTO
    }
}

enum class WidgetPrivacy(val key: String, val label: String) {
    FOLLOW_APP("follow", "Follow app"),
    HIDE_AMOUNTS("hide", "Hide ₹ (% only)"),
    SHOW_AMOUNTS("show", "Always show ₹");

    companion object {
        fun fromKey(key: String?): WidgetPrivacy =
            entries.firstOrNull { it.key == key } ?: FOLLOW_APP
    }
}

enum class MarketStatus { LIVE, CLOSED, STALE }

data class BreadthState(
    val up: Int,
    val down: Int,
    val hasData: Boolean,
    val max: Int,
    val progress: Int
)

/** Pure widget calculation helpers (no Android framework dependencies). */
object WidgetMath {
    private const val STALE_MS = 30 * 60_000L

    fun shortTicker(ticker: String): String =
        ticker.substringBefore('.').removeSuffix("-SM")

    fun effectiveHideAmounts(privacy: WidgetPrivacy, appHideAmounts: Boolean): Boolean =
        when (privacy) {
            WidgetPrivacy.FOLLOW_APP -> appHideAmounts
            WidgetPrivacy.HIDE_AMOUNTS -> true
            WidgetPrivacy.SHOW_AMOUNTS -> false
        }

    fun maskAmount(text: String, hide: Boolean): String = if (hide) "₹••••" else text

    /** Returns null instead of NaN/Infinity when denominator is zero or non-finite. */
    fun safePercent(delta: Double, base: Double): Double? {
        if (!delta.isFinite() || !base.isFinite() || base <= 0.0) return null
        val pct = delta / base * 100.0
        return pct.takeIf { it.isFinite() }
    }

    fun breadthState(up: Int, down: Int): BreadthState {
        val safeUp = up.coerceAtLeast(0)
        val safeDown = down.coerceAtLeast(0)
        val total = safeUp + safeDown
        return BreadthState(
            up = safeUp,
            down = safeDown,
            hasData = total > 0,
            max = maxOf(total, 1),
            progress = safeUp
        )
    }

    fun marketStatus(
        isOpen: Boolean,
        fetchedAt: Long,
        failedCount: Int,
        now: Long = System.currentTimeMillis()
    ): MarketStatus = when {
        fetchedAt == 0L || failedCount > 0 -> MarketStatus.STALE
        isOpen && now - fetchedAt > STALE_MS -> MarketStatus.STALE
        isOpen -> MarketStatus.LIVE
        else -> MarketStatus.CLOSED
    }

    fun dayChangePct(position: Position, quotes: Map<String, Quote>): Double? {
        val q = quotes[position.ticker] ?: return null
        val prev = q.previousClose ?: return null
        return safePercent(q.price - prev, prev)
    }

    fun totalChangePct(position: Position, quotes: Map<String, Quote>): Double? {
        val q = quotes[position.ticker] ?: return null
        return safePercent(position.quantity * q.price - position.invested, position.invested)
    }

    fun sortPositions(
        rows: List<Position>,
        quotes: Map<String, Quote>,
        holdingsMode: Boolean,
        sort: WidgetSort
    ): List<Position> = when (sort) {
        WidgetSort.AUTO -> if (holdingsMode) {
            rows.sortedByDescending { it.quantity * (quotes[it.ticker]?.price ?: it.averagePrice) }
        } else {
            rows.sortedWith(
                compareByDescending<Position> { dayChangePct(it, quotes)?.let(::abs) ?: Double.NEGATIVE_INFINITY }
                    .thenBy { shortTicker(it.ticker) }
            )
        }
        WidgetSort.VALUE -> rows.sortedByDescending {
            it.quantity * (quotes[it.ticker]?.price ?: it.averagePrice)
        }
        WidgetSort.DAY_PCT -> rows.sortedWith(
            compareByDescending<Position> { dayChangePct(it, quotes) ?: Double.NEGATIVE_INFINITY }
                .thenBy { shortTicker(it.ticker) }
        )
        WidgetSort.TOTAL_PCT -> rows.sortedWith(
            compareByDescending<Position> { totalChangePct(it, quotes) ?: Double.NEGATIVE_INFINITY }
                .thenBy { shortTicker(it.ticker) }
        )
        WidgetSort.NAME -> rows.sortedBy { shortTicker(it.ticker) }
    }

    /** Sign bucket for move colors: 1 positive, -1 negative, 0 flat/unknown. */
    fun signBucket(value: Double?): Int = when {
        value == null || !value.isFinite() || value == 0.0 -> 0
        value > 0.0 -> 1
        else -> -1
    }
}
