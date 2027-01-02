package com.portfolioradar.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class ScanGroup(val label: String) { BASES("Bases"), TREND("Breakouts"), REVERSAL("Reversals"), CANDLE("Candles") }

/** `bull` is null for setups that don't point either way. */
enum class Scan(val label: String, val bull: Boolean?, val group: ScanGroup, val rule: String) {
    CUP_HANDLE("Cup and handle", true, ScanGroup.BASES, "Rounded base back to the old high, then a small dip"),
    VCP("Volatility contraction", true, ScanGroup.BASES, "Uptrend with three ever smaller ranges and quiet volume"),
    VCP_PIVOT("VCP near pivot", true, ScanGroup.BASES, "Contraction within 3% of its breakout level"),
    BULL_FLAG("Bull flag", true, ScanGroup.BASES, "Sharp rise, then a shallow drift lower"),
    FLAT_BASE("Flat base", true, ScanGroup.BASES, "Six weeks within 15% after a 20% rise"),
    DARVAS("Darvas box", true, ScanGroup.BASES, "Tight box under a high near the year's best"),
    ASC_TRIANGLE("Ascending triangle", true, ScanGroup.BASES, "Level highs with rising lows"),
    SYM_TRIANGLE("Symmetrical triangle", null, ScanGroup.BASES, "Falling highs with rising lows"),
    DESC_TRIANGLE("Descending triangle", false, ScanGroup.BASES, "Level lows with falling highs"),
    BEAR_FLAG("Bear flag", false, ScanGroup.BASES, "Sharp fall, then a weak bounce"),
    HIGH_TIGHT("High tight flag", true, ScanGroup.BASES, "Nearly doubled in 8 weeks, then held within 25%"),
    THREE_TIGHT("Three weeks tight", true, ScanGroup.BASES, "Three weekly closes within 1.5%"),
    SAUCER("Rounding bottom", true, ScanGroup.BASES, "Slow saucer-shaped recovery over six months"),
    CUP("Cup without handle", true, ScanGroup.BASES, "Rounded base just back at the old high"),
    BASE_ON_BASE("Base on base", true, ScanGroup.BASES, "A new base sitting on top of the last one"),
    ASC_BASE("Ascending base", true, ScanGroup.BASES, "Three pullbacks, each ending higher"),

    BLUE_SKY("Blue sky", true, ScanGroup.TREND, "Within 3% of the highest price in the data"),
    HIGH("52W breakout", true, ScanGroup.TREND, "Closes above the past year's high"),
    TIGHT("Tight near high", true, ScanGroup.TREND, "Within 5% of the year's high, 10-day range under 8%"),
    STAGE2("Stage 2 uptrend", true, ScanGroup.TREND, "Trend template: rising averages in order, near the high"),
    GOLDEN("Golden cross", true, ScanGroup.TREND, "50-day moved above 200-day in the last 5 sessions"),
    PULLBACK("50 DMA pullback", true, ScanGroup.TREND, "Uptrend that has come back to its 50-day average"),
    RECLAIM("200 DMA reclaim", true, ScanGroup.TREND, "Back above the 200-day in the last 3 sessions"),
    MULTI_YEAR("Multi-year breakout", true, ScanGroup.TREND, "Clears a high that had stood for months"),
    IPO_BASE("IPO base", true, ScanGroup.TREND, "Listed within a year and holding a tight range"),
    STAGE4("Stage 4 breakdown", false, ScanGroup.TREND, "Started a declining stage in the last 10 sessions"),
    SURGE("Volume surge", true, ScanGroup.TREND, "Up 4% or more on twice the usual volume"),
    LOW("52W breakdown", false, ScanGroup.TREND, "Closes below the past year's low"),
    DEATH("Death cross", false, ScanGroup.TREND, "50-day moved below 200-day in the last 5 sessions"),
    LOSE200("Lost 200 DMA", false, ScanGroup.TREND, "Fell below the 200-day in the last 3 sessions"),
    LOSE50("Lost 50 DMA", false, ScanGroup.TREND, "Fell below the 50-day on 1.5x volume"),
    SELLOFF("Volume selloff", false, ScanGroup.TREND, "Down 4% or more on twice the usual volume"),

