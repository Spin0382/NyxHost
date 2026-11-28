package com.serverbox.ui

import androidx.compose.foundation.background
import com.serverbox.ui.theme.GoogleSansCode
import com.serverbox.ui.theme.ambientGlow
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serverbox.data.ConsoleLine
import com.serverbox.download.Modrinth
import com.serverbox.model.GameType
import com.serverbox.ui.theme.PillShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Backward travel (px) a drag must net before it counts as "reading history". */
private const val DRAG_PAUSE_SLOP_PX = 24

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerDetailScreen(
    vm: AppViewModel,
    id: String,
    onBack: () -> Unit,
    onOpenFiles: (String) -> Unit,
    onOpenSettings: (String) -> Unit,
    onOpenMods: (String) -> Unit,
) {
    val servers by vm.servers.collectAsStateWithLifecycle()
    val runningMap by vm.running.collectAsStateWithLifecycle()
    val fsRevision by remember(id) { vm.fsRevision(id) }.collectAsStateWithLifecycle()
    val install by vm.install.collectAsStateWithLifecycle()
    val installServerId by vm.installServerId.collectAsStateWithLifecycle()
    var showDelete by rememberSaveable { mutableStateOf(false) }
    var showTunnel by rememberSaveable { mutableStateOf(false) }

    val config = servers.firstOrNull { it.id == id }
    if (config == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }

    val isRunning = runningMap[id] == true
    // Seeded on first composition, refreshed off the main thread on every fs revision.
    var installed by remember(id) { mutableStateOf(vm.isServerInstalled(id)) }
    LaunchedEffect(id, fsRevision) {
        installed = withContext(Dispatchers.IO) { vm.isServerInstalled(id) }
    }
    // Derived so download progress ticks do not recompose the whole screen.
    val isInstalling by remember(id) {
        derivedStateOf {
            installServerId == id &&
                (install is AppViewModel.InstallState.Running || install is AppViewModel.InstallState.Failed)
        }
    }
    val needsDownload = !installed
    val context = LocalContext.current
    var showBatteryPrompt by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(isRunning) {
        if (isRunning && !vm.batteryPromptSeen()) showBatteryPrompt = true
    }

    var dirSizeLabel by remember(id, fsRevision) { mutableStateOf("") }
    LaunchedEffect(id, fsRevision) {
        val bytes = withContext(Dispatchers.IO) { vm.dirSize(id) }
        dirSizeLabel = formatBytes(bytes)
    }

    // Halo bajo el Scaffold: dos planos de luz que cambian de color con el servidor.
    Box(modifier = Modifier.fillMaxSize().ambientGlow(isRunning)) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            config.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                        }
                    },
                    actions = {
                        IconButton(onClick = { showTunnel = true }) {
                            Icon(
                                Icons.Default.Public,
                                contentDescription = "Túnel",
                            )
                        }
                        IconButton(onClick = { onOpenFiles(id) }) {
                            Icon(
                                Icons.Outlined.FolderOpen,
                                contentDescription = "Archivos del servidor",
                            )
                        }
                        IconButton(onClick = { onOpenSettings(id) }) {
                            Icon(
                                Icons.Default.Settings,
                                contentDescription = "Ajustes del servidor",
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                )
            },
        ) { padding ->
            // Con el teclado abierto la cabecera e info se comen el alto y la consola
            // quedaba en dos líneas: mientras el IME esté visible se pliegan y la consola
            // crece. Se mira el IME y no el foco: "atrás" cierra el teclado sin quitar foco.
            @OptIn(ExperimentalLayoutApi::class)
            val typing = WindowInsets.isImeVisible
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .imePadding()
                    .padding(horizontal = 12.dp),
            ) {
                AnimatedVisibility(
                    visible = !typing,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Column {
                        ServerHero(
                            config = config,
                            isRunning = isRunning,
                            canDownload = needsDownload,
                            downloadEnabled = !isInstalling,
                            onToggle = { if (isRunning) vm.stop(id) else vm.start(id) },
                            onDownload = { vm.downloadServer(id) },
                            onOpenMods = { onOpenMods(id) },
                            onDelete = { showDelete = true },
                        )

                        Spacer(Modifier.height(12.dp))

                        InfoCard(
                            software = if (config.type == GameType.MINECRAFT) config.flavor.label else "Terraria",
                            port = config.port,
                            size = if (dirSizeLabel.isEmpty()) "…" else dirSizeLabel,
                            extra = if (config.type == GameType.MINECRAFT) "${config.memoryMb} MB RAM" else "",
                        )

                        Spacer(Modifier.height(12.dp))
                    }
                }

                if (isInstalling) {
                    InstallSection(vm = vm, onRetry = { vm.downloadServer(id) })
                    Spacer(Modifier.weight(1f))
                    Spacer(Modifier.height(12.dp))
                } else {
                    ConsoleSection(
                        vm = vm,
                        id = id,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    CommandBar(
                        enabled = isRunning,
                        onSend = { command -> vm.sendCommand(id, command) },
                    )
                    Spacer(Modifier.height(12.dp))
                }
            }
    }
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text("Eliminar \"${config.name}\"?") },
            text = { Text("Se borrará la carpeta del servidor, su mundo y sus archivos. Esta acción no se puede deshacer.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDelete = false
                        vm.delete(id)
                        onBack()
                    },
                ) {
                    Text("Eliminar", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDelete = false }) { Text("Cancelar") }
            },
        )
    }

    if (showTunnel) {
        TunnelSheet(
            vm = vm,
            onDismiss = { showTunnel = false },
            initialServerId = id,
        )
    }

    if (showBatteryPrompt) {
        BatteryOptimizationDialog(
            onAllow = {
                openBatterySettings(context)
                vm.markBatteryPromptSeen()
                showBatteryPrompt = false
            },
            onDismiss = {
                vm.markBatteryPromptSeen()
                showBatteryPrompt = false
            },
        )
    }
}

