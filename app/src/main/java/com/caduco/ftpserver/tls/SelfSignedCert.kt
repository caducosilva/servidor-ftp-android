package com.caduco.ftpserver.tls

import java.io.ByteArrayInputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Gera um certificado X.509 autoassinado escrevendo o DER na mão.
 *
 * O Android não expõe uma API pública para isso e as alternativas prontas
 * (BouncyCastle) trariam alguns megabytes só para emitir um certificado. São
 * ~150 linhas de ASN.1 contra uma dependência inteira — vale a pena.
 */
object SelfSignedCert {

    private const val SEQUENCE = 0x30
    private const val SET = 0x31
    private const val INTEGER = 0x02
    private const val BIT_STRING = 0x03
    private const val OCTET_STRING = 0x04
    private const val NULL = 0x05
    private const val BOOLEAN = 0x01
    private const val UTF8_STRING = 0x0C
    private const val UTC_TIME = 0x17
    private const val CTX_0 = 0xA0
    private const val CTX_3 = 0xA3
    private const val SAN_DNS = 0x82

    // OIDs já em DER, prontos para concatenar.
    private val OID_SHA256_RSA = bytes(0x06, 0x09, 0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x0B)
    private val OID_CN = bytes(0x06, 0x03, 0x55, 0x04, 0x03)
    private val OID_O = bytes(0x06, 0x03, 0x55, 0x04, 0x0A)
    private val OID_KEY_USAGE = bytes(0x06, 0x03, 0x55, 0x1D, 0x0F)
    private val OID_EXT_KEY_USAGE = bytes(0x06, 0x03, 0x55, 0x1D, 0x25)
    private val OID_SAN = bytes(0x06, 0x03, 0x55, 0x1D, 0x11)
    private val OID_SERVER_AUTH = bytes(0x06, 0x08, 0x2B, 0x06, 0x01, 0x05, 0x05, 0x07, 0x03, 0x01)

    data class Result(val keyPair: KeyPair, val certificate: X509Certificate)

    /** Cria par de chaves RSA-2048 e o certificado correspondente, válido por [years] anos. */
    fun generate(commonName: String = "Servidor FTP", years: Int = 20): Result {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = now - 24L * 60 * 60 * 1000            // 1 dia de folga p/ relógio torto
        val notAfter = now + years * 365L * 24 * 60 * 60 * 1000

        val serial = ByteArray(16).also { SecureRandom().nextBytes(it) }
        serial[0] = (serial[0].toInt() and 0x7F).toByte()      // serial precisa ser positivo

        val name = tlv(
            SEQUENCE,
            tlv(SET, tlv(SEQUENCE, OID_CN, tlv(UTF8_STRING, commonName.toByteArray()))),
            tlv(SET, tlv(SEQUENCE, OID_O, tlv(UTF8_STRING, "Servidor FTP".toByteArray())))
        )

        val algId = tlv(SEQUENCE, OID_SHA256_RSA, tlv(NULL))

        val validity = tlv(
            SEQUENCE,
            tlv(UTC_TIME, utcTime(notBefore).toByteArray()),
            tlv(UTC_TIME, utcTime(notAfter).toByteArray())
        )

        // getEncoded() de uma chave pública já vem como SubjectPublicKeyInfo DER.
        val spki = kp.public.encoded

        val tbs = tlv(
            SEQUENCE,
            tlv(CTX_0, tlv(INTEGER, byteArrayOf(2))),         // versão v3
            tlv(INTEGER, positive(serial)),
            algId,
            name,                                             // emissor == sujeito
            validity,
            name,
            spki,
            tlv(CTX_3, extensions())
        )

        val sig = Signature.getInstance("SHA256withRSA").run {
            initSign(kp.private)
            update(tbs)
            sign()
        }

        val der = tlv(SEQUENCE, tbs, algId, tlv(BIT_STRING, byteArrayOf(0) + sig))
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(der)) as X509Certificate
        return Result(kp, cert)
    }

    private fun extensions(): ByteArray {
        // keyUsage crítico: digitalSignature + keyEncipherment (bits 0 e 2).
        val keyUsage = ext(
            OID_KEY_USAGE, critical = true,
            value = tlv(BIT_STRING, byteArrayOf(5, 0xA0.toByte()))
        )
        val extKeyUsage = ext(
            OID_EXT_KEY_USAGE, critical = false,
            value = tlv(SEQUENCE, OID_SERVER_AUTH)
        )
        // O IP muda a cada rede, então o SAN traz só nomes fixos. Clientes FTPS
        // com certificado autoassinado validam por impressão digital, não por nome.
        val san = ext(
            OID_SAN, critical = false,
            value = tlv(
                SEQUENCE,
                tlv(SAN_DNS, "localhost".toByteArray()),
                tlv(SAN_DNS, "servidor-ftp.local".toByteArray())
            )
        )
        return tlv(SEQUENCE, keyUsage, extKeyUsage, san)
    }

    private fun ext(oid: ByteArray, critical: Boolean, value: ByteArray): ByteArray =
        if (critical)
            tlv(SEQUENCE, oid, tlv(BOOLEAN, byteArrayOf(0xFF.toByte())), tlv(OCTET_STRING, value))
        else
            tlv(SEQUENCE, oid, tlv(OCTET_STRING, value))

    // --- primitivas ASN.1/DER ---

    private fun tlv(tag: Int, vararg parts: ByteArray): ByteArray {
        var body = ByteArray(0)
        for (p in parts) body += p
        return byteArrayOf(tag.toByte()) + derLength(body.size) + body
    }

    private fun derLength(n: Int): ByteArray {
        if (n < 0x80) return byteArrayOf(n.toByte())
        var v = n
        val out = ArrayDeque<Byte>()
        while (v > 0) {
            out.addFirst((v and 0xFF).toByte())
            v = v ushr 8
        }
        return byteArrayOf((0x80 or out.size).toByte()) + out.toByteArray()
    }

    /** INTEGER em DER não pode ter o bit alto ligado sem um 0x00 na frente. */
    private fun positive(b: ByteArray): ByteArray =
        if (b.isNotEmpty() && (b[0].toInt() and 0x80) != 0) byteArrayOf(0) + b else b

    private fun utcTime(millis: Long): String =
        SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(millis))

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
}
