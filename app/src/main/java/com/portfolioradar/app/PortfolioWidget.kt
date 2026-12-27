package com.portfolioradar.app

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.text.SpannableString
import android.text.style.RelativeSizeSpan
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val ACTION_REFRESH = "com.portfolioradar.app.REFRESH_WIDGET"
private const val ACTION_USERS = "com.portfolioradar.app.WIDGET_USERS"
private const val ACTION_PICK = "com.portfolioradar.app.WIDGET_PICK"
private const val ACTION_VIEW = "com.portfolioradar.app.WIDGET_VIEW"
private const val EXTRA_PICK = "pick"
private const val EXTRA_OPEN_APP = "open_app"
private const val WIDGET_PREFS = "widgets"
private const val JOB_ID = 1001
private const val NOW_JOB_ID = 1002
private const val FIFTEEN_MINUTES = 15 * 60 * 1000L
private const val REFRESH_POLL_MS = 500L
private const val REFRESH_TIMEOUT_MS = 8_000L

const val EXTRA_OPEN_TAB = "open_tab"

private fun loadWidgetData(context: Context) {
    HoldingsStore.load(context)
    QuoteStore.load(context)
}

internal fun appHideAmounts(context: Context): Boolean =
    context.getSharedPreferences("theme", Context.MODE_PRIVATE).getBoolean("hide", false)

internal fun widgetColorForMove(context: Context, value: Double?): Int = when (WidgetMath.signBucket(value)) {
    1 -> context.getColor(R.color.widget_positive)
    -1 -> context.getColor(R.color.widget_negative)
    else -> context.getColor(R.color.widget_text_secondary)
}

internal fun statusDotDrawable(status: MarketStatus): Int = when (status) {
    MarketStatus.LIVE -> R.drawable.dot_live
    MarketStatus.CLOSED -> R.drawable.dot_closed
    MarketStatus.STALE -> R.drawable.dot_stale
}

internal fun openAppPendingIntent(
    context: Context,
    requestCode: Int,
    tab: Int = 0
): PendingIntent {
    val intent = Intent(context, MainActivity::class.java)
        .putExtra(EXTRA_OPEN_TAB, tab)
        .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        .setData(Uri.parse("portfolioradar://open/$tab/$requestCode"))
    val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    return PendingIntent.getActivity(context, requestCode, intent, flags)
}

internal fun clearWidgetPrefs(context: Context, id: Int) {
    PortfolioWidget.prefs(context).edit()
        .remove("user_$id")
        .remove("holder_$id")
        .remove("holdings_$id")
        .remove("picking_$id")
        .remove("sort_$id")
        .remove("privacy_$id")
        .remove("ticker_$id")
        .remove("show_pnl_$id")
        .apply()
}

internal fun formatStatusNote(
    status: MarketStatus,
    rowsEmpty: Boolean,
    missing: Int,
    old: Int
): String = when {
    rowsEmpty -> "No holdings"
    missing > 0 -> "$missing missing · ${QuoteStore.timeText()}"
    old > 0 -> "$old stale · ${QuoteStore.timeText()}"
    QuoteStore.fetchedAt == 0L -> "Tap ↻ to load prices"
    status == MarketStatus.LIVE -> "Live · ${QuoteStore.timeText()}"
    status == MarketStatus.STALE -> "Stale · ${QuoteStore.timeText()}"
    else -> "Closed · ${QuoteStore.timeText()}"
}

