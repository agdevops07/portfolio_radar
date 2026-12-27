package com.portfolioradar.app

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** One trading day. `day` counts days since 1970 in IST. */
data class Bar(val day: Long, val high: Double, val low: Double, val close: Double, val volume: Double)

/** Indicator maths only, with no Android code. NaN means there isn't enough history. */
object Indicators {
    fun sma(v: List<Double>, n: Int, back: Int = 0): Double =
        if (v.size < n + back) Double.NaN else v.subList(v.size - back - n, v.size - back).average()

    fun ema(v: List<Double>, n: Int): List<Double> {
        if (v.isEmpty()) return emptyList()
        val k = 2.0 / (n + 1)
        var e = v.first()
        return v.map { e += k * (it - e); e }
    }

    /** Wilder smoothing, seeded with a plain average. */
    private fun wilder(v: List<Double>, n: Int): List<Double> {
        if (v.size < n) return emptyList()
        var s = v.take(n).average()
        return listOf(s) + v.drop(n).map { s += (it - s) / n; s }
    }

    fun rsi(close: List<Double>, n: Int = 14): Double {
        val moves = close.zipWithNext { a, b -> b - a }
        val up = wilder(moves.map { max(it, 0.0) }, n).lastOrNull() ?: return Double.NaN
        val down = wilder(moves.map { max(-it, 0.0) }, n).last()
        return if (up + down == 0.0) 50.0 else 100 * up / (up + down)
    }

    /** MACD line and signal line (12, 26, 9). */
    fun macd(close: List<Double>): Pair<Double, Double> {
        if (close.size < 35) return Double.NaN to Double.NaN
        val line = ema(close, 12).zip(ema(close, 26)) { a, b -> a - b }
        return line.last() to ema(line, 9).last()
    }

    /** ATR and ADX over 14 days. */
    fun atrAdx(bars: List<Bar>, n: Int = 14): Pair<Double, Double> {
        val tr = mutableListOf<Double>()
        val plus = mutableListOf<Double>()
        val minus = mutableListOf<Double>()
        bars.zipWithNext { p, c ->
            tr.add(max(c.high - c.low, max(abs(c.high - p.close), abs(c.low - p.close))))
            val up = c.high - p.high
            val down = p.low - c.low
            plus.add(if (up > down && up > 0) up else 0.0)
            minus.add(if (down > up && down > 0) down else 0.0)
        }
        val atr = wilder(tr, n)
        val p = wilder(plus, n)
        val m = wilder(minus, n)
        val dx = atr.indices.map {
            val sum = p[it] + m[it]
            if (sum == 0.0) 0.0 else 100 * abs(p[it] - m[it]) / sum
        }
        return (atr.lastOrNull() ?: Double.NaN) to (wilder(dx, n).lastOrNull() ?: Double.NaN)
    }

    /** Last close of each Monday-to-Sunday week. 1 Jan 1970 was a Thursday. */
    fun weekly(bars: List<Bar>): List<Double> =
        bars.groupBy { (it.day + 3) / 7 }.values.map { it.last().close }

    private fun cross(close: List<Double>): String {
        if (close.size < 200) return "Not enough history"
        val diff = ema(close, 50).zip(ema(close, 200)) { a, b -> a - b }
        val above = diff.last() > 0
        // The first 100 days are ignored while the long average settles.
        val index = (diff.size - 1 downTo 100).firstOrNull { (diff[it - 1] > 0) != above }
            ?: return "Not confirmed"
        val name = if (above) "Golden cross" else "Death cross"
        return "$name – ${diff.size - 1 - index} sessions ago"
    }

    /** Straight-line fit through the log of the last year's closes, per 21 sessions. */
    private fun trend(close: List<Double>): String {
        val y = close.takeLast(252).map { ln(it) }
        val mx = (y.size - 1) / 2.0
        val my = y.average()
        val slope = y.indices.sumOf { (it - mx) * (y[it] - my) } /
                y.indices.sumOf { (it - mx) * (it - mx) }
        val monthly = (exp(slope * 21) - 1) * 100
        val word = if (monthly > 1) "Up" else if (monthly < -1) "Down" else "Sideways"
        return "$word, ${signed(monthly)}%/month"
    }

    /** Needs at least 30 bars. `index` is the Nifty 50, and may be empty. */
    fun snapshot(symbol: String, company: String, bars: List<Bar>, index: List<Bar>): StockSnapshot {
        val close = bars.map { it.close }
        val last = close.last()
        fun versus(n: Int) = (last / sma(close, n) - 1) * 100
        val s50 = sma(close, 50)
        val s200 = sma(close, 200)
        val s200Before = sma(close, 200, 20)
        val stage = when {
            s200Before.isNaN() -> "Stage unknown – short history"
            last > s200 && s50 > s200 && s200 > s200Before -> "Stage 2 – Advancing"
            last < s200 && s50 < s200 && s200 < s200Before -> "Stage 4 – Declining"
            else -> "Stage 1 or 3 – Basing or topping"
        }
        val (macd, signal) = macd(close)
        val (atr, adx) = atrAdx(bars)
        val year = bars.takeLast(252)
        val month = bars.takeLast(20)
        val average = bars.dropLast(1).takeLast(20).map { it.volume }.average()

        var strength = "Not available"
        if (close.size > 63 && index.isNotEmpty()) {
            val start = bars[bars.size - 64].day
            val then = index.lastOrNull { it.day <= start }
            if (then != null) {
                val diff = (last / close[close.size - 64] - index.last().close / then.close) * 100
                val word = if (diff >= 0) "Ahead of" else "Behind"
                strength = "$word Nifty by ${money(abs(diff))}% (3 months)"
            }
        }

        return StockSnapshot(
            symbol, company, last, (last / close[close.size - 2] - 1) * 100,
            versus(20), versus(50), versus(200), stage,
            rsi(close), rsi(weekly(bars)), macd, signal, adx, atr / last * 100,
            year.maxOf { it.high }, year.minOf { it.low },
            if (average > 0) bars.last().volume / average else Double.NaN,
            strength,
            month.minOf { min(it.low, it.close) }, month.maxOf { max(it.high, it.close) },
            cross(close), trend(close)
        )
    }
}