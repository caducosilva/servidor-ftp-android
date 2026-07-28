package com.caduco.ftpserver.ftp

import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Estado publicado do servidor, consumido pela UI e pela notificação. */
sealed class ServerState {
    data object Stopped : ServerState()
    data class Running(val port: Int) : ServerState()
    data class Failed(val reason: String) : ServerState()
}

interface ServerListener {
    fun onStateChanged(state: ServerState)
    fun onSessionsChanged(sessions: List<SessionInfo>)
    fun onLog(line: String)
    fun onFileChanged(file: File)
}

/**
 * Aceita conexões na porta configurada e entrega cada uma a uma [FtpSession].
 * Escuta em 0.0.0.0, então responde por qualquer interface ativa — Wi-Fi,
 * tethering, VPN ou dados móveis.
 */
class FtpServer(
    private val config: SessionConfig,
    private val port: Int,
    private val maxClients: Int,
    private val listener: ServerListener
) {

    private val sessions = Collections.synchronizedList(mutableListOf<FtpSession>())
    private val ids = AtomicInteger(1)
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "ftp-session").apply { isDaemon = true }
    }

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    @Volatile private var stopping = false

    @Volatile
    var state: ServerState = ServerState.Stopped
        private set

    private val hooks = object : SessionHooks {
        override fun log(message: String) = listener.onLog(message)
        override fun onFileChanged(file: File) = listener.onFileChanged(file)
        override fun onSessionUpdated() = publishSessions()
        override fun onSessionClosed(session: FtpSession) {
            sessions.remove(session)
            publishSessions()
        }
        override fun isStopping(): Boolean = stopping
    }

    /** Sobe o servidor. Devolve false e publica [ServerState.Failed] se a porta não abrir. */
    fun start(): Boolean {
        if (serverSocket != null) return true
        stopping = false

        val socket = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(port), BACKLOG)
                soTimeout = ACCEPT_POLL_MS
            }
        } catch (e: IOException) {
            val reason = when {
                port < 1024 -> "Portas abaixo de 1024 exigem root. Use 2121."
                else -> "Nao foi possivel abrir a porta $port: ${e.message}"
            }
            setState(ServerState.Failed(reason))
            listener.onLog(reason)
            return false
        }

        serverSocket = socket
        setState(ServerState.Running(port))
        listener.onLog("Servidor no ar na porta $port, raiz ${config.rootDir}")

        acceptThread = Thread({ acceptLoop(socket) }, "ftp-accept").apply {
            isDaemon = true
            start()
        }
        return true
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!stopping) {
            val client = try {
                socket.accept()
            } catch (_: SocketTimeoutException) {
                continue
            } catch (e: IOException) {
                if (!stopping) listener.onLog("Loop de conexoes encerrado: ${e.message}")
                break
            }

            if (sessions.size >= maxClients) {
                runCatching {
                    client.getOutputStream().write(
                        "421 Limite de $maxClients clientes atingido\r\n".toByteArray()
                    )
                    client.close()
                }
                listener.onLog("Conexao recusada (limite de clientes)")
                continue
            }

            val session = FtpSession(ids.getAndIncrement(), client, config, hooks)
            sessions.add(session)
            publishSessions()
            try {
                pool.execute(session)
            } catch (_: Exception) {
                sessions.remove(session)
                runCatching { client.close() }
            }
        }
    }

    fun stop() {
        if (stopping && serverSocket == null) return
        stopping = true
        runCatching { serverSocket?.close() }
        serverSocket = null

        synchronized(sessions) { sessions.toList() }.forEach { runCatching { it.close() } }
        sessions.clear()
        publishSessions()

        acceptThread?.let { runCatching { it.join(1500) } }
        acceptThread = null
        pool.shutdownNow()

        setState(ServerState.Stopped)
        listener.onLog("Servidor parado")
    }

    fun activeSessions(): List<SessionInfo> =
        synchronized(sessions) { sessions.map { it.info() } }

    private fun publishSessions() = listener.onSessionsChanged(activeSessions())

    private fun setState(s: ServerState) {
        state = s
        listener.onStateChanged(s)
    }

    companion object {
        private const val BACKLOG = 16
        // Acorda o accept de tempos em tempos para conseguir observar `stopping`.
        private const val ACCEPT_POLL_MS = 1000
    }
}