internal fun pollWidgetRefresh(
    provider: AppWidgetProvider,
    context: Context,
    layoutId: Int,
    noteViewId: Int,
    dotViewId: Int,
    targetClass: Class<out AppWidgetProvider>
) {
    val manager = AppWidgetManager.getInstance(context)
    val targetIds = manager.getAppWidgetIds(ComponentName(context, targetClass))
    if (targetClass == PortfolioWidget::class.java) {
        val edit = PortfolioWidget.prefs(context).edit()
        targetIds.forEach { edit.putBoolean("picking_$it", false) }
        edit.apply()
    }

    val refreshing = RemoteViews(context.packageName, layoutId)
    refreshing.setTextViewText(noteViewId, "Refreshing…")
    targetIds.forEach { manager.partiallyUpdateAppWidget(it, refreshing) }

    loadWidgetData(context)
    val before = QuoteStore.fetchedAt
    PortfolioWidget.refreshNow(context)

    val pending = provider.goAsync()
    CoroutineScope(Dispatchers.Main).launch {
        try {
            var elapsed = 0L
            var updated = false
            while (elapsed < REFRESH_TIMEOUT_MS) {
                delay(REFRESH_POLL_MS)
                elapsed += REFRESH_POLL_MS
                QuoteStore.load(context)
                if (QuoteStore.fetchedAt != before) {
                    updated = true
                    break
                }
            }
            PortfolioWidget.updateAll(context)
            if (!updated) {
                val late = RemoteViews(context.packageName, layoutId)
                late.setImageViewResource(dotViewId, R.drawable.dot_stale)
                late.setTextViewText(
                    noteViewId,
                    "Waiting for network · ${QuoteStore.timeText()}"
                )
                manager.getAppWidgetIds(ComponentName(context, targetClass))
                    .forEach { manager.partiallyUpdateAppWidget(it, late) }
            }
        } finally {
            pending.finish()
        }
    }
}

class PortfolioWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        loadWidgetData(context)
        val edit = prefs(context).edit()
        ids.forEach { edit.putBoolean("picking_$it", false) }
        edit.apply()
        ids.forEach { render(context, manager, it) }
        schedule(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)
        when (intent.action) {
            ACTION_REFRESH -> pollWidgetRefresh(
                provider = this,
                context = context,
                layoutId = R.layout.widget_portfolio,
                noteViewId = R.id.widget_note,
                dotViewId = R.id.widget_status_dot,
                targetClass = PortfolioWidget::class.java
            )
            ACTION_USERS -> {
                loadWidgetData(context)
                prefs(context).edit()
                    .putBoolean("picking_$id", !prefs(context).getBoolean("picking_$id", false))
                    .apply()
                render(context, AppWidgetManager.getInstance(context), id)
            }
            ACTION_VIEW -> {
                loadWidgetData(context)
                prefs(context).edit()
                    .putBoolean("holdings_$id", !showsHoldings(context, id))
                    .putBoolean("picking_$id", false)
                    .apply()
                render(context, AppWidgetManager.getInstance(context), id)
            }
            ACTION_PICK -> {
                if (intent.getBooleanExtra(EXTRA_OPEN_APP, false)) {
                    val launch = Intent(context, MainActivity::class.java)
                        .putExtra(EXTRA_OPEN_TAB, 0)
                        .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    context.startActivity(launch)
                } else {
                    intent.getStringExtra(EXTRA_PICK)?.let {
                        loadWidgetData(context)
                        selectUser(context, id, it)
                    }
                }
            }
            else -> super.onReceive(context, intent)
        }
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        ids.forEach { clearWidgetPrefs(context, it) }
        cancelJobIfNoWidgets(context)
    }

    companion object {
        fun prefs(context: Context) =
            context.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE)

        fun showsHoldings(context: Context, id: Int): Boolean =
            prefs(context).getBoolean("holdings_$id", false)

        fun selectedUser(context: Context, id: Int): String =
            prefs(context).getString("user_$id", "").orEmpty()

        fun selectedHolder(context: Context, id: Int): String =
            prefs(context).getString("holder_$id", "").orEmpty()

        fun selectedSort(context: Context, id: Int): WidgetSort =
            WidgetSort.fromKey(prefs(context).getString("sort_$id", WidgetSort.AUTO.key))

        fun selectedPrivacy(context: Context, id: Int): WidgetPrivacy =
            WidgetPrivacy.fromKey(prefs(context).getString("privacy_$id", WidgetPrivacy.FOLLOW_APP.key))

        fun hideAmounts(context: Context, id: Int): Boolean =
            WidgetMath.effectiveHideAmounts(selectedPrivacy(context, id), appHideAmounts(context))

        fun configure(
            context: Context,
            id: Int,
            user: String,
            holder: String,
            holdings: Boolean,
            sort: WidgetSort,
            privacy: WidgetPrivacy
        ) {
            prefs(context).edit()
                .putString("user_$id", user)
                .putString("holder_$id", holder)
                .putBoolean("holdings_$id", holdings)
                .putBoolean("picking_$id", false)
                .putString("sort_$id", sort.key)
                .putString("privacy_$id", privacy.key)
                .apply()
            render(context, AppWidgetManager.getInstance(context), id)
            schedule(context)
        }

        fun selectUser(context: Context, id: Int, user: String) {
            prefs(context).edit()
                .putString("user_$id", user)
                .putBoolean("picking_$id", false)
                .apply()
            render(context, AppWidgetManager.getInstance(context), id)
            schedule(context)
        }

        /** A job is allowed to use the network in the background; a plain broadcast may not be. */
        internal fun refreshNow(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            val builder = JobInfo.Builder(
                NOW_JOB_ID, ComponentName(context, WidgetRefreshJob::class.java)
            ).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            val normal = builder.build()
            if (Build.VERSION.SDK_INT >= 31) {
                builder.setExpedited(true)
                if (scheduler.schedule(builder.build()) == JobScheduler.RESULT_SUCCESS) return
            } else {
                builder.setOverrideDeadline(0)
                scheduler.schedule(builder.build())
                return
            }
            scheduler.schedule(normal)
        }

        private fun ids(context: Context): IntArray = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, PortfolioWidget::class.java))

        private fun hasAnyWidgets(context: Context): Boolean =
            ids(context).isNotEmpty() ||
                CompactPortfolioWidget.ids(context).isNotEmpty() ||
                TopMoversWidget.ids(context).isNotEmpty() ||
                RadarPulseWidget.ids(context).isNotEmpty() ||
                SingleStockWidget.ids(context).isNotEmpty()

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            ids(context).forEach { render(context, manager, it) }
            CompactPortfolioWidget.updateAll(context)
            TopMoversWidget.updateAll(context)
            RadarPulseWidget.updateAll(context)
            SingleStockWidget.updateAll(context)
        }

        /** Background refresh; 15 minutes is the shortest repeat Android allows for jobs. */
        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.allPendingJobs.any { it.id == JOB_ID }) return
            scheduler.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(context, WidgetRefreshJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(FIFTEEN_MINUTES)
                    .setPersisted(true)
                    .build()
            )
        }

        internal fun cancelJobIfNoWidgets(context: Context) {
            if (hasAnyWidgets(context)) return
            val scheduler = context.getSystemService(JobScheduler::class.java)
            scheduler.cancel(JOB_ID)
            scheduler.cancel(NOW_JOB_ID)
        }

        private fun render(context: Context, manager: AppWidgetManager, id: Int) {
            val user = selectedUser(context, id)
            val holder = selectedHolder(context, id)
            val holdings = showsHoldings(context, id)
            val hide = hideAmounts(context, id)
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
            val dayPercent = WidgetMath.safePercent(day, previousValue)
            val totalGain = value - invested
            val totalPercent = WidgetMath.safePercent(totalGain, invested)

            val missing = rows.size - priced.size
            val old = priced.count { it.ticker in QuoteStore.failed }
            val status = WidgetMath.marketStatus(Market.isOpen(), QuoteStore.fetchedAt, old + missing)
            val note = formatStatusNote(status, rows.isEmpty(), missing, old)

            val views = RemoteViews(context.packageName, R.layout.widget_portfolio)
            val userLabel = user.ifEmpty { holder.ifEmpty { "All users" } }
            views.setTextViewText(R.id.widget_user, "$userLabel ▾")
            views.setImageViewResource(R.id.widget_status_dot, statusDotDrawable(status))
            views.setTextViewText(R.id.widget_note, note)

            views.setTextViewText(
                R.id.widget_value,
                when {
                    priced.isEmpty() -> "—"
                    hide -> "₹••••"
                    else -> "₹${whole(value)}"
                }
            )
            views.setInt(
                R.id.widget_card,
                "setBackgroundResource",
                cardFor(
                    when {
                        priced.isEmpty() -> null
                        holdings -> totalGain
                        previousValue > 0 -> day
                        else -> null
                    }
                )
            )

            val showTotal = holdings && totalPercent != null
            views.setViewVisibility(R.id.widget_total, if (showTotal) View.VISIBLE else View.GONE)
            if (showTotal) {
                val pnlText = if (hide) {
                    "P&L ${signed(totalPercent!!)}%"
                } else {
                    "P&L ${signedRupees(totalGain)} (${signed(totalPercent!!)}%)"
                }
                val dayText = if (dayPercent != null) {
                    if (hide) "Day ${signed(dayPercent)}%"
                    else "Day ${signedRupees(day)} (${signed(dayPercent)}%)"
                } else "—"
                views.setTextViewText(R.id.widget_change, pnlText)
                views.setTextColor(R.id.widget_change, widgetColorForMove(context, totalGain))
                views.setTextViewText(R.id.widget_total, dayText)
                views.setTextColor(R.id.widget_total, widgetColorForMove(context, dayPercent))
            } else {
                val dayText = if (dayPercent != null) {
                    if (hide) "${signed(dayPercent)}%"
                    else "${signedRupees(day)} (${signed(dayPercent)}%)"
                } else "—"
                views.setTextViewText(R.id.widget_change, dayText)
                views.setTextColor(R.id.widget_change, widgetColorForMove(context, dayPercent))
            }

            // Holdings view ranks by total P&L; day change view ranks by today's move.
            val moves = priced.mapNotNull { p ->
                val q = quotes.getValue(p.ticker)
                val base = if (holdings) p.averagePrice else q.previousClose
                base?.let { b ->
                    WidgetMath.safePercent(q.price - b, b)?.let { pct ->
                        WidgetMath.shortTicker(p.ticker) to pct
                    }
                }
            }
            val amounts = priced.mapNotNull { p ->
                val q = quotes.getValue(p.ticker)
                val base = if (holdings) p.averagePrice else q.previousClose
                base?.let { b ->
                    WidgetMath.shortTicker(p.ticker) to p.quantity * (q.price - b)
                }
            }.toMap()

            val breadth = WidgetMath.breadthState(
                up = moves.count { it.second > 0 },
                down = moves.count { it.second < 0 }
            )
            views.setTextViewText(R.id.widget_up, "▲ ${breadth.up}")
            views.setTextViewText(R.id.widget_down, "${breadth.down} ▼")
            views.setViewVisibility(R.id.widget_bar, if (breadth.hasData) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.widget_bar_empty, if (breadth.hasData) View.GONE else View.VISIBLE)
            if (breadth.hasData) {
                views.setProgressBar(R.id.widget_bar, breadth.max, breadth.progress, false)
            }

            val period = if (holdings) "TOTAL" else "TODAY"
            val best = moves.maxByOrNull { it.second }
            val worst = moves.minByOrNull { it.second }
            views.setTextViewText(R.id.best_label, "▲ BEST $period")
            views.setTextViewText(R.id.worst_label, "▼ WORST $period")
            views.setTextViewText(R.id.best_name, best?.first ?: "—")
            views.setTextViewText(R.id.best_pct, best?.let { "${signed(it.second)}%" } ?: "")
            views.setTextColor(R.id.best_pct, widgetColorForMove(context, best?.second))
            views.setTextViewText(R.id.worst_name, worst?.first ?: "—")
            views.setTextViewText(R.id.worst_pct, worst?.let { "${signed(it.second)}%" } ?: "")
            views.setTextColor(R.id.worst_pct, widgetColorForMove(context, worst?.second))

            val most = amounts.entries.maxByOrNull { it.value }
            val least = amounts.entries.minByOrNull { it.value }
            val showAmtRow = !hide
            views.setViewVisibility(R.id.best_amt_name, if (showAmtRow) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.best_amt, if (showAmtRow) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.worst_amt_name, if (showAmtRow) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.worst_amt, if (showAmtRow) View.VISIBLE else View.GONE)
            if (showAmtRow) {
                views.setTextViewText(R.id.best_amt_name, most?.key ?: "—")
                views.setTextViewText(R.id.best_amt, most?.let { signedRupees(it.value) } ?: "")
                views.setTextColor(R.id.best_amt, widgetColorForMove(context, most?.value))
                views.setTextViewText(R.id.worst_amt_name, least?.key ?: "—")
                views.setTextViewText(R.id.worst_amt, least?.let { signedRupees(it.value) } ?: "")
                views.setTextColor(R.id.worst_amt, widgetColorForMove(context, least?.value))
            }

            views.setTextViewText(R.id.widget_view, if (holdings) "Holdings ⇄" else "Day ⇄")

            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            fun action(name: String) = Intent(context, PortfolioWidget::class.java)
                .setAction(name)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .setData(Uri.parse("portfolioradar://$name/$id"))

            views.setOnClickPendingIntent(
                R.id.widget_user,
                PendingIntent.getBroadcast(context, id, action(ACTION_USERS), flags)
            )
            views.setOnClickPendingIntent(
                R.id.widget_view,
                PendingIntent.getBroadcast(context, id, action(ACTION_VIEW), flags)
            )
            views.setOnClickPendingIntent(
                R.id.widget_refresh,
                PendingIntent.getBroadcast(context, id, action(ACTION_REFRESH), flags)
            )
            // Tapping the hero card opens the app on the Portfolio tab.
            views.setOnClickPendingIntent(
                R.id.widget_card,
                openAppPendingIntent(context, requestCode = id * 10 + 1, tab = 0)
            )

            if (Build.VERSION.SDK_INT >= 31) {
                val items = RemoteViews.RemoteCollectionItems.Builder()
                    .setViewTypeCount(2)
                    .setHasStableIds(false)
                listRows(context, id).forEachIndexed { i, row -> items.addItem(i.toLong(), row) }
                views.setRemoteAdapter(R.id.widget_list, items.build())
            } else {
                val adapter = Intent(context, WidgetListService::class.java)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .setData(Uri.parse("portfolioradar://list/$id"))
                views.setRemoteAdapter(R.id.widget_list, adapter)
            }

            // User-picker rows fill in EXTRA_PICK; stock tiles fill in EXTRA_OPEN_APP.
            val mutable = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            views.setPendingIntentTemplate(
                R.id.widget_list,
                PendingIntent.getBroadcast(context, id, action(ACTION_PICK), mutable)
            )
            manager.updateAppWidget(id, views)
            if (Build.VERSION.SDK_INT < 31) {
                manager.notifyAppWidgetViewDataChanged(id, R.id.widget_list)
            }
        }
    }
}

