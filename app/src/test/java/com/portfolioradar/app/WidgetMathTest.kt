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
        assertEquals(1, WidgetMath.signBucket(0.8))   // worst stock on all-green day is still positive
        assertEquals(-1, WidgetMath.signBucket(-0.4)) // best stock on all-red day is still negative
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
        val a = Position("AAA.NS", 10, 1000.0)   // value ~1010, day +1%
        val b = Position("BBB.NS", 2, 200.0)     // value ~190,  day -5%
        val c = Position("CCC.NS", 5, 500.0)     // value ~515,  day +3%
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
}
