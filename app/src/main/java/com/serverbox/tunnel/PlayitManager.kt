package com.serverbox.tunnel

import com.serverbox.data.ConsoleLine
import com.serverbox.data.ConsoleStore
import com.serverbox.runtime.DebExtractor
import com.serverbox.runtime.DebPackage
import com.serverbox.runtime.Elf
import com.serverbox.runtime.PackageIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * playit.gg tunnel support.
 *
 * On 64-bit ABIs the GitHub release binaries are static musl and exec natively; on 32-bit
 * ABIs they are glibc-linked (ENOEXEC on bionic), so we take the Android-native build from
 * the Termux TUR apt repo (`playit_<ver>_<arch>.deb`, unpacked with [DebExtractor]).
 * The daemon (`playitd`) needs a writable
 * `--socket-path` (Android has no /run) and waits for a frontend to provision the secret
 * over IPC. `playit-cli setup` performs that provisioning and prints the claim URL;
 * `playit-cli status` reports the daemon state and tunnel address.
 *
 * Output is fed to the server console (ANSI stripped) and the claim URL / public
 * address are parsed out for the UI.
 */
class PlayitManager(
    private val baseDir: File,
    private val console: ConsoleStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {

    data class PlayitState(
        val installed: Boolean = false,
        val installing: Boolean = false,
        val running: Boolean = false,
        val progress: Float = 0f,
        val label: String = "",
        val claimUrl: String? = null,
        val address: String? = null,
        val error: String? = null,
        val configured: Boolean = false,
        val phase: String? = null,
        val setupRunning: Boolean = false,
        val serverId: String? = null,
        val localPort: Int? = null,
    )

    private data class PublicTunnel(val address: String, val localPort: Int?)

    private val homeDir = File(baseDir, "home")
    private val agentBin = File(baseDir, "playit")
    private val cliBin = File(baseDir, "playit-cli")
    private val socketFile = File(baseDir, "playitd.sock")

    private val _state = MutableStateFlow(PlayitState())
    val state: StateFlow<PlayitState> = _state

    @Volatile
    private var daemon: Process? = null

    @Volatile
    private var setupProcess: Process? = null

    @Volatile
    private var lastConsoleLine: String? = null

    @Volatile
    private var lastPhase: String? = null

    @Volatile
    private var addressFetchInFlight = false

    @Volatile
    private var lastAddressFetch = 0L

    @Volatile
    private var addressBackoffMs = ADDRESS_FIRST_RETRY_MS

    private fun resetAddressRetry() {
        lastAddressFetch = 0L
        addressBackoffMs = ADDRESS_FIRST_RETRY_MS
    }

    @Volatile
    private var appVisible = true

    private val probeInFlight = AtomicBoolean(false)

    /** The activity reports visibility so a stable tunnel can poll slowly while hidden. */
    fun setAppVisible(visible: Boolean) {
        appVisible = visible
    }

    fun isInstalled(): Boolean =
        agentBin.isFile && cliBin.isFile &&
            !Elf.isForeign(agentBin) && !Elf.isForeign(cliBin) &&
            Elf.isAndroidNative(agentBin) && Elf.isAndroidNative(cliBin)

    fun refreshInstalled() {
        _state.value = _state.value.copy(installed = isInstalled())
    }

    suspend fun install(): Boolean = withContext(Dispatchers.IO) {
        // Replacing the binaries under a live daemon would keep the old inode running.
        if (daemon != null) stop()
        baseDir.mkdirs()
        homeDir.mkdirs()
        _state.value = _state.value.copy(installing = true, error = null, progress = 0f, label = "Descargando playit…")
        try {
            if (Elf.is64Bit) installFromGithub() else installFromTur()
            agentBin.setExecutable(true, false)
            cliBin.setExecutable(true, false)
            if (Elf.isForeign(agentBin) || Elf.isForeign(cliBin) ||
                !Elf.isAndroidNative(agentBin) || !Elf.isAndroidNative(cliBin)
            ) {
                throw IllegalStateException("Los binarios de playit no son compatibles con este dispositivo")
            }
            _state.value = _state.value.copy(installed = true, installing = false, progress = 1f, label = "Listo")
            true
        } catch (e: Exception) {
            _state.value = _state.value.copy(installing = false, error = e.message ?: "Error de descarga")
            false
        }
    }

    /** 64-bit: the GitHub assets are static musl and exec natively on Android. */
    private fun installFromGithub() {
        download("$GITHUB/playit-linux-${Elf.playitArch}", agentBin) { fraction ->
            _state.value = _state.value.copy(progress = fraction * 0.75f, label = "Descargando playit…")
        }
        download("$GITHUB/playit-cli-linux-${Elf.playitArch}", cliBin) { fraction ->
            _state.value = _state.value.copy(progress = 0.75f + fraction * 0.25f, label = "Descargando playit-cli…")
        }
    }

    /**
     * 32-bit: the GitHub assets are linked against glibc (ENOEXEC on bionic), so we pull the
     * Android-native build from the Termux TUR apt repository and unpack it with [DebExtractor].
     */
    private fun installFromTur() {
        val (mirror, pkg) = fetchPlayitPackage()
        val deb = File(baseDir, "playit.deb")
        download("$mirror${pkg.filename}", deb) { fraction ->
            _state.value = _state.value.copy(progress = fraction * 0.9f, label = "Descargando playit…")
        }
        _state.value = _state.value.copy(progress = 0.95f, label = "Instalando playit…")
        try {
            extractPlayit(deb)
        } finally {
            deb.delete()
        }
    }

    /** Returns the mirror and the playit deb entry from the TUR index. */
    private fun fetchPlayitPackage(): Pair<String, DebPackage> {
        val path = "dists/tur-packages/tur/binary-${Elf.aptArch}/Packages"
        var last: Exception? = null
        for (mirror in TUR_MIRRORS) {
            try {
                val pkg = PackageIndex.parse(readText("$mirror$path")).get("playit")
                if (pkg != null) return mirror to pkg
            } catch (e: Exception) {
                last = e
            }
        }
        throw IllegalStateException("No se pudo descargar playit: ${last?.message ?: "sin conexión"}")
    }

    /** The deb maps the Termux prefix onto usr/, so the binaries land in usr/bin. */
    private fun extractPlayit(deb: File) {
        val tmp = File(baseDir, "pkg")
        tmp.deleteRecursively()
        tmp.mkdirs()
        DebExtractor.extract(deb, tmp)
        val daemon = File(tmp, "usr/bin/playitd")
        val cli = File(tmp, "usr/bin/playit-cli")
        if (!daemon.isFile || !cli.isFile) {
            tmp.deleteRecursively()
            throw IllegalStateException("El paquete de playit no contiene los binarios")
        }
        daemon.copyTo(agentBin, overwrite = true)
        cli.copyTo(cliBin, overwrite = true)
        tmp.deleteRecursively()
    }

    /** Starts the daemon and provisions the claim. [serverId] is only used for console logging. */
    fun start(serverId: String, port: Int) {
        if (daemon != null) return
        if (!isInstalled()) {
            _state.value = _state.value.copy(error = "playit no está instalado")
            return
        }
        baseDir.mkdirs()
        homeDir.mkdirs()
        agentBin.setExecutable(true, false)
        cliBin.setExecutable(true, false)
        runCatching { socketFile.delete() }
        lastPhase = null
        lastConsoleLine = null
        lastAddressFetch = 0L
        addressBackoffMs = ADDRESS_FIRST_RETRY_MS

        val process = try {
            ProcessBuilder(agentBin.absolutePath, "--socket-path", socketFile.absolutePath)
                .directory(baseDir)
                .redirectErrorStream(true)
                .apply {
                    environment()["HOME"] = homeDir.absolutePath
                    environment()["TERM"] = "dumb"
                }
                .start()
        } catch (e: Exception) {
            _state.value = _state.value.copy(error = e.message ?: "No se pudo iniciar el túnel")
            console.append(serverId, ConsoleLine("[playit] error al arrancar: ${e.message}", isError = true))
            return
        }
        daemon = process
        _state.value = _state.value.copy(
            running = true,
            error = null,
            claimUrl = null,
            address = null,
            configured = false,
            phase = null,
            setupRunning = false,
            serverId = serverId,
            localPort = port,
        )
        console.append(
            serverId,
            ConsoleLine("[playit] daemon iniciado · túnel para 127.0.0.1:$port", isSystem = true),
        )

        scope.launch {
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { handleLine(serverId, it) }
                }
            } catch (_: Exception) {
                // stream closed when the process ends
            }
            val code = process.waitFor()
            val wasCurrent = daemon === process
            // A quick stop+start (switch server / relink) can make the old process exit
            // after the new one is already running; never clobber the fresh state.
            if (wasCurrent) {
                daemon = null
                setupProcess?.destroy()
                setupProcess = null
                _state.value = _state.value.copy(running = false, setupRunning = false)
                if (code != 0) {
                    _state.value = _state.value.copy(error = "El túnel se cerró (código $code)")
                }
            }
            console.append(serverId, ConsoleLine("[playit] daemon detenido (código $code)", isSystem = true))
        }

        scope.launch { provisionClaim(serverId, process) }
        scope.launch { pollStatus(serverId, process) }
    }

    fun stop() {
        setupProcess?.destroy()
        setupProcess = null
        val process = daemon
        daemon = null
        process?.destroy()
        lastPhase = null
        lastConsoleLine = null
        _state.value = _state.value.copy(
            running = false,
            claimUrl = null,
            address = null,
            configured = false,
            phase = null,
            setupRunning = false,
            serverId = null,
            localPort = null,
            error = null,
        )
    }

    /** Re-runs setup after a failed or expired claim. */
    fun retryProvisioning(serverId: String) {
        if (daemon == null || setupProcess != null) return
        lastConsoleLine = null
        _state.value = _state.value.copy(error = null, claimUrl = null)
        launchSetup(serverId)
    }

    /** Deletes the local playit secret so the agent can be claimed again. */
    private fun resetSecret() {
        runCatching { File(homeDir, ".config/playit_gg/playit.toml").delete() }
    }

    /** Stops the tunnel, forgets the current agent and starts a fresh claim. */
    fun relink(serverId: String, port: Int) {
        stop()
        resetSecret()
        start(serverId, port)
    }

    // --- claim / status -------------------------------------------------------

    /**
     * Waits until the daemon accepts IPC, then runs `playit-cli setup` as a supervised
     * process. `setup` stays open until the claim completes, so it must not be run with
     * a blocking wait — we pump its output and capture the claim URL as it appears.
     */
    private suspend fun provisionClaim(serverId: String, process: Process) {
        // The daemon stdout also reports "waiting for secret"; a few polls are enough.
        repeat(5) {
            if (daemon !== process) return
            val status = runCli("status")
            val waiting = status.contains("waiting for secret", ignoreCase = true)
            val configured = status.contains("Secret configured: true") && !waiting
            if (configured) return
            if (waiting) {
                delay(800)
                launchSetup(serverId)
                return
            }
            delay(1500)
        }
    }

    @Synchronized
    private fun launchSetup(serverId: String) {
        if (setupProcess != null) return
        val command = listOf(cliBin.absolutePath, "-s", "--socket-path", socketFile.absolutePath, "setup")
        val process = try {
            ProcessBuilder(command)
                .directory(baseDir)
                .redirectErrorStream(true)
                .apply {
                    environment()["HOME"] = homeDir.absolutePath
                    environment()["TERM"] = "dumb"
                }
                .start()
        } catch (e: Exception) {
            _state.value = _state.value.copy(setupRunning = false, error = "No se pudo iniciar la vinculación")
            console.append(serverId, ConsoleLine("[playit] error al iniciar setup: ${e.message}", isError = true))
            return
        }
        setupProcess = process
        _state.value = _state.value.copy(setupRunning = true, error = null)
        scope.launch {
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { handleLine(serverId, it) }
                }
            } catch (_: Exception) {
                // stream closed when the process ends
            }
            val code = process.waitFor()
            if (setupProcess === process) setupProcess = null
            _state.value = _state.value.copy(setupRunning = false)
            console.append(serverId, ConsoleLine("[playit] setup terminó (código $code)", isSystem = true))
            if (daemon != null && !_state.value.configured && code != 0) {
                _state.value = _state.value.copy(error = "No se pudo vincular la cuenta (código $code)")
            }
        }
    }

    private suspend fun pollStatus(serverId: String, process: Process) {
        // Bind the loop to its own daemon: stop+start must not leave a second poller.
        var stablePolls = 0
        while (daemon === process) {
            val out = probeStatus()
            if (out.isNotBlank()) applyStatus(serverId, out)
            val state = _state.value
            stablePolls = if (state.configured && state.address != null) stablePolls + 1 else 0
            delay(PollPolicy.intervalMs(state.configured, state.address != null, stablePolls, appVisible))
        }
    }

    /** One CLI probe at a time: the periodic loop and on-demand refreshes share this gate. */
    private fun probeStatus(): String {
        if (!probeInFlight.compareAndSet(false, true)) return ""
        return try {
            runCli("status")
        } finally {
            probeInFlight.set(false)
        }
    }

    /**
     * One extra status probe, e.g. when the tunnel sheet becomes visible. Same parsing and
     * console output as the periodic loop; it only makes the visible state fresher.
     */
    fun refreshStatus() {
        val process = daemon ?: return
        val serverId = _state.value.serverId ?: return
        // The sheet is visible: if the tunnel has no address yet, retry now instead of
        // waiting out an API backoff that grew while the user was linking the account.
        if (_state.value.configured && _state.value.address == null) resetAddressRetry()
        scope.launch {
            val out = probeStatus()
            if (out.isNotBlank() && daemon === process) applyStatus(serverId, out)
        }
    }

    private fun applyStatus(serverId: String, raw: String) {
        val clean = stripAnsi(raw)
        val phase = PHASE_RE.find(clean)?.groupValues?.get(1)?.trim()
        val waiting = phase?.contains("waiting for secret", ignoreCase = true) == true
        val configured = clean.contains("Secret configured: true") && !waiting
        val current = _state.value
        val wasConfigured = current.configured
        var next = current
        val address = PlayitStatus.address(clean)
        if (address != null && address != current.address) next = next.copy(address = address)
        if (phase != null && phase != lastPhase) {
            lastPhase = phase
            next = next.copy(phase = phase)
            console.append(serverId, ConsoleLine("[playit] estado: $phase", isSystem = true))
        }
        if (waiting) {
            next = next.copy(configured = false, address = null)
        } else if (configured) {
            next = next.copy(configured = true, claimUrl = null, error = null)
        }
        // A stable tunnel produces identical snapshots every poll; do not wake the UI for them.
        if (next != current) _state.value = next
        if (address != null && address != current.address) {
            console.append(
                serverId,
                ConsoleLine("[playit] dirección pública: $address", isSystem = true),
            )
        }
        // The claim just completed: start the address retries now, not after a stale backoff.
        if (configured && !wasConfigured) resetAddressRetry()
        if (configured && _state.value.address == null && !addressFetchInFlight &&
            System.currentTimeMillis() - lastAddressFetch > addressBackoffMs
        ) {
            addressFetchInFlight = true
            lastAddressFetch = System.currentTimeMillis()
            scope.launch {
                val value = try { fetchPublicAddress() } catch (_: Exception) { null }
                if (value != null) {
                    addressBackoffMs = ADDRESS_FIRST_RETRY_MS
                    if (daemon != null && _state.value.address != value) {
                        _state.value = _state.value.copy(address = value)
                        console.append(
                            serverId,
                            ConsoleLine("[playit] dirección pública: $value", isSystem = true),
                        )
                    }
                } else {
                    addressBackoffMs = (addressBackoffMs * 2).coerceAtMost(ADDRESS_MAX_RETRY_MS)
                }
                addressFetchInFlight = false
            }
        }
    }

    private fun handleLine(serverId: String, raw: String) {
        val line = stripAnsi(raw).trimEnd()
        if (line.isBlank()) return
        val claim = CLAIM_RE.find(line)?.value
        if (claim != null) {
            if (_state.value.claimUrl != claim) {
                _state.value = _state.value.copy(claimUrl = claim)
                console.append(
                    serverId,
                    ConsoleLine("[playit] abre $claim para vincular tu cuenta", isSystem = true),
                )
            }
            return
        }
        if (line.contains("secret is no longer valid", ignoreCase = true) ||
            line.contains("InvalidAgentKey")
        ) {
            resetSecret()
            _state.value = _state.value.copy(configured = false, claimUrl = null, address = null, error = null)
        }
        if (line.contains("Waiting for frontend secret provisioning", ignoreCase = true)) {
            _state.value = _state.value.copy(configured = false, address = null)
            if (setupProcess == null) {
                scope.launch {
                    delay(1000)
                    if (daemon != null && setupProcess == null) launchSetup(serverId)
                }
            }
        }
        if (line == lastConsoleLine) return
        lastConsoleLine = line
        console.append(serverId, ConsoleLine("[playit] $line", isSystem = true))
    }

    /** Runs playit-cli against our socket, returning ANSI-free output (bounded wait). */
    private fun runCli(vararg args: String): String {
        if (!cliBin.isFile) return ""
        val command = buildList {
            add(cliBin.absolutePath)
            add("-s")
            add("--socket-path")
            add(socketFile.absolutePath)
            args.forEach { add(it) }
        }
        return try {
            val process = ProcessBuilder(command)
                .directory(baseDir)
                .redirectErrorStream(true)
                .apply { environment()["HOME"] = homeDir.absolutePath }
                .start()
            val finished = process.waitFor(20, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                ""
            } else {
                stripAnsi(process.inputStream.bufferedReader().readText())
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun stripAnsi(value: String): String = ANSI_RE.replace(value, "")

    /** Reads the agent key the daemon saved after a successful claim. */
    private fun readSecret(): String? {
        val file = File(homeDir, ".config/playit_gg/playit.toml")
        if (!file.isFile) return null
        val text = runCatching { file.readText() }.getOrNull()?.trim() ?: return null
        if (text.matches(Regex("[0-9a-fA-F]+"))) return text
        return Regex("""secret_key\s*=\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
    }

    /**
     * playit-cli status does not expose tunnel addresses, so we ask the API directly.
     * The /v1/agents/rundata endpoint returns the agent's tunnels with display_address.
     */
    private fun fetchPublicAddress(): String? {
        val secret = readSecret() ?: return null
        val connection = (URL("https://api.playit.gg/v1/agents/rundata").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 10_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Agent-Key $secret")
        }
        return try {
            connection.outputStream.use { it.write("{}".toByteArray()) }
            if (connection.responseCode !in 200..299) return null
            val body = connection.inputStream.bufferedReader().readText()
            val root = JSONObject(body)
            if (root.optString("status") != "success") return null
            val tunnels = root.optJSONObject("data")?.optJSONArray("tunnels") ?: return null
            val candidates = ArrayList<PublicTunnel>()
            for (i in 0 until tunnels.length()) {
                val tunnel = tunnels.optJSONObject(i) ?: continue
                val address = tunnel.optString("display_address").orEmpty()
                if (address.isBlank() || address == "null") continue
                var localPort: Int? = null
                val fields = tunnel.optJSONObject("agent_config")?.optJSONArray("fields")
                if (fields != null) {
                    for (j in 0 until fields.length()) {
                        val field = fields.optJSONObject(j) ?: continue
                        if (field.optString("name") == "local_port") {
                            localPort = field.optString("value").toIntOrNull()
                        }
                    }
                }
                candidates.add(PublicTunnel(address, localPort))
            }
            val localPort = _state.value.localPort
            (candidates.firstOrNull { it.localPort == localPort } ?: candidates.firstOrNull())?.address
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    private fun readText(url: String): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "ServerBox/0.1")
            connect()
            if (responseCode !in 200..299) {
                disconnect()
                throw IllegalStateException("HTTP $responseCode")
            }
        }
        return try {
            connection.inputStream.bufferedReader().readText()
        } finally {
            connection.disconnect()
        }
    }

    private fun download(url: String, dest: File, onProgress: (Float) -> Unit) {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, "${dest.name}.part")
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "ServerBox/0.1")
            connect()
            if (responseCode !in 200..299) {
                disconnect()
                throw IllegalStateException("El servidor respondió HTTP $responseCode")
            }
        }
        val total = connection.contentLengthLong
        var done = 0L
        try {
            connection.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastPercent = -1
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        if (total > 0) {
                            // One callback per integer percent instead of one per 64 KB.
                            val percent = (done * 100 / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(done.toFloat() / total)
                            }
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        if (total > 0 && done != total) {
            tmp.delete()
            throw IllegalStateException("Descarga incompleta: $done/$total bytes")
        }
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
    }

    companion object {
        /** Static 64-bit musl builds; its 32-bit assets are glibc and cannot exec on Android. */
        private const val GITHUB = "https://github.com/playit-cloud/playit-agent/releases/latest/download"

        /** Termux TUR apt repository; it ships Android-native (bionic) playit builds. */
        private val TUR_MIRRORS = listOf("https://tur.kcubeterm.com/")

        private const val ADDRESS_FIRST_RETRY_MS = 5_000L
        private const val ADDRESS_MAX_RETRY_MS = 60_000L
        private val PHASE_RE = Regex("""Phase:\s*(.+)""")
        private val ANSI_RE = Regex("\u001B\\[[0-9;]*[A-Za-z]")
        private val CLAIM_RE = Regex("""https://playit\.gg/claim/[A-Za-z0-9]+""")
    }
}
