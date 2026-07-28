package com.caduco.ftpserver

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.caduco.ftpserver.databinding.ActivityMainBinding
import com.caduco.ftpserver.databinding.ItemAddressBinding
import com.caduco.ftpserver.ftp.ServerState
import com.caduco.ftpserver.tls.TlsProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import java.io.File

class MainActivity : AppCompatActivity(), ServerBus.Observer {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: Prefs

    /** Ligado enquanto preenchemos os campos, para não gravar o que acabamos de ler. */
    private var loading = false

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { render() }

    private val storagePermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { render() }

    private val settingsReturn = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = Prefs(this)

        wireInputs()
        wireButtons()
        askNotificationPermission()
    }

    override fun onStart() {
        super.onStart()
        ServerBus.addObserver(this)
        loadSettings()
        render()
    }

    override fun onStop() {
        ServerBus.removeObserver(this)
        super.onStop()
    }

    override fun onServerChanged() = render()

    // ------------------------------------------------------------- ligações

    private fun wireButtons() = with(binding) {
        toggleButton.setOnClickListener {
            if (ServerBus.running) {
                FtpService.stop(this@MainActivity)
            } else {
                if (!saveSettings()) return@setOnClickListener
                FtpService.start(this@MainActivity)
            }
        }

        permissionButton.setOnClickListener { requestStorageAccess() }

        rootButton.setOnClickListener { chooseRoot() }

        generatePasswordButton.setOnClickListener {
            val novo = Prefs.randomPassword()
            passwordInput.setText(novo)
            prefs.password = novo
        }

        copyCredentialsButton.setOnClickListener {
            val addr = NetUtils.visibleAddresses(prefs.wifiOnly).firstOrNull()
            val text = buildString {
                if (addr != null) append("ftp://${addr.ip}:${prefs.port}\n")
                append("${getString(R.string.label_user)}: ${prefs.username}\n")
                append("${getString(R.string.label_password)}: ${prefs.password}")
            }
            copy(text)
        }

        batteryButton.setOnClickListener { requestIgnoreBatteryOptimizations() }

        mobileHintButton.setOnClickListener {
            MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle(R.string.hint_mobile_title)
                .setMessage(R.string.hint_mobile_body)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }

        clearLogButton.setOnClickListener { ServerBus.clearLog() }
    }

    private fun wireInputs() = with(binding) {
        userInput.onChange { if (it.isNotBlank()) prefs.username = it.trim() }
        passwordInput.onChange { if (it.isNotEmpty()) prefs.password = it }
        externalIpInput.onChange { prefs.externalIp = it.trim() }
        portInput.onChange { it.trim().toIntOrNull()?.takeIf { p -> p in 1024..65535 }?.let { p -> prefs.port = p } }
        pasvInput.onChange { parsePasv(it)?.let { (a, b) -> prefs.pasvMin = a; prefs.pasvMax = b } }

        switchTls.setOnCheckedChangeListener { _, v ->
            if (loading) return@setOnCheckedChangeListener
            prefs.tlsEnabled = v
            if (!v) {
                switchTlsRequired.isChecked = false
                prefs.tlsRequired = false
            }
            render()
        }
        switchTlsRequired.setOnCheckedChangeListener { _, v ->
            if (loading) return@setOnCheckedChangeListener
            prefs.tlsRequired = v
            if (v && !switchTls.isChecked) {
                switchTls.isChecked = true
                prefs.tlsEnabled = true
            }
        }
        switchReadOnly.setOnCheckedChangeListener { _, v -> if (!loading) prefs.readOnly = v }
        switchAnonymous.setOnCheckedChangeListener { _, v -> if (!loading) prefs.anonymous = v }
        switchWifiOnly.setOnCheckedChangeListener { _, v -> if (!loading) { prefs.wifiOnly = v; render() } }
        switchAwake.setOnCheckedChangeListener { _, v -> if (!loading) prefs.keepAwake = v }
        switchBoot.setOnCheckedChangeListener { _, v -> if (!loading) prefs.startOnBoot = v }
    }

    private fun loadSettings() {
        loading = true
        with(binding) {
            userInput.setText(prefs.username)
            passwordInput.setText(prefs.password)
            portInput.setText(prefs.port.toString())
            pasvInput.setText("${prefs.pasvMin}-${prefs.pasvMax}")
            externalIpInput.setText(prefs.externalIp)
            rootText.text = prefs.rootDir
            switchTls.isChecked = prefs.tlsEnabled
            switchTlsRequired.isChecked = prefs.tlsRequired
            switchReadOnly.isChecked = prefs.readOnly
            switchAnonymous.isChecked = prefs.anonymous
            switchWifiOnly.isChecked = prefs.wifiOnly
            switchAwake.isChecked = prefs.keepAwake
            switchBoot.isChecked = prefs.startOnBoot
        }
        loading = false
    }

    /** Valida o que está na tela antes de subir o servidor. */
    private fun saveSettings(): Boolean {
        val port = binding.portInput.text.toString().trim().toIntOrNull()
        if (port == null || port !in 1024..65535) {
            snack(getString(R.string.err_port))
            return false
        }
        prefs.port = port

        val pasv = parsePasv(binding.pasvInput.text.toString())
        if (pasv == null) {
            snack(getString(R.string.err_pasv))
            return false
        }
        prefs.pasvMin = pasv.first
        prefs.pasvMax = pasv.second

        val user = binding.userInput.text.toString().trim()
        val pass = binding.passwordInput.text.toString()
        if (!prefs.anonymous && (user.isBlank() || pass.isEmpty())) {
            snack(getString(R.string.err_user_empty))
            return false
        }
        if (user.isNotBlank()) prefs.username = user
        if (pass.isNotEmpty()) prefs.password = pass
        prefs.externalIp = binding.externalIpInput.text.toString().trim()
        return true
    }

    private fun parsePasv(text: String): Pair<Int, Int>? {
        val parts = text.split('-', ':', ' ').filter { it.isNotBlank() }
        if (parts.size != 2) return null
        val a = parts[0].trim().toIntOrNull() ?: return null
        val b = parts[1].trim().toIntOrNull() ?: return null
        if (a !in 1024..65535 || b !in 1024..65535 || b < a) return null
        return a to b
    }

    // -------------------------------------------------------------- desenho

    private fun render() {
        val running = ServerBus.running
        val state = ServerBus.state

        binding.statusText.text = when (state) {
            is ServerState.Running -> getString(R.string.status_running)
            is ServerState.Failed -> getString(R.string.status_failed)
            ServerState.Stopped -> getString(R.string.status_stopped)
        }
        binding.toggleButton.setText(
            if (running) R.string.action_stop_server else R.string.action_start
        )

        val addresses = NetUtils.visibleAddresses(prefs.wifiOnly)
        binding.statusHint.text = when {
            state is ServerState.Failed -> state.reason
            running && addresses.isEmpty() -> getString(R.string.status_no_network)
            running -> getString(R.string.status_hint_running)
            else -> getString(R.string.status_hint_stopped)
        }

        renderAddresses(running, addresses)
        renderPermissions()
        renderClients()
        renderLog()
        renderFingerprint()

        // Mexer na porta ou na raiz com o servidor no ar só confundiria: o que
        // vale é o que foi lido no start.
        setSettingsEnabled(!running)
        binding.settingsLocked.visibility = if (running) View.VISIBLE else View.GONE
        binding.rootText.text = prefs.rootDir
    }

    private fun renderAddresses(running: Boolean, addresses: List<LocalAddress>) {
        binding.addressList.removeAllViews()
        if (!running || addresses.isEmpty()) {
            binding.addressGroup.visibility = View.GONE
            return
        }
        binding.addressGroup.visibility = View.VISIBLE
        val port = (ServerBus.state as? ServerState.Running)?.port ?: prefs.port
        val scheme = if (prefs.tlsRequired) "ftps" else "ftp"

        for (addr in addresses) {
            val row = ItemAddressBinding.inflate(LayoutInflater.from(this), binding.addressList, false)
            val url = "$scheme://${addr.ip}:$port"
            row.addressValue.text = url
            row.addressKind.text = addr.label
            row.addressCopy.setOnClickListener { copy(url) }
            row.root.setOnClickListener { copy(url) }
            binding.addressList.addView(row.root)
        }
    }

    private fun renderPermissions() {
        val granted = hasStorageAccess()
        binding.permissionCard.visibility = if (granted) View.GONE else View.VISIBLE
    }

    private fun renderClients() {
        val sessions = ServerBus.sessions
        binding.clientsText.text = if (sessions.isEmpty()) {
            getString(R.string.no_clients)
        } else {
            sessions.joinToString("\n") { s ->
                val user = s.user ?: "-"
                val lock = if (s.secure) " TLS" else ""
                "${s.remote}$lock · $user · ${s.activity}"
            }
        }
    }

    private fun renderLog() {
        val lines = ServerBus.logSnapshot()
        binding.logText.text = if (lines.isEmpty()) {
            getString(R.string.log_empty)
        } else {
            lines.takeLast(60).joinToString("\n")
        }
    }

    private fun renderFingerprint() {
        if (!prefs.tlsEnabled) {
            binding.fingerprintText.visibility = View.GONE
            return
        }
        val fp = runCatching { TlsProvider(this).fingerprint() }.getOrNull()
        if (fp == null) {
            binding.fingerprintText.visibility = View.GONE
        } else {
            binding.fingerprintText.visibility = View.VISIBLE
            binding.fingerprintText.text = "${getString(R.string.tls_fingerprint)}\n$fp"
        }
    }

    private fun setSettingsEnabled(enabled: Boolean) {
        val skip = setOf(binding.settingsLocked.id, binding.mobileHintButton.id, binding.batteryButton.id)
        for (i in 0 until binding.settingsContainer.childCount) {
            val child = binding.settingsContainer.getChildAt(i)
            if (child.id in skip) continue
            setEnabledDeep(child, enabled)
        }
    }

    private fun setEnabledDeep(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) setEnabledDeep(view.getChildAt(i), enabled)
        }
    }

    // ---------------------------------------------------------- permissões

    private fun hasStorageAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                .setData(Uri.parse("package:$packageName"))
            runCatching { settingsReturn.launch(intent) }.onFailure {
                settingsReturn.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            storagePermission.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED
        ) return
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun requestIgnoreBatteryOptimizations() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            snack(getString(R.string.perm_granted))
            return
        }
        // Abrimos a tela geral de otimização: o atalho direto por pacote é
        // recusado por várias ROMs, incluindo a da Samsung.
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.parse("package:$packageName"))
        runCatching { settingsReturn.launch(direct) }.onFailure {
            runCatching {
                settingsReturn.launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    // ------------------------------------------------------------ pasta raiz

    private fun chooseRoot() {
        val options = mutableListOf<Pair<String, String>>()
        val internal = Environment.getExternalStorageDirectory()
        options += getString(R.string.root_internal) to internal.absolutePath

        // Volumes removíveis: o caminho público sai de getExternalFilesDirs
        // recortando o sufixo /Android/data/<pacote>/files.
        getExternalFilesDirs(null).forEach { dir ->
            val path = dir?.absolutePath ?: return@forEach
            val cut = path.indexOf("/Android/data/")
            if (cut <= 0) return@forEach
            val volume = path.substring(0, cut)
            if (volume != internal.absolutePath && File(volume).isDirectory) {
                options += getString(R.string.root_sdcard) to volume
            }
        }
        options += "Download" to File(internal, "Download").absolutePath
        options += "DCIM" to File(internal, "DCIM").absolutePath
        options += "/storage" to "/storage"
        options += getString(R.string.root_custom) to CUSTOM

        val labels = options.map { (name, path) ->
            if (path == CUSTOM) name else "$name\n$path"
        }.toTypedArray()

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.root_title)
            .setItems(labels) { _, which ->
                val path = options[which].second
                if (path == CUSTOM) promptCustomRoot() else applyRoot(path)
            }
            .show()
    }

    private fun promptCustomRoot() {
        val input = EditText(this).apply {
            setText(prefs.rootDir)
            setPadding(48, 32, 48, 32)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.root_custom)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                applyRoot(input.text.toString().trim())
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun applyRoot(path: String) {
        val f = File(path)
        if (!f.isDirectory || !f.canRead()) {
            snack(getString(R.string.root_invalid))
            return
        }
        prefs.rootDir = f.absolutePath
        binding.rootText.text = prefs.rootDir
    }

    // ---------------------------------------------------------------- util

    private fun copy(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("ftp", text))
        // A partir do Android 13 o próprio sistema já mostra um aviso de cópia.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            snack(getString(R.string.copied, text.lineSequence().first()))
        }
    }

    private fun snack(message: String) {
        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
    }

    private fun TextView.onChange(action: (String) -> Unit) {
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (!loading) action(s?.toString().orEmpty())
            }
        })
    }

    private companion object {
        const val CUSTOM = "__custom__"
    }
}