    DOUBLE_BOTTOM("Double bottom breakout", true, ScanGroup.REVERSAL, "Two similar lows, now above the peak between"),
    HEAD_SHOULDERS("Head and shoulders", false, ScanGroup.REVERSAL, "Three peaks, middle highest, neckline broken"),
    DOUBLE_TOP("Double top breakdown", false, ScanGroup.REVERSAL, "Two similar highs, now below the dip between"),
    INVERSE_HS("Inverse head and shoulders", true, ScanGroup.REVERSAL, "Three troughs, middle lowest, neckline cleared"),
    FAILED_BREAKOUT("Failed breakout", false, ScanGroup.REVERSAL, "Broke out in the last 5 sessions and fell back"),

    BULL_ENGULF("Bullish engulfing", true, ScanGroup.CANDLE, "Up day swallows the previous down day after a fall"),
    HAMMER("Hammer", true, ScanGroup.CANDLE, "Long lower wick after a fall"),
    INSIDE("Inside day", null, ScanGroup.CANDLE, "Today's range sits inside yesterday's"),
    BEAR_ENGULF("Bearish engulfing", false, ScanGroup.CANDLE, "Down day swallows the previous up day after a rise"),
    SHOOTING_STAR("Shooting star", false, ScanGroup.CANDLE, "Long upper wick after a rise"),
    MORNING_STAR("Morning star", true, ScanGroup.CANDLE, "Fall, pause, then a strong recovery day"),
    EVENING_STAR("Evening star", false, ScanGroup.CANDLE, "Rise, pause, then a strong down day"),
    NR7("NR7", null, ScanGroup.CANDLE, "Narrowest range in 7 sessions"),
    OUTSIDE("Outside day", null, ScanGroup.CANDLE, "Range covers all of yesterday's"),
    PIERCING("Piercing line", true, ScanGroup.CANDLE, "Opens lower, closes above the middle of the down day"),
    DARK_CLOUD("Dark cloud cover", false, ScanGroup.CANDLE, "Opens higher, closes below the middle of the up day"),
    BULL_HARAMI("Bullish harami", true, ScanGroup.CANDLE, "Small up body inside a large down body"),
    BEAR_HARAMI("Bearish harami", false, ScanGroup.CANDLE, "Small down body inside a large up body")
}

/** `open` is NaN where the source doesn't give it; candle shapes are then skipped. */
class Candle(val open: Double, val high: Double, val low: Double, val close: Double, val volume: Double)

