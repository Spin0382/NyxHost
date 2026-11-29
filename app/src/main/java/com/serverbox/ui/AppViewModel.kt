package com.serverbox.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.serverbox.ServerBoxApp
import com.serverbox.data.AddonFiles
import com.serverbox.data.ConsoleLine
import com.serverbox.download.Http
import com.serverbox.download.McDownloaders
import com.serverbox.download.ModpackInstaller
import com.serverbox.download.Modrinth
import com.serverbox.engine.Core
import com.serverbox.engine.Engines
import com.serverbox.model.GameType
import com.serverbox.model.ServerConfig
import com.serverbox.model.ServerFlavor
import com.serverbox.runtime.TerrariaInstaller
import com.serverbox.service.ServerService
import com.serverbox.tunnel.PlayitManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

private const val MAX_VIEW_LINES = 5000
private const val MAX_TEXT_FILE_BYTES = 5_000_000L

class AppViewModel(application: Application) : AndroidViewModel(application) {

    private val app get() = getApplication<ServerBoxApp>()
    private val repo get() = app.repository
    private val host get() = app.processHost
    private val console get() = app.console

    val servers = MutableStateFlow(repo.list())
    val running: StateFlow<Map<String, Boolean>> = host.running

    private val _busy = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    /** Server ids with a download in flight. */
    val busy: StateFlow<Map<String, Boolean>> = _busy

    /** Java, Mono and game files share the prefix/cache; only one install may run at a time. */
    private val installGate = Mutex()

    private val fsRevisions = ConcurrentHashMap<String, MutableStateFlow<Int>>()

    /** Per-server revision: installing addons on one server must not rescan another. */
    fun fsRevision(id: String): StateFlow<Int> =
        fsRevisions.getOrPut(id) { MutableStateFlow(0) }

    fun refresh() {
        servers.value = repo.list()
    }

    fun find(id: String): ServerConfig? =
        servers.value.firstOrNull { it.id == id } ?: repo.get(id)

    fun delete(id: String) {
        if (_busy.value[id] == true) {
            report(id, "Espera a que termine la instalación antes de borrar el servidor.")
            return
        }
        // Deleting a world can walk tens of thousands of files; keep it off the main thread.
        viewModelScope.launch {
            if (host.isRunning(id)) {
                host.stop(id)
                host.awaitStopped(id, 15_000)
                if (host.isRunning(id)) {
                    report(id, "No se pudo detener el servidor; no se borraron sus archivos.")
                    return@launch
                }
            }
            withContext(Dispatchers.IO) { repo.delete(id) }
            console.remove(id)
            sizeCache.remove(id)
            fsRevisions.remove(id)
            refresh()
        }
    }

    /** Persists edited settings and pushes them to server.properties / serverconfig.txt / pumpkin.toml. */
    fun updateServer(config: ServerConfig) {
        // Cache and StateFlow update here; the index is written on IO, so tapping "Guardar"
        // does not pay for the copy-write-rename on the UI thread.
        repo.stageSave(config)
        refresh()
        viewModelScope.launch(Dispatchers.IO) {
            // Settings on disk and the index must not disagree: a failed save stops here.
            val saved = runCatching { repo.flush() }
                .onFailure { report(config.id, "No se pudieron guardar los ajustes: ${it.message}") }
            if (saved.isFailure) return@launch
            runCatching { Engines.applySettings(config, repo.rootDirFor(config.id)) }
                .onFailure { report(config.id, "No se pudieron escribir los ajustes: ${it.message}") }
        }
    }

