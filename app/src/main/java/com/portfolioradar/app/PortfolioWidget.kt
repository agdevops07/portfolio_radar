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
import android.text.SpannableString
import android.text.style.RelativeSizeSpan
import android.view.View
import android.os.Build
import android.widget.RemoteViewsService
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val ACTION_REFRESH = "com.portfolioradar.app.REFRESH_WIDGET"
private const val WIDGET_PREFS = "widgets"
private const val JOB_ID = 1001
private const val NOW_JOB_ID = 1002
private const val ACTION_USERS = "com.portfolioradar.app.WIDGET_USERS"
private const val ACTION_PICK = "com.portfolioradar.app.WIDGET_PICK"
private const val EXTRA_PICK = "pick"
private const val ACTION_VIEW = "com.portfolioradar.app.WIDGET_VIEW"
private const val FIFTEEN_MINUTES = 15 * 60 * 1000L

private fun loadData(context: Context) {
    HoldingsStore.load(context)
    QuoteStore.load(context)
}

class PortfolioWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        loadData(context)
        ids.forEach { render(context, manager, it) }
        schedule(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)
        when (intent.action) {
            ACTION_REFRESH -> {
                val views = RemoteViews(context.packageName, R.layout.widget_portfolio)
                views.setTextViewText(R.id.widget_note, "Refreshing…")
                val manager = AppWidgetManager.getInstance(context)
                manager.getAppWidgetIds(ComponentName(context, PortfolioWidget::class.java))
                    .forEach { manager.partiallyUpdateAppWidget(it, views) }
                loadData(context)
                val before = QuoteStore.fetchedAt
                refreshNow(context)
                // If Android delays the job, don't leave "Refreshing…" on screen.
                val pending = goAsync()
                CoroutineScope(Dispatchers.Main).launch {
                    try {
                        delay(8_000)
                        QuoteStore.load(context)
                        val waiting = QuoteStore.fetchedAt == before
                        updateAll(context)
                        if (waiting) {
                            val late = RemoteViews(context.packageName, R.layout.widget_portfolio)
                            late.setTextViewText(
                                R.id.widget_note,
                                "Not updated yet · ${QuoteStore.timeText()}"
                            )
                            manager.getAppWidgetIds(
                                ComponentName(context, PortfolioWidget::class.java)
                            ).forEach { manager.partiallyUpdateAppWidget(it, late) }
                        }
                    } finally {
                        pending.finish()
                    }
                }
            }
            ACTION_USERS -> {
                loadData(context)
                prefs(context).edit()
                    .putBoolean("picking_$id", !prefs(context).getBoolean("picking_$id", false))
                    .apply()
                render(context, AppWidgetManager.getInstance(context), id)
            }
            ACTION_VIEW -> {
                loadData(context)
                prefs(context).edit()
                    .putBoolean("holdings_$id", !showsHoldings(context, id))
                    .putBoolean("picking_$id", false)
                    .apply()
                render(context, AppWidgetManager.getInstance(context), id)
            }
            ACTION_PICK -> intent.getStringExtra(EXTRA_PICK)?.let {
                loadData(context)
                selectUser(context, id, it)
            }
            else -> super.onReceive(context, intent)
        }
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        val edit = context.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE).edit()
        ids.forEach { edit.remove("user_$it") }
        edit.apply()
    }

    companion object {
        fun prefs(context: Context) =
            context.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE)

        fun showsHoldings(context: Context, id: Int): Boolean =
            prefs(context).getBoolean("holdings_$id", false)

        /** A job is allowed to use the network in the background; a plain broadcast may not be. */
        private fun refreshNow(context: Context) {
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

        /** An empty string means all users. */
        fun selectedUser(context: Context, id: Int): String =
            context.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE)
                .getString("user_$id", "").orEmpty()

        fun selectUser(context: Context, id: Int, user: String) {
            context.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE)
                .edit().putString("user_$id", user).putBoolean("picking_$id", false).apply()
            render(context, AppWidgetManager.getInstance(context), id)
            schedule(context)
        }

        private fun ids(context: Context): IntArray = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, PortfolioWidget::class.java))

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            ids(context).forEach { render(context, manager, it) }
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

        private fun render(context: Context, manager: AppWidgetManager, id: Int) {
            val user = selectedUser(context, id)
            val rows = positions(null, user.ifEmpty { null })
            val quotes = QuoteStore.quotes

            val priced = rows.filter { it.ticker in quotes }
            val value = priced.sumOf { it.quantity * quotes.getValue(it.ticker).price }
            var day = 0.0
            var previousValue = 0.0
            priced.forEach { p ->
                val q = quotes.getValue(p.ticker)
                q.previousClose?.let {
                    day += p.quantity * (q.price - it)
                    previousValue += p.quantity * it
                }
            }
            val percent = if (previousValue > 0) day / previousValue * 100 else 0.0

            val missing = rows.size - priced.size
            val old = priced.count { it.ticker in QuoteStore.failed }
            val note = when {
                rows.isEmpty() -> "No holdings"
                missing > 0 -> "$missing stocks have no price"
                old > 0 -> "$old old prices · ${QuoteStore.timeText()}"
                else -> QuoteStore.timeText()
            }

            val views = RemoteViews(context.packageName, R.layout.widget_portfolio)
            views.setTextViewText(R.id.widget_user, (user.ifEmpty { "All users" }) + " ▾")
            views.setTextViewText(
                R.id.widget_value,
                if (priced.isEmpty()) "—" else "₹${whole(value)}"
            )
            views.setTextViewText(
                R.id.widget_change,
                if (previousValue > 0) "${signedRupees(day)} (${signed(percent)}%)" else "—"
            )
            views.setInt(
                R.id.widget_card,
                "setBackgroundResource",
                cardFor(
                    when {
                        priced.isEmpty() -> null
                        // Holdings: value against invested. Day change: today's move.
                        showsHoldings(context, id) -> value - priced.sumOf { it.invested }
                        previousValue > 0 -> day
                        else -> null
                    }
                )
            )
            val holdings = showsHoldings(context, id)
            val invested = priced.sumOf { it.invested }
            // Holdings view ranks by total P&L; day change view ranks by today's move.
            val moves = priced.mapNotNull { p ->
                val q = quotes.getValue(p.ticker)
                val base = if (holdings) p.averagePrice else q.previousClose
                base?.let {
                    p.ticker.substringBefore('.').removeSuffix("-SM") to (q.price - it) / it * 100
                }
            }
            // Rupee gain or loss on the holding, over the same period as the percentage.
            val amounts = priced.mapNotNull { p ->
                val q = quotes.getValue(p.ticker)
                val base = if (holdings) p.averagePrice else q.previousClose
                base?.let {
                    p.ticker.substringBefore('.').removeSuffix("-SM") to p.quantity * (q.price - it)
                }
            }.toMap()
            val up = moves.count { it.second > 0 }
            val down = moves.count { it.second < 0 }
            views.setTextViewText(R.id.widget_up, "▲ $up")
            views.setTextViewText(R.id.widget_down, "$down ▼")
            views.setProgressBar(R.id.widget_bar, maxOf(up + down, 1), up, false)

            val period = if (holdings) "TOTAL" else "TODAY"
            val best = moves.maxByOrNull { it.second }
            val worst = moves.minByOrNull { it.second }
            views.setTextViewText(R.id.best_label, "▲ BEST $period")
            views.setTextViewText(R.id.worst_label, "▼ WORST $period")
            views.setTextViewText(R.id.best_name, best?.first ?: "—")
            views.setTextViewText(R.id.best_pct, best?.let { "${signed(it.second)}%" } ?: "")
            views.setTextViewText(R.id.worst_name, worst?.first ?: "—")
            views.setTextViewText(R.id.worst_pct, worst?.let { "${signed(it.second)}%" } ?: "")

            // Second line: the leader in rupees, which can differ from the leader in percent.
            val most = amounts.entries.maxByOrNull { it.value }
            val least = amounts.entries.minByOrNull { it.value }
            views.setTextViewText(R.id.best_amt_name, most?.key ?: "—")
            views.setTextViewText(R.id.best_amt, most?.let { signedRupees(it.value) } ?: "")
            views.setTextViewText(R.id.worst_amt_name, least?.key ?: "—")
            views.setTextViewText(R.id.worst_amt, least?.let { signedRupees(it.value) } ?: "")

            val gain = value - invested
            val showTotal = holdings && invested > 0
            views.setViewVisibility(R.id.widget_total, if (showTotal) View.VISIBLE else View.GONE)
            if (showTotal) {
                views.setTextViewText(
                    R.id.widget_total,
                    "Day ${signedRupees(day)} (${signed(percent)}%)"
                )
                views.setTextViewText(
                    R.id.widget_change,
                    "P&L ${signedRupees(gain)} (${signed(gain / invested * 100)}%)"
                )
            }
            views.setTextViewText(
                R.id.widget_view, if (holdings) "Holdings ⇄" else "Day change ⇄"
            )
            views.setTextViewText(R.id.widget_note, note)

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
            // Row taps fill in the chosen user, so this one must be mutable.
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
    val pick: String? = null
)

