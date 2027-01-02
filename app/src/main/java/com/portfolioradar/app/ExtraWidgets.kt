package com.portfolioradar.app

import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import org.json.JSONObject

internal const val NIFTY_TICKER = "^NSEI"

private const val ACTION_COMPACT_REFRESH = "com.portfolioradar.app.COMPACT_REFRESH"
private const val ACTION_MOVERS_REFRESH = "com.portfolioradar.app.MOVERS_REFRESH"
private const val ACTION_MOVERS_TOGGLE = "com.portfolioradar.app.MOVERS_TOGGLE"
private const val ACTION_RADAR_REFRESH = "com.portfolioradar.app.RADAR_REFRESH"

internal fun pillForMove(value: Double?): Int = when (WidgetMath.signBucket(value)) {
    1 -> R.drawable.pill_up
    -1 -> R.drawable.pill_down
    else -> R.drawable.pill_flat
}

private fun broadcastIntent(
    context: Context,
    target: Class<*>,
    action: String,
    id: Int
): PendingIntent {
    val intent = Intent(context, target)
        .setAction(action)
        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        .setData(Uri.parse("portfolioradar://$action/$id"))
    val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    return PendingIntent.getBroadcast(context, id, intent, flags)
}

/** Lightweight persistence for Radar tab technicals so widgets survive process restarts. */
object RadarPulseCache {
    private const val PREFS = "radar_pulse_cache"

    data class CachedSummary(
        val above200: Int,
        val total200: Int,
        val rsiOversold: Int,
        val rsiOverbought: Int,
        val sma200BySymbol: Map<String, Boolean>,
        val savedAt: Long
    )

    fun save(context: Context, snapshots: List<StockSnapshot>) {
        val with200 = snapshots.filter { it.sma200Pct.isFinite() }
        val smaMap = JSONObject()
        with200.forEach { smaMap.put(it.symbol, it.sma200Pct >= 0.0) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("above200", with200.count { it.sma200Pct >= 0.0 })
            .putInt("total200", with200.size)
            .putInt("oversold", snapshots.count { it.rsiDaily.isFinite() && it.rsiDaily < 30.0 })
            .putInt("overbought", snapshots.count { it.rsiDaily.isFinite() && it.rsiDaily > 70.0 })
            .putString("sma_map", smaMap.toString())
            .putLong("saved_at", System.currentTimeMillis())
            .apply()
    }

    fun load(context: Context): CachedSummary? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val savedAt = prefs.getLong("saved_at", 0L)
        if (savedAt == 0L) return null
        val json = runCatching { JSONObject(prefs.getString("sma_map", "{}") ?: "{}") }
            .getOrElse { JSONObject() }
        val map = json.keys().asSequence().associateWith { json.optBoolean(it) }
        return CachedSummary(
            above200 = prefs.getInt("above200", 0),
            total200 = prefs.getInt("total200", 0),
            rsiOversold = prefs.getInt("oversold", 0),
            rsiOverbought = prefs.getInt("overbought", 0),
            sma200BySymbol = map,
            savedAt = savedAt
        )
    }
}