    /**
     * Starts a server, repairing its runtime first when the prefix is missing or was built
     * for another ABI. Without this an app restored from a 64-bit phone dies on a 32-bit
     * ROM with "Exec format error" and the UI offers no way to recover.
     */
    fun start(id: String) {
        if (_busy.value[id] == true) return
        val config = find(id) ?: return
        // Missing game files are reported by the service; only the runtime is repaired here.
        if (!isServerInstalled(id) || runtimeReady(config)) {
            ServerService.start(app, id)
            return
        }
        if (app.processHost.runningIds().isNotEmpty()) {
            report(id, "Detén los servidores antes de actualizar el runtime.")
            return
        }
        _busy.value = _busy.value + (id to true)
        viewModelScope.launch {
            if (!installGate.tryLock()) {
                report(id, "Ya hay otra instalación en curso. Espera a que termine.")
                _busy.value = _busy.value - id
                return@launch
            }
            try {
                _installServerId.value = id
                _install.value = InstallState.Running("Preparando…", 0f)
                ensureRuntime(config)
                _install.value = InstallState.Done
                ServerService.start(app, id)
            } catch (e: Exception) {
                report(id, "Instalación fallida: ${friendlyMessage(e)}")
                _install.value = InstallState.Failed(friendlyMessage(e))
            } finally {
                installGate.unlock()
                _busy.value = _busy.value - id
            }
        }
    }

    private fun runtimeReady(config: ServerConfig): Boolean = when (config.type) {
        GameType.MINECRAFT -> {
            if (!config.flavor.requiresJvm) {
                true
            } else {
                val installed = app.runtimeInstaller.installedJavaMajor()
                app.runtimeInstaller.isJavaInstalled() &&
                    installed != null &&
                    installed >= app.runtimeInstaller.recommendedJavaMajor(config.mcVersion)
            }
        }
        GameType.TERRARIA -> app.runtimeInstaller.isMonoInstalled()
    }

    fun stop(id: String) = ServerService.stop(app, id)

    fun sendCommand(id: String, text: String) = host.sendCommand(id, text)

    fun consoleVersion(id: String) = console.version(id)

    fun consoleSnapshot(id: String) = console.snapshot(id)

    fun clearConsole(id: String) = console.clear(id)

    private val sizeCache = ConcurrentHashMap<String, Pair<Int, Long>>()

    /** Cached per file-system revision: walking a world directory is expensive. */
    fun dirSize(id: String): Long {
        val revision = fsRevision(id).value
        sizeCache[id]?.takeIf { it.first == revision }?.let { return it.second }
        val size = repo.dirSizeBytes(id)
        sizeCache[id] = revision to size
        return size
    }

    /** True when the game server files for [id] are already on disk (any flavor). */
    fun isServerInstalled(id: String): Boolean {
        val config = find(id) ?: return false
        // Read-only probe: `rootDirFor` created the directory, and this runs on the first
        // composition of the card, before the IO refresh.
        val dir = repo.dirPathFor(id)
        return when {
            config.type == GameType.TERRARIA ->
                File(dir, "Linux/TerrariaServer.exe").isFile ||
                    File(dir, "TerrariaServer.exe").isFile
            config.flavor == ServerFlavor.PUMPKIN -> File(dir, Engines.PUMPKIN_BINARY).isFile
            config.flavor == ServerFlavor.FORGE || config.flavor == ServerFlavor.NEOFORGE ->
                File(dir, "run.sh").isFile
            else -> File(dir, Engines.MINECRAFT_JAR).isFile
        }
    }

    // --- file manager ---------------------------------------------------------

    data class FileEntry(
        val name: String,
        val relativePath: String,
        val isDirectory: Boolean,
        val size: Long,
        val modified: Long,
        /** Preformatted "4.2 MB · 18/10/26 15:30" label; rows must not format in composition. */
        val subtitle: String,
    )

    fun listDir(id: String, relativePath: String): List<FileEntry> {
        val root = repo.rootDirFor(id)
        val dir = resolveInside(root, relativePath) ?: return emptyList()
        val files = dir.listFiles() ?: return emptyList()
        // One stat pass per entry, then sort on the materialized fields: the old comparator
        // called File.isDirectory (a syscall) inside every comparison.
        val entries = files.map { entry ->
            val isDirectory = entry.isDirectory
            val size = if (!isDirectory && entry.isFile) entry.length() else 0L
            val modified = entry.lastModified()
            FileEntry(
                name = entry.name,
                relativePath = entry.relativeTo(root).path,
                isDirectory = isDirectory,
                size = size,
                modified = modified,
                subtitle = if (isDirectory) {
                    "Carpeta · ${formatDate(modified)}"
                } else {
                    "${formatSize(size)} · ${formatDate(modified)}"
                },
            )
        }
        val sortKeys = entries.associateWith { it.name.lowercase() }
        return entries.sortedWith(
            compareByDescending<FileEntry> { it.isDirectory }.thenBy { sortKeys.getValue(it) },
        )
    }

