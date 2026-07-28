package com.caduco.ftpserver.ftp

import java.io.File
import java.io.IOException

/**
 * Traduz os caminhos virtuais do FTP (sempre estilo Unix, começando em "/")
 * para arquivos reais dentro de [root], sem deixar ninguém escapar da raiz.
 */
class FtpFs(root: File) {

    /** Raiz canônica. Tudo que o cliente enxerga fica abaixo dela. */
    val root: File = root.canonicalFileOrSelf()

    /**
     * Normaliza [arg] em relação a [cwd] e devolve o caminho virtual resultante.
     * Um ".." na raiz simplesmente para na raiz, como manda o costume do FTP.
     */
    fun resolveVirtual(cwd: String, arg: String): String {
        val base = if (arg.startsWith("/")) "/" else cwd
        val parts = ArrayDeque<String>()
        base.split('/').filter { it.isNotEmpty() }.forEach { parts.addLast(it) }
        for (seg in arg.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(seg)
            }
        }
        return "/" + parts.joinToString("/")
    }

    /**
     * Converte um caminho virtual já normalizado no [File] correspondente.
     * Devolve null se, depois de resolver links simbólicos, o alvo cair fora da raiz.
     */
    fun toFile(virtualPath: String): File? {
        val rel = virtualPath.trimStart('/')
        val f = if (rel.isEmpty()) root else File(root, rel)
        val canon = f.canonicalFileOrSelf()
        return if (isInsideRoot(canon)) canon else null
    }

    private fun isInsideRoot(f: File): Boolean {
        val rootPath = root.path.trimEnd('/')
        val p = f.path
        return p == rootPath || p.startsWith("$rootPath/")
    }

    /** Caminho virtual de um arquivo real (inverso de [toFile]). */
    fun toVirtual(f: File): String {
        val canon = f.canonicalFileOrSelf()
        val rootPath = root.path.trimEnd('/')
        if (canon.path == rootPath) return "/"
        if (!canon.path.startsWith("$rootPath/")) return "/"
        return canon.path.substring(rootPath.length)
    }

    private fun File.canonicalFileOrSelf(): File =
        try { canonicalFile } catch (_: IOException) { absoluteFile }
}
