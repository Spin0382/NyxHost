package com.serverbox.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serverbox.data.AddonFiles
import com.serverbox.download.McDownloaders
import com.serverbox.download.Modrinth
import com.serverbox.download.ModrinthIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.Intent
import android.net.Uri

private const val PAGE_SIZE = 20
private val CardShape = RoundedCornerShape(20.dp)
private val PillShape = RoundedCornerShape(50)

/**
 * Mods / plugins manager for a Minecraft server, laid out like the AnvilMC screen:
 * an INSTALADO card (with "add your own file"), then the inline Modrinth browser with
 * pagination. Disabling is a rename to `.disabled`, never a delete.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddonsScreen(
    vm: AppViewModel,
    serverId: String,
    onBack: () -> Unit,
) {
    val servers by vm.servers.collectAsStateWithLifecycle()
    val fsRevision by remember(serverId) { vm.fsRevision(serverId) }.collectAsStateWithLifecycle()
    val config = servers.firstOrNull { it.id == serverId }
    if (config == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }

    val isPlugin = Modrinth.isPluginFlavor(config.flavor)
    val projectType = if (isPlugin) "plugin" else "mod"
    val loaders = remember(config.flavor) { Modrinth.loadersFor(config.flavor) }
    val dirName = if (isPlugin) AddonFiles.PLUGINS_DIR else AddonFiles.MODS_DIR
    val title = if (isPlugin) "Plugins" else "Mods"
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    // Version used to filter Modrinth; persisted at install or resolved like the installer does.
    var gameVersion by remember(serverId) { mutableStateOf(config.mcVersion) }
    LaunchedEffect(serverId, config.mcVersion) {
        if (gameVersion.isBlank()) {
            gameVersion = withContext(Dispatchers.IO) {
                runCatching { McDownloaders.stableVersions(config.flavor).firstOrNull() }.getOrNull().orEmpty()
            }
        }
    }

    var entries by remember { mutableStateOf<List<AppViewModel.FileEntry>>(emptyList()) }
    LaunchedEffect(serverId, fsRevision) {
        entries = withContext(Dispatchers.IO) { vm.listDir(serverId, dirName) }
    }
    val addonFiles = remember(entries) { entries.filter { !it.isDirectory } }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) vm.importAddons(serverId, uris)
    }

    // --- Modrinth search ------------------------------------------------------
    var query by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableIntStateOf(0) }
    var searchTick by remember { mutableIntStateOf(0) }
    var results by remember { mutableStateOf<List<Modrinth.Hit>>(emptyList()) }
    var totalHits by remember { mutableIntStateOf(0) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var installedProjects by remember { mutableStateOf<Set<String>>(emptySet()) }
    val installedNames = remember(addonFiles) { addonFiles.map { it.name.lowercase() } }

    fun isInstalled(hit: Modrinth.Hit): Boolean {
        if (hit.projectId in installedProjects) return true
        val slug = hit.slug.lowercase()
        return installedNames.any { it.startsWith(slug) }
    }

    LaunchedEffect(gameVersion) { page = 0 }
    LaunchedEffect(searchTick, gameVersion) {
        // Runs on entry too: without a query the API returns the most downloaded mods.
        val text = query.trim()
        searching = true
        searchError = null
        runCatching {
            Modrinth.search(text, projectType, loaders, gameVersion, offset = page * PAGE_SIZE, limit = PAGE_SIZE)
        }.onSuccess {
            results = it.hits
            totalHits = it.totalHits
            searchError = null
        }.onFailure {
            // A key change (e.g. the version resolving) cancels the in-flight search;
            // that is not a search failure and must never be painted as one.
            if (it is CancellationException) throw it
            results = emptyList()
            totalHits = 0
            searchError = it.message ?: "No se pudo conectar con Modrinth"
        }
        searching = false
    }

    // --- install / actions state ----------------------------------------------
    var actionTarget by remember { mutableStateOf<AppViewModel.FileEntry?>(null) }
    var deleteTarget by remember { mutableStateOf<AppViewModel.FileEntry?>(null) }
    var versionTarget by remember { mutableStateOf<Modrinth.Hit?>(null) }
    var versionOptions by remember { mutableStateOf<List<Modrinth.AddonVersion>?>(null) }
    var installingVersion by remember { mutableStateOf<String?>(null) }
    var depsProposal by remember { mutableStateOf<List<Pair<String, String>>?>(null) }

    suspend fun installVersion(hit: Modrinth.Hit, version: Modrinth.AddonVersion) {
        installingVersion = version.versionId
        runCatching { vm.installAddonFile(serverId, version.fileName, version.fileUrl, version.sha1) }
            .onSuccess { name ->
                installedProjects = installedProjects + hit.projectId
                versionTarget = null
                snackbarHostState.showSnackbar("Instalado $name")
                if (version.requiredProjectIds.isNotEmpty()) {
                    val names = withContext(Dispatchers.IO) { Modrinth.projectNames(version.requiredProjectIds) }
                    depsProposal = version.requiredProjectIds.map { it to (names[it] ?: it) }
                }
            }
            .onFailure { error ->
                if (error is CancellationException) throw error
                snackbarHostState.showSnackbar(error.message ?: "Instalación fallida")
            }
        installingVersion = null
    }

    LaunchedEffect(versionTarget) {
        val hit = versionTarget ?: return@LaunchedEffect
        versionOptions = null
        versionOptions = withContext(Dispatchers.IO) {
            runCatching { Modrinth.versions(hit.slug, loaders, gameVersion) }
                .getOrElse { error -> if (error is CancellationException) throw error; emptyList() }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                InstalledCard(
                    title = title,
                    files = addonFiles,
                    onAddOwn = { importLauncher.launch(arrayOf("*/*")) },
                    onOpenActions = { actionTarget = it },
                )
            }

            item {
                SearchCard(
                    query = query,
                    onQuery = { query = it },
                    onSearch = {
                        page = 0
                        searchTick++
                    },
                    searching = searching,
                    error = searchError,
                    version = gameVersion,
                    results = results,
                    totalHits = totalHits,
                    page = page,
                    isInstalled = ::isInstalled,
                    showInstalledSheet = { hit ->
                        versionTarget = hit
                    },
                    onInstallNow = { hit ->
                        scope.launch {
                            runCatching { Modrinth.bestVersion(hit.slug, loaders, gameVersion) }
                                .onSuccess { best ->
                                    if (best != null) installVersion(hit, best)
                                    else snackbarHostState.showSnackbar("Sin versión compatible para $gameVersion")
                                }
                                .onFailure { error ->
                                    if (error is CancellationException) throw error
                                    snackbarHostState.showSnackbar(error.message ?: "Error de red")
                                }
                        }
                    },
                    onOpenExternal = { hit ->
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse("https://modrinth.com/$projectType/${hit.slug}")),
                            )
                        }
                    },
                    onPage = { newPage ->
                        page = newPage
                        searchTick++
                    },
                )
            }
        }
    }

    actionTarget?.let { entry ->
        AddonActionsSheet(
            entry = entry,
            onDismiss = { actionTarget = null },
            onToggle = {
                vm.toggleAddon(serverId, entry.relativePath)
                actionTarget = null
            },
            onDelete = {
                deleteTarget = entry
                actionTarget = null
            },
        )
    }

    deleteTarget?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("¿Eliminar \"${AddonFiles.stripDisabled(entry.name)}\"?") },
            text = { Text("Se borrará el archivo de la carpeta $dirName/.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteEntry(serverId, entry.relativePath)
                        deleteTarget = null
                    },
                ) {
                    Text("Eliminar", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancelar") }
            },
        )
    }

    versionTarget?.let { hit ->
        VersionSheet(
            hit = hit,
            versions = versionOptions,
            installingVersion = installingVersion,
            onDismiss = { versionTarget = null },
            onInstall = { version -> scope.launch { installVersion(hit, version) } },
        )
    }

    depsProposal?.let { deps ->
        AlertDialog(
            onDismissRequest = { depsProposal = null },
            title = { Text("Dependencias requeridas") },
            text = {
                Column {
                    Text(
                        "Estos addons son necesarios para que funcione. Misma versión y loader.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    deps.forEach { (projectId, name) ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(name, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        runCatching {
                                            val best = Modrinth.bestVersion(projectId, loaders, gameVersion)
                                                ?: error("Sin versión compatible")
                                            vm.installAddonFile(serverId, best.fileName, best.fileUrl, best.sha1)
                                            installedProjects = installedProjects + projectId
                                        }.onSuccess { name ->
                                            val left = depsProposal?.filterNot { it.first == projectId }
                                            depsProposal = left?.takeIf { it.isNotEmpty() }
                                            snackbarHostState.showSnackbar("Instalado $name")
                                        }.onFailure { error ->
                                            if (error is CancellationException) throw error
                                            snackbarHostState.showSnackbar(error.message ?: "Instalación fallida")
                                        }
                                    }
                                },
                            ) {
                                Text("Instalar")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { depsProposal = null }) { Text("Cerrar") }
            },
        )
    }
}

