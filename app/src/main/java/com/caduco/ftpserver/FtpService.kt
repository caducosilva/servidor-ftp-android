package com.caduco.ftpserver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.caduco.ftpserver.ftp.FtpServer
import com.caduco.ftpserver.ftp.ServerListener
import com.caduco.ftpserver.ftp.ServerState
import com.caduco.ftpserver.ftp.SessionConfig
import com.caduco.ftpserver.ftp.SessionInfo
import com.caduco.ftpserver.tls.TlsProvider
import java.io.File

/**
 * Mantém o servidor de pé em primeiro plano. O tipo `specialUse` é o único que
 * não tem teto de duração no Android 15 — `dataSync` derrubaria o serviço no
 * meio de uma cópia grande.
 */
class FtpService : Service(), ServerListener {

    private lateinit var prefs: Prefs
    private var server: FtpServer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Precisa acontecer antes de qualquer trabalho pesado, senão o sistema
        // mata o processo por demorar a virar primeiro plano.
        startForegroundSafely(buildNotification(getString(R.string.notif_starting)))

        when (intent?.action) {
            ACTION_STOP -> {
                shutdown()
                return START_NOT_STICKY
            }
            else -> startServer()
        }
        return START_STICKY
    }

    private fun startServer() {
        if (server != null) {
            refreshNotification()
            return
        }

        val root = File(prefs.rootDir)
        if (!root.isDirectory) {
            ServerBus.setState(ServerState.Failed(getString(R.string.err_root_missing, root.path)))
            ServerBus.log(getString(R.string.err_root_missing, root.path))
            stopSelf()
            return
        }

        val tls = TlsProvider(this)
        if (prefs.tlsEnabled) {
            // Gerar a chave RSA leva alguns segundos; melhor falhar agora, com
            // o usuário olhando, do que no meio de um AUTH TLS.
            runCatching { tls.warmUp() }.onFailure {
                ServerBus.log("Aviso: TLS indisponivel (${it.message}); seguindo sem FTPS")
            }
        }

        val config = SessionConfig(
            username = prefs.username,
            password = prefs.password,
            anonymous = prefs.anonymous,
            readOnly = prefs.readOnly,
            rootDir = root,
            pasvMin = prefs.pasvMin,
            pasvMax = prefs.pasvMax,
            tlsEnabled = prefs.tlsEnabled,
            tlsRequired = prefs.tlsRequired,
            idleTimeoutSec = prefs.idleTimeoutSec,
            externalIp = prefs.externalIp,
            tls = tls
        )

        val srv = FtpServer(config, prefs.port, prefs.maxClients, this)
        if (!srv.start()) {
            stopSelf()
            return
        }
        server = srv
        prefs.wasRunning = true

        acquireLocks()
        watchNetwork()
        refreshNotification()
    }

    private fun shutdown() {
        prefs.wasRunning = false
        server?.stop()
        server = null
        releaseLocks()
        unwatchNetwork()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        server?.stop()
        server = null
        releaseLocks()
        unwatchNetwork()
        ServerBus.setState(ServerState.Stopped)
        super.onDestroy()
    }

    // ------------------------------------------------------------ ServerListener

    override fun onStateChanged(state: ServerState) {
        ServerBus.setState(state)
        if (state is ServerState.Failed) {
            ServerBus.log(state.reason)
            stopSelf()
        } else {
            refreshNotification()
        }
    }

    override fun onSessionsChanged(sessions: List<SessionInfo>) {
        ServerBus.setSessions(sessions)
        refreshNotification()
    }

    override fun onLog(line: String) {
        ServerBus.log(line)
    }

    override fun onFileChanged(file: File) {
        // Sem isso, o que você copia pelo FTP só aparece na galeria depois de
        // reiniciar o celular.
        runCatching {
            MediaScannerConnection.scanFile(this, arrayOf(file.absolutePath), null, null)
        }
    }

    // ------------------------------------------------------------------ locks

    private fun acquireLocks() {
        if (!prefs.keepAwake) return
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ServidorFTP:cpu").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val mode = WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifiLock = wm.createWifiLock(mode, "ServidorFTP:wifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        wifiLock = null
    }

    // ---------------------------------------------------------------- rede

    /** Ao trocar de Wi-Fi o IP muda; a notificação precisa acompanhar. */
    private fun watchNetwork() {
        if (networkCallback != null) return
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = refreshNotification()
                override fun onLost(network: Network) = refreshNotification()
            }
            cm.registerNetworkCallback(NetworkRequest.Builder().build(), cb)
            networkCallback = cb
        }
    }

    private fun unwatchNetwork() {
        val cb = networkCallback ?: return
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.unregisterNetworkCallback(cb)
        }
        networkCallback = null
    }

    // --------------------------------------------------------- notificação

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
        )
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, FtpService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_ftp)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .addAction(0, getString(R.string.action_stop), stop)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .build()
    }

    private fun refreshNotification() {
        val text = when (val s = ServerBus.state) {
            is ServerState.Running -> {
                val addrs = NetUtils.visibleAddresses(prefs.wifiOnly)
                val where = addrs.firstOrNull()?.let { "ftp://${it.ip}:${s.port}" }
                    ?: getString(R.string.notif_no_network)
                val clients = ServerBus.sessions.size
                if (clients > 0)
                    getString(R.string.notif_running_clients, where, clients)
                else
                    getString(R.string.notif_running, where)
            }
            is ServerState.Failed -> s.reason
            ServerState.Stopped -> getString(R.string.notif_stopped)
        }
        runCatching {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIF_ID, buildNotification(text))
        }
    }

    private fun startForegroundSafely(notification: Notification) {
        runCatching {
            // O tipo `specialUse` só existe a partir do Android 14; antes disso
            // passar a constante faria o sistema recusar o serviço.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(
                    this, NOTIF_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
        }.onFailure {
            ServerBus.log("Nao foi possivel entrar em primeiro plano: ${it.message}")
        }
    }

    companion object {
        const val ACTION_START = "com.caduco.ftpserver.START"
        const val ACTION_STOP = "com.caduco.ftpserver.STOP"

        private const val CHANNEL_ID = "servidor_ftp"
        private const val NOTIF_ID = 1001

        fun start(context: Context) {
            val i = Intent(context, FtpService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun stop(context: Context) {
            context.startService(Intent(context, FtpService::class.java).setAction(ACTION_STOP))
        }
    }
}
