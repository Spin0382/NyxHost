package com.serverbox.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serverbox.download.Modrinth
import com.serverbox.model.GameType
import com.serverbox.model.ServerConfig
import com.serverbox.ui.theme.PillShape
import kotlinx.coroutines.flow.map

private val SettingsPill = PillShape

private val MC_GAMEMODE_LABELS = linkedMapOf(
    "survival" to "Supervivencia",
    "creative" to "Creativo",
    "adventure" to "Aventura",
    "spectator" to "Espectador",
)

private val MC_DIFFICULTY_LABELS = linkedMapOf(
    "peaceful" to "Pacífico",
    "easy" to "Fácil",
    "normal" to "Normal",
    "hard" to "Difícil",
)

/**
 * In-app editor for the values that end up in server.properties / serverconfig.txt /
 * pumpkin.toml, so the user no longer needs the file manager to tweak a server.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ServerSettingsScreen(
    vm: AppViewModel,
    id: String,
    onBack: () -> Unit,
    onOpenFiles: (String) -> Unit,
    onOpenMods: (String) -> Unit,
) {
    val servers by vm.servers.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    // Mapped to a boolean so tunnel polling does not recompose the settings screen.
    val tunnelUsesThis by remember(id) {
        vm.playit.map { it.running && it.serverId == id }
    }.collectAsStateWithLifecycle(initialValue = false)
    val config = servers.firstOrNull { it.id == id }

    if (config == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }

    val isMinecraft = config.type == GameType.MINECRAFT
    val isRunning = running[id] == true
    val requiresJvm = isMinecraft && config.flavor.requiresJvm
    val terrariaLabel = if (isMinecraft) {
        ""
    } else {
        vm.terrariaReleases().firstOrNull { it.build == config.terrariaBuild }?.label ?: config.terrariaBuild
    }

    var name by rememberSaveable(config.id) { mutableStateOf(config.name) }
    var port by rememberSaveable(config.id) { mutableStateOf(config.port.toString()) }
    var players by rememberSaveable(config.id) { mutableStateOf(config.maxPlayers.toString()) }
    val memory = rememberSaveable(config.id) { mutableStateOf(config.memoryMb.toFloat()) }
    var motd by rememberSaveable(config.id) { mutableStateOf(config.motd) }
    var seed by rememberSaveable(config.id) { mutableStateOf(config.seed) }
    var password by rememberSaveable(config.id) { mutableStateOf(config.password) }
    var gameMode by rememberSaveable(config.id) { mutableStateOf(config.gameMode) }
    var difficulty by rememberSaveable(config.id) { mutableStateOf(config.difficulty) }
    var pvp by rememberSaveable(config.id) { mutableStateOf(config.pvp) }
    var onlineMode by rememberSaveable(config.id) { mutableStateOf(config.onlineMode) }
    var worldSize by rememberSaveable(config.id) { mutableStateOf(config.terrariaWorldSize) }
    var terrariaDifficulty by rememberSaveable(config.id) { mutableStateOf(config.terrariaDifficulty) }

    val portValue = port.toIntOrNull()
    val playersValue = players.toIntOrNull()
    val maxPlayersLimit = if (isMinecraft) 500 else 255
    val portError = portValue == null || portValue !in 1..65535
    val playersError = playersValue == null || playersValue !in 1..maxPlayersLimit
    val canSave = name.isNotBlank() && !portError && !playersError
    val portChangedUnderTunnel = tunnelUsesThis && portValue != null && portValue != config.port

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "Ajustes",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            name.ifBlank { config.name },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding(),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                Spacer(Modifier.height(8.dp))
                SettingsHeader(
                    config = config,
                    displayName = name.ifBlank { config.name },
                    versionLabel = if (isMinecraft) {
                        config.mcVersion.ifBlank { "Última" }
                    } else {
                        terrariaLabel
                    },
                    isRunning = isRunning,
                    memoryMb = { memory.value.toInt() },
                    maxPlayers = playersValue ?: config.maxPlayers,
                )

                if (isRunning) {
                    Spacer(Modifier.height(12.dp))
                    RunningBanner()
                }

                Spacer(Modifier.height(20.dp))
                SettingsSectionLabel("Juego")
                SettingsCard {
                    if (isMinecraft) {
                        SettingsField(
                            label = "Mensaje del día (MOTD)",
                            value = motd,
                            onValueChange = { motd = it },
                            placeholder = "Mi servidor de Minecraft",
                        )
                        SettingsField(
                            label = "Semilla del mundo",
                            value = seed,
                            onValueChange = { seed = it },
                            placeholder = "Aleatoria",
                        )
                        DropdownField(
                            label = "Modo de juego",
                            options = MC_GAMEMODE_LABELS.values.toList(),
                            selected = MC_GAMEMODE_LABELS[gameMode] ?: gameMode,
                            onSelect = { label ->
                                MC_GAMEMODE_LABELS.entries.firstOrNull { it.value == label }
                                    ?.let { gameMode = it.key }
                            },
                        )
                        DropdownField(
                            label = "Dificultad",
                            options = MC_DIFFICULTY_LABELS.values.toList(),
                            selected = MC_DIFFICULTY_LABELS[difficulty] ?: difficulty,
                            onSelect = { label ->
                                MC_DIFFICULTY_LABELS.entries.firstOrNull { it.value == label }
                                    ?.let { difficulty = it.key }
                            },
                        )
                        SettingsSwitch(
                            title = "PvP",
                            checked = pvp,
                            onCheckedChange = { pvp = it },
                        )
                        SettingsSwitch(
                            title = "Permitir cuentas no premium",
                            checked = !onlineMode,
                            onCheckedChange = { onlineMode = !it },
                        )
                    } else {
                        SettingsField(
                            label = "Mensaje del día (MOTD)",
                            value = motd,
                            onValueChange = { motd = it },
                            placeholder = "Servidor con ServerBox",
                        )
                        SettingsField(
                            label = "Contraseña",
                            value = password,
                            onValueChange = { password = it },
                            placeholder = "Sin contraseña",
                        )
                        SettingsField(
                            label = "Semilla del mundo",
                            value = seed,
                            onValueChange = { seed = it },
                            placeholder = "Aleatoria",
                        )
                        DropdownField(
                            label = "Tamaño del mundo",
                            options = ServerConfig.TERRARIA_SIZES,
                            selected = ServerConfig.TERRARIA_SIZES[worldSize.coerceIn(1, 3) - 1],
                            onSelect = { label ->
                                worldSize = ServerConfig.TERRARIA_SIZES.indexOf(label) + 1
                            },
                        )
                        DropdownField(
                            label = "Dificultad",
                            options = ServerConfig.TERRARIA_DIFFICULTIES,
                            selected = ServerConfig.TERRARIA_DIFFICULTIES[terrariaDifficulty.coerceIn(0, 3)],
                            onSelect = { label ->
                                terrariaDifficulty = ServerConfig.TERRARIA_DIFFICULTIES.indexOf(label)
                            },
                        )
                        SettingsHint("Tamaño y dificultad solo se aplican al crear un mundo nuevo.")
                    }
                }

                Spacer(Modifier.height(20.dp))
                SettingsSectionLabel("Servidor")
                SettingsCard {
                    SettingsField(
                        label = "Nombre",
                        value = name,
                        onValueChange = { name = it },
                        placeholder = "Mi servidor",
                    )
                    SettingsField(
                        label = "Puerto local",
                        value = port,
                        onValueChange = { port = it.filter(Char::isDigit).take(5) },
                        placeholder = if (isMinecraft) "25565" else "7777",
                        numeric = true,
                        supporting = when {
                            portError -> "Usa un puerto entre 1 y 65535."
                            portChangedUnderTunnel ->
                                "El túnel activo apunta al puerto ${config.port}; actualízalo también en playit.gg."
                            else -> null
                        },
                        isError = portError,
                    )
                    SettingsField(
                        label = "Jugadores máx.",
                        value = players,
                        onValueChange = { players = it.filter(Char::isDigit).take(3) },
                        placeholder = "20",
                        numeric = true,
                        supporting = if (playersError) "Usa un valor entre 1 y $maxPlayersLimit." else null,
                        isError = playersError,
                    )
                    if (requiresJvm) {
                        MemorySection(memory = memory)
                    }
                }

                Spacer(Modifier.height(20.dp))
                SettingsSectionLabel("Mantenimiento")
                SettingsCard {
                    SettingsActionRow(
                        title = "Archivos del servidor",
                        onClick = { onOpenFiles(id) },
                    )
                    if (isMinecraft && Modrinth.supportsAddons(config.flavor)) {
                        SettingsActionRow(
                            title = if (Modrinth.isPluginFlavor(config.flavor)) "Plugins" else "Mods",
                            onClick = { onOpenMods(id) },
                        )
                    }
                }

                Spacer(Modifier.height(20.dp))
            }

            Surface(
                color = MaterialTheme.colorScheme.background,
                shadowElevation = 12.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Button(
                        onClick = {
                            val updated = config.copy(
                                name = name.trim(),
                                port = portValue ?: config.port,
                                maxPlayers = playersValue ?: config.maxPlayers,
                                memoryMb = memory.value.toInt(),
                                motd = motd.trim(),
                                seed = seed.trim(),
                                password = password,
                                gameMode = gameMode,
                                difficulty = difficulty,
                                pvp = pvp,
                                onlineMode = onlineMode,
                                terrariaWorldSize = worldSize.coerceIn(1, 3),
                                terrariaDifficulty = terrariaDifficulty.coerceIn(0, 3),
                            )
                            vm.updateServer(updated)
                            onBack()
                        },
                        enabled = canSave,
                        shape = SettingsPill,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp),
                    ) {
                        Text("Guardar cambios")
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsHeader(
    config: ServerConfig,
    displayName: String,
    versionLabel: String,
    isRunning: Boolean,
    /** Deferred read so dragging the memory slider does not recompose the whole screen. */
    memoryMb: () -> Int,
    maxPlayers: Int,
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
                        displayName,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        buildString {
                            if (config.type == GameType.MINECRAFT) {
                                append(config.flavor.label)
                                if (config.mcVersion.isNotBlank()) {
                                    append(" ")
                                    append(config.mcVersion)
                                }
                            } else {
                                append("Terraria ")
                                append(versionLabel)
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
            Row(modifier = Modifier.fillMaxWidth()) {
                SettingsStat("VERSIÓN", versionLabel, Modifier.weight(1f))
                SettingsStat(
                    "MEMORIA",
                    if (config.type == GameType.MINECRAFT && config.flavor.requiresJvm) {
                        "${memoryMb()} MB"
                    } else {
                        "—"
                    },
                    Modifier.weight(1f),
                )
                SettingsStat("MÁX. JUGADORES", maxPlayers.toString(), Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun SettingsStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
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

@Composable
private fun RunningBanner() {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                "El servidor está en marcha. Los cambios se aplicarán al reiniciarlo.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun SettingsSectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
    }
}

@Composable
private fun SettingsField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    numeric: Boolean = false,
    supporting: String? = null,
    isError: Boolean = false,
) {
    Column {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = { Text(placeholder, color = MaterialTheme.colorScheme.onSurfaceVariant) },
            singleLine = true,
            isError = isError,
            supportingText = supporting?.let { { Text(it) } },
            keyboardOptions = if (numeric) {
                KeyboardOptions(keyboardType = KeyboardType.Number)
            } else {
                KeyboardOptions.Default
            },
            shape = MaterialTheme.shapes.medium,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                errorBorderColor = MaterialTheme.colorScheme.error,
                focusedTextColor = MaterialTheme.colorScheme.onSurface,
                unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                cursorColor = MaterialTheme.colorScheme.primary,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                errorContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
            // Material no asocia el Text de arriba al campo, y sin label interno el campo
            // queda sin nombre para TalkBack. Se declara aqui en vez de dentro del borde para
            // no duplicar el texto en pantalla.
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = label },
        )
    }
}

@Composable
private fun SettingsSwitch(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingsHint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SettingsActionRow(title: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.FolderOpen,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Owns the slider reads: dragging recomposes only this section, not the whole screen. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun MemorySection(memory: MutableState<Float>) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Memoria JVM",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            "${memory.value.toInt()} MB",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    AnimatedMemorySlider(
        value = memory.value,
        onValueChange = { memory.value = it },
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MemoryChip("0.5 GB", memory.value == 512f) { memory.value = 512f }
        MemoryChip("1 GB", memory.value == 1024f) { memory.value = 1024f }
        MemoryChip("2 GB", memory.value == 2048f) { memory.value = 2048f }
        MemoryChip("4 GB", memory.value == 4096f) { memory.value = 4096f }
    }
}

@Composable
private fun MemoryChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = SettingsPill,
        border = BorderStroke(
            if (selected) 1.5.dp else 1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        ),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}
