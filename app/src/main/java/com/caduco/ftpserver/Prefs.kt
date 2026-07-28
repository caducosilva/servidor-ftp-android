package com.caduco.ftpserver

import android.content.Context
import android.os.Environment
import java.security.SecureRandom

/** Configuração persistida do servidor. Um único ponto de leitura/escrita. */
class Prefs(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("servidor_ftp", Context.MODE_PRIVATE)

    var port: Int
        get() = sp.getInt(K_PORT, 2121)
        set(v) = sp.edit().putInt(K_PORT, v).apply()

    var username: String
        get() = sp.getString(K_USER, "android") ?: "android"
        set(v) = sp.edit().putString(K_USER, v).apply()

    /** Gerada aleatoriamente na primeira execução para nunca existir instalação sem senha. */
    var password: String
        get() {
            val cur = sp.getString(K_PASS, null)
            if (cur != null) return cur
            val gen = randomPassword()
            sp.edit().putString(K_PASS, gen).apply()
            return gen
        }
        set(v) = sp.edit().putString(K_PASS, v).apply()

    var anonymous: Boolean
        get() = sp.getBoolean(K_ANON, false)
        set(v) = sp.edit().putBoolean(K_ANON, v).apply()

    var readOnly: Boolean
        get() = sp.getBoolean(K_RO, false)
        set(v) = sp.edit().putBoolean(K_RO, v).apply()

    var rootDir: String
        get() = sp.getString(K_ROOT, null)
            ?: Environment.getExternalStorageDirectory().absolutePath
        set(v) = sp.edit().putString(K_ROOT, v).apply()

    var pasvMin: Int
        get() = sp.getInt(K_PASV_MIN, 50000)
        set(v) = sp.edit().putInt(K_PASV_MIN, v).apply()

    var pasvMax: Int
        get() = sp.getInt(K_PASV_MAX, 50100)
        set(v) = sp.edit().putInt(K_PASV_MAX, v).apply()

    /** Aceita AUTH TLS (FTPS explícito). O canal continua abrindo em texto puro. */
    var tlsEnabled: Boolean
        get() = sp.getBoolean(K_TLS, true)
        set(v) = sp.edit().putBoolean(K_TLS, v).apply()

    /** Recusa login sem TLS. Deixe ligado quando expuser o servidor fora do Wi-Fi de casa. */
    var tlsRequired: Boolean
        get() = sp.getBoolean(K_TLS_REQ, false)
        set(v) = sp.edit().putBoolean(K_TLS_REQ, v).apply()

    var startOnBoot: Boolean
        get() = sp.getBoolean(K_BOOT, false)
        set(v) = sp.edit().putBoolean(K_BOOT, v).apply()

    var keepAwake: Boolean
        get() = sp.getBoolean(K_AWAKE, true)
        set(v) = sp.edit().putBoolean(K_AWAKE, v).apply()

    /** Só escuta em interfaces Wi-Fi/Ethernet. Desligado = escuta também em dados móveis. */
    var wifiOnly: Boolean
        get() = sp.getBoolean(K_WIFI_ONLY, false)
        set(v) = sp.edit().putBoolean(K_WIFI_ONLY, v).apply()

    var idleTimeoutSec: Int
        get() = sp.getInt(K_IDLE, 300)
        set(v) = sp.edit().putInt(K_IDLE, v).apply()

    var maxClients: Int
        get() = sp.getInt(K_MAX, 8)
        set(v) = sp.edit().putInt(K_MAX, v).apply()

    /** Se o celular estiver atrás de NAT, o IP público a anunciar em PASV. Vazio = automático. */
    var externalIp: String
        get() = sp.getString(K_EXT_IP, "") ?: ""
        set(v) = sp.edit().putString(K_EXT_IP, v).apply()

    /** Marcado quando o serviço está no ar, para o BootReceiver saber se deve religar. */
    var wasRunning: Boolean
        get() = sp.getBoolean(K_WAS_RUNNING, false)
        set(v) = sp.edit().putBoolean(K_WAS_RUNNING, v).apply()

    companion object {
        private const val K_PORT = "port"
        private const val K_USER = "user"
        private const val K_PASS = "pass"
        private const val K_ANON = "anonymous"
        private const val K_RO = "read_only"
        private const val K_ROOT = "root_dir"
        private const val K_PASV_MIN = "pasv_min"
        private const val K_PASV_MAX = "pasv_max"
        private const val K_TLS = "tls"
        private const val K_TLS_REQ = "tls_required"
        private const val K_BOOT = "start_on_boot"
        private const val K_AWAKE = "keep_awake"
        private const val K_WIFI_ONLY = "wifi_only"
        private const val K_IDLE = "idle_timeout"
        private const val K_MAX = "max_clients"
        private const val K_EXT_IP = "external_ip"
        private const val K_WAS_RUNNING = "was_running"

        // Sem I/l/0/O para não confundir na hora de digitar no outro aparelho.
        private const val ALPHABET = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

        fun randomPassword(len: Int = 12): String {
            val rnd = SecureRandom()
            return (1..len).map { ALPHABET[rnd.nextInt(ALPHABET.length)] }.joinToString("")
        }
    }
}
