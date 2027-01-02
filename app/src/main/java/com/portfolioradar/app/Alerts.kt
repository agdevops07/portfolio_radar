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
        if (!Market.isOpen()) return
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission("android.permission.POST_NOTIFICATIONS") !=
            PackageManager.PERMISSION_GRANTED
        ) return

        val prefs = context.getSharedPreferences("alerts", Context.MODE_PRIVATE)
        val today = (System.currentTimeMillis() + 19_800_000) / 86_400_000

        // Alerts you set yourself work even when the automatic ones are off.
        checkOwn(context, prefs, today)
        checkVolume(context, prefs, today)
        if (!AppSettings.alertsOn) return
        checkScans(context, prefs, today)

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

    /** Tells you when one of your stocks comes under a bullish or bearish scan. */
    private suspend fun checkScans(context: Context, prefs: android.content.SharedPreferences, today: Long) {
        ScanStore.scanMine(context)
        for (ticker in ScanStore.mine()) {
            val hit = ScanStore.hits[ticker] ?: continue
            for ((side, scans) in listOf("Bullish" to hit.bullish, "Bearish" to hit.bearish)) {
                val fresh = scans.filter { it.group != ScanGroup.CANDLE && prefs.getLong("scan_${ticker}_${it.name}", 0) != today }
                if (fresh.isEmpty()) continue
                notify(
                    context, "scan_${side}_$ticker",
                    "${shortName(ticker)}: $side signal",
                    fresh.joinToString { it.label } + " · ₹${money(hit.price)}"
                )
                fresh.forEach { prefs.edit().putLong("scan_${ticker}_${it.name}", today).apply() }
            }
        }
    }

    /** Holdings and watchlist stocks trading far above their usual volume. */
    private suspend fun checkVolume(context: Context, prefs: android.content.SharedPreferences, today: Long) {
        val times = AppSettings.volumeTimes
        if (times <= 0) return
        for (ticker in (HoldingsStore.lots.map { it.ticker } + WatchStore.watch).distinct()) {
            if (prefs.getLong("volume_$ticker", 0) == today) continue
            val stats = runCatching { volumeStats(History.daily(ticker).bars) }.getOrNull() ?: continue
            if (!stats.isToday || stats.times < times) continue
            val name = ticker.substringBefore('.').removeSuffix("-SM")
            notify(
                context, "volume_$ticker",
                "$name volume ${String.format(java.util.Locale.US, "%.1f", stats.times)}x average",
                "Today ${shortVolume(stats.latest)}, 20-day average ${shortVolume(stats.average)}"
            )
            prefs.edit().putLong("volume_$ticker", today).apply()
        }
    }

    /** Your price levels and merger spreads, each at most once a day. */
    private fun checkOwn(context: Context, prefs: android.content.SharedPreferences, today: Long) {
        fun price(ticker: String) =
            if (ticker in QuoteStore.failed) null else QuoteStore.quotes[ticker]?.price
        fun name(ticker: String) = ticker.substringBefore('.').removeSuffix("-SM")
        fun once(key: String, title: String, text: String) {
            if (prefs.getLong(key, 0) == today) return
            notify(context, key, title, text)
            prefs.edit().putLong(key, today).apply()
        }

        WatchStore.alerts.forEach { a ->
            val now = price(a.ticker) ?: return@forEach
            if (a.above != null && now >= a.above) {
                once("above_${a.ticker}", "${name(a.ticker)} is above ₹${money(a.above)}", "Now ₹${money(now)}")
            }
            if (a.below != null && now <= a.below) {
                once("belowSet_${a.ticker}", "${name(a.ticker)} is below ₹${money(a.below)}", "Now ₹${money(now)}")
            }
        }
        WatchStore.mergers.forEach { m ->
            val target = price(m.target) ?: return@forEach
            val acquirer = price(m.acquirer) ?: return@forEach
            val spread = m.spread(target, acquirer)
            if (abs(spread) >= m.gap) {
                once(
                    "merger_${m.id}",
                    "${name(m.target)} → ${name(m.acquirer)}: spread ${signed(spread)}%",
                    "${name(m.target)} ₹${money(target)}, ${name(m.acquirer)} ₹${money(acquirer)}"
                )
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