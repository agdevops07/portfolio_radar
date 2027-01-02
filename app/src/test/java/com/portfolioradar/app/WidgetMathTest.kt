package com.portfolioradar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetMathTest {
    @Test
    fun breadthState_handlesEmptyAndMixedCounts() {
        val empty = WidgetMath.breadthState(0, 0)
        assertFalse(empty.hasData)
        assertEquals(1, empty.max)
        assertEquals(0, empty.progress)

        val mixed = WidgetMath.breadthState(7, 3)
        assertTrue(mixed.hasData)
        assertEquals(10, mixed.max)
        assertEquals(7, mixed.progress)
    }

    @Test
    fun safePercent_guardsZeroAndNonFinite() {
        assertNull(WidgetMath.safePercent(100.0, 0.0))
        assertNull(WidgetMath.safePercent(100.0, -10.0))
        assertNull(WidgetMath.safePercent(Double.NaN, 100.0))
        assertEquals(10.0, WidgetMath.safePercent(10.0, 100.0)!!, 0.0001)
    }

    @Test
    fun signBucket_preservesActualMoveSignOnAllGreenOrAllRedDays() {
        assertEquals(1, WidgetMath.signBucket(0.8))
        assertEquals(-1, WidgetMath.signBucket(-0.4))
        assertEquals(0, WidgetMath.signBucket(0.0))
        assertEquals(0, WidgetMath.signBucket(null))
    }

    @Test
    fun effectiveHideAmounts_respectsOverrideAndAppSetting() {
        assertTrue(WidgetMath.effectiveHideAmounts(WidgetPrivacy.FOLLOW_APP, appHideAmounts = true))
        assertFalse(WidgetMath.effectiveHideAmounts(WidgetPrivacy.FOLLOW_APP, appHideAmounts = false))
        assertTrue(WidgetMath.effectiveHideAmounts(WidgetPrivacy.HIDE_AMOUNTS, appHideAmounts = false))
        assertFalse(WidgetMath.effectiveHideAmounts(WidgetPrivacy.SHOW_AMOUNTS, appHideAmounts = true))
    }

    @Test
    fun marketStatus_classifiesLiveClosedAndStale() {
        val now = 1_766_840_000_000L
        assertEquals(MarketStatus.STALE, WidgetMath.marketStatus(isOpen = true, fetchedAt = 0L, failedCount = 0, now = now))
        assertEquals(MarketStatus.STALE, WidgetMath.marketStatus(isOpen = false, fetchedAt = now - 60_000L, failedCount = 1, now = now))
        assertEquals(MarketStatus.STALE, WidgetMath.marketStatus(isOpen = true, fetchedAt = now - 40 * 60_000L, failedCount = 0, now = now))
        assertEquals(MarketStatus.LIVE, WidgetMath.marketStatus(isOpen = true, fetchedAt = now - 60_000L, failedCount = 0, now = now))
        assertEquals(MarketStatus.CLOSED, WidgetMath.marketStatus(isOpen = false, fetchedAt = now - 40 * 60_000L, failedCount = 0, now = now))
    }

    @Test
    fun sortPositions_autoUsesAbsDayPctInDayModeAndValueInHoldingsMode() {
        val a = Position("AAA.NS", 10, 1000.0)
        val b = Position("BBB.NS", 2, 200.0)
        val c = Position("CCC.NS", 5, 500.0)
        val quotes = mapOf(
            "AAA.NS" to Quote(101.0, 100.0),
            "BBB.NS" to Quote(95.0, 100.0),
            "CCC.NS" to Quote(103.0, 100.0)
        )
        val dayOrder = WidgetMath.sortPositions(listOf(a, b, c), quotes, holdingsMode = false, sort = WidgetSort.AUTO)
        assertEquals(listOf("BBB.NS", "CCC.NS", "AAA.NS"), dayOrder.map { it.ticker })

        val holdingsOrder = WidgetMath.sortPositions(listOf(a, b, c), quotes, holdingsMode = true, sort = WidgetSort.AUTO)
        assertEquals(listOf("AAA.NS", "CCC.NS", "BBB.NS"), holdingsOrder.map { it.ticker })

        val totalPctOrder = WidgetMath.sortPositions(listOf(a, b, c), quotes, holdingsMode = true, sort = WidgetSort.TOTAL_PCT)
        assertEquals(listOf("CCC.NS", "AAA.NS", "BBB.NS"), totalPctOrder.map { it.ticker })
    }

    @Test
    fun topMovers_separatesPositiveGainersAndNegativeLosers() {
        val rows = listOf(
            Position("AAA.NS", 10, 1000.0), // +4%
            Position("BBB.NS", 10, 1000.0), // +1%
            Position("CCC.NS", 10, 1000.0), // +2%
            Position("DDD.NS", 10, 1000.0), // +6%
            Position("EEE.NS", 10, 1000.0)  // 0%
        )
        val quotes = mapOf(
            "AAA.NS" to Quote(104.0, 100.0),
            "BBB.NS" to Quote(101.0, 100.0),
            "CCC.NS" to Quote(102.0, 100.0),
            "DDD.NS" to Quote(106.0, 100.0),
            "EEE.NS" to Quote(100.0, 100.0)
        )
        val (gainers, losers) = WidgetMath.topMovers(rows, quotes, totalMode = false, limit = 3)
        assertEquals(listOf("DDD", "AAA", "CCC"), gainers.map { it.symbol })
        assertTrue(losers.isEmpty())
    }

    @Test
    fun radarSignalCounts_computes200dRsiAndBigMoves() {
        fun snap(sym: String, sma200: Double, rsi: Double) = StockSnapshot(
            symbol = sym, company = sym, close = 100.0, change = 0.0,
            sma20Pct = 0.0, sma50Pct = 0.0, sma200Pct = sma200, stage = "",
            rsiDaily = rsi, rsiWeekly = 50.0, macdValue = 0.0, macdSignal = 0.0,
            adx = 20.0, atrPercent = 2.0, high52 = 120.0, low52 = 80.0,
            volumeRatio = 1.0, relativeStrength = "", support = 90.0,
            resistance = 110.0, emaCross = "", trend = ""
        )
        val counts = WidgetMath.radarSignalCounts(
            snapshots = listOf(
                snap("A", sma200 = 5.0, rsi = 74.0),
                snap("B", sma200 = -3.0, rsi = 26.0),
                snap("C", sma200 = Double.NaN, rsi = 50.0)
            ),
            tickers = listOf("A.NS", "B.NS", "C.NS"),
            quotes = mapOf(
                "A.NS" to Quote(106.0, 100.0), // +6% -> big move
                "B.NS" to Quote(94.0, 100.0),  // -6% -> big move
                "C.NS" to Quote(101.0, 100.0)
            )
        )
        assertEquals(1, counts.above200)
        assertEquals(2, counts.total200)
        assertEquals(1, counts.rsiOversold)
        assertEquals(1, counts.rsiOverbought)
        assertEquals(2, counts.bigMoves)
    }
}
