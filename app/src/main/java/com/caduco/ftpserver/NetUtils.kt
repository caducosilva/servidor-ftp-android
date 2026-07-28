package com.caduco.ftpserver

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/** Um endereço utilizável para se conectar ao servidor. */
data class LocalAddress(
    val ip: String,
    val ifaceName: String,
    val kind: Kind
) {
    enum class Kind { WIFI, MOBILE, USB, VPN, OTHER }

    val label: String
        get() = when (kind) {
            Kind.WIFI -> "Wi-Fi"
            Kind.MOBILE -> "Dados móveis"
            Kind.USB -> "USB / tethering"
            Kind.VPN -> "VPN"
            Kind.OTHER -> ifaceName
        }
}

object NetUtils {

    /**
     * Lista os IPv4 de todas as interfaces ativas, na ordem em que fazem sentido
     * para o usuário: Wi-Fi primeiro, depois USB/VPN, e dados móveis por último.
     */
    fun localAddresses(): List<LocalAddress> {
        val out = mutableListOf<LocalAddress>()
        val ifaces = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        for (iface in ifaces) {
            val up = try { iface.isUp && !iface.isLoopback } catch (_: Exception) { false }
            if (!up) continue
            val kind = classify(iface.name)
            for (addr in iface.inetAddresses) {
                if (addr !is Inet4Address) continue
                if (addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                out += LocalAddress(addr.hostAddress ?: continue, iface.name, kind)
            }
        }
        val order = listOf(
            LocalAddress.Kind.WIFI,
            LocalAddress.Kind.USB,
            LocalAddress.Kind.VPN,
            LocalAddress.Kind.OTHER,
            LocalAddress.Kind.MOBILE
        )
        return out.sortedBy { order.indexOf(it.kind) }
    }

    private fun classify(name: String): LocalAddress.Kind {
        val n = name.lowercase()
        return when {
            n.startsWith("wlan") || n.startsWith("eth") || n.startsWith("ap") ->
                LocalAddress.Kind.WIFI
            n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("pdp") ||
                n.startsWith("clat") || n.startsWith("v4-rmnet") -> LocalAddress.Kind.MOBILE
            n.startsWith("rndis") || n.startsWith("usb") || n.startsWith("ncm") ->
                LocalAddress.Kind.USB
            n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("tap") ->
                LocalAddress.Kind.VPN
            else -> LocalAddress.Kind.OTHER
        }
    }

    /** IPv4 de uma interface Wi-Fi/Ethernet, se houver. */
    fun wifiAddress(): LocalAddress? =
        localAddresses().firstOrNull { it.kind == LocalAddress.Kind.WIFI }

    /**
     * Endereços que fazem sentido anunciar dado o modo escolhido. Com [wifiOnly]
     * ligado, dados móveis somem da lista.
     */
    fun visibleAddresses(wifiOnly: Boolean): List<LocalAddress> =
        localAddresses().filter { !wifiOnly || it.kind != LocalAddress.Kind.MOBILE }

    /** Formato exigido pela resposta 227 do PASV: h1,h2,h3,h4,p1,p2. */
    fun pasvTuple(addr: InetAddress, port: Int): String {
        val b = addr.address
        return "%d,%d,%d,%d,%d,%d".format(
            b[0].toInt() and 0xFF, b[1].toInt() and 0xFF,
            b[2].toInt() and 0xFF, b[3].toInt() and 0xFF,
            (port shr 8) and 0xFF, port and 0xFF
        )
    }
}
