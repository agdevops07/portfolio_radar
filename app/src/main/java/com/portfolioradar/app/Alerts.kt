package com.portfolioradar.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlin.math.abs

private const val CHANNEL = "price_alerts"

/** Notifies once a day per stock: a big move, or a fall below the 200-day average. */
object Alerts {
    suspend fun check(context: Context) {
        if (!Market.isOpen() || !AppSettings.alertsOn) return
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission("android.permission.POST_NOTIFICATIONS") !=
            PackageManager.PERMISSION_GRANTED
        ) return

        val prefs = context.getSharedPreferences("alerts", Context.MODE_PRIVATE)
        val today = (System.currentTimeMillis() + 19_800_000) / 86_400_000

        for (ticker in HoldingsStore.lots.map { it.ticker }.distinct()) {
            // Skip prices that failed to refresh: they may be from an earlier day.
            if (ticker in QuoteStore.failed) continue
            val quote = QuoteStore.quotes[ticker] ?: continue
            val previous = quote.previousClose ?: continue
            val name = ticker.substringBefore('.').removeSuffix("-SM")
            val change = (quote.price / previous - 1) * 100

            if (abs(change) >= AppSettings.movePercent && prefs.getLong("move_$ticker", 0) != today) {
                notify(
                    context, "move_$ticker",
                    "$name ${signed(change)}% today", "Now ₹${money(quote.price)}"
                )
                prefs.edit().putLong("move_$ticker", today).apply()
            }

            if (!AppSettings.averageAlert) continue

            // The average is worked out once a day, from closes before today.
            if (prefs.getLong("smaDay_$ticker", 0) != today) {
                val closes = runCatching {
                    History.daily(ticker).bars.filter { it.day < today }.map { it.close }
                }.getOrNull() ?: continue
                prefs.edit()
                    .putLong("smaDay_$ticker", today)
                    .putFloat("sma_$ticker", Indicators.sma(closes, 200).toFloat())
                    .apply()
            }
            val average = prefs.getFloat("sma_$ticker", Float.NaN).toDouble()
            if (previous >= average && quote.price < average &&
                prefs.getLong("below_$ticker", 0) != today
            ) {
                notify(
                    context, "below_$ticker",
                    "$name fell below its 200-day average",
                    "Price ₹${money(quote.price)}, average ₹${money(average)}"
                )
                prefs.edit().putLong("below_$ticker", today).apply()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun notify(context: Context, id: String, title: String, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Price alerts", NotificationManager.IMPORTANCE_DEFAULT)
            )
            Notification.Builder(context, CHANNEL)
        } else {
            Notification.Builder(context)
        }
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        manager.notify(
            id.hashCode(),
            builder.setSmallIcon(R.drawable.ic_radar_monochrome)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        )
    }
}