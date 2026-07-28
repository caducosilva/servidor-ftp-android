package com.caduco.ftpserver.ftp

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Formatação das listagens de diretório (LIST, MLSD/MLST) e de horários. */
object Listing {

    private val SIX_MONTHS_MS = 180L * 24 * 60 * 60 * 1000

    private fun utc(pattern: String) = SimpleDateFormat(pattern, Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    /** Timestamp de MDTM/MLSD: YYYYMMDDhhmmss em UTC. */
    fun mdtm(millis: Long): String = utc("yyyyMMddHHmmss").format(Date(millis))

    /** Lê um timestamp de MFMT/MDTM-set de volta para millis, ou null se inválido. */
    fun parseMdtm(text: String): Long? = try {
        val t = text.take(14)
        if (t.length != 14 || !t.all { it.isDigit() }) null
        else utc("yyyyMMddHHmmss").parse(t)?.time
    } catch (_: Exception) {
        null
    }

    /**
     * Uma linha no formato "ls -l" que todo cliente FTP entende.
     * O dono/grupo é fixo: no Android essa informação não é útil nem acessível.
     */
    fun unixLine(f: File, name: String = f.name): String {
        val dir = f.isDirectory
        val perms = buildString {
            append(if (dir) 'd' else '-')
            append(if (f.canRead()) 'r' else '-')
            append(if (f.canWrite()) 'w' else '-')
            append(if (dir) 'x' else '-')
            append("r-")
            append(if (dir) 'x' else '-')
            append("---")
        }
        val size = if (dir) 4096L else f.length()
        val links = if (dir) 2 else 1
        return "%s %3d %-8s %-8s %12d %s %s".format(
            Locale.US, perms, links, "ftp", "ftp", size, dateColumn(f.lastModified()), name
        )
    }

    /** A coluna de data do "ls -l": hora se recente, ano se antigo. */
    private fun dateColumn(millis: Long): String {
        val now = System.currentTimeMillis()
        val recent = millis <= now + SIX_MONTHS_MS && millis >= now - SIX_MONTHS_MS
        val fmt = if (recent) "MMM dd HH:mm" else "MMM dd  yyyy"
        return SimpleDateFormat(fmt, Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }.format(Date(millis))
    }

    /**
     * Uma entrada MLSD/MLST (RFC 3659). Mais confiável que o LIST porque é
     * legível por máquina — clientes modernos preferem esta.
     */
    fun mlsxLine(f: File, name: String, readOnly: Boolean): String {
        val dir = f.isDirectory
        val type = when {
            name == "." -> "cdir"
            name == ".." -> "pdir"
            dir -> "dir"
            else -> "file"
        }
        val perm = buildString {
            if (dir) {
                if (f.canRead()) append("el")
                if (!readOnly && f.canWrite()) append("cmpd")
            } else {
                if (f.canRead()) append("r")
                if (!readOnly && f.canWrite()) append("adfw")
            }
        }
        val sb = StringBuilder()
        sb.append("type=").append(type).append(';')
        if (!dir) sb.append("size=").append(f.length()).append(';')
        sb.append("modify=").append(mdtm(f.lastModified())).append(';')
        sb.append("perm=").append(perm).append(';')
        sb.append(' ').append(name)
        return sb.toString()
    }

    /** Ordena como um gerenciador de arquivos: pastas primeiro, depois nome. */
    fun sorted(files: Array<File>?): List<File> =
        files?.sortedWith(
            compareByDescending<File> { it.isDirectory }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        ) ?: emptyList()
}
