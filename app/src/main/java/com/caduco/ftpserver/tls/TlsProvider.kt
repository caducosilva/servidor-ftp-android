package com.caduco.ftpserver.tls

import android.content.Context
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocketFactory
import javax.net.ssl.SSLSocketFactory

/**
 * Guarda a identidade TLS do servidor num PKCS#12 dentro do armazenamento
 * privado do app. É gerada uma única vez, então a impressão digital do
 * certificado não muda e você consegue confiar nela no cliente.
 */
class TlsProvider(context: Context) {

    private val appContext = context.applicationContext
    private val storeFile = File(appContext.filesDir, "ftps.p12")
    private val storePassword = "servidor-ftp".toCharArray()

    @Volatile
    private var sslContext: SSLContext? = null

    @Volatile
    private var certificate: X509Certificate? = null

    /** Protocolos e cifras aceitos: TLS 1.2+ apenas. */
    private val enabledProtocols = arrayOf("TLSv1.3", "TLSv1.2")

    @Synchronized
    private fun context(): SSLContext {
        sslContext?.let { return it }

        val ks = KeyStore.getInstance("PKCS12")
        if (storeFile.exists()) {
            try {
                storeFile.inputStream().use { ks.load(it, storePassword) }
            } catch (_: Exception) {
                storeFile.delete()
                ks.load(null, null)
            }
        } else {
            ks.load(null, null)
        }

        if (!ks.containsAlias(ALIAS)) {
            val gen = SelfSignedCert.generate()
            ks.setKeyEntry(ALIAS, gen.keyPair.private, storePassword, arrayOf(gen.certificate))
            storeFile.outputStream().use { ks.store(it, storePassword) }
        }

        certificate = ks.getCertificate(ALIAS) as? X509Certificate

        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, storePassword)

        val ctx = SSLContext.getInstance("TLS")
        ctx.init(kmf.keyManagers, null, null)
        sslContext = ctx
        return ctx
    }

    fun socketFactory(): SSLSocketFactory = context().socketFactory

    @Suppress("unused")
    fun serverSocketFactory(): SSLServerSocketFactory = context().serverSocketFactory

    fun protocols(): Array<String> = enabledProtocols

    /** SHA-256 do certificado, em hexa com dois-pontos — para conferir no cliente. */
    fun fingerprint(): String? {
        val cert = certificate ?: run { runCatching { context() }; certificate } ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        return digest.joinToString(":") { "%02X".format(it) }
    }

    /** Força a criação da identidade agora, para o erro (se houver) aparecer cedo. */
    fun warmUp() {
        context()
    }

    companion object {
        private const val ALIAS = "ftps"
    }
}