/** Which scans the latest daily candle completes. */
object Patterns {
    fun find(x: List<Candle>): List<Scan> {
        val n = x.size
        val found = mutableSetOf<Scan>()
        fun add(scan: Scan, condition: Boolean) { if (condition) found += scan }
        if (n < 30) return emptyList()

        val t = n - 1
        val now = x[t]
        val before = x[t - 1]
        val c = now.close
        val sums = DoubleArray(n + 1)
        for (i in 0 until n) sums[i + 1] = sums[i] + x[i].close
        fun avg(i: Int, length: Int) = (sums[i + 1] - sums[i + 1 - length]) / length
        fun high(from: Int, to: Int) = (max(0, from)..to).maxOf { x[it].high }
        fun low(from: Int, to: Int) = (max(0, from)..to).minOf { x[it].low }
        fun range(from: Int, to: Int) = high(from, to).let { (it - low(from, to)) / it }
        val usual = (t - 20 until t).sumOf { x[it].volume } / 20
        val times = if (usual > 0) now.volume / usual else 0.0
        val change = (c / before.close - 1) * 100

        // Candle shapes.
        candles(x, ::add)
        add(Scan.INSIDE, now.high < before.high && now.low > before.low)
        add(Scan.OUTSIDE, now.high > before.high && now.low < before.low)
        add(Scan.NR7, (t - 6 until t).all { x[it].high - x[it].low > now.high - now.low })
        add(Scan.SURGE, change >= 4 && times >= 2)
        add(Scan.SELLOFF, change <= -4 && times >= 2)

        // A young listing has little history.
        add(Scan.IPO_BASE, n < 250 && range(t - 19, t) <= 0.20 && c >= high(0, t) * 0.85)
        if (n < 60) return found.toList()

        val s50 = avg(t, 50)
        add(Scan.LOSE50, c < s50 && before.close >= avg(t - 1, 50) && times >= 1.5)
        add(Scan.THREE_TIGHT, c > s50 && listOf(x[t - 5].close, x[t - 10].close).all { abs(it / c - 1) <= 0.015 })

        // Flags: a sharp move ending a few sessions ago, then a partial retrace.
        val peak = (t - 24..t).maxByOrNull { x[it].high }!!
        if (peak in t - 20..t - 3) {
            val top = x[peak].high
            val base = low(peak - 20, peak)
            val dip = low(peak + 1, t)
            add(Scan.BULL_FLAG, top / base >= 1.2 && dip >= top - (top - base) * 0.5 && c < top)
            add(Scan.HIGH_TIGHT, top / low(peak - 40, peak) >= 1.9 && dip >= top * 0.75)
        }
        val trough = (t - 24..t).minByOrNull { x[it].low }!!
        if (trough in t - 20..t - 3) {
            val bottom = x[trough].low
            val from = high(trough - 20, trough)
            add(Scan.BEAR_FLAG, bottom / from <= 0.85 &&
                    high(trough + 1, t) <= bottom + (from - bottom) * 0.5 && c > bottom)
        }

        // Swing points: the highest or lowest within 4 sessions either side.
        val highs = (max(4, t - 90)..t - 4).filter { i -> (i - 4..i + 4).all { x[it].high <= x[i].high } }
        val lows = (max(4, t - 90)..t - 4).filter { i -> (i - 4..i + 4).all { x[it].low >= x[i].low } }
        val recentHighs = highs.filter { it >= t - 60 }.takeLast(3).map { x[it].high }
        val recentLows = lows.filter { it >= t - 60 }.takeLast(3).map { x[it].low }
        if (recentHighs.size >= 2 && recentLows.size >= 2) {
            val (h1, h2) = recentHighs.takeLast(2)
            val (l1, l2) = recentLows.takeLast(2)
            val levelHighs = abs(h2 / h1 - 1) <= 0.025
            val levelLows = abs(l2 / l1 - 1) <= 0.025
            val rising = l2 > l1 * 1.025
            val falling = h2 < h1 * 0.975
            val inside = c <= max(h1, h2) * 1.01 && c >= min(l1, l2) * 0.99
            add(Scan.ASC_TRIANGLE, inside && levelHighs && rising)
            add(Scan.SYM_TRIANGLE, inside && falling && rising)
            add(Scan.DESC_TRIANGLE, inside && falling && levelLows)
        }

        // Double and triple swing reversals, counted only when the break is recent.
        fun brokeUp(level: Double) = c > level && (t - 5 until t).any { x[it].close <= level }
        fun brokeDown(level: Double) = c < level && (t - 5 until t).any { x[it].close >= level }
        if (lows.size >= 2) {
            val (a, b) = lows.takeLast(2)
            add(Scan.DOUBLE_BOTTOM, b - a >= 15 && abs(x[b].low / x[a].low - 1) <= 0.03 && brokeUp(high(a, b)))
        }
        if (highs.size >= 2) {
            val (a, b) = highs.takeLast(2)
            add(Scan.DOUBLE_TOP, b - a >= 15 && abs(x[b].high / x[a].high - 1) <= 0.03 && brokeDown(low(a, b)))
        }
        if (highs.size >= 3) {
            val (a, b, d) = highs.takeLast(3)
            add(Scan.HEAD_SHOULDERS, x[b].high > max(x[a].high, x[d].high) * 1.03 &&
                    abs(x[d].high / x[a].high - 1) <= 0.06 && brokeDown((low(a, b) + low(b, d)) / 2))
        }
        if (lows.size >= 3) {
            val (a, b, d) = lows.takeLast(3)
            add(Scan.INVERSE_HS, x[b].low < min(x[a].low, x[d].low) * 0.97 &&
                    abs(x[d].low / x[a].low - 1) <= 0.06 && brokeUp((high(a, b) + high(b, d)) / 2))
        }
        if (n >= 70) {
            val ceiling = high(t - 65, t - 5)
            add(Scan.FAILED_BREAKOUT, high(t - 4, t) > ceiling && c < ceiling)
        }

        if (n >= 100) {
            add(Scan.FLAT_BASE, range(t - 29, t) <= 0.15 && c > s50 && c >= high(t - 29, t) * 0.9 &&
                    x[t - 30].close / low(t - 90, t - 30) >= 1.2)
            add(Scan.BASE_ON_BASE, c > s50 && range(t - 24, t) <= 0.15 && range(t - 60, t - 30) <= 0.20 &&
                    low(t - 24, t) >= high(t - 60, t - 30) * 0.95)
            val legs = listOf(t - 71 to t - 48, t - 47 to t - 24, t - 23 to t)
            val tops = legs.map { high(it.first, it.second) }
            val floors = legs.map { low(it.first, it.second) }
            add(Scan.ASC_BASE, tops[0] < tops[1] && tops[1] < tops[2] && floors[0] < floors[1] &&
                    floors[1] < floors[2] && legs.all { range(it.first, it.second) in 0.08..0.22 })
        }

        if (n >= 160) {
            // Cup: an old high, a rounded dip of 12 to 40%, and a return to it.
            val rim = (t - 150..t - 35).maxByOrNull { x[it].high }!!
            val rimHigh = x[rim].high
            val bottom = (rim..t).minByOrNull { x[it].low }!!
            val depth = 1 - x[bottom].low / rimHigh
            if (depth in 0.12..0.40 && bottom - rim >= 10 && t - bottom >= 10) {
                val right = (bottom..t).maxByOrNull { x[it].high }!!
                val back = x[right].high >= rimHigh * 0.95 && right - rim >= 35
                val dip = if (right < t) 1 - low(right + 1, t) / x[right].high else 0.0
                add(Scan.CUP_HANDLE, back && t - right in 5..25 && dip in 0.03..0.15 && c <= rimHigh * 1.02)
                add(Scan.CUP, back && dip < 0.03 && c >= rimHigh * 0.95 && c <= rimHigh * 1.02)
            }
            val first = avg(t - 80, 40)
            val middle = avg(t - 40, 40)
            val last = avg(t, 40)
            add(Scan.SAUCER, middle < first * 0.95 && middle < last * 0.95 &&
                    range(t - 119, t) in 0.12..0.40 && c >= high(t - 119, t) * 0.92)
        }

        if (n >= 30) add(Scan.BLUE_SKY, n >= 250 && c >= high(0, t) * 0.97)
        if (n >= 400) {
            val old = high(0, t - 60)
            add(Scan.MULTI_YEAR, c > old && (t - 20 until t).any { x[it].close <= old })
        }

        if (n >= 100) {
            val box = high(t - 20, t - 3)
            add(Scan.DARVAS, high(t - 2, t) <= box && c >= low(t - 14, t) && range(t - 14, t) <= 0.12 &&
                    box >= high(t - 249, t) * 0.9 && c >= box * 0.92)
            // Three shrinking 20-day ranges in an uptrend, with volume drying up.
            val quiet = (t - 9..t).sumOf { x[it].volume } / 10 < (t - 49..t).sumOf { x[it].volume } / 50
            val third = range(t - 19, t)
            val contracting = c > s50 && range(t - 59, t - 40) > range(t - 39, t - 20) &&
                    range(t - 39, t - 20) > third && third < 0.10 && quiet
            add(Scan.VCP, contracting)
            add(Scan.VCP_PIVOT, contracting && c >= high(t - 19, t) * 0.97)
        }

        if (n < 230) return found.toList()
        val s150 = avg(t, 150)
        val s200 = avg(t, 200)
        val yearHigh = high(t - 251, t - 1)
        val yearLow = low(t - 251, t - 1)
        add(Scan.HIGH, c > yearHigh)
        add(Scan.LOW, c < yearLow)
        add(Scan.TIGHT, c <= yearHigh && c >= yearHigh * 0.95 && range(t - 9, t) < 0.08)
        // Minervini's trend template.
        add(Scan.STAGE2, c > s50 && s50 > s150 && s150 > s200 && s200 > avg(t - 21, 200) &&
                c >= yearLow * 1.25 && c >= yearHigh * 0.75)
        val spread = avg(t - 5, 50) - avg(t - 5, 200)
        add(Scan.GOLDEN, s50 > s200 && spread <= 0)
        add(Scan.DEATH, s50 < s200 && spread >= 0)
        add(Scan.RECLAIM, c > s200 && (t - 3 until t).any { x[it].close < avg(it, 200) })
        add(Scan.LOSE200, c < s200 && (t - 3 until t).any { x[it].close > avg(it, 200) })
        add(Scan.PULLBACK, c > s200 && s50 > s200 && c >= s50 * 0.98 && c <= s50 * 1.03 &&
                (t - 29..t).maxOf { x[it].close } > s50 * 1.10)
        fun declining(i: Int) = x[i].close < avg(i, 200) && avg(i, 50) < avg(i, 200) &&
                avg(i, 200) < avg(i - 20, 200)
        if (n >= 231) add(Scan.STAGE4, declining(t) && !declining(t - 10))
        return found.toList()
    }

