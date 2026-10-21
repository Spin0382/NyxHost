package com.serverbox.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.serverbox.MainActivity
import com.serverbox.R
import com.serverbox.ServerBoxApp
import com.serverbox.data.ConsoleLine
import com.serverbox.engine.Engines
import com.serverbox.engine.JvmLocator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground service that owns server lifecycle while servers are running, so Android
 * does not reclaim the process mid-game. UI only sends intents and observes flows.
 */
class ServerService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var foregroundActive = false

    @Volatile
    private var startInProgress = 0

    @Volatile
    private var lastStartId = 0

    private var foregroundNotification: Notification? = null
    private var lastNotifiedSubtitle: String? = null

    private val startingIds = ConcurrentHashMap.newKeySet<String>()
    private val stopRequested = ConcurrentHashMap.newKeySet<String>()

    private val app get() = ServerBoxApp.from(this)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        scope.launch {
            app.processHost.running.collect { state ->
                if (state.isNotEmpty()) {
                    acquireWakeLock()
                    notifyState(state.keys)
                } else {
                    stopIfIdle()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (intent?.action) {
            ACTION_START -> {
                // Foreground must be reached within 5s of startForegroundService, even on failure.
                startForegroundCompat()
                val id = intent.getStringExtra(EXTRA_ID)
                if (id == null) {
                    stopIfIdle()
                } else {
                    stopRequested.remove(id)
                    if (startingIds.add(id)) {
                        startInProgress++
                        scope.launch {
                            try {
                                startServer(id)
                            } finally {
                                startingIds.remove(id)
                                startInProgress--
                                stopIfIdle()
                            }
                        }
                    } else {
                        stopIfIdle()
                    }
                }
            }
            ACTION_STOP -> intent.getStringExtra(EXTRA_ID)?.let { id ->
                stopRequested.add(id)
                app.processHost.stop(id)
                stopIfIdle()
            }
            ACTION_STOP_ALL -> {
                stopRequested.addAll(startingIds)
                stopRequested.addAll(app.processHost.runningIds())
                app.processHost.stopAll()
                stopIfIdle()
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun startServer(id: String) {
        try {
            withContext(Dispatchers.IO) {
                val config = app.repository.get(id) ?: return@withContext
                val dir = app.repository.rootDirFor(id)
                Engines.prepare(config, dir)
                // isMonoInstalled also rejects a prefix built for another ABI, which would
                // otherwise fail later with an opaque "Exec format error".
                val monoPath = app.runtimeInstaller.monoExecutable()
                    .takeIf { app.runtimeInstaller.isMonoInstalled() }?.absolutePath
                val javaPath = if (config.flavor.requiresJvm) JvmLocator.locate(app) else null
                val spec = Engines.build(config, dir, javaPath, monoPath)
                if (stopRequested.remove(id)) return@withContext
                acquireWakeLock()
                // start() reports exec failures as false; without this the service would keep a
                // foreground notification and a wake lock with no process behind it.
                val started = app.processHost.start(config, spec)
                if (started && stopRequested.remove(id)) app.processHost.stop(id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            app.console.append(id, ConsoleLine("> No se pudo arrancar: ${e.message ?: e.javaClass.simpleName}", isError = true))
        }
    }

    private fun stopIfIdle() {
        scope.launch(Dispatchers.Main.immediate) {
            if (!foregroundActive || startInProgress > 0 || app.processHost.runningIds().isNotEmpty()) {
                return@launch
            }
            foregroundActive = false
            releaseWakeLock()
            stopForegroundCompat()
            stopSelfResult(lastStartId)
        }
    }

    // --- foreground lifecycle -------------------------------------------------

    private fun startForegroundCompat() {
        // Every ACTION_START would otherwise rebuild the notification and its PendingIntents.
        val initialSubtitle = app.getString(R.string.notif_title)
        val notification = foregroundNotification
            ?: buildNotification(listOf(initialSubtitle)).also {
                foregroundNotification = it
                lastNotifiedSubtitle = initialSubtitle
            }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        foregroundActive = true
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        foregroundNotification = null
        lastNotifiedSubtitle = null
    }

    private fun notifyState(running: Collection<String>) {
        val names = running.mapNotNull { app.repository.get(it)?.name }.sorted()
        if (names.isEmpty()) return
        val subtitle = if (names.size == 1) names[0] else "${names.size} servidores activos"
        if (subtitle == lastNotifiedSubtitle) return
        val notification = buildNotification(names)
        lastNotifiedSubtitle = subtitle
        foregroundNotification = notification
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIF_ID, notification)
    }

    private fun buildNotification(names: List<String>): android.app.Notification {
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, ServerService::class.java).setAction(ACTION_STOP_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val subtitle = when {
            names.size == 1 -> names[0]
            else -> "${names.size} servidores activos"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(subtitle)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.action_stop), stopIntent)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            },
        )
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG).apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    override fun onDestroy() {
        scope.cancel()
        app.processHost.stopAll()
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.serverbox.action.START"
        const val ACTION_STOP = "com.serverbox.action.STOP"
        const val ACTION_STOP_ALL = "com.serverbox.action.STOP_ALL"
        const val EXTRA_ID = "server_id"
        private const val NOTIF_ID = 42
        private const val CHANNEL_ID = "servers_running"
        private const val WAKE_TAG = "ServerBox::wake"

        fun start(context: Context, id: String) {
            val intent = Intent(context, ServerService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_ID, id)
            context.startForegroundService(intent)
        }

        fun stop(context: Context, id: String) {
            val intent = Intent(context, ServerService::class.java)
                .setAction(ACTION_STOP)
                .putExtra(EXTRA_ID, id)
            context.startService(intent)
        }
    }
}
