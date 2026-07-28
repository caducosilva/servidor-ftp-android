package com.caduco.ftpserver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Religa o servidor depois de reiniciar o celular ou atualizar o app. */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return

        val prefs = Prefs(context)
        if (!prefs.startOnBoot) return

        runCatching { FtpService.start(context) }
            .onFailure {
                // Em algumas ROMs o sistema recusa serviços em primeiro plano
                // logo no boot. Nesse caso o usuário abre o app e inicia à mão.
                ServerBus.log("Nao foi possivel iniciar no boot: ${it.message}")
            }
    }
}