    fun readTextFile(id: String, relativePath: String): String {
        val root = repo.rootDirFor(id)
        val file = resolveInside(root, relativePath) ?: return ""
        // The editor only opens files under 200 KB; anything near this cap is not text
        // worth materializing.
        if (file.length() > MAX_TEXT_FILE_BYTES) return ""
        return runCatching { file.readText() }.getOrDefault("")
    }

    fun readLines(id: String, relativePath: String): List<String> {
        val root = repo.rootDirFor(id)
        val file = resolveInside(root, relativePath) ?: return emptyList()
        return runCatching {
            file.useLines { lines -> lines.take(MAX_VIEW_LINES).toList() }
        }.getOrDefault(emptyList())
    }

    fun writeTextFile(id: String, relativePath: String, content: String): Boolean {
        val root = repo.rootDirFor(id)
        val file = resolveInside(root, relativePath) ?: return false
        val ok = runCatching { file.writeText(content); true }.getOrDefault(false)
        if (ok) touchFs(id)
        return ok
    }

    fun deleteEntry(id: String, relativePath: String): Boolean {
        val root = repo.rootDirFor(id)
        val file = resolveInside(root, relativePath) ?: return false
        if (file.canonicalPath == root.canonicalPath) return false
        val ok = runCatching { deleteSafely(file) }.getOrDefault(false)
        if (ok) touchFs(id)
        return ok
    }

    /** Never follows directory symlinks, which could point at the runtime prefix. */
    private fun deleteSafely(file: File): Boolean {
        if (java.nio.file.Files.isSymbolicLink(file.toPath())) return file.delete()
        if (file.isDirectory) {
            file.listFiles()?.forEach { child -> if (!deleteSafely(child)) return false }
        }
        return file.delete()
    }

    fun createEntry(id: String, dirRelativePath: String, name: String, directory: Boolean): Boolean {
        val root = repo.rootDirFor(id)
        val parent = resolveInside(root, dirRelativePath) ?: return false
        val clean = name.trim()
        if (clean.isEmpty() || clean.contains('/')) return false
        val target = File(parent, clean)
        if (target.exists()) return false
        val ok = runCatching { if (directory) target.mkdirs() else target.createNewFile() }.getOrDefault(false)
        if (ok) touchFs(id)
        return ok
    }

    fun renameEntry(id: String, relativePath: String, newName: String): Boolean {
        val root = repo.rootDirFor(id)
        val file = resolveInside(root, relativePath) ?: return false
        val clean = newName.trim()
        if (clean.isEmpty() || clean.contains('/')) return false
        if (file.canonicalPath == root.canonicalPath) return false
        val ok = runCatching { file.renameTo(File(file.parentFile, clean)) }.getOrDefault(false)
        if (ok) touchFs(id)
        return ok
    }

    private fun resolveInside(root: File, relativePath: String): File? {
        val target = if (relativePath.isBlank()) root else File(root, relativePath)
        val rootPath = root.canonicalPath
        val targetPath = target.canonicalPath
        return if (targetPath == rootPath || targetPath.startsWith(rootPath + File.separator)) target else null
    }

    private fun touchFs(id: String) {
        val revision = fsRevisions.getOrPut(id) { MutableStateFlow(0) }
        revision.value += 1
    }

    /** Copies a SAF document through the core fd: bytes never touch a Java buffer. */
    private fun copyPicked(uri: Uri, dest: File) {
        val descriptor = app.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalStateException("No se pudo abrir el archivo")
        // detachFd() hands over ownership: the core closes the descriptor even if the copy fails.
        Core.nativeImportFd(descriptor.detachFd(), dest.absolutePath)
    }

