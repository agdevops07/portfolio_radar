package com.portfolioradar.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val LIVE_CHANNEL = "live_mode"
private const val LIVE_ID = 2001
private const val ACTION_STOP = "com.portfolioradar.app.STOP_LIVE"
private const val EVERY_MS = 60_000L

/** Refreshes prices and widgets every minute until the market closes. */
class LiveService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var loop: Job? = null

    // Android pauses timers while the phone sleeps, so catch up as the screen turns on.
    private val screenOn = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            scope.launch { refresh() }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        HoldingsStore.load(this)
        QuoteStore.load(this)
        registerReceiver(screenOn, IntentFilter(Intent.ACTION_SCREEN_ON))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(LIVE_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(LIVE_ID, notification())
            }
        }
        if (started.isFailure) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        if (loop?.isActive != true) {
            loop = scope.launch {
                while (true) {
                    refresh()
                    if (!Market.isOpen()) break
                    delay(EVERY_MS)
                }
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        unregisterReceiver(screenOn)
        super.onDestroy()
    }

    private suspend fun refresh() {
        runCatching { Refresher.refresh(applicationContext) }
        getSystemService(NotificationManager::class.java).notify(LIVE_ID, notification())
    }

    @Suppress("DEPRECATION")
    private fun notification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(LIVE_CHANNEL, "Live mode", NotificationManager.IMPORTANCE_LOW)
            )
            Notification.Builder(this, LIVE_CHANNEL)
        } else {
            Notification.Builder(this)
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, LiveService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return builder.setSmallIcon(R.drawable.ic_radar_monochrome)
            .setContentTitle("Live mode on")
            .setContentText("Updated ${QuoteStore.timeText()}")
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    companion object {
        var running by mutableStateOf(false)
            private set

        /** Call only while the app is on screen: Android blocks most background starts. */
        fun toggle(context: Context) {
            val intent = Intent(context, LiveService::class.java)
            when {
                running -> context.stopService(intent)
                Build.VERSION.SDK_INT >= 26 -> context.startForegroundService(intent)
                else -> context.startService(intent)
            }
        }
    }
}