package com.portfolioradar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureHelpersTest {
    @Test
    fun alignNormalizedOverlay_scalesToBaselineAndCarriesForward() {
        val times = listOf(1L, 2L, 3L, 4L)
        val index = mapOf(1L to 20_000.0, 3L to 22_000.0)
        val aligned = alignNormalizedOverlay(times, baseline = 100_000.0, indexPoints = index)
        assertEquals(4, aligned.size)
        assertEquals(100_000.0, aligned[0], 0.01)
        assertEquals(100_000.0, aligned[1], 0.01)
        assertEquals(110_000.0, aligned[2], 0.01)
        assertEquals(110_000.0, aligned[3], 0.01)
    }

    @Test
    fun alignNormalizedOverlay_returnsEmptyForInvalidInput() {
        assertTrue(alignNormalizedOverlay(listOf(1L), 100_000.0, mapOf(1L to 20_000.0)).isEmpty())
        assertTrue(alignNormalizedOverlay(listOf(1L, 2L), 0.0, mapOf(1L to 20_000.0)).isEmpty())
        assertTrue(alignNormalizedOverlay(listOf(1L, 2L), 100_000.0, emptyMap()).isEmpty())
    }

    @Test
    fun cleanHeadline_stripsTrailingSource() {
        val title = "Infosys Q3 results beat estimates - CNBC TV18"
        assertEquals("Infosys Q3 results beat estimates", News.cleanHeadline(title, "CNBC TV18"))
        assertEquals(title, News.cleanHeadline(title, "Mint"))
    }

    @Test
    fun formatNewsAge_formatsRelativeWindows() {
        val now = 1_766_840_000_000L
        assertEquals("Just now", News.formatNewsAge(now - 20_000L, now))
        assertEquals("15m ago", News.formatNewsAge(now - 15 * 60_000L, now))
        assertEquals("3h ago", News.formatNewsAge(now - 3 * 3_600_000L, now))
        assertEquals("2d ago", News.formatNewsAge(now - 2 * 86_400_000L, now))
        assertEquals("", News.formatNewsAge(0L, now))
    }
}