    private fun candles(x: List<Candle>, add: (Scan, Boolean) -> Unit) {
        val t = x.size - 1
        val a = x[t - 2]
        val p = x[t - 1]
        val d = x[t]
        if (a.open.isNaN() || p.open.isNaN() || d.open.isNaN()) return
        fun body(k: Candle) = abs(k.close - k.open)
        fun up(k: Candle) = k.close > k.open
        fun down(k: Candle) = k.close < k.open
        fun large(k: Candle) = body(k) >= (k.high - k.low) * 0.5
        val fell = x[t - 1].close < x[t - 6].close
        val rose = x[t - 1].close > x[t - 6].close
        val upper = d.high - max(d.open, d.close)
        val lower = min(d.open, d.close) - d.low
        val real = body(d) > 0

        add(Scan.BULL_ENGULF, fell && down(p) && up(d) && d.open <= p.close && d.close >= p.open && body(d) > body(p))
        add(Scan.BEAR_ENGULF, rose && up(p) && down(d) && d.open >= p.close && d.close <= p.open && body(d) > body(p))
        add(Scan.HAMMER, fell && real && lower >= body(d) * 2 && upper <= body(d))
        add(Scan.SHOOTING_STAR, rose && real && upper >= body(d) * 2 && lower <= body(d))
        add(Scan.MORNING_STAR, down(a) && large(a) && body(p) <= body(a) * 0.35 && up(d) &&
                d.close > (a.open + a.close) / 2)
        add(Scan.EVENING_STAR, up(a) && large(a) && body(p) <= body(a) * 0.35 && down(d) &&
                d.close < (a.open + a.close) / 2)
        add(Scan.PIERCING, fell && down(p) && large(p) && up(d) && d.open < p.close &&
                d.close > (p.open + p.close) / 2 && d.close < p.open)
        add(Scan.DARK_CLOUD, rose && up(p) && large(p) && down(d) && d.open > p.close &&
                d.close < (p.open + p.close) / 2 && d.close > p.open)
        add(Scan.BULL_HARAMI, down(p) && large(p) && up(d) && d.open > p.close && d.close < p.open &&
                body(d) <= body(p) * 0.5)
        add(Scan.BEAR_HARAMI, up(p) && large(p) && down(d) && d.open < p.close && d.close > p.open &&
                body(d) <= body(p) * 0.5)
    }
}