    /**
     * Copies a user-picked file (SAF) into [relativeDir] of the server. A `.jar` dropped in
     * the root of a Minecraft server keeps the old behaviour: it replaces `server.jar`.
     */
    fun importInto(id: String, relativeDir: String, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val root = repo.rootDirFor(id)
                val dir = resolveInside(root, relativeDir) ?: throw IllegalStateException("Ruta inválida")
                dir.mkdirs()
                val suggested = AddonFiles.sanitize(displayName(uri) ?: "server-file.bin")
                val config = find(id)
                val replacesServerJar = relativeDir.isBlank() &&
                    config?.type == GameType.MINECRAFT && suggested.endsWith(".jar", true)
                val targetName = if (replacesServerJar) Engines.MINECRAFT_JAR else suggested
                val dest = if (replacesServerJar) {
                    File(dir, targetName)
                } else {
                    File(dir, AddonFiles.uniqueName(dir.list()?.toSet() ?: emptySet(), targetName))
                }
                copyPicked(uri, dest)
                if (replacesServerJar) dest.setExecutable(true, false)
                touchFs(id)
                console.append(
                    id,
                    ConsoleLine("> Importado ${dest.name} (${dest.length() / 1024} KB)", isSystem = true),
                )
            } catch (e: Exception) {
                console.append(id, ConsoleLine("> Importación fallida: ${e.message}", isError = true))
            }
        }
    }

    // --- mods / plugins (Modrinth) ---------------------------------------------

    /** Folder holding this server's Modrinth content. */
    fun addonsDir(config: ServerConfig): String =
        if (Modrinth.isPluginFlavor(config.flavor)) AddonFiles.PLUGINS_DIR else AddonFiles.MODS_DIR

    /** Copies user-picked files (SAF) into the addons folder of [id]. */
    fun importAddons(id: String, uris: List<Uri>) {
        val config = find(id) ?: return
        val dirName = addonsDir(config)
        viewModelScope.launch(Dispatchers.IO) {
            val dir = File(repo.rootDirFor(id), dirName).apply { mkdirs() }
            var imported = 0
            uris.forEach { uri ->
                try {
                    val name = AddonFiles.sanitize(displayName(uri) ?: "addon.jar")
                    val target = File(dir, AddonFiles.uniqueName(dir.list()?.toSet() ?: emptySet(), name))
                    copyPicked(uri, target)
                    imported++
                } catch (e: Exception) {
                    console.append(id, ConsoleLine("> Addon no importado: ${e.message}", isError = true))
                }
            }
            if (imported > 0) {
                touchFs(id)
                console.append(
                    id,
                    ConsoleLine("> $imported archivo(s) añadido(s) a $dirName/", isSystem = true),
                )
            }
        }
    }

    /** Downloads one Modrinth file into the addons folder ([Http] verifies size and SHA-1). */
    suspend fun installAddonFile(id: String, fileName: String, url: String, sha1: String): String {
        val config = find(id) ?: throw IllegalStateException("Servidor no encontrado")
        val name = downloadAddonFile(config, fileName, url, sha1)
        console.append(id, ConsoleLine("> Instalado $name", isSystem = true))
        return name
    }

    private suspend fun downloadAddonFile(
        config: ServerConfig,
        fileName: String,
        url: String,
        sha1: String,
        size: Long = -1,
    ): String =
        withContext(Dispatchers.IO) {
            val dir = File(repo.rootDirFor(config.id), addonsDir(config)).apply { mkdirs() }
            val clean = AddonFiles.sanitize(fileName)
            val target = File(dir, AddonFiles.uniqueName(dir.list()?.toSet() ?: emptySet(), clean))
            // Modrinth only publishes sha1/sha512; the default here was SHA-256, which
            // could never match a 40-hex sha1 and made every addon install fail.
            Http.downloadTo(target, url, sha1, { _, _ -> }, hashAlgorithm = "SHA-1", expectedSize = size)
            touchFs(config.id)
            target.name
        }

    /** Enable/disable by renaming with the `.disabled` suffix; server loaders ignore those. */
    fun toggleAddon(id: String, relativePath: String): Boolean {
        val file = resolveInside(repo.rootDirFor(id), relativePath) ?: return false
        val newName = AddonFiles.toggleName(file.name)
        val ok = renameEntry(id, relativePath, newName)
        if (ok) {
            val action = if (AddonFiles.isDisabled(newName)) "Desactivado" else "Activado"
            console.append(id, ConsoleLine("> $action $newName", isSystem = true))
        }
        return ok
    }

    /** Downloads the configured server (flavor + version) into the server directory. */
    fun downloadServer(id: String) {
        if (_busy.value[id] == true) return
        val config = find(id) ?: return
        _busy.value = _busy.value + (id to true)
        viewModelScope.launch {
            if (!installGate.tryLock()) {
                report(id, "Ya hay otra instalación en curso. Espera a que termine.")
                _busy.value = _busy.value - id
                return@launch
            }
            try {
                _installServerId.value = id
                _install.value = InstallState.Running("Preparando…", 0f)
                installServer(config)
                _install.value = InstallState.Done
                touchFs(id)
            } catch (e: Exception) {
                report(id, "Descarga fallida: ${friendlyMessage(e)}")
                _install.value = InstallState.Failed(friendlyMessage(e))
            } finally {
                installGate.unlock()
                _busy.value = _busy.value - id
            }
        }
    }

    /** Maps low-level network exceptions to a message a normal user can act on. */
    private fun friendlyMessage(e: Throwable): String {
        var cause: Throwable? = e
        while (cause != null) {
            if (cause is java.net.UnknownHostException ||
                cause is java.net.ConnectException ||
                cause is java.net.SocketTimeoutException ||
                cause is java.net.SocketException
            ) {
                return "Sin conexión a Internet. Revisa tu red e inténtalo de nuevo."
            }
            cause = cause.cause
        }
        return e.message ?: e.javaClass.simpleName
    }

    private fun displayName(uri: Uri): String? =
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }

    // --- playit.gg tunnel -----------------------------------------------------

    val playit: StateFlow<PlayitManager.PlayitState> = app.playit.state

    fun refreshPlayitInstalled() = app.playit.refreshInstalled()

    fun refreshPlayitStatus() = app.playit.refreshStatus()

    /** Installs playit if needed and starts the tunnel for the server's port. */
    fun startTunnel(id: String) {
        val config = find(id)
        if (config == null) {
            report(id, "No se encontró el servidor para el túnel")
            return
        }
        viewModelScope.launch {
            val ready = withContext(Dispatchers.IO) { app.playit.isInstalled() || app.playit.install() }
            if (ready) withContext(Dispatchers.IO) { app.playit.start(id, config.port) }
        }
    }

    fun stopTunnel() = app.playit.stop()

    fun retryTunnelClaim(id: String) {
        viewModelScope.launch(Dispatchers.IO) { app.playit.retryProvisioning(id) }
    }

    /** Forgets the current playit agent and starts a fresh claim. */
    fun relinkTunnel(id: String) {
        val config = find(id) ?: return
        viewModelScope.launch(Dispatchers.IO) { app.playit.relink(id, config.port) }
    }

    // --- setup wizard ---------------------------------------------------------

    private val prefs = app.getSharedPreferences("setup", Context.MODE_PRIVATE)

    val setupDone: Boolean get() = prefs.getBoolean("done", false)

    private val _setupSkipped = MutableStateFlow(false)
    /** In-memory only: skip the wizard for this session (e.g. limited data, UI review). */
    val setupSkipped: StateFlow<Boolean> = _setupSkipped

    fun skipSetup() {
        _setupSkipped.value = true
    }

    fun resumeSetup() {
        _setupSkipped.value = false
    }

    fun finishSetup() {
        prefs.edit().putBoolean("done", true).apply()
    }

    fun batteryPromptSeen(): Boolean = prefs.getBoolean("battery_seen", false)

    fun markBatteryPromptSeen() {
        prefs.edit().putBoolean("battery_seen", true).apply()
    }

    sealed interface InstallState {
        data object Idle : InstallState
        data class Running(val label: String, val fraction: Float) : InstallState
        data class Failed(val message: String) : InstallState
        data object Done : InstallState
    }

    private val _install = MutableStateFlow<InstallState>(InstallState.Idle)
    val install: StateFlow<InstallState> = _install

    private val _installServerId = MutableStateFlow<String?>(null)
    /** Server the current install belongs to (null while idle). */
    val installServerId: StateFlow<String?> = _installServerId

    /** Stable Minecraft versions for the picker (empty list = offline / API down). */
    suspend fun fetchMcVersions(flavor: ServerFlavor): List<String> =
        runCatching { McDownloaders.stableVersions(flavor) }.getOrDefault(emptyList())

    fun terrariaReleases(): List<TerrariaInstaller.Release> = app.terrariaInstaller.releases

    /**
     * One-tap setup: installs the runtime (Termux OpenJDK / Mono) plus the game server
     * files, then registers the server. Progress is surfaced via [install].
     */
    /** One queued project from the wizard; its concrete version resolves at install time. */
    data class AddonRequest(val projectId: String, val slug: String, val title: String)

    /**
     * Full setup from the wizard: server files (or a modpack, which pins loader and version)
     * plus every queued addon. Addon failures are reported to the console and never abort
     * the install; [onDone] receives the final config (pack flavor/version included).
     */
    fun runSetup(
        config: ServerConfig,
        addons: List<AddonRequest> = emptyList(),
        pack: Modrinth.AddonVersion? = null,
        onDone: (ServerConfig) -> Unit,
    ) {
        if (_busy.value[config.id] == true) return
        _busy.value = _busy.value + (config.id to true)
        viewModelScope.launch {
            if (!installGate.tryLock()) {
                report(config.id, "Ya hay otra instalación en curso. Espera a que termine.")
                _busy.value = _busy.value - config.id
                return@launch
            }
            try {
                _installServerId.value = config.id
                _install.value = InstallState.Running("Preparando…", 0f)
                val effective = withAvailablePort(config)
                val finalConfig = if (pack != null) installPack(effective, pack) else installClassic(effective, addons)
                repo.stageSave(finalConfig)
                refresh()
                withContext(Dispatchers.IO) { repo.flush() }
                touchFs(config.id)
                _install.value = InstallState.Done
                onDone(finalConfig)
            } catch (e: Exception) {
                report(config.id, "Instalación fallida: ${friendlyMessage(e)}")
                _install.value = InstallState.Failed(friendlyMessage(e))
            } finally {
                installGate.unlock()
                _busy.value = _busy.value - config.id
            }
        }
    }

    /** New servers share the default port; pick the next free one before writing configs. */
    private fun withAvailablePort(config: ServerConfig): ServerConfig {
        val default = if (config.type == GameType.MINECRAFT) {
            ServerConfig.MINECRAFT_PORT
        } else {
            ServerConfig.TERRARIA_PORT
        }
        if (config.port != default) return config
        val used = servers.value
            .filter { it.id != config.id && it.type == config.type }
            .mapTo(HashSet()) { it.port }
        if (config.port !in used) return config
        val free = (default..default + 200).firstOrNull { it !in used } ?: return config
        report(config.id, "Puerto $default ocupado; se usará $free")
        return config.copy(port = free)
    }

    private suspend fun installClassic(config: ServerConfig, addons: List<AddonRequest>): ServerConfig {
        ensureRuntime(config)
        if (config.type == GameType.MINECRAFT) installMinecraft(config) else installTerraria(config)
        if (config.type != GameType.MINECRAFT || addons.isEmpty() || !Modrinth.supportsAddons(config.flavor)) {
            return config
        }
        val mcVersion = resolvedMcVersion(config)
        if (mcVersion.isBlank()) {
            report(config.id, "No se pudo detectar la versión de Minecraft; addons omitidos")
            return config
        }
        installAddons(config, mcVersion, addons)
        return config.copy(mcVersion = config.mcVersion.ifBlank { mcVersion })
    }

    /** Same source the installer uses, so queued addons target the version being installed. */
    private suspend fun resolvedMcVersion(config: ServerConfig): String {
        if (config.mcVersion.isNotBlank()) return config.mcVersion
        return withContext(Dispatchers.IO) {
            runCatching { McDownloaders.stableVersions(config.flavor).firstOrNull() }.getOrNull()
        }.orEmpty()
    }

    private suspend fun installAddons(config: ServerConfig, mcVersion: String, requests: List<AddonRequest>) {
        val loaders = Modrinth.loadersFor(config.flavor)
        val pending = ArrayDeque(requests)
        val visited = mutableSetOf<String>()
        var done = 0
        // Dependencies arrive without a title; one batch lookup keeps the console readable.
        val names = withContext(Dispatchers.IO) {
            runCatching { Modrinth.projectNames(pending.map { it.projectId.ifBlank { it.slug } }) }
                .getOrDefault(emptyMap())
        }
        while (pending.isNotEmpty()) {
            val request = pending.removeFirst()
            val key = request.projectId.ifBlank { request.slug }
            if (!visited.add(key)) continue
            done++
            setInstall("Addons ($done)…", 0.75f + 0.25f * done / (done + pending.size).toFloat())
            report(config.id, "Instalando ${request.title}…")
            try {
                val best = withContext(Dispatchers.IO) {
                    Modrinth.bestVersion(key, loaders, mcVersion)
                } ?: throw IllegalStateException("sin versión compatible con $mcVersion")
                val name = downloadAddonFile(config, best.fileName, best.fileUrl, best.sha1, best.size)
                report(config.id, "Instalado $name")
                best.requiredProjectIds.forEach { dependency ->
                    if (dependency !in visited) {
                        pending.addLast(AddonRequest(dependency, dependency, names[dependency] ?: dependency))
                    }
                }
            } catch (e: Exception) {
                report(config.id, "No se pudo instalar ${request.title}: ${friendlyMessage(e)}")
            }
        }
        setInstall("Addons listos", 1f)
    }

    private suspend fun installPack(config: ServerConfig, pack: Modrinth.AddonVersion): ServerConfig {
        val dir = repo.rootDirFor(config.id)
        val index = ModpackInstaller.readIndex(pack, dir) { label, fraction ->
            setInstall(label, fraction * 0.15f)
        }
        report(config.id, "Modpack ${index.name}: ${index.flavor.label} ${index.mcVersion}")
        ensureRuntime(config.copy(mcVersion = index.mcVersion))
        val javaPath = app.runtimeInstaller.javaExecutable()?.absolutePath
        val warnings = ModpackInstaller.installInto(index, dir, javaPath) { label, fraction ->
            setInstall(label, 0.15f + fraction * 0.8f)
        }
        warnings.forEach { report(config.id, it) }
        touchFs(config.id)
        report(config.id, "Modpack instalado ✓ (${index.files.size} archivos)")
        return config.copy(flavor = index.flavor, mcVersion = index.mcVersion)
    }

    /** Installs the game server files (and its runtime) for [config]. */
    private suspend fun installServer(config: ServerConfig) {
        ensureRuntime(config)
        if (config.type == GameType.MINECRAFT) installMinecraft(config) else installTerraria(config)
    }

    /** Installs the interpreter only when missing, outdated, or built for another ABI. */
    private suspend fun ensureRuntime(config: ServerConfig) {
        // Native engines (Pumpkin) do not use Java at all.
        if (config.type == GameType.MINECRAFT && !config.flavor.requiresJvm) return
        if (app.runtimeInstaller.needsRebuild() && app.processHost.runningIds().isNotEmpty()) {
            throw IllegalStateException("Detén los servidores antes de actualizar el runtime.")
        }
        // Java and Mono share one prefix, so rebuilding it for one drops the other.
        val hadJava = app.runtimeInstaller.isJavaInstalled()
        val hadMono = app.runtimeInstaller.isMonoInstalled()
        var javaMajor = 0
        var mcVersion = ""
        if (config.type == GameType.MINECRAFT) {
            mcVersion = resolvedMcVersion(config)
            javaMajor = requiredJavaMajor(mcVersion)
            val installed = app.runtimeInstaller.installedJavaMajor()
            if (installed == null || installed < javaMajor) {
                report(config.id, "Instalando Java $javaMajor…")
                withContext(Dispatchers.IO) {
                    app.runtimeInstaller.installJava(mcVersion, javaMajor) { name, fraction ->
                        setInstall("Java: $name", fraction * 0.7f)
                    }
                }
            }
        } else if (!hadMono) {
            report(config.id, "Instalando el runtime de Mono…")
            withContext(Dispatchers.IO) {
                app.runtimeInstaller.installMono { name, fraction ->
                    setInstall("Mono: $name", fraction * 0.6f)
                }
            }
        }
        restoreRuntime(config, java = hadJava, mono = hadMono, mcVersion = mcVersion, javaMajor = javaMajor)

        // A server must not be reported as installed if the interpreter it needs is unusable:
        // it would only fail later with an opaque exec error.
        if (config.type == GameType.MINECRAFT && config.flavor.requiresJvm) {
            val installed = app.runtimeInstaller.installedJavaMajor()
            if (!app.runtimeInstaller.isJavaInstalled() || installed == null || installed < javaMajor) {
                throw IllegalStateException("Java $javaMajor no quedó instalado correctamente")
            }
        }
        if (config.type == GameType.TERRARIA && !app.runtimeInstaller.isMonoInstalled()) {
            throw IllegalStateException("Mono no quedó instalado correctamente")
        }
    }

    /** Exact major from Mojang's metadata, with an offline-safe fallback. */
    private suspend fun requiredJavaMajor(mcVersion: String): Int {
        val fallback = app.runtimeInstaller.recommendedJavaMajor(mcVersion)
        val installed = app.runtimeInstaller.installedJavaMajor()
        if (installed != null && installed >= fallback) return fallback
        return withContext(Dispatchers.IO) {
            runCatching { McDownloaders.requiredJavaMajor(mcVersion) }.getOrNull()
        } ?: fallback
    }

    /**
     * Rebuilds an interpreter that the other runtime's install removed. Failures propagate:
     * continuing would leave the server marked as installed but unable to start.
     */
    private suspend fun restoreRuntime(
        config: ServerConfig,
        java: Boolean,
        mono: Boolean,
        mcVersion: String,
        javaMajor: Int,
    ) {
        if (java && !app.runtimeInstaller.isJavaInstalled()) {
            report(config.id, "Restaurando Java…")
            withContext(Dispatchers.IO) {
                app.runtimeInstaller.installJava(mcVersion, javaMajor.takeIf { it > 0 }) { name, fraction ->
                    setInstall("Java: $name", 0.7f + fraction * 0.3f)
                }
            }
        }
        if (mono && !app.runtimeInstaller.isMonoInstalled()) {
            report(config.id, "Restaurando Mono…")
            withContext(Dispatchers.IO) {
                app.runtimeInstaller.installMono { name, fraction ->
                    setInstall("Mono: $name", 0.7f + fraction * 0.3f)
                }
            }
        }
    }

    private suspend fun installMinecraft(config: ServerConfig) {
        val javaPath = if (config.flavor.requiresJvm) {
            app.runtimeInstaller.javaExecutable()?.absolutePath
        } else {
            null
        }
        val base = if (config.flavor.requiresJvm) 0.75f else 0f
        val span = if (config.flavor.requiresJvm) 0.25f else 1f
        withContext(Dispatchers.IO) {
            McDownloaders.install(
                flavor = config.flavor,
                mcVersion = config.mcVersion,
                dir = repo.rootDirFor(config.id),
                javaPath = javaPath,
                onProgress = { label, fraction ->
                    setInstall(label.ifBlank { "Descargando ${config.flavor.label}…" }, base + span * fraction)
                },
            )
        }
        report(config.id, "${config.flavor.label} instalado ✓")
    }

    private suspend fun installTerraria(config: ServerConfig) {
        val release = app.terrariaInstaller.release(config.terrariaBuild)
        report(config.id, "Descargando servidor de Terraria ${release.label}…")
        withContext(Dispatchers.IO) {
            app.terrariaInstaller.installInto(repo.rootDirFor(config.id), config.terrariaBuild) { _, fraction ->
                setInstall("Servidor de Terraria…", 0.6f + 0.4f * fraction)
            }
        }
        report(config.id, "Instalación completa ✓")
    }

    private fun setInstall(label: String, fraction: Float) {
        _install.value = InstallState.Running(label, fraction.coerceIn(0f, 1f))
    }

    private fun report(id: String, message: String) {
        console.append(id, ConsoleLine("> $message", isSystem = true))
    }
}