private data class Cell(
    val name: CharSequence,
    val value: String,
    val background: Int,
    val detail: Pair<String, String> = "" to "",
    val extra: Pair<String, String> = "" to "",
    val pick: String? = null,
    val openApp: Boolean = false
)

internal fun cardFor(change: Double?): Int = when (WidgetMath.signBucket(change)) {
    1 -> R.drawable.card_up
    -1 -> R.drawable.card_down
    else -> R.drawable.card_flat
}

private val CARD_IDS = listOf(
    intArrayOf(
        R.id.card1, R.id.name1, R.id.value1,
        R.id.detail1, R.id.detailr1, R.id.extra1, R.id.extrar1
    ),
    intArrayOf(
        R.id.card2, R.id.name2, R.id.value2,
        R.id.detail2, R.id.detailr2, R.id.extra2, R.id.extrar2
    )
)

/** Lays cells out two to a row. */
private fun grid(context: Context, cells: List<Cell>): List<RemoteViews> =
    cells.chunked(2).map { pair ->
        RemoteViews(context.packageName, R.layout.widget_row).apply {
            CARD_IDS.forEachIndexed { i, ids ->
                val cell = pair.getOrNull(i)
                setViewVisibility(ids[0], if (cell == null) View.INVISIBLE else View.VISIBLE)
                if (cell != null) {
                    val texts = listOf(
                        cell.name, cell.value, cell.detail.first, cell.detail.second,
                        cell.extra.first, cell.extra.second
                    )
                    texts.forEachIndexed { n, text ->
                        setTextViewText(ids[n + 1], text)
                        setViewVisibility(ids[n + 1], if (text.isEmpty()) View.GONE else View.VISIBLE)
                    }
                    setInt(ids[0], "setBackgroundResource", cell.background)
                    when {
                        cell.pick != null -> setOnClickFillInIntent(ids[0], Intent().putExtra(EXTRA_PICK, cell.pick))
                        cell.openApp -> setOnClickFillInIntent(ids[0], Intent().putExtra(EXTRA_OPEN_APP, true))
                    }
                }
            }
        }
    }