/** 4×1 (resizable to 2×1) glanceable portfolio strip. */
class CompactPortfolioWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        HoldingsStore.load(context)
        QuoteStore.load(context)
        ids.forEach { render(context, manager, it) }
        PortfolioWidget.schedule(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_COMPACT_REFRESH) {
            pollWidgetRefresh(
                provider = this,
                context = context,
                layoutId = R.layout.widget_compact,
                noteViewId = R.id.compact_total,
                dotViewId = R.id.compact_dot,
                targetClass = CompactPortfolioWidget::class.java
            )
        } else {
            super.onReceive(context, intent)
        }
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        ids.forEach { clearWidgetPrefs(context, it) }
        PortfolioWidget.cancelJobIfNoWidgets(context)
    }

    companion object {
        fun configure(
            context: Context,
            id: Int,
            user: String,
            holder: String,
            privacy: WidgetPrivacy
        ) {
            PortfolioWidget.prefs(context).edit()
                .putString("user_$id", user)
                .putString("holder_$id", holder)
                .putString("privacy_$id", privacy.key)
                .apply()
            render(context, AppWidgetManager.getInstance(context), id)
            PortfolioWidget.schedule(context)
        }

        fun ids(context: Context): IntArray = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, CompactPortfolioWidget::class.java))

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            ids(context).forEach { render(context, manager, it) }
        }

        private fun render(context: Context, manager: AppWidgetManager, id: Int) {
            val user = PortfolioWidget.selectedUser(context, id)
            val holder = PortfolioWidget.selectedHolder(context, id)
            val hide = PortfolioWidget.hideAmounts(context, id)
            val rows = positions(holder.ifEmpty { null }, user.ifEmpty { null })
            val quotes = QuoteStore.quotes

            val priced = rows.filter { it.ticker in quotes }
            val value = priced.sumOf { it.quantity * quotes.getValue(it.ticker).price }
            val invested = priced.sumOf { it.invested }
            var day = 0.0
            var previousValue = 0.0
            priced.forEach { p ->
                val q = quotes.getValue(p.ticker)
                q.previousClose?.let {
                    day += p.quantity * (q.price - it)
                    previousValue += p.quantity * it
                }
            }
            val dayPct = WidgetMath.safePercent(day, previousValue)
            val totalGain = value - invested
            val totalPct = WidgetMath.safePercent(totalGain, invested)
            val missing = rows.size - priced.size
            val old = priced.count { it.ticker in QuoteStore.failed }
            val status = WidgetMath.marketStatus(Market.isOpen(), QuoteStore.fetchedAt, missing + old)

            val views = RemoteViews(context.packageName, R.layout.widget_compact)
            views.setImageViewResource(R.id.compact_dot, statusDotDrawable(status))
            views.setTextViewText(
                R.id.compact_value,
                when {
                    priced.isEmpty() -> "—"
                    hide -> "₹••••"
                    else -> "₹${whole(value)}"
                }
            )
            views.setTextViewText(
                R.id.compact_total,
                when {
                    totalPct == null -> if (rows.isEmpty()) "No holdings" else QuoteStore.timeText()
                    hide -> "Total ${signed(totalPct)}%"
                    else -> "Total ${signedRupees(totalGain)} (${signed(totalPct)}%)"
                }
            )
            views.setTextColor(R.id.compact_total, widgetColorForMove(context, totalPct))

            val dayText = when {
                dayPct == null -> "—"
                hide -> "${signed(dayPct)}%"
                else -> "${signedRupees(day)} ${signed(dayPct)}%"
            }
            views.setTextViewText(R.id.compact_day_pill, dayText)
            views.setInt(R.id.compact_day_pill, "setBackgroundResource", pillForMove(dayPct))
            views.setTextColor(R.id.compact_day_pill, widgetColorForMove(context, dayPct))

            views.setOnClickPendingIntent(
                R.id.compact_body,
                openAppPendingIntent(context, requestCode = id * 10 + 2, tab = 0)
            )
            views.setOnClickPendingIntent(
                R.id.compact_day_pill,
                openAppPendingIntent(context, requestCode = id * 10 + 3, tab = 0)
            )
            views.setOnClickPendingIntent(
                R.id.compact_refresh,
                broadcastIntent(context, CompactPortfolioWidget::class.java, ACTION_COMPACT_REFRESH, id)
            )
            manager.updateAppWidget(id, views)
        }
    }
}

private fun shortAmount(value: Double): String = when {
    value >= 100_000 -> String.format(java.util.Locale.US, "%.2fL", value / 100_000)
    value >= 1_000 -> String.format(java.util.Locale.US, "%.1fK", value / 1_000)
    else -> String.format(java.util.Locale.US, "%.0f", value)
}