@Composable
private fun BatteryOptimizationDialog(onAllow: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mantén el servidor activo") },
        text = {
            Text("Sin esta excepción, Android puede suspender el servidor con la pantalla apagada.")
        },
        confirmButton = {
            TextButton(onClick = onAllow) {
                Text("Desactivar", color = MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Ahora no") }
        },
    )
}

private fun openBatterySettings(context: Context) {
    val request = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val opened = runCatching { context.startActivity(request) }.isSuccess
    if (!opened) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

/** Server header: status, logo, name and the one primary + few secondary actions. */
@Composable
private fun ServerHero(
    config: com.serverbox.model.ServerConfig,
    isRunning: Boolean,
    canDownload: Boolean,
    downloadEnabled: Boolean,
    onToggle: () -> Unit,
    onDownload: () -> Unit,
    onOpenMods: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LogoTile(logoRes = serverLogoRes(config), size = 56.dp, highlighted = isRunning)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = config.name,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = buildString {
                            if (config.type == GameType.MINECRAFT) {
                                append(config.flavor.label)
                                if (config.mcVersion.isNotBlank()) {
                                    append(" ")
                                    append(config.mcVersion)
                                }
                            } else {
                                append("Terraria")
                            }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onToggle,
                    shape = PillShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isRunning) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primary,
                        contentColor = if (isRunning) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimary,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Icon(
                        imageVector = if (isRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (isRunning) "Detener" else "Iniciar",
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                Spacer(Modifier.width(10.dp))
                if (canDownload) {
                    HeroIconButton(
                        icon = Icons.Default.FileDownload,
                        description = "Descargar servidor",
                        enabled = downloadEnabled,
                        onClick = onDownload,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                if (config.type == GameType.MINECRAFT && Modrinth.supportsAddons(config.flavor)) {
                    HeroIconButton(
                        icon = Icons.Default.Extension,
                        description = if (Modrinth.isPluginFlavor(config.flavor)) {
                            "Plugins del servidor"
                        } else {
                            "Mods del servidor"
                        },
                        onClick = onOpenMods,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                HeroIconButton(
                    icon = Icons.Default.Delete,
                    description = "Eliminar servidor",
                    onClick = onDelete,
                )
            }
        }
    }
}

@Composable
private fun HeroIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(48.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Icon(
            icon,
            contentDescription = description,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun InfoCard(software: String, port: Int, size: String, extra: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Stat("Software", software)
                Stat("Puerto local", port.toString())
                Stat("Tamaño", size)
            }
            if (extra.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = extra,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Leaf collector: only this card recomposes on download progress ticks. */
@Composable
private fun InstallSection(vm: AppViewModel, onRetry: () -> Unit) {
    val install by vm.install.collectAsStateWithLifecycle()
    InstallProgressCard(state = install, onRetry = onRetry)
}

@Composable
private fun ConsoleSection(vm: AppViewModel, id: String, modifier: Modifier = Modifier) {
    // Collecting here keeps console updates from recomposing the hero and command bar.
    val versions = remember(id) { vm.consoleVersion(id) }
    // A busy server can bump the version dozens of times per second. Conflate to 10 Hz so
    // the 2000-line snapshot copy stays bounded; the state flow keeps the latest value
    // during the pause, so auto-scroll lags at most 100 ms.
    val throttled = remember(versions) {
        flow {
            versions.collect {
                emit(it)
                delay(CONSOLE_REFRESH_MS)
            }
        }
    }
    val version by throttled.collectAsStateWithLifecycle(initialValue = versions.value)
    val lines = remember(version) { vm.consoleSnapshot(id) }
    ConsoleView(lines = lines, onClear = { vm.clearConsole(id) }, modifier = modifier)
}

private const val CONSOLE_REFRESH_MS = 100L

@Composable
private fun ConsoleView(
    lines: List<ConsoleLine>,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()

    // Following is decided by the user's own gestures only, and a gesture is judged as
    // a whole when the finger lifts. Per-frame position deltas are not reliable:
    // programmatic scrolls, appended items, viewport resizes and the overscroll bounce
    // all move the visible index around, which used to latch "not following" while the
    // user did nothing (console silently stopped auto-scrolling after a while).
    var follow by remember { mutableStateOf(true) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(listState) {
        var dragStartIndex = listState.firstVisibleItemIndex
        var dragStartOffset = listState.firstVisibleItemScrollOffset
        coroutineScope {
            launch {
                listState.interactionSource.interactions.collect { interaction ->
                    when (interaction) {
                        is DragInteraction.Start -> {
                            dragging = true
                            dragStartIndex = listState.firstVisibleItemIndex
                            dragStartOffset = listState.firstVisibleItemScrollOffset
                        }
                        is DragInteraction.Stop -> {
                            dragging = false
                            val index = listState.firstVisibleItemIndex
                            val offset = listState.firstVisibleItemScrollOffset
                            when {
                                // The whole gesture went up the history: user is reading.
                                index < dragStartIndex ||
                                    (index == dragStartIndex &&
                                        offset < dragStartOffset - DRAG_PAUSE_SLOP_PX) ->
                                    follow = false
                                // Or it ended at the newest output: follow again.
                                !listState.canScrollForward -> follow = true
                            }
                        }
                        is DragInteraction.Cancel -> dragging = false
                    }
                }
            }
            launch {
                snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                    .collect {
                        // Back at the end (fling, clear, resize) following resumes.
                        if (!listState.canScrollForward) follow = true
                    }
            }
        }
    }
    // Stable ids keep the key changing even when the ring buffer is full. While the
    // finger is down the list belongs to the user; on release it snaps back if following.
    LaunchedEffect(lines.lastOrNull()?.id, follow, dragging) {
        if (follow && !dragging && lines.isNotEmpty()) {
            listState.scrollToItem(lines.lastIndex)
        }
    }
    LaunchedEffect(lines.isEmpty()) {
        if (lines.isEmpty()) follow = true
    }

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Consola",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                )
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = {
                        follow = true
                        onClear()
                    },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        Icons.Default.Clear,
                        contentDescription = "Limpiar consola",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                if (lines.isEmpty()) {
                    Text(
                        "Sin salida.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(20.dp),
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        items(lines, key = { it.id }, contentType = { 0 }) { line ->
                            Text(
                                text = line.text,
                                color = when {
                                    line.isError -> MaterialTheme.colorScheme.error
                                    line.isSystem -> MaterialTheme.colorScheme.tertiary
                                    else -> MaterialTheme.colorScheme.onSurface
                                },
                                fontFamily = GoogleSansCode,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                            )
                        }
                    }
                    if (!follow) {
                        FilledIconButton(
                            onClick = { follow = true },
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(12.dp)
                                .size(34.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.primary,
                            ),
                        ) {
                            Icon(
                                Icons.Default.KeyboardArrowDown,
                                contentDescription = "Ir al final de la consola",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommandBar(enabled: Boolean, onSend: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val submit = {
        if (text.isNotBlank()) {
            onSend(text)
            text = ""
        }
        Unit
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.weight(1f),
            singleLine = true,
            enabled = enabled,
            placeholder = { Text(if (enabled) "Comando…" else "Servidor detenido") },
            shape = MaterialTheme.shapes.medium,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { submit() }),
        )
        FilledIconButton(
            onClick = { submit() },
            enabled = enabled,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
        ) {
            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Enviar comando")
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    bytes >= 1L shl 10 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
