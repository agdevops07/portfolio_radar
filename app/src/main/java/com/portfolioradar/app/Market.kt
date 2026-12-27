package com.portfolioradar.app

import java.util.Calendar
import java.util.TimeZone

/** NSE session window used for automatic refresh. Exchange holidays are not known here. */
object Market {
    private val IST = TimeZone.getTimeZone("Asia/Kolkata")
    private const val OPEN = 9 * 60 + 10
    private const val CLOSE = 16 * 60 + 15

    private fun at(millis: Long) = Calendar.getInstance(IST).apply { timeInMillis = millis }

    private fun isWeekday(c: Calendar) =
        c.get(Calendar.DAY_OF_WEEK).let { it != Calendar.SATURDAY && it != Calendar.SUNDAY }

    fun isOpen(now: Long = System.currentTimeMillis()): Boolean {
        val c = at(now)
        val minutes = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        return isWeekday(c) && minutes in OPEN until CLOSE
    }

    private fun lastClose(now: Long): Long {
        val c = at(now).apply {
            set(Calendar.HOUR_OF_DAY, CLOSE / 60)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        while (!isWeekday(c) || c.timeInMillis > now) c.add(Calendar.DAY_OF_MONTH, -1)
        return c.timeInMillis
    }

    /** True while open, or once afterwards if the closing prices haven't been fetched. */
    fun needsFetch(fetchedAt: Long, now: Long = System.currentTimeMillis()): Boolean =
        isOpen(now) || fetchedAt < lastClose(now)
}