private fun userRows(context: Context, id: Int): List<RemoteViews> {
    val selected = PortfolioWidget.selectedUser(context, id)
    return (listOf("") + HoldingsStore.lots.map { it.user }.distinct()).map { user ->
        RemoteViews(context.packageName, R.layout.widget_user_row).apply {
            val name = user.ifEmpty { "All users" }
            setTextViewText(R.id.user_name, if (user == selected) "$name  ✓" else name)
            setInt(
                R.id.user_name, "setBackgroundResource",
                if (user == selected) R.drawable.widget_chip_active else R.drawable.widget_chip
            )
            setOnClickFillInIntent(R.id.user_row, Intent().putExtra(EXTRA_PICK, user))
        }
    }
}

private fun stockCells(context: Context, id: Int): List<Cell> {
    val user = PortfolioWidget.selectedUser(context, id)
    val holder = PortfolioWidget.selectedHolder(context, id)
    val holdings = PortfolioWidget.showsHoldings(context, id)
    val sort = PortfolioWidget.selectedSort(context, id)
    val hide = PortfolioWidget.hideAmounts(context, id)
    val quotes = QuoteStore.quotes

    return WidgetMath.sortPositions(
        rows = positions(holder.ifEmpty { null }, user.ifEmpty { null }),
        quotes = quotes,
        holdingsMode = holdings,
        sort = sort
    ).map { p ->
        val q = quotes[p.ticker]
        val prev = q?.previousClose
        val day = if (q != null && prev != null) q.price - prev else null
        val dayPct = WidgetMath.dayChangePct(p, quotes)
        val pctText = dayPct?.let { "${signed(it)}%" } ?: "—"
        val name = WidgetMath.shortTicker(p.ticker)
        val dayGain = day?.let { p.quantity * it }

        if (holdings) {
            val gain = q?.let { p.quantity * it.price - p.invested }
            val gainPct = WidgetMath.totalChangePct(p, quotes)
            val title = if (hide) {
                name
            } else {
                SpannableString("$name ×${p.quantity}").apply {
                    setSpan(RelativeSizeSpan(0.85f), name.length, length, 0)
                }
            }
            Cell(
                name = title,
                value = when {
                    q == null -> "—"
                    hide -> gainPct?.let { "${signed(it)}%" } ?: "—"
                    else -> "₹${whole(p.quantity * q.price)}"
                },
                background = cardFor(gain),
                detail = if (hide) {
                    "Day" to pctText
                } else {
                    ("P&L ${gain?.let { signedRupees(it) } ?: "—"}") to
                        (gainPct?.let { "${signed(it)}%" } ?: "—")
                },
                extra = if (hide) {
                    "" to ""
                } else {
                    ("Day ${dayGain?.let { signedRupees(it) } ?: "—"}") to pctText
                },
                openApp = true
            )
        } else {
            Cell(
                name = name,
                value = pctText,
                background = cardFor(day),
                detail = (q?.let { "₹${whole(it.price)}" } ?: "—") to
                    (if (hide) "" else dayGain?.let { signedRupees(it) } ?: "—"),
                openApp = true
            )
        }
    }
}