/** Builds side-by-side scrollable gainer/loser rows for TopMoversWidget. */
private fun topMoverRows(context: Context, id: Int): Triple<List<RemoteViews>, Int, Int> {
    val user = PortfolioWidget.selectedUser(context, id)
    val holder = PortfolioWidget.selectedHolder(context, id)
    val totalMode = PortfolioWidget.showsHoldings(context, id)
    val hide = PortfolioWidget.hideAmounts(context, id)
    val rows = positions(holder.ifEmpty { null }, user.ifEmpty { null })
    val quotes = QuoteStore.quotes
    val (gainers, losers) = WidgetMath.topMovers(
        rows = rows,
        quotes = quotes,
        totalMode = totalMode,
        limit = rows.size.coerceAtLeast(1)
    )
    val rowCount = maxOf(gainers.size, losers.size)
    val views = (0 until rowCount).map { i ->
        RemoteViews(context.packageName, R.layout.widget_movers_row).apply {
            fun bindSide(
                item: MoverItem?,
                cellId: Int,
                nameId: Int,
                pctId: Int,
                amtId: Int
            ) {
                if (item == null) {
                    setViewVisibility(cellId, View.INVISIBLE)
                    return
                }
                setViewVisibility(cellId, View.VISIBLE)
                setTextViewText(nameId, item.symbol)
                setTextViewText(pctId, "${signed(item.percent)}%")
                setTextColor(pctId, widgetColorForMove(context, item.percent))
                if (hide) {
                    setViewVisibility(amtId, View.GONE)
                } else {
                    setViewVisibility(amtId, View.VISIBLE)
                    setTextViewText(amtId, signedRupees(item.rupeeImpact))
                }
                setOnClickFillInIntent(cellId, Intent())
            }
            bindSide(
                gainers.getOrNull(i),
                R.id.mover_gainer_cell,
                R.id.mover_gainer_name,
                R.id.mover_gainer_pct,
                R.id.mover_gainer_amt
            )
            bindSide(
                losers.getOrNull(i),
                R.id.mover_loser_cell,
                R.id.mover_loser_name,
                R.id.mover_loser_pct,
                R.id.mover_loser_amt
            )
        }
    }
    return Triple(views, gainers.size, losers.size)
}

/** Used only below Android 12; newer versions receive rows inline via RemoteCollectionItems. */
class TopMoversListService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val context = applicationContext
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)
        return object : RemoteViewsFactory {
            private var rows = emptyList<RemoteViews>()
            override fun onDataSetChanged() {
                HoldingsStore.load(context)
                QuoteStore.load(context)
                rows = topMoverRows(context, id).first
            }
            override fun getCount() = rows.size
            override fun getViewAt(position: Int): RemoteViews? = rows.getOrNull(position)
            override fun getLoadingView(): RemoteViews? = null
            override fun getViewTypeCount() = 1
            override fun getItemId(position: Int) = position.toLong()
            override fun hasStableIds() = false
            override fun onCreate() {}
            override fun onDestroy() {}
        }
    }
}