/** Card with the installed files and the dashed "add your own" button. */
@Composable
private fun InstalledCard(
    title: String,
    files: List<AppViewModel.FileEntry>,
    onAddOwn: () -> Unit,
    onOpenActions: (AppViewModel.FileEntry) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                "INSTALADO",
                style = MaterialTheme.typography.labelMedium,
                letterSpacing = 1.5.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            if (files.isEmpty()) {
                Text(
                    "Nada por aquí todavía.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                // A modpack can ship hundreds of jars: compose only the visible rows. The
                // bounded height keeps the card look and leaves the page scroll for search.
                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    items(files, key = { it.relativePath }) { entry ->
                        InstalledRow(entry = entry, onClick = { onOpenActions(entry) })
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .dashedBorder(Color(0xFF3A403A))
                    .clickable(onClick = onAddOwn)
                    .padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Default.Upload,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "Sube tu propio ${if (title == "Plugins") "plugin" else "mod"}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun InstalledRow(entry: AppViewModel.FileEntry, onClick: () -> Unit) {
    val disabled = AddonFiles.isDisabled(entry.name)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GenericAddonIcon(disabled = disabled)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                AddonFiles.stripDisabled(entry.name),
                style = MaterialTheme.typography.bodyLarge,
                color = if (disabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (disabled) "Desactivado · ${entry.subtitle.substringBefore(" ·")}" else entry.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun GenericAddonIcon(disabled: Boolean) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Default.Extension,
            contentDescription = null,
            tint = if (disabled) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** Inline Modrinth browser: field, results and pagination footer. */
@Composable
private fun SearchCard(
    query: String,
    onQuery: (String) -> Unit,
    onSearch: () -> Unit,
    searching: Boolean,
    error: String?,
    version: String,
    results: List<Modrinth.Hit>,
    totalHits: Int,
    page: Int,
    isInstalled: (Modrinth.Hit) -> Boolean,
    showInstalledSheet: (Modrinth.Hit) -> Unit,
    onInstallNow: (Modrinth.Hit) -> Unit,
    onOpenExternal: (Modrinth.Hit) -> Unit,
    onPage: (Int) -> Unit,
) {
    val pages = if (totalHits == 0) 1 else (totalHits + PAGE_SIZE - 1) / PAGE_SIZE
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(Modifier.padding(14.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = onQuery,
                placeholder = {
                    Text("Buscar en Modrinth", color = MaterialTheme.colorScheme.onSurfaceVariant)
                },
                leadingIcon = {
                    Icon(Icons.Default.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    focusedTextColor = MaterialTheme.colorScheme.onSurface,
                    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                    cursorColor = MaterialTheme.colorScheme.primary,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            if (searching) {
                Row(
                    modifier = Modifier.padding(vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "Buscando…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            error?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }

            if (!searching && error == null && results.isEmpty() && totalHits > 0) {
                Text(
                    "Sin resultados.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }

            if (query.isBlank() && results.isNotEmpty()) {
                Text(
                    "Populares en Modrinth",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
                )
            }

            results.forEach { hit ->
                ResultRow(
                    hit = hit,
                    installed = isInstalled(hit),
                    onOpenSheet = { showInstalledSheet(hit) },
                    onInstall = { onInstallNow(hit) },
                    onOpenExternal = { onOpenExternal(hit) },
                )
            }

            if (totalHits > 0) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { onPage(page - 1) }, enabled = page > 0) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Anterior")
                    }
                    Text(
                        "Página ${page + 1} / $pages",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    IconButton(onClick = { onPage(page + 1) }, enabled = page + 1 < pages) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Siguiente")
                    }
                }
                if (version.isNotBlank()) {
                    Text(
                        "Filtrando por Minecraft $version y tu loader.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ResultRow(
    hit: Modrinth.Hit,
    installed: Boolean,
    onOpenSheet: () -> Unit,
    onInstall: () -> Unit,
    onOpenExternal: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenSheet)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RemoteIcon(hit.iconUrl, size = 42.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                hit.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                hit.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onOpenExternal) {
            Icon(
                Icons.Default.OpenInNew,
                contentDescription = "Abrir en Modrinth",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .border(
                    1.dp,
                    if (installed) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary,
                    RoundedCornerShape(12.dp),
                )
                .clickable(enabled = !installed, onClick = onInstall),
            contentAlignment = Alignment.Center,
        ) {
            when {
                installed -> Icon(
                    Icons.Default.Check,
                    contentDescription = "Instalado",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                else -> Icon(
                    Icons.Default.FileDownload,
                    contentDescription = "Instalar",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddonActionsSheet(
    entry: AppViewModel.FileEntry,
    onDismiss: () -> Unit,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
) {
    val disabled = AddonFiles.isDisabled(entry.name)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
            Text(
                AddonFiles.stripDisabled(entry.name),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(12.dp))
            SheetActionRow(
                text = if (disabled) "Activar" else "Desactivar",
                onClick = onToggle,
            )
            SheetActionRow(text = "Eliminar", danger = true, onClick = onDelete)
        }
    }
}

@Composable
private fun SheetActionRow(text: String, danger: Boolean = false, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (danger) {
            Icon(
                Icons.Default.Delete,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(12.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VersionSheet(
    hit: Modrinth.Hit,
    versions: List<Modrinth.AddonVersion>?,
    installingVersion: String?,
    onDismiss: () -> Unit,
    onInstall: (Modrinth.AddonVersion) -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
            Text(
                hit.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                "Elige una versión compatible",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            when {
                versions == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "Consultando versiones…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                versions.isEmpty() -> Text(
                    "No hay versiones compatibles con tu loader y versión.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                else -> versions.take(30).forEach { version ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = installingVersion == null) { onInstall(version) }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                version.versionNumber,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                "${version.stability} · ${humanSize(version.size)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (installingVersion == version.versionId) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(
                                Icons.Default.FileDownload,
                                contentDescription = "Instalar",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun RemoteIcon(url: String?, size: Dp) {
    val context = LocalContext.current
    var bitmap by remember(url) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(url) {
        bitmap = url?.let { ModrinthIcons.load(context, it) }
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(size / 3.5f))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                Icons.Default.Extension,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(size * 0.45f),
            )
        }
    }
}

private fun Modifier.dashedBorder(color: Color, radius: Dp = 14.dp): Modifier = drawBehind {
    drawRoundRect(
        color = color,
        cornerRadius = CornerRadius(radius.toPx()),
        style = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))),
    )
}

private fun humanSize(bytes: Long): String = when {
    bytes >= 1_048_576 -> "%.1f MB".format(bytes / 1_048_576f)
    bytes >= 1024 -> "%.0f KB".format(bytes / 1024f)
    else -> "$bytes B"
}