private fun listRows(context: Context, id: Int): List<RemoteViews> =
    if (PortfolioWidget.prefs(context).getBoolean("picking_$id", false)) {
        userRows(context, id)
    } else {
        grid(context, stockCells(context, id))
    }

/** Used only below Android 12; newer versions get the rows inside the widget update. */
class WidgetListService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val context = applicationContext
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)
        return object : RemoteViewsFactory {
            private var rows = emptyList<RemoteViews>()

            override fun onDataSetChanged() {
                loadWidgetData(context)
                rows = listRows(context, id)
            }

            override fun getCount() = rows.size
            override fun getViewAt(position: Int): RemoteViews? = rows.getOrNull(position)
            override fun getLoadingView(): RemoteViews? = null
            override fun getViewTypeCount() = 2
            override fun getItemId(position: Int) = position.toLong()
            override fun hasStableIds() = false
            override fun onCreate() {}
            override fun onDestroy() {}
        }
    }
}

class WidgetRefreshJob : JobService() {
    private val running = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        loadWidgetData(this)
        // A tap on refresh always fetches; the repeating job respects market hours.
        if (params.jobId != NOW_JOB_ID && !Market.needsFetch(QuoteStore.fetchedAt)) return false
        running[params.jobId] = CoroutineScope(Dispatchers.Main).launch {
            try {
                Refresher.refresh(applicationContext)
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return false
    }
}