/** 4×3 (resizable to 2 rows) scrollable Top Movers widget showing all gainers and losers. */
class TopMoversWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        HoldingsStore.load(context)
        QuoteStore.load(context)
        ids.forEach { render(context, manager, it) }
        PortfolioWidget.schedule(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)
        when (intent.action) {
            ACTION_MOVERS_TOGGLE -> {
                HoldingsStore.load(context)
                QuoteStore.load(context)
                val next = !PortfolioWidget.showsHoldings(context, id)
                PortfolioWidget.prefs(context).edit().putBoolean("holdings_$id", next).apply()
                render(context, AppWidgetManager.getInstance(context), id)
            }
            ACTION_MOVERS_REFRESH -> {
                pollWidgetRefresh(
                    provider = this,
                    context = context,
                    layoutId = R.layout.widget_top_movers,
                    noteViewId = R.id.movers_title,
                    dotViewId = R.id.movers_dot,
                    targetClass = TopMoversWidget::class.java
                )
            }
            else -> super.onReceive(context, intent)
        }
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        ids.forEach { clearWidgetPrefs(context, it) }
        PortfolioWidget.cancelJobIfNoWidgets(context)
    }

    companion object {
        fun configure(
            context: Context,
            id: Int,
            user: String,
            holder: String,
            totalMode: Boolean,
            privacy: WidgetPrivacy
        ) {
            PortfolioWidget.prefs(context).edit()
                .putString("user_$id", user)
                .putString("holder_$id", holder)
                .putBoolean("holdings_$id", totalMode)
                .putString("privacy_$id", privacy.key)
                .apply()
            render(context, AppWidgetManager.getInstance(context), id)
            PortfolioWidget.schedule(context)
        }

        fun ids(context: Context): IntArray = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, TopMoversWidget::class.java))

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            ids(context).forEach { render(context, manager, it) }
        }

        private fun render(context: Context, manager: AppWidgetManager, id: Int) {
            val user = PortfolioWidget.selectedUser(context, id)
            val holder = PortfolioWidget.selectedHolder(context, id)
            val totalMode = PortfolioWidget.showsHoldings(context, id)
            val rows = positions(holder.ifEmpty { null }, user.ifEmpty { null })
            val quotes = QuoteStore.quotes

            val priced = rows.filter { it.ticker in quotes }
            val status = WidgetMath.marketStatus(
                isOpen = Market.isOpen(),
                fetchedAt = QuoteStore.fetchedAt,
                failedCount = (rows.size - priced.size) + priced.count { it.ticker in QuoteStore.failed }
            )
            val (itemViews, gainerCount, loserCount) = topMoverRows(context, id)

            val views = RemoteViews(context.packageName, R.layout.widget_top_movers)
            views.setImageViewResource(R.id.movers_dot, statusDotDrawable(status))
            var day = 0.0
            var previous = 0.0
            priced.forEach { p ->
                val q = quotes.getValue(p.ticker)
                q.previousClose?.let {
                    day += p.quantity * (q.price - it)
                    previous += p.quantity * it
                }
            }
            val dayPct = WidgetMath.safePercent(day, previous)
            val name = user.ifEmpty { holder }
            val change = when {
                dayPct == null -> name.ifEmpty { "Top Movers" }
                PortfolioWidget.hideAmounts(context, id) -> "Day ${signed(dayPct)}%"
                else -> "${if (day < 0) "-" else "+"}₹${shortAmount(Math.abs(day))} (${signed(dayPct)}%)"
            }
            val title = SpannableString(
                if (name.isEmpty() || dayPct == null) change else "$change · $name"
            )
            if (dayPct != null) {
                title.setSpan(
                    ForegroundColorSpan(widgetColorForMove(context, dayPct)),
                    0, change.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            views.setTextViewText(R.id.movers_title, title)
            views.setTextViewText(R.id.movers_toggle, if (totalMode) "Total ⇄" else "Today ⇄")
            views.setTextViewText(R.id.movers_gainers_header, "▲ GAINERS ($gainerCount)")
            views.setTextViewText(R.id.movers_losers_header, "▼ LOSERS ($loserCount)")

            views.setOnClickPendingIntent(
                R.id.movers_toggle,
                broadcastIntent(context, TopMoversWidget::class.java, ACTION_MOVERS_TOGGLE, id)
            )
            views.setOnClickPendingIntent(
                R.id.movers_refresh,
                broadcastIntent(context, TopMoversWidget::class.java, ACTION_MOVERS_REFRESH, id)
            )

            if (Build.VERSION.SDK_INT >= 31) {
                val items = RemoteViews.RemoteCollectionItems.Builder()
                    .setViewTypeCount(1)
                    .setHasStableIds(false)
                itemViews.forEachIndexed { i, row -> items.addItem(i.toLong(), row) }
                views.setRemoteAdapter(R.id.movers_list, items.build())
            } else {
                val adapter = Intent(context, TopMoversListService::class.java)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .setData(Uri.parse("portfolioradar://movers/$id"))
                views.setRemoteAdapter(R.id.movers_list, adapter)
            }
            val openApp = Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_TAB, 0)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .setData(Uri.parse("portfolioradar://movers_open/$id"))
            val mutable = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            views.setPendingIntentTemplate(
                R.id.movers_list,
                PendingIntent.getActivity(context, id * 10 + 4, openApp, mutable)
            )

            manager.updateAppWidget(id, views)
            if (Build.VERSION.SDK_INT < 31) {
                manager.notifyAppWidgetViewDataChanged(id, R.id.movers_list)
            }
        }
    }
}

/** 4×2 Market / Radar Pulse widget: Nifty 50, breadth bar, >200D, ±5%, RSI extremes. */
class RadarPulseWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        HoldingsStore.load(context)
        QuoteStore.load(context)
        ids.forEach { render(context, manager, it) }
        PortfolioWidget.schedule(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_RADAR_REFRESH) {
            pollWidgetRefresh(
                provider = this,
                context = context,
                layoutId = R.layout.widget_radar_pulse,
                noteViewId = R.id.radar_note,
                dotViewId = R.id.radar_dot,
                targetClass = RadarPulseWidget::class.java
            )
        } else {
            super.onReceive(context, intent)
        }
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        ids.forEach { clearWidgetPrefs(context, it) }
        PortfolioWidget.cancelJobIfNoWidgets(context)
    }

    companion object {
        fun ids(context: Context): IntArray = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, RadarPulseWidget::class.java))

        fun hasWidgets(context: Context): Boolean = ids(context).isNotEmpty()

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            ids(context).forEach { render(context, manager, it) }
        }

        private fun render(context: Context, manager: AppWidgetManager, id: Int) {
            val quotes = QuoteStore.quotes
            val tickers = HoldingsStore.lots.map { it.ticker }.distinct()
            val nifty = quotes[NIFTY_TICKER]
            val niftyPct = nifty?.previousClose?.let { prev ->
                WidgetMath.safePercent(nifty.price - prev, prev)
            }

            var up = 0
            var down = 0
            tickers.forEach { t ->
                val q = quotes[t] ?: return@forEach
                val prev = q.previousClose ?: return@forEach
                when (WidgetMath.signBucket(q.price - prev)) {
                    1 -> up++
                    -1 -> down++
                }
            }
            val breadth = WidgetMath.breadthState(up, down)
            val liveSnapshots = LiveRadar.stocks
            val cached = RadarPulseCache.load(context)
            val counts = if (liveSnapshots.isNotEmpty()) {
                WidgetMath.radarSignalCounts(liveSnapshots, tickers, quotes)
            } else {
                val liveBigMoves = WidgetMath.radarSignalCounts(emptyList(), tickers, quotes).bigMoves
                RadarSignalCounts(
                    above200 = cached?.above200 ?: 0,
                    total200 = cached?.total200 ?: 0,
                    rsiOversold = cached?.rsiOversold ?: 0,
                    rsiOverbought = cached?.rsiOverbought ?: 0,
                    bigMoves = liveBigMoves
                )
            }
            val failed = tickers.count { it in QuoteStore.failed }
            val status = WidgetMath.marketStatus(Market.isOpen(), QuoteStore.fetchedAt, failed)

            val views = RemoteViews(context.packageName, R.layout.widget_radar_pulse)
            views.setImageViewResource(R.id.radar_dot, statusDotDrawable(status))
            views.setTextViewText(R.id.radar_nifty_value, nifty?.let { whole(it.price) } ?: "—")
            views.setTextViewText(R.id.radar_nifty_pill, niftyPct?.let { "${signed(it)}%" } ?: "—")
            views.setInt(R.id.radar_nifty_pill, "setBackgroundResource", pillForMove(niftyPct))
            views.setTextColor(R.id.radar_nifty_pill, widgetColorForMove(context, niftyPct))

            views.setTextViewText(R.id.radar_up, "▲ ${breadth.up}")
            views.setTextViewText(R.id.radar_down, "${breadth.down} ▼")
            views.setViewVisibility(R.id.radar_bar, if (breadth.hasData) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.radar_bar_empty, if (breadth.hasData) View.GONE else View.VISIBLE)
            if (breadth.hasData) {
                views.setProgressBar(R.id.radar_bar, breadth.max, breadth.progress, false)
            }

            val smaText = if (counts.total200 > 0) ">200D ${counts.above200}/${counts.total200}" else ">200D —"
            views.setTextViewText(R.id.radar_sma200, smaText)
            views.setInt(
                R.id.radar_sma200,
                "setBackgroundResource",
                if (counts.total200 > 0 && counts.above200 * 2 >= counts.total200) R.drawable.pill_up
                else if (counts.total200 > 0) R.drawable.pill_down
                else R.drawable.pill_flat
            )

            views.setTextViewText(R.id.radar_big_moves, "±5%: ${counts.bigMoves}")
            views.setInt(
                R.id.radar_big_moves,
                "setBackgroundResource",
                if (counts.bigMoves > 0) R.drawable.pill_warn else R.drawable.pill_flat
            )

            views.setTextViewText(R.id.radar_rsi_low, "RSI<30: ${counts.rsiOversold}")
            views.setInt(
                R.id.radar_rsi_low,
                "setBackgroundResource",
                if (counts.rsiOversold > 0) R.drawable.pill_up else R.drawable.pill_flat
            )

            views.setTextViewText(R.id.radar_rsi_high, "RSI>70: ${counts.rsiOverbought}")
            views.setInt(
                R.id.radar_rsi_high,
                "setBackgroundResource",
                if (counts.rsiOverbought > 0) R.drawable.pill_down else R.drawable.pill_flat
            )

            val noteText = when {
                counts.total200 == 0 -> "Open Radar tab once to populate 200D & RSI"
                else -> formatStatusNote(status, tickers.isEmpty(), 0, failed)
            }
            views.setTextViewText(R.id.radar_note, noteText)

            val openRadar = openAppPendingIntent(context, requestCode = id * 10 + 5, tab = 1)
            views.setOnClickPendingIntent(R.id.radar_header_tap, openRadar)
            views.setOnClickPendingIntent(R.id.radar_body, openRadar)
            views.setOnClickPendingIntent(
                R.id.radar_refresh,
                broadcastIntent(context, RadarPulseWidget::class.java, ACTION_RADAR_REFRESH, id)
            )
            manager.updateAppWidget(id, views)
        }
    }
}

/** 2×1 Single-Stock Ticker widget for pinning one holding on the home screen. */
class SingleStockWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        HoldingsStore.load(context)
        QuoteStore.load(context)
        ids.forEach { render(context, manager, it) }
        PortfolioWidget.schedule(context)
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        ids.forEach { clearWidgetPrefs(context, it) }
        PortfolioWidget.cancelJobIfNoWidgets(context)
    }

    companion object {
        fun selectedTicker(context: Context, id: Int): String =
            PortfolioWidget.prefs(context).getString("ticker_$id", "").orEmpty()

        fun showsHeldPnl(context: Context, id: Int): Boolean =
            PortfolioWidget.prefs(context).getBoolean("show_pnl_$id", true)

        fun configure(
            context: Context,
            id: Int,
            ticker: String,
            showPnl: Boolean,
            privacy: WidgetPrivacy
        ) {
            PortfolioWidget.prefs(context).edit()
                .putString("ticker_$id", ticker)
                .putBoolean("show_pnl_$id", showPnl)
                .putString("privacy_$id", privacy.key)
                .apply()
            render(context, AppWidgetManager.getInstance(context), id)
            PortfolioWidget.schedule(context)
        }

        fun ids(context: Context): IntArray = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, SingleStockWidget::class.java))

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            ids(context).forEach { render(context, manager, it) }
        }

        private fun render(context: Context, manager: AppWidgetManager, id: Int) {
            val allTickers = HoldingsStore.lots.map { it.ticker }.distinct()
            val ticker = selectedTicker(context, id).ifEmpty { allTickers.firstOrNull().orEmpty() }
            val hide = PortfolioWidget.hideAmounts(context, id)
            val showPnl = showsHeldPnl(context, id)
            val symbol = if (ticker.isNotEmpty()) WidgetMath.shortTicker(ticker) else "No stock"
            val q = QuoteStore.quotes[ticker]
            val dayPct = q?.previousClose?.let { prev -> WidgetMath.safePercent(q.price - prev, prev) }
            val status = WidgetMath.marketStatus(
                isOpen = Market.isOpen(),
                fetchedAt = QuoteStore.fetchedAt,
                failedCount = if (ticker in QuoteStore.failed || q == null) 1 else 0
            )

            val views = RemoteViews(context.packageName, R.layout.widget_single_stock)
            views.setInt(R.id.single_root, "setBackgroundResource", cardFor(dayPct))
            views.setImageViewResource(R.id.single_dot, statusDotDrawable(status))
            views.setTextViewText(R.id.single_symbol, symbol)
            views.setTextViewText(R.id.single_price, q?.let { "₹${money(it.price)}" } ?: "—")
            views.setTextViewText(R.id.single_pct, dayPct?.let { "${signed(it)}%" } ?: "—")
            views.setInt(R.id.single_pct, "setBackgroundResource", pillForMove(dayPct))
            views.setTextColor(R.id.single_pct, widgetColorForMove(context, dayPct))

            val above200 = LiveRadar.stocks.firstOrNull { it.symbol == symbol }
                ?.takeIf { it.sma200Pct.isFinite() }
                ?.let { it.sma200Pct >= 0.0 }
                ?: RadarPulseCache.load(context)?.sma200BySymbol?.get(symbol)
            if (above200 != null) {
                views.setViewVisibility(R.id.single_sma_badge, View.VISIBLE)
                views.setTextViewText(R.id.single_sma_badge, if (above200) ">200D" else "<200D")
                views.setInt(
                    R.id.single_sma_badge,
                    "setBackgroundResource",
                    if (above200) R.drawable.pill_up else R.drawable.pill_down
                )
                views.setTextColor(
                    R.id.single_sma_badge,
                    context.getColor(if (above200) R.color.widget_positive else R.color.widget_negative)
                )
            } else {
                views.setViewVisibility(R.id.single_sma_badge, View.GONE)
            }

            val position = positions(null, null).firstOrNull { it.ticker == ticker }
            if (showPnl && position != null && q != null) {
                val gain = position.quantity * q.price - position.invested
                val gainPct = WidgetMath.safePercent(gain, position.invested)
                views.setViewVisibility(R.id.single_pnl, View.VISIBLE)
                val pnlText = when {
                    gainPct == null -> "P&L —"
                    hide -> "P&L ${signed(gainPct)}%"
                    else -> "P&L ${signedRupees(gain)} (${signed(gainPct)}%)"
                }
                views.setTextViewText(R.id.single_pnl, pnlText)
                views.setTextColor(R.id.single_pnl, widgetColorForMove(context, gainPct))
            } else {
                views.setViewVisibility(R.id.single_pnl, View.GONE)
            }

            views.setOnClickPendingIntent(
                R.id.single_root,
                openAppPendingIntent(context, requestCode = id * 10 + 6, tab = 0)
            )
            manager.updateAppWidget(id, views)
        }
    }
}