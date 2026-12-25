package com.inventory.app.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.AssetManager
import android.os.Build
import android.os.IBinder
import com.inventory.app.R
import com.inventory.app.ai.AiQueryEngine
import com.inventory.app.data.CurrencySettingsStore
import com.inventory.app.importer.HomeboxImportCoordinator
import com.inventory.app.model.InventoryRepository
import com.inventory.app.model.MediaBlobStore
import com.inventory.app.model.ThumbnailGenerator
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.FileNotFoundException
import java.net.BindException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class LanServerState(
    val running: Boolean = false,
    val url: String? = null,
    val port: Int = LanServerService.DEFAULT_PORT,
    val pin: String? = null,
    val pinExpiresAt: Long? = null,
    val onWifi: Boolean = false,
    val error: String? = null,
)

data class LanServerDependencies(
    val repository: InventoryRepository,
    val blobStore: MediaBlobStore,
    val importCoordinator: HomeboxImportCoordinator,
    val thumbnailGenerator: ThumbnailGenerator? = null,
    val lanUiAssetProvider: LanUiAssetProvider? = null,
    val clock: () -> Long = System::currentTimeMillis,
    val backups: LanBackups? = null,
    val ai: AiQueryEngine? = null,
    val sync: LanSync? = null,
    val currencySettings: CurrencySettingsStore? = null,
)

data class LanAddress(
    val hostAddress: String,
    val onWifi: Boolean,
)

class LanServerService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serverLock = Any()
    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    private var startJob: Job? = null
    private var stopped = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServerAndSelf(startId)
            return START_NOT_STICKY
        }

        val requestedPort = intent?.getIntExtra(EXTRA_PORT, DEFAULT_PORT) ?: DEFAULT_PORT
        startInForeground(buildNotification(getString(R.string.lan_server_starting)))

        synchronized(serverLock) {
            if (server != null || startJob?.isActive == true) {
                return START_NOT_STICKY
            }
            stopped = false
        }

        val deps = dependenciesProvider?.invoke()
        if (deps == null) {
            _state.value = LanServerState(
                running = false,
                port = requestedPort,
                error = "Server dependencies are not initialized",
            )
            stopServerAndSelf(startId)
            return START_NOT_STICKY
        }

        synchronized(serverLock) {
            startJob = serviceScope.launch {
                startEmbeddedServer(requestedPort, startId, deps)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopEmbeddedServer()
        serviceScope.cancel()
        super.onDestroy()
    }

    private suspend fun startEmbeddedServer(requestedPort: Int, startId: Int, deps: LanServerDependencies) {
        val stopLatch = pendingStopLatch
        if (stopLatch != null) {
            runInterruptible {
                stopLatch.await(1_500L, TimeUnit.MILLISECONDS)
            }
        }

        val manager = PairingManager(repository = deps.repository, clock = deps.clock)
        val assetProvider = deps.lanUiAssetProvider ?: androidLanUiAssetProvider(applicationContext.assets)

        val engine = try {
            createAndStartServer(requestedPort, deps, manager, assetProvider)
        } catch (_: BindException) {
            try {
                createAndStartServer(0, deps, manager, assetProvider)
            } catch (e: Exception) {
                handleStartFailure(requestedPort, startId, e)
                return
            }
        } catch (e: Exception) {
            handleStartFailure(requestedPort, startId, e)
            return
        }

        val wasStopped = synchronized(serverLock) {
            if (stopped || !coroutineContext.isActive) {
                true
            } else {
                server = engine
                activePairingManager = manager
                false
            }
        }
        if (wasStopped) {
            engine.stop(gracePeriodMillis = 200L, timeoutMillis = 500L)
            return
        }

        val boundPort = try {
            engine.engine.resolvedConnectors().firstOrNull()?.port ?: requestedPort
        } catch (_: Exception) {
            requestedPort
        }
        val lanAddress = discoverLanAddress()
        val activeUrl = lanAddress?.let { "http://${it.hostAddress}:$boundPort" }
        val pin = manager.currentPin()

        val shouldNotify = synchronized(serverLock) {
            if (stopped || server !== engine) {
                false
            } else {
                _state.value = LanServerState(
                    running = true,
                    url = activeUrl,
                    port = boundPort,
                    pin = pin.pin,
                    pinExpiresAt = pin.expiresAt,
                    onWifi = lanAddress?.onWifi == true,
                    error = null,
                )
                true
            }
        }
        if (!shouldNotify) return

        val contentText = activeUrl ?: getString(R.string.lan_server_no_wifi)
        val notification = buildNotification(contentText)
        val managerService = getSystemService(NotificationManager::class.java)
        synchronized(serverLock) {
            if (!stopped && server === engine) {
                managerService?.notify(NOTIFICATION_ID, notification)
            }
        }
    }

    private fun handleStartFailure(requestedPort: Int, startId: Int, error: Throwable) {
        val shouldUpdate = synchronized(serverLock) {
            if (stopped) {
                false
            } else {
                activePairingManager = null
                true
            }
        }
        if (!shouldUpdate) return
        _state.value = LanServerState(
            running = false,
            port = requestedPort,
            error = error.message ?: "Failed to start LAN server",
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    private fun createAndStartServer(
        port: Int,
        deps: LanServerDependencies,
        pairingManager: PairingManager,
        assetProvider: LanUiAssetProvider,
    ): EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration> =
        embeddedServer(CIO, host = "0.0.0.0", port = port) {
            inventoryServerModule(
                repository = deps.repository,
                blobStore = deps.blobStore,
                importCoordinator = deps.importCoordinator,
                pairingManager = pairingManager,
                thumbnailGenerator = deps.thumbnailGenerator,
                lanUiAssetProvider = assetProvider,
                clock = deps.clock,
                backups = deps.backups,
                ai = deps.ai,
                sync = deps.sync,
                currencySettings = deps.currencySettings,
            )
        }.start(wait = false)

    private fun stopServerAndSelf(startId: Int) {
        stopEmbeddedServer()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    private fun stopEmbeddedServer() {
        val activeServer = synchronized(serverLock) {
            stopped = true
            startJob?.cancel()
            startJob = null
            val current = server
            server = null
            activePairingManager = null
            current
        }
        if (activeServer != null) {
            val latch = CountDownLatch(1)
            pendingStopLatch = latch
            Thread(
                {
                    try {
                        activeServer.stop(gracePeriodMillis = 500L, timeoutMillis = 1_500L)
                    } finally {
                        latch.countDown()
                        if (pendingStopLatch === latch) {
                            pendingStopLatch = null
                        }
                    }
                },
                "lan-server-stop",
            ).start()
        }
        _state.value = LanServerState(
            running = false,
            url = null,
            port = _state.value.port,
            pin = null,
            pinExpiresAt = null,
            onWifi = false,
            error = null,
        )
    }

    private fun startInForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.lan_server_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.lan_server_channel_desc)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(contentText: String): Notification {
        val stopIntent = Intent(this, LanServerService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle(getString(R.string.lan_server_notification_title))
            .setContentText(contentText)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    getString(R.string.lan_server_stop_action),
                    stopPendingIntent,
                ).build(),
            )
            .build()
    }

    companion object {
        const val DEFAULT_PORT: Int = 8745
        const val ACTION_START = "com.inventory.app.server.START"
        const val ACTION_STOP = "com.inventory.app.server.STOP"
        const val EXTRA_PORT = "extra_port"

        private const val CHANNEL_ID = "lan_server"
        private const val NOTIFICATION_ID = 8745

        private val _state = MutableStateFlow(LanServerState())
        val state: StateFlow<LanServerState> = _state.asStateFlow()

        @Volatile
        var dependenciesProvider: (() -> LanServerDependencies)? = null

        @Volatile
        private var activePairingManager: PairingManager? = null

        @Volatile
        private var pendingStopLatch: CountDownLatch? = null

        fun start(context: Context, port: Int = DEFAULT_PORT) {
            val intent = Intent(context, LanServerService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PORT, port)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LanServerService::class.java))
        }

        fun regeneratePin(): PairingPin? {
            val manager = activePairingManager ?: return null
            val next = manager.regeneratePin()
            _state.value = _state.value.copy(pin = next.pin, pinExpiresAt = next.expiresAt)
            return next
        }
    }
}

fun androidLanUiAssetProvider(
    assets: AssetManager,
    baseDir: String = "lan-ui",
): LanUiAssetProvider = LanUiAssetProvider { rawPath ->
    val segments = rawPath.split('/')
    if (!isSafeAssetPath(segments)) return@LanUiAssetProvider null
    val assetPath = "$baseDir/$rawPath"
    try {
        val bytes = assets.open(assetPath).use { it.readBytes() }
        LanUiAsset(bytes = bytes, contentType = contentTypeForAsset(rawPath))
    } catch (_: FileNotFoundException) {
        null
    }
}

private fun contentTypeForAsset(path: String): String =
    when (path.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "js", "mjs" -> "application/javascript; charset=utf-8"
        "json" -> "application/json; charset=utf-8"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "ico" -> "image/x-icon"
        "woff2" -> "font/woff2"
        else -> "application/octet-stream"
    }

internal fun discoverLanAddress(): LanAddress? {
    val preferredPrefixes = listOf("wlan", "eth", "en", "ap")
    val excludedPrefixes = listOf("rmnet", "ccmni", "pdp", "tun", "ppp")
    var fallback: LanAddress? = null

    val interfaces = try {
        NetworkInterface.getNetworkInterfaces()
    } catch (_: SocketException) {
        null
    } ?: return null
    try {
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
            val name = iface.name.orEmpty().lowercase()
            val isPreferred = preferredPrefixes.any { name.startsWith(it) }
            val isExcluded = excludedPrefixes.any { name.startsWith(it) }

            val addrs = iface.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                val host = addr.hostAddress ?: continue
                if (isPreferred && addr.isSiteLocalAddress) {
                    return LanAddress(hostAddress = host, onWifi = true)
                }
                if (!isExcluded && fallback == null && addr.isSiteLocalAddress) {
                    fallback = LanAddress(hostAddress = host, onWifi = isPreferred)
                }
            }
        }
    } catch (_: SocketException) {
        return fallback
    }
    return fallback
}