private fun cardFor(change: Double?): Int = when {
    change == null || change == 0.0 -> R.drawable.card_flat
    change > 0 -> R.drawable.card_up
    else -> R.drawable.card_down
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
                    cell.pick?.let {
                        setOnClickFillInIntent(ids[0], Intent().putExtra(EXTRA_PICK, it))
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
                if (user == selected) R.drawable.card_up else R.drawable.widget_chip
            )
            setOnClickFillInIntent(R.id.user_row, Intent().putExtra(EXTRA_PICK, user))
        }
    }
}

private fun stockCells(context: Context, id: Int): List<Cell> {
    val user = PortfolioWidget.selectedUser(context, id)
    val holdings = PortfolioWidget.showsHoldings(context, id)
    return positions(null, user.ifEmpty { null })
        .sortedByDescending {
            it.quantity * (QuoteStore.quotes[it.ticker]?.price ?: it.averagePrice)
        }
        .map { p ->
            val q = QuoteStore.quotes[p.ticker]
            val prev = q?.previousClose
            val day = if (q != null && prev != null) q.price - prev else null
            val name = p.ticker.substringBefore('.').removeSuffix("-SM")
            // Holdings cards are coloured by total P&L, day change cards by the day.
            val percent = if (day != null && prev != null) "${signed(day / prev * 100)}%" else "—"
            val dayGain = day?.let { p.quantity * it }
            if (holdings) {
                val gain = q?.let { p.quantity * it.price - p.invested }
                // Quantity in smaller type after the name, so both fit.
                val title = SpannableString("$name ×${p.quantity}")
                title.setSpan(RelativeSizeSpan(0.85f), name.length, title.length, 0)
                Cell(
                    title,
                    q?.let { "₹${whole(p.quantity * it.price)}" } ?: "—",
                    cardFor(gain),
                    "P&L ${gain?.let { signedRupees(it) } ?: "—"}" to
                            (gain?.let { "${signed(it / p.invested * 100)}%" } ?: ""),
                    "Day ${dayGain?.let { signedRupees(it) } ?: "—"}" to percent
                )
            } else {
                Cell(
                    name,
                    percent,
                    cardFor(day),
                    (q?.let { "₹${whole(it.price)}" } ?: "—") to
                            (dayGain?.let { signedRupees(it) } ?: "—")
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
                loadData(context)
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
        loadData(this)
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