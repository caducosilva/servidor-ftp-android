package com.caduco.ftpserver.ftp

import com.caduco.ftpserver.NetUtils
import com.caduco.ftpserver.tls.TlsProvider
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import javax.net.ssl.SSLSocket

/** Tudo que uma sessão precisa saber da configuração, congelado no start do servidor. */
data class SessionConfig(
    val username: String,
    val password: String,
    val anonymous: Boolean,
    val readOnly: Boolean,
    val rootDir: File,
    val pasvMin: Int,
    val pasvMax: Int,
    val tlsEnabled: Boolean,
    val tlsRequired: Boolean,
    val idleTimeoutSec: Int,
    val externalIp: String,
    val tls: TlsProvider
)

/** Ganchos da sessão para o mundo externo (log, media scanner, contabilidade). */
interface SessionHooks {
    fun log(message: String)
    fun onFileChanged(file: File)
    fun onSessionUpdated()
    fun onSessionClosed(session: FtpSession)
    fun isStopping(): Boolean
}

/**
 * Uma conexão de controle FTP. Roda numa thread própria do começo ao fim.
 *
 * Implementa RFC 959 mais as extensões que os clientes atuais realmente usam:
 * 3659 (MLSD/MLST/SIZE/MDTM/REST), 2428 (EPSV/EPRT), 2640 (UTF-8) e
 * 4217 (AUTH TLS / PBSZ / PROT).
 */
class FtpSession(
    val id: Int,
    private val control: Socket,
    private val cfg: SessionConfig,
    private val hooks: SessionHooks
) : Runnable {

    private val fs = FtpFs(cfg.rootDir)

    private var input: InputStream = control.getInputStream()
    private var output: OutputStream = BufferedOutputStream(control.getOutputStream(), 4096)

    private var cwd = "/"
    private var loggedIn = false
    private var pendingUser: String? = null
    private var binaryType = true
    private var restartOffset = 0L
    private var renameFrom: File? = null

    private var passiveServer: ServerSocket? = null
    private var activeTarget: InetSocketAddress? = null
    private var protectData = false

    @Volatile private var secure = false
    @Volatile private var closed = false
    @Volatile private var activity = "ocioso"
    @Volatile private var currentTransfer: Socket? = null

    val remoteAddress: String
        get() = control.inetAddress?.hostAddress ?: "?"

    fun info(): SessionInfo = SessionInfo(
        id = id,
        remote = remoteAddress,
        user = if (loggedIn) (pendingUser ?: cfg.username) else null,
        secure = secure,
        activity = activity
    )

    // ------------------------------------------------------------------ ciclo

    override fun run() {
        try {
            control.tcpNoDelay = true
            control.keepAlive = true
            control.soTimeout = cfg.idleTimeoutSec * 1000

            reply(220, "Servidor FTP pronto (UTF8)")

            while (!closed && !hooks.isStopping()) {
                val line = try {
                    readCommand() ?: break
                } catch (_: SocketTimeoutException) {
                    reply(421, "Tempo ocioso esgotado, encerrando conexao")
                    break
                }
                if (line.isBlank()) continue

                val space = line.indexOf(' ')
                val verb = (if (space < 0) line else line.substring(0, space)).uppercase()
                val arg = if (space < 0) "" else line.substring(space + 1)

                // Nunca registre a senha em log.
                hooks.log("[$id] <- " + if (verb == "PASS") "PASS ***" else line)

                try {
                    dispatch(verb, arg)
                } catch (e: IOException) {
                    throw e
                } catch (e: Exception) {
                    hooks.log("[$id] erro em $verb: ${e.message}")
                    reply(550, "Falha: ${e.message}")
                }
            }
        } catch (_: IOException) {
            // Cliente sumiu; nada a fazer além de limpar.
        } catch (e: Exception) {
            hooks.log("[$id] sessao abortada: ${e.message}")
        } finally {
            cleanup()
            hooks.onSessionClosed(this)
        }
    }

    /** Derruba a sessão de fora (botão parar / limite de clientes). */
    fun close() {
        closed = true
        runCatching { currentTransfer?.close() }
        runCatching { passiveServer?.close() }
        runCatching { control.close() }
    }

    private fun cleanup() {
        closed = true
        runCatching { output.flush() }
        runCatching { passiveServer?.close() }
        runCatching { currentTransfer?.close() }
        runCatching { control.close() }
    }

    // ------------------------------------------------------------ despachante

    private fun dispatch(verb: String, arg: String) {
        // Comandos permitidos antes do login.
        when (verb) {
            "USER" -> return cmdUser(arg)
            "PASS" -> return cmdPass(arg)
            "QUIT" -> {
                reply(221, "Ate mais")
                closed = true
                return
            }
            "AUTH" -> return cmdAuth(arg)
            "PBSZ" -> return reply(200, "PBSZ=0")
            "PROT" -> return cmdProt(arg)
            "FEAT" -> return cmdFeat()
            "OPTS" -> return cmdOpts(arg)
            "SYST" -> return reply(215, "UNIX Type: L8")
            "NOOP" -> return reply(200, "Ok")
            "HELP" -> return reply(214, "Comandos: USER PASS PWD CWD CDUP LIST MLSD RETR STOR DELE MKD RMD RNFR RNTO SIZE MDTM QUIT")
        }

        if (!loggedIn) {
            reply(530, "Faca login primeiro")
            return
        }

        when (verb) {
            "PWD", "XPWD" -> reply(257, "\"${escapePath(cwd)}\" e o diretorio atual")
            "CWD", "XCWD" -> cmdCwd(arg)
            "CDUP", "XCUP" -> cmdCwd("..")
            "TYPE" -> cmdType(arg)
            "MODE" -> if (arg.uppercase() == "S") reply(200, "Modo S") else reply(504, "Somente modo S")
            "STRU" -> if (arg.uppercase() == "F") reply(200, "Estrutura F") else reply(504, "Somente estrutura F")
            "PASV" -> cmdPasv()
            "EPSV" -> cmdEpsv(arg)
            "PORT" -> cmdPort(arg)
            "EPRT" -> cmdEprt(arg)
            "LIST" -> cmdList(arg, mlsd = false, namesOnly = false)
            "NLST" -> cmdList(arg, mlsd = false, namesOnly = true)
            "MLSD" -> cmdList(arg, mlsd = true, namesOnly = false)
            "MLST" -> cmdMlst(arg)
            "RETR" -> cmdRetr(arg)
            "STOR" -> cmdStor(arg, append = false)
            "APPE" -> cmdStor(arg, append = true)
            "STOU" -> cmdStou(arg)
            "REST" -> cmdRest(arg)
            "DELE" -> cmdDele(arg)
            "MKD", "XMKD" -> cmdMkd(arg)
            "RMD", "XRMD" -> cmdRmd(arg)
            "RNFR" -> cmdRnfr(arg)
            "RNTO" -> cmdRnto(arg)
            "SIZE" -> cmdSize(arg)
            "MDTM" -> cmdMdtm(arg)
            "MFMT" -> cmdMfmt(arg)
            "ABOR" -> cmdAbor()
            "ALLO" -> reply(202, "Nao e necessario")
            "STAT" -> cmdStat(arg)
            "SITE" -> reply(200, "Ok")
            "REIN" -> {
                loggedIn = false; cwd = "/"; reply(220, "Sessao reiniciada")
            }
            else -> reply(502, "Comando nao implementado: $verb")
        }
    }

    // ------------------------------------------------------------ autenticação

    private fun cmdUser(arg: String) {
        if (cfg.tlsRequired && !secure) {
            reply(534, "TLS obrigatorio: envie AUTH TLS antes de autenticar")
            return
        }
        loggedIn = false
        pendingUser = arg
        if (cfg.anonymous && (arg.equals("anonymous", true) || arg.equals("ftp", true))) {
            loggedIn = true
            activity = "conectado"
            hooks.onSessionUpdated()
            reply(230, "Acesso anonimo liberado")
            return
        }
        reply(331, "Senha, por favor")
    }

    private fun cmdPass(arg: String) {
        if (cfg.tlsRequired && !secure) {
            reply(534, "TLS obrigatorio")
            return
        }
        val user = pendingUser
        if (user == null) {
            reply(503, "Envie USER antes")
            return
        }
        val ok = constantTimeEquals(user, cfg.username) && constantTimeEquals(arg, cfg.password)
        if (ok) {
            loggedIn = true
            activity = "conectado"
            hooks.onSessionUpdated()
            hooks.log("[$id] login de $remoteAddress como $user${if (secure) " (TLS)" else ""}")
            reply(230, "Login efetuado")
        } else {
            hooks.log("[$id] senha incorreta para \"$user\" vinda de $remoteAddress")
            // Atrasa a resposta para tornar tentativa em massa inviável.
            Thread.sleep(1500)
            reply(530, "Usuario ou senha invalidos")
        }
    }

    private fun cmdAuth(arg: String) {
        val mech = arg.uppercase()
        if (!cfg.tlsEnabled) {
            reply(534, "TLS desativado nas configuracoes")
            return
        }
        if (mech != "TLS" && mech != "TLS-C" && mech != "SSL") {
            reply(504, "Mecanismo nao suportado")
            return
        }
        if (secure) {
            reply(534, "Canal ja esta protegido")
            return
        }
        reply(234, "Prosseguindo com TLS")
        try {
            val ssl = cfg.tls.socketFactory().createSocket(
                control, remoteAddress, control.port, false
            ) as SSLSocket
            ssl.useClientMode = false
            ssl.enabledProtocols = ssl.supportedProtocols
                .filter { it in cfg.tls.protocols() }
                .ifEmpty { ssl.enabledProtocols.toList() }
                .toTypedArray()
            ssl.startHandshake()
            input = ssl.inputStream
            output = BufferedOutputStream(ssl.outputStream, 4096)
            secure = true
            hooks.onSessionUpdated()
            hooks.log("[$id] canal de controle protegido (${ssl.session.protocol})")
        } catch (e: Exception) {
            hooks.log("[$id] falha no TLS: ${e.message}")
            closed = true
        }
    }

    private fun cmdProt(arg: String) {
        when (arg.uppercase()) {
            "P" -> {
                if (!secure) {
                    reply(503, "Use AUTH TLS antes de PROT P")
                    return
                }
                protectData = true
                reply(200, "Canal de dados protegido")
            }
            "C" -> {
                protectData = false
                reply(200, "Canal de dados em texto puro")
            }
            else -> reply(504, "Somente PROT C ou P")
        }
    }

    private fun cmdFeat() {
        val feats = buildList {
            add("UTF8")
            add("MLST type*;size*;modify*;perm*;")
            add("MLSD")
            add("SIZE")
            add("MDTM")
            add("MFMT")
            add("REST STREAM")
            add("TVFS")
            add("EPSV")
            add("EPRT")
            if (cfg.tlsEnabled) {
                add("AUTH TLS")
                add("PBSZ")
                add("PROT")
            }
        }
        val body = feats.joinToString("\r\n") { " $it" }
        writeRaw("211-Extensoes suportadas:\r\n$body\r\n211 Fim\r\n")
    }

    private fun cmdOpts(arg: String) {
        val parts = arg.trim().split(' ')
        if (parts.getOrNull(0)?.uppercase() == "UTF8") {
            // Já é sempre UTF-8; aceitar ON e OFF evita cliente travado.
            reply(200, "UTF8 sempre ativo")
        } else {
            reply(501, "Opcao desconhecida")
        }
    }

    // -------------------------------------------------------------- navegação

    private fun cmdCwd(arg: String) {
        val virtual = fs.resolveVirtual(cwd, arg)
        val f = fs.toFile(virtual)
        if (f == null || !f.isDirectory) {
            reply(550, "Diretorio inexistente")
            return
        }
        if (!f.canRead()) {
            reply(550, "Sem permissao de leitura")
            return
        }
        cwd = virtual
        reply(250, "Diretorio agora e \"${escapePath(cwd)}\"")
    }

    private fun cmdType(arg: String) {
        when (arg.trim().uppercase().firstOrNull()) {
            'I', 'L' -> {
                binaryType = true; reply(200, "Tipo binario")
            }
            'A' -> {
                // Aceitamos ASCII mas transferimos byte a byte: converter quebras
                // de linha corrompe arquivo, e todo cliente sério usa binário.
                binaryType = false; reply(200, "Tipo ASCII (transferido sem conversao)")
            }
            else -> reply(504, "Tipo nao suportado")
        }
    }

    // --------------------------------------------------------- canal de dados

    private fun cmdPasv() {
        closePassive()
        val server = openPassiveSocket() ?: run {
            reply(425, "Nao foi possivel abrir porta passiva")
            return
        }
        passiveServer = server
        activeTarget = null

        val ip = pasvAdvertisedIp()
        if (ip == null) {
            closePassive()
            reply(425, "Sem endereco IPv4 para anunciar")
            return
        }
        reply(227, "Modo passivo (${NetUtils.pasvTuple(ip, server.localPort)})")
    }

    private fun cmdEpsv(arg: String) {
        val a = arg.trim().uppercase()
        if (a == "ALL") {
            reply(200, "EPSV ALL aceito")
            return
        }
        if (a.isNotEmpty() && a != "1" && a != "2") {
            reply(522, "Somente protocolo de rede 1 (IPv4), use EPSV ou EPSV 1")
            return
        }
        closePassive()
        val server = openPassiveSocket() ?: run {
            reply(425, "Nao foi possivel abrir porta passiva")
            return
        }
        passiveServer = server
        activeTarget = null
        reply(229, "Modo passivo estendido (|||${server.localPort}|)")
    }

    /**
     * Abre a escuta passiva na mesma interface em que o cliente chegou — assim
     * um celular com Wi-Fi e dados móveis ao mesmo tempo responde sempre pelo
     * caminho certo. Varre a faixa configurada e cai para porta efêmera no fim.
     */
    private fun openPassiveSocket(): ServerSocket? {
        val bind = control.localAddress
        val lo = minOf(cfg.pasvMin, cfg.pasvMax).coerceIn(1024, 65535)
        val hi = maxOf(cfg.pasvMin, cfg.pasvMax).coerceIn(lo, 65535)
        // Começa num ponto rotativo da faixa para não brigar por porta quando
        // várias transferências abrem ao mesmo tempo.
        val span = hi - lo + 1
        val start = lo + ((System.nanoTime().toInt() and Int.MAX_VALUE) % span)

        for (i in 0 until span) {
            val port = lo + ((start - lo + i) % span)
            try {
                return ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(bind, port), 1)
                    soTimeout = PASSIVE_ACCEPT_TIMEOUT_MS
                }
            } catch (_: IOException) {
                continue
            }
        }
        return try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(bind, 0), 1)
                soTimeout = PASSIVE_ACCEPT_TIMEOUT_MS
            }
        } catch (_: IOException) {
            null
        }
    }

    private fun pasvAdvertisedIp(): InetAddress? {
        if (cfg.externalIp.isNotBlank()) {
            runCatching { return InetAddress.getByName(cfg.externalIp) }
        }
        val local = control.localAddress
        if (local is Inet4Address && !local.isAnyLocalAddress) return local
        return NetUtils.localAddresses().firstOrNull()?.let {
            runCatching { InetAddress.getByName(it.ip) }.getOrNull()
        }
    }

    private fun cmdPort(arg: String) {
        val p = arg.trim().split(',')
        if (p.size != 6) {
            reply(501, "Formato invalido")
            return
        }
        val nums = p.map { it.trim().toIntOrNull() ?: -1 }
        if (nums.any { it < 0 || it > 255 }) {
            reply(501, "Formato invalido")
            return
        }
        closePassive()
        val host = "${nums[0]}.${nums[1]}.${nums[2]}.${nums[3]}"
        activeTarget = InetSocketAddress(host, (nums[4] shl 8) or nums[5])
        reply(200, "Modo ativo configurado")
    }

    private fun cmdEprt(arg: String) {
        val sep = arg.firstOrNull() ?: run {
            reply(501, "Formato invalido"); return
        }
        val parts = arg.split(sep)
        // <sep>proto<sep>endereco<sep>porta<sep>  →  ["", proto, addr, port, ""]
        if (parts.size < 4) {
            reply(501, "Formato invalido")
            return
        }
        val proto = parts[1]
        if (proto != "1" && proto != "2") {
            reply(522, "Protocolos suportados: (1,2)")
            return
        }
        val port = parts[3].toIntOrNull() ?: run {
            reply(501, "Porta invalida"); return
        }
        closePassive()
        activeTarget = InetSocketAddress(parts[2], port)
        reply(200, "Modo ativo estendido configurado")
    }

    /**
     * Estabelece a conexão de dados, ainda em texto puro.
     *
     * O handshake TLS fica para [secureData], que só pode rodar depois do 150:
     * o cliente espera a resposta do comando antes de mandar o ClientHello, e
     * inverter essa ordem trava os dois lados esperando um pelo outro.
     */
    private fun openDataConnection(): Socket? {
        val raw: Socket = try {
            val srv = passiveServer
            if (srv != null) {
                srv.accept()
            } else {
                val target = activeTarget ?: run {
                    reply(425, "Use PASV ou PORT antes")
                    return null
                }
                Socket().apply {
                    soTimeout = DATA_TIMEOUT_MS
                    connect(target, CONNECT_TIMEOUT_MS)
                }
            }
        } catch (_: SocketTimeoutException) {
            reply(425, "O cliente nao abriu a conexao de dados a tempo")
            return null
        } catch (e: IOException) {
            reply(425, "Falha ao abrir conexao de dados: ${e.message}")
            return null
        } finally {
            // Uma escuta passiva serve a uma transferência só.
            closePassive()
        }

        raw.soTimeout = DATA_TIMEOUT_MS
        raw.tcpNoDelay = true
        return raw
    }

    /**
     * Envolve a conexão de dados em TLS quando PROT P está ativo. Chame sempre
     * *depois* de enviar o 150. Em caso de falha já responde 425 e devolve null.
     */
    private fun secureData(raw: Socket): Socket? {
        if (!protectData) return raw
        return try {
            (cfg.tls.socketFactory().createSocket(
                raw, raw.inetAddress.hostAddress, raw.port, true
            ) as SSLSocket).apply {
                useClientMode = false
                enabledProtocols = supportedProtocols
                    .filter { it in cfg.tls.protocols() }
                    .ifEmpty { enabledProtocols.toList() }
                    .toTypedArray()
                startHandshake()
            }
        } catch (e: Exception) {
            runCatching { raw.close() }
            reply(425, "Falha no TLS do canal de dados: ${e.message}")
            null
        }
    }

    private fun closePassive() {
        passiveServer?.let { runCatching { it.close() } }
        passiveServer = null
    }

    // -------------------------------------------------------------- listagens

    private fun cmdList(arg: String, mlsd: Boolean, namesOnly: Boolean) {
        val target = stripListFlags(arg)
        val virtual = fs.resolveVirtual(cwd, target)
        val f = fs.toFile(virtual)
        if (f == null || !f.exists()) {
            reply(550, "Caminho inexistente")
            return
        }

        val text = StringBuilder()
        if (f.isDirectory) {
            if (mlsd) {
                for (child in Listing.sorted(f.listFiles())) {
                    text.append(Listing.mlsxLine(child, child.name, cfg.readOnly)).append("\r\n")
                }
            } else {
                for (child in Listing.sorted(f.listFiles())) {
                    text.append(
                        if (namesOnly) child.name else Listing.unixLine(child)
                    ).append("\r\n")
                }
            }
        } else {
            text.append(
                when {
                    mlsd -> Listing.mlsxLine(f, f.name, cfg.readOnly)
                    namesOnly -> f.name
                    else -> Listing.unixLine(f)
                }
            ).append("\r\n")
        }

        val raw = openDataConnection() ?: return
        reply(150, "Enviando listagem")
        val data = secureData(raw) ?: return
        try {
            data.getOutputStream().use { out ->
                out.write(text.toString().toByteArray(StandardCharsets.UTF_8))
                out.flush()
            }
            reply(226, "Listagem concluida")
        } catch (e: IOException) {
            reply(426, "Conexao de dados interrompida")
        } finally {
            runCatching { data.close() }
        }
    }

    /** Remove as flags estilo "ls" que muitos clientes mandam junto do LIST. */
    private fun stripListFlags(arg: String): String {
        val tokens = arg.trim().split(' ').filter { it.isNotEmpty() }
        val path = tokens.filterNot { it.startsWith("-") }
        return path.joinToString(" ")
    }

    private fun cmdMlst(arg: String) {
        val virtual = fs.resolveVirtual(cwd, arg)
        val f = fs.toFile(virtual)
        if (f == null || !f.exists()) {
            reply(550, "Caminho inexistente")
            return
        }
        val line = Listing.mlsxLine(f, virtual, cfg.readOnly)
        writeRaw("250-Detalhes:\r\n $line\r\n250 Fim\r\n")
    }

    // ------------------------------------------------------------ transferência

    private fun cmdRest(arg: String) {
        val n = arg.trim().toLongOrNull()
        if (n == null || n < 0) {
            reply(501, "Deslocamento invalido")
            return
        }
        restartOffset = n
        reply(350, "Reiniciando em $n; envie RETR ou STOR")
    }

    private fun cmdRetr(arg: String) {
        val virtual = fs.resolveVirtual(cwd, arg)
        val f = fs.toFile(virtual)
        if (f == null || !f.isFile) {
            reply(550, "Arquivo inexistente")
            return
        }
        if (!f.canRead()) {
            reply(550, "Sem permissao de leitura")
            return
        }
        val offset = restartOffset.also { restartOffset = 0 }
        if (offset > f.length()) {
            reply(554, "Deslocamento maior que o arquivo")
            return
        }

        val raw = openDataConnection() ?: return
        activity = "enviando ${f.name}"
        hooks.onSessionUpdated()
        reply(150, "Enviando ${f.name} (${f.length()} bytes)")
        val data = secureData(raw) ?: run {
            activity = "conectado"; hooks.onSessionUpdated(); return
        }
        currentTransfer = data

        var sent = 0L
        try {
            RandomAccessFile(f, "r").use { raf ->
                if (offset > 0) raf.seek(offset)
                val out = data.getOutputStream()
                val buf = ByteArray(BUFFER)
                while (!closed && !hooks.isStopping()) {
                    val n = raf.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    sent += n
                }
                out.flush()
            }
            runCatching { data.close() }
            reply(226, "Transferencia concluida ($sent bytes)")
        } catch (e: IOException) {
            runCatching { data.close() }
            reply(426, "Transferencia interrompida apos $sent bytes")
        } finally {
            currentTransfer = null
            activity = "conectado"
            hooks.onSessionUpdated()
        }
    }

    private fun cmdStor(arg: String, append: Boolean) {
        if (denyWrite()) return
        val virtual = fs.resolveVirtual(cwd, arg)
        val f = fs.toFile(virtual)
        if (f == null) {
            reply(550, "Caminho invalido")
            return
        }
        if (f.isDirectory) {
            reply(550, "Ja existe uma pasta com esse nome")
            return
        }
        val parent = f.parentFile
        if (parent == null || !parent.isDirectory) {
            reply(550, "Pasta de destino inexistente")
            return
        }
        receiveInto(f, append = append, offset = restartOffset.also { restartOffset = 0 })
    }

    private fun cmdStou(arg: String) {
        if (denyWrite()) return
        val base = if (arg.isBlank()) "arquivo" else arg
        val virtual = fs.resolveVirtual(cwd, base)
        var f = fs.toFile(virtual) ?: run {
            reply(550, "Caminho invalido"); return
        }
        var i = 1
        val stem = f.nameWithoutExtension
        val ext = f.extension.let { if (it.isEmpty()) "" else ".$it" }
        while (f.exists()) {
            f = File(f.parentFile, "$stem.$i$ext")
            i++
        }
        reply(150, "FILE: ${fs.toVirtual(f)}")
        receiveInto(f, append = false, offset = 0, alreadyAnnounced = true)
    }

    private fun receiveInto(f: File, append: Boolean, offset: Long, alreadyAnnounced: Boolean = false) {
        val raw = openDataConnection() ?: return
        activity = "recebendo ${f.name}"
        hooks.onSessionUpdated()
        if (!alreadyAnnounced) reply(150, "Recebendo ${f.name}")
        val data = secureData(raw) ?: run {
            activity = "conectado"; hooks.onSessionUpdated(); return
        }
        currentTransfer = data

        var received = 0L
        var ok = false
        try {
            RandomAccessFile(f, "rw").use { raf ->
                when {
                    append -> raf.seek(raf.length())
                    offset > 0 -> raf.seek(minOf(offset, raf.length()))
                    else -> raf.setLength(0)
                }
                val inp = data.getInputStream()
                val buf = ByteArray(BUFFER)
                while (!closed && !hooks.isStopping()) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        raf.write(buf, 0, n)
                        received += n
                    }
                }
                // Garante que os dados saíram do cache antes de confirmar 226.
                runCatching { raf.fd.sync() }
            }
            ok = true
            runCatching { data.close() }
            reply(226, "Transferencia concluida ($received bytes)")
        } catch (e: IOException) {
            runCatching { data.close() }
            reply(426, "Transferencia interrompida apos $received bytes")
        } finally {
            currentTransfer = null
            activity = "conectado"
            hooks.onSessionUpdated()
            if (ok) hooks.onFileChanged(f)
        }
    }

    private fun cmdAbor() {
        val t = currentTransfer
        if (t != null) {
            runCatching { t.close() }
            reply(226, "Transferencia abortada")
        } else {
            reply(226, "Nada em andamento")
        }
        closePassive()
    }

    // ------------------------------------------------------ criação / remoção

    private fun cmdMkd(arg: String) {
        if (denyWrite()) return
        val virtual = fs.resolveVirtual(cwd, arg)
        val f = fs.toFile(virtual)
        if (f == null) {
            reply(550, "Caminho invalido")
            return
        }
        if (f.exists()) {
            reply(550, "Ja existe")
            return
        }
        if (f.mkdirs()) {
            hooks.onFileChanged(f)
            reply(257, "\"${escapePath(virtual)}\" criado")
        } else {
            reply(550, "Nao foi possivel criar a pasta")
        }
    }

    private fun cmdRmd(arg: String) {
        if (denyWrite()) return
        val virtual = fs.resolveVirtual(cwd, arg)
        val f = fs.toFile(virtual)
        if (f == null || !f.isDirectory) {
            reply(550, "Pasta inexistente")
            return
        }
        if (f == fs.root) {
            reply(550, "Nao e possivel remover a raiz")
            return
        }
        // FTP não tem "remover recursivo", mas todo gerenciador de arquivos
        // espera que apagar uma pasta cheia funcione. Fazemos recursivo.
        if (deleteRecursively(f)) {
            hooks.onFileChanged(f)
            reply(250, "Pasta removida")
        } else {
            reply(550, "Nao foi possivel remover a pasta")
        }
    }

    private fun deleteRecursively(f: File): Boolean {
        if (f.isDirectory) {
            f.listFiles()?.forEach { if (!deleteRecursively(it)) return false }
        }
        return f.delete()
    }

    private fun cmdDele(arg: String) {
        if (denyWrite()) return
        val virtual = fs.resolveVirtual(cwd, arg)
        val f = fs.toFile(virtual)
        if (f == null || !f.isFile) {
            reply(550, "Arquivo inexistente")
            return
        }
        if (f.delete()) {
            hooks.onFileChanged(f)
            reply(250, "Arquivo removido")
        } else {
            reply(550, "Nao foi possivel remover")
        }
    }

    private fun cmdRnfr(arg: String) {
        if (denyWrite()) return
        val virtual = fs.resolveVirtual(cwd, arg)
        val f = fs.toFile(virtual)
        if (f == null || !f.exists()) {
            reply(550, "Caminho inexistente")
            return
        }
        renameFrom = f
        reply(350, "Pronto, envie RNTO")
    }

    private fun cmdRnto(arg: String) {
        if (denyWrite()) return
        val from = renameFrom
        renameFrom = null
        if (from == null) {
            reply(503, "Envie RNFR antes")
            return
        }
        val virtual = fs.resolveVirtual(cwd, arg)
        val to = fs.toFile(virtual)
        if (to == null) {
            reply(550, "Destino invalido")
            return
        }
        if (to.exists()) {
            reply(550, "Destino ja existe")
            return
        }
        to.parentFile?.mkdirs()
        if (from.renameTo(to)) {
            hooks.onFileChanged(from)
            hooks.onFileChanged(to)
            reply(250, "Renomeado")
        } else {
            reply(550, "Nao foi possivel renomear (destino em outro volume?)")
        }
    }

    // ------------------------------------------------------------- metadados

    private fun cmdSize(arg: String) {
        val f = fs.toFile(fs.resolveVirtual(cwd, arg))
        if (f == null || !f.isFile) {
            reply(550, "Arquivo inexistente")
            return
        }
        reply(213, f.length().toString())
    }

    private fun cmdMdtm(arg: String) {
        val f = fs.toFile(fs.resolveVirtual(cwd, arg))
        if (f == null || !f.exists()) {
            reply(550, "Caminho inexistente")
            return
        }
        reply(213, Listing.mdtm(f.lastModified()))
    }

    /** MFMT: o cliente ajusta a data do arquivo depois de enviar. */
    private fun cmdMfmt(arg: String) {
        if (denyWrite()) return
        val space = arg.indexOf(' ')
        if (space < 0) {
            reply(501, "Uso: MFMT AAAAMMDDhhmmss caminho")
            return
        }
        val millis = Listing.parseMdtm(arg.substring(0, space)) ?: run {
            reply(501, "Data invalida"); return
        }
        val f = fs.toFile(fs.resolveVirtual(cwd, arg.substring(space + 1)))
        if (f == null || !f.exists()) {
            reply(550, "Caminho inexistente")
            return
        }
        f.setLastModified(millis)
        reply(213, "Modify=${Listing.mdtm(f.lastModified())}; ${f.name}")
    }

    private fun cmdStat(arg: String) {
        if (arg.isBlank()) {
            writeRaw(
                "211-Status da sessao\r\n" +
                    " Conectado de $remoteAddress\r\n" +
                    " Usuario: ${if (loggedIn) (pendingUser ?: "-") else "nao autenticado"}\r\n" +
                    " TLS: ${if (secure) "sim" else "nao"}\r\n" +
                    " Tipo: ${if (binaryType) "BINARY" else "ASCII"}\r\n" +
                    " Diretorio: ${escapePath(cwd)}\r\n" +
                    "211 Fim\r\n"
            )
        } else {
            cmdList(arg, mlsd = false, namesOnly = false)
        }
    }

    private fun denyWrite(): Boolean {
        if (cfg.readOnly) {
            reply(550, "Servidor em modo somente leitura")
            return true
        }
        return false
    }

    // --------------------------------------------------------------- protocolo

    /**
     * Lê uma linha de comando. Descarta sequências TELNET (IAC) que os clientes
     * enviam junto do ABOR e que, sem tratamento, viram comando corrompido.
     */
    private fun readCommand(): String? {
        val buf = ByteArray(MAX_COMMAND)
        var len = 0
        while (true) {
            val b = input.read()
            if (b < 0) return if (len == 0) null else decode(buf, len)
            when {
                b == 0xFF -> {
                    // IAC: consome o byte de comando (e o de opção, se houver).
                    val cmd = input.read()
                    if (cmd == 0xFB || cmd == 0xFC || cmd == 0xFD || cmd == 0xFE) input.read()
                }
                b == '\n'.code -> return decode(buf, len)
                b == '\r'.code -> Unit
                len < MAX_COMMAND -> buf[len++] = b.toByte()
                else -> Unit // linha absurda: trunca em vez de estourar memória
            }
        }
    }

    private fun decode(buf: ByteArray, len: Int) =
        String(buf, 0, len, StandardCharsets.UTF_8).trim()

    private fun reply(code: Int, text: String) {
        writeRaw("$code $text\r\n")
        hooks.log("[$id] -> $code $text")
    }

    private fun writeRaw(s: String) {
        output.write(s.toByteArray(StandardCharsets.UTF_8))
        output.flush()
    }

    /** Aspas dentro de um caminho são duplicadas na resposta 257 (RFC 959). */
    private fun escapePath(p: String) = p.replace("\"", "\"\"")

    /** Comparação sem atalho: o tempo não revela quantos caracteres bateram. */
    private fun constantTimeEquals(a: String, b: String): Boolean {
        val x = a.toByteArray(StandardCharsets.UTF_8)
        val y = b.toByteArray(StandardCharsets.UTF_8)
        var diff = x.size xor y.size
        val n = maxOf(x.size, y.size)
        for (i in 0 until n) {
            val xi = if (i < x.size) x[i].toInt() else 0
            val yi = if (i < y.size) y[i].toInt() else 0
            diff = diff or (xi xor yi)
        }
        return diff == 0
    }

    companion object {
        private const val BUFFER = 64 * 1024
        private const val MAX_COMMAND = 8192
        private const val PASSIVE_ACCEPT_TIMEOUT_MS = 30_000
        private const val DATA_TIMEOUT_MS = 120_000
        private const val CONNECT_TIMEOUT_MS = 15_000
    }
}

/** Instantâneo de uma sessão para exibir na tela. */
data class SessionInfo(
    val id: Int,
    val remote: String,
    val user: String?,
    val secure: Boolean,
    val activity: String
)
