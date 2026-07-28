package com.caduco.ftpserver

import android.os.Handler
import android.os.Looper
import com.caduco.ftpserver.ftp.ServerState
import com.caduco.ftpserver.ftp.SessionInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Ponto único de verdade sobre o servidor, compartilhado entre o serviço e a
 * tela. Um LiveData resolveria isso, mas seria uma dependência inteira para
 * três campos — aqui basta um punhado de observadores na thread principal.
 */
object ServerBus {

    fun interface Observer {
        fun onServerChanged()
    }

    private val main = Handler(Looper.getMainLooper())
    private val observers = CopyOnWriteArrayList<Observer>()
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    @Volatile
    var state: ServerState = ServerState.Stopped
        private set

    @Volatile
    var sessions: List<SessionInfo> = emptyList()
        private set

    private val logBuffer = ArrayDeque<String>()

    val running: Boolean get() = state is ServerState.Running

    fun addObserver(o: Observer) {
        observers.addIfAbsent(o)
    }

    fun removeObserver(o: Observer) {
        observers.remove(o)
    }

    fun setState(s: ServerState) {
        state = s
        notifyObservers()
    }

    fun setSessions(list: List<SessionInfo>) {
        sessions = list
        notifyObservers()
    }

    fun log(line: String) {
        synchronized(logBuffer) {
            logBuffer.addLast("${clock.format(Date())}  $line")
            while (logBuffer.size > MAX_LOG_LINES) logBuffer.removeFirst()
        }
        notifyObservers()
    }

    fun logSnapshot(): List<String> = synchronized(logBuffer) { logBuffer.toList() }

    fun clearLog() {
        synchronized(logBuffer) { logBuffer.clear() }
        notifyObservers()
    }

    private fun notifyObservers() {
        main.post { observers.forEach { runCatching { it.onServerChanged() } } }
    }

    private const val MAX_LOG_LINES = 400
}
