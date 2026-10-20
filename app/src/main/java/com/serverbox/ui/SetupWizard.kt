package com.serverbox.ui

import androidx.annotation.DrawableRes
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.derivedStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.serverbox.R
import com.serverbox.download.McDownloaders
import com.serverbox.download.Modrinth
import com.serverbox.model.GameType
import com.serverbox.model.ServerConfig
import com.serverbox.model.ServerFlavor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val LATEST = "Última"

private val CardShape = RoundedCornerShape(22.dp)
private val PillShape = RoundedCornerShape(50)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SetupWizard(
    vm: AppViewModel,
    onFinished: (ServerConfig) -> Unit,
    /** "Nuevo servidor" mode: no setup banner, closable, same steps as the first-run wizard. */
    creating: Boolean = false,
    onDismiss: () -> Unit = {},
) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    // Stable across retries/recreations so progress from a previous wizard cannot leak in.
    val wizardId = rememberSaveable { ServerConfig.newId() }
    var gameIndex by rememberSaveable { mutableIntStateOf(-1) }
    var flavorName by rememberSaveable { mutableStateOf(ServerFlavor.PAPER.name) }
    var version by rememberSaveable { mutableStateOf(LATEST) }
    var terrariaBuild by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var players by rememberSaveable { mutableStateOf("20") }
    // Hoisted state: the slider recomposes only its leaf section, not the whole wizard.
    val memory = rememberSaveable { mutableFloatStateOf(1024f) }
    var motd by rememberSaveable { mutableStateOf("") }
    var seed by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var gameMode by rememberSaveable { mutableStateOf("survival") }
    var mcDifficulty by rememberSaveable { mutableStateOf("easy") }
    var onlineMode by rememberSaveable { mutableStateOf(false) }
    var terrariaSize by rememberSaveable { mutableIntStateOf(2) }
    var terrariaDifficulty by rememberSaveable { mutableIntStateOf(0) }

    // Queued mods/plugins (resolved against the final flavor and version at install time).
    var browsed by remember { mutableStateOf<List<AppViewModel.AddonRequest>>(emptyList()) }
    var presetDisabled by remember { mutableStateOf<Set<String>>(emptySet()) }
    var packHit by remember { mutableStateOf<Modrinth.Hit?>(null) }
    var packVersion by remember { mutableStateOf<Modrinth.AddonVersion?>(null) }
    var pickerMode by remember { mutableStateOf<WizardPicker?>(null) }
    var pickerVersion by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    val install by vm.install.collectAsStateWithLifecycle()
    val installServerId by vm.installServerId.collectAsStateWithLifecycle()

    val isMinecraft = gameIndex == 0
    val flavor = ServerFlavor.valueOf(flavorName)
    // Derived so per-tick progress updates do not recompose the wizard.
    val installing by remember(wizardId) {
        derivedStateOf {
            installServerId == wizardId && install is AppViewModel.InstallState.Running
        }
    }

    val hasPack = packHit != null && packVersion != null
    // With a pack the loader comes from the pack, not from the flavor picker.
    val installFlavor = packVersion?.let {
        loaderFromName(it.loaders.firstOrNull().orEmpty()) ?: ServerFlavor.FABRIC
    } ?: flavor
    // A modpack pins loader and version; native engines only support their latest release.
    val steps = remember(isMinecraft, hasPack, flavor.selectableMcVersion) {
        when {
            !isMinecraft -> listOf(WizardStep.GAME, WizardStep.CONFIG, WizardStep.VERSION)
            hasPack || !flavor.selectableMcVersion ->
                listOf(WizardStep.GAME, WizardStep.SOFTWARE, WizardStep.CONFIG)
            else -> listOf(WizardStep.GAME, WizardStep.SOFTWARE, WizardStep.CONFIG, WizardStep.VERSION)
        }
    }
    LaunchedEffect(steps.size) {
        if (step > steps.lastIndex) step = steps.lastIndex
    }
    val current = steps.getOrElse(step) { steps.last() }
    val presetQueue = remember(flavor, hasPack, presetDisabled) {
        if (flavor == ServerFlavor.FABRIC && !hasPack) {
            OPTIMIZATION_MODS.filter { it.slug !in presetDisabled }
        } else {
            emptyList()
        }
    }
    val queuedKeys = remember(presetQueue, browsed) {
        buildSet {
            presetQueue.forEach { add(it.slug) }
            browsed.forEach {
                add(it.projectId)
                add(it.slug)
            }
        }
    }

    LaunchedEffect(pickerMode) {
        if (pickerMode == WizardPicker.ADDONS && isMinecraft) {
            pickerVersion = withContext(Dispatchers.IO) {
                runCatching { McDownloaders.stableVersions(flavor).firstOrNull() }
                    .getOrElse { error -> if (error is CancellationException) throw error; null }
                    .orEmpty()
            }
        }
    }

    val buildConfig: (ServerFlavor, String) -> ServerConfig = { cfgFlavor, cfgVersion ->
        val maxPlayersLimit = if (isMinecraft) 500 else 255
        ServerConfig.create(
            id = wizardId,
            name = name.ifBlank { "Mi servidor" },
            type = if (isMinecraft) GameType.MINECRAFT else GameType.TERRARIA,
            memoryMb = memory.floatValue.toInt().coerceIn(256, 8192),
            maxPlayers = (players.toIntOrNull() ?: 20).coerceIn(1, maxPlayersLimit),
            flavor = cfgFlavor,
            mcVersion = cfgVersion,
            terrariaBuild = terrariaBuild,
            motd = motd,
            seed = seed,
            password = password,
            gameMode = gameMode,
            difficulty = mcDifficulty,
            onlineMode = onlineMode,
            terrariaWorldSize = terrariaSize,
            terrariaDifficulty = terrariaDifficulty,
        )
    }

    val startInstall: (Modrinth.AddonVersion?) -> Unit = { pack ->
        if (pack != null) {
            val packFlavor = loaderFromName(pack.loaders.firstOrNull().orEmpty())
                ?: ServerFlavor.FABRIC
            val packMc = pack.gameVersions.firstOrNull().orEmpty()
            vm.runSetup(buildConfig(packFlavor, packMc), pack = pack) { finalConfig ->
                vm.finishSetup()
                onFinished(finalConfig)
            }
        } else {
            val requests = buildList {
                presetQueue.forEach { add(AppViewModel.AddonRequest("", it.slug, it.title)) }
                browsed.forEach { add(it) }
            }
            val config = buildConfig(flavor, version.takeIf { it != LATEST } ?: "")
            vm.runSetup(config, addons = requests) { finalConfig ->
                vm.finishSetup()
                onFinished(finalConfig)
            }
        }
    }

    BackHandler(enabled = step > 0 && !installing && pickerMode == null) { step-- }
    BackHandler(enabled = creating && step == 0 && !installing && pickerMode == null) { onDismiss() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 12.dp, end = if (creating) 8.dp else 20.dp, top = 10.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (step > 0 && !installing) {
                IconButton(onClick = { step-- }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                }
            }
            Text(
                if (creating) "Nuevo servidor" else "Setup guiado",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (creating) {
                IconButton(onClick = onDismiss, enabled = !installing) {
                    Icon(Icons.Default.Close, contentDescription = "Cerrar")
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(10.dp))
            StepIndicator(current = step + 1, total = steps.size)
            Spacer(Modifier.height(20.dp))

            when (current) {
                WizardStep.GAME -> GameStep(
                    selected = gameIndex,
                    onSelect = {
                        gameIndex = it
                        if (it != 0) {
                            packHit = null
                            packVersion = null
                            browsed = emptyList()
                            presetDisabled = emptySet()
                        }
                    },
                )
                WizardStep.SOFTWARE -> SoftwareStep(
                    flavor = flavor,
                    onFlavor = {
                        flavorName = it.name
                        version = LATEST
                    },
                    packHit = packHit,
                    packVersion = packVersion,
                    onExplorePack = { pickerMode = WizardPicker.PACK },
                    onRemovePack = {
                        packHit = null
                        packVersion = null
                    },
                    presetDisabled = presetDisabled,
                    onTogglePreset = { slug ->
                        presetDisabled = if (slug in presetDisabled) presetDisabled - slug else presetDisabled + slug
                    },
                    onRestorePreset = { presetDisabled = emptySet() },
                    browsed = browsed,
                    onRemoveBrowsed = { key ->
                        browsed = browsed.filterNot { it.projectId == key || it.slug == key }
                    },
                    onExploreAddons = { pickerMode = WizardPicker.ADDONS },
                )
                WizardStep.CONFIG -> ConfigStep(
                    isMinecraft = isMinecraft,
                    showJvmMemory = isMinecraft && installFlavor.requiresJvm,
                    name = name,
                    onName = { name = it },
                    players = players,
                    onPlayers = { players = it.filter(Char::isDigit).take(3) },
                    memory = memory,
                    motd = motd,
                    onMotd = { motd = it },
                    seed = seed,
                    onSeed = { seed = it },
                    password = password,
                    onPassword = { password = it },
                    gameMode = gameMode,
                    onGameMode = { gameMode = it },
                    mcDifficulty = mcDifficulty,
                    onMcDifficulty = { mcDifficulty = it },
                    allowNonPremium = !onlineMode,
                    onAllowNonPremium = { onlineMode = !it },
                    terrariaSize = terrariaSize,
                    onTerrariaSize = { terrariaSize = it },
                    terrariaDifficulty = terrariaDifficulty,
                    onTerrariaDifficulty = { terrariaDifficulty = it },
                    footer = if (isMinecraft && (hasPack || !flavor.selectableMcVersion)) {
                        {
                            InstallFooter(
                                vm = vm,
                                wizardId = wizardId,
                                onInstall = { startInstall(packVersion) },
                            )
                        }
                    } else {
                        null
                    },
                )
                WizardStep.VERSION -> VersionStep(
                    vm = vm,
                    wizardId = wizardId,
                    isMinecraft = isMinecraft,
                    flavor = flavor,
                    version = version,
                    onVersion = { version = it },
                    terrariaBuild = terrariaBuild,
                    onTerrariaBuild = { terrariaBuild = it },
                    onInstall = { startInstall(null) },
                )
            }
            Spacer(Modifier.height(24.dp))
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (step < steps.lastIndex) {
                Button(
                    onClick = { step++ },
                    enabled = step != 0 || gameIndex >= 0,
                    shape = PillShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                ) {
                    Text(
                        "SIGUIENTE  →",
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                    )
                }
            }
            if (!installing && !creating) {
                TextButton(onClick = { vm.skipSetup() }) {
                    Text("Omitir por ahora", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    pickerMode?.let { mode ->
        ModrinthPicker(
            title = when (mode) {
                WizardPicker.ADDONS -> if (Modrinth.isPluginFlavor(flavor)) "Plugins" else "Mods"
                WizardPicker.PACK -> "Modpacks"
            },
            projectType = when {
                mode == WizardPicker.PACK -> "modpack"
                Modrinth.isPluginFlavor(flavor) -> "plugin"
                else -> "mod"
            },
            loaders = if (mode == WizardPicker.PACK) emptyList() else Modrinth.loadersFor(flavor),
            gameVersion = if (mode == WizardPicker.ADDONS) pickerVersion else "",
            queued = if (mode == WizardPicker.ADDONS) queuedKeys else emptySet(),
            onBack = { pickerMode = null },
            onPick = { hit ->
                when (mode) {
                    WizardPicker.ADDONS -> {
                        if (hit.projectId !in queuedKeys && hit.slug !in queuedKeys) {
                            browsed = browsed + AppViewModel.AddonRequest(hit.projectId, hit.slug, hit.title)
                        }
                    }

                    WizardPicker.PACK -> {
                        pickerMode = null
                        scope.launch {
                            val version = withContext(Dispatchers.IO) {
                                runCatching { Modrinth.bestVersion(hit.slug) }
                                    .getOrElse { error -> if (error is CancellationException) throw error; null }
                            }
                            if (version != null) {
                                packHit = hit
                                packVersion = version
                            }
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun StepIndicator(current: Int, total: Int) {
    Text(
        "PASO $current DE $total",
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Bold,
        letterSpacing = 2.sp,
        style = MaterialTheme.typography.labelLarge,
    )
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(total) { index ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(5.dp)
                    .clip(PillShape)
                    .background(
                        if (index < current) MaterialTheme.colorScheme.primary
                        else Color(0xFF232623),
                    ),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GameStep(selected: Int, onSelect: (Int) -> Unit) {
    Text(
        "¿Qué servidor quieres hostear?",
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        "Lanza servidores directamente desde tu Android.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(18.dp))
    GameCard(
        title = "Minecraft",
        subtitle = "Java Edition · Paper, Purpur, Fabric, Forge…",
        iconRes = R.drawable.ic_minecraft,
        selected = selected == 0,
        onClick = { onSelect(0) },
    )
    Spacer(Modifier.height(12.dp))
    GameCard(
        title = "Terraria",
        subtitle = "Servidor dedicado oficial · Puerto 7777",
        iconRes = R.drawable.ic_terraria,
        selected = selected == 1,
        onClick = { onSelect(1) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GameCard(
    title: String,
    subtitle: String,
    @DrawableRes iconRes: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        shape = CardShape,
        border = if (selected) {
            BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        },
        colors = CardDefaults.cardColors(
            containerColor = if (selected) Color(0xFF0F2213)
            else MaterialTheme.colorScheme.surface,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .size(40.dp)
                        .padding(4.dp),
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            RadioDot(selected = selected)
        }
    }
}

@Composable
private fun RadioDot(selected: Boolean) {
    Box(
        modifier = Modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
            .border(
                width = 1.5.dp,
                color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outline,
                shape = CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onPrimary),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ConfigStep(
    isMinecraft: Boolean,
    showJvmMemory: Boolean,
    name: String,
    onName: (String) -> Unit,
    players: String,
    onPlayers: (String) -> Unit,
    memory: MutableFloatState,
    motd: String,
    onMotd: (String) -> Unit,
    seed: String,
    onSeed: (String) -> Unit,
    password: String,
    onPassword: (String) -> Unit,
    gameMode: String,
    onGameMode: (String) -> Unit,
    mcDifficulty: String,
    onMcDifficulty: (String) -> Unit,
    allowNonPremium: Boolean,
    onAllowNonPremium: (Boolean) -> Unit,
    terrariaSize: Int,
    onTerrariaSize: (Int) -> Unit,
    terrariaDifficulty: Int,
    onTerrariaDifficulty: (Int) -> Unit,
    footer: (@Composable () -> Unit)? = null,
) {
    Text(
        "Configura tu servidor",
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        "Dale nombre y ajusta el mundo. Podrás cambiarlo luego desde los archivos.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(18.dp))

    FieldLabel("Nombre del servidor")
    DarkField(
        value = name,
        onValueChange = onName,
        placeholder = "ej. Mundo Supervivencia",
        modifier = Modifier.fillMaxWidth(),
    )

    Spacer(Modifier.height(6.dp))
    FieldLabel("Sugerencias")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Survival World", "Creative Hub", "SMP Server", "Mini Games", "Modded World")
            .forEach { suggestion ->
                PillChip(text = suggestion, selected = false, onClick = { onName(suggestion) })
            }
    }

    Spacer(Modifier.height(14.dp))
    FieldLabel("Jugadores máx.")
    DarkField(
        value = players,
        onValueChange = onPlayers,
        placeholder = "20",
        numeric = true,
        modifier = Modifier.fillMaxWidth(),
    )

    Spacer(Modifier.height(14.dp))
    FieldLabel("MOTD · mensaje del día (opcional)")
    DarkField(
        value = motd,
        onValueChange = onMotd,
        placeholder = "¡Bienvenidos!",
        modifier = Modifier.fillMaxWidth(),
    )

    if (isMinecraft) {
        Spacer(Modifier.height(14.dp))
        FieldLabel("Modo de juego")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ServerConfig.MC_GAMEMODES.forEach { mode ->
                PillChip(
                    text = mode.replaceFirstChar { it.uppercase() },
                    selected = gameMode == mode,
                    onClick = { onGameMode(mode) },
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        FieldLabel("Dificultad")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ServerConfig.MC_DIFFICULTIES.forEach { level ->
                PillChip(
                    text = level.replaceFirstChar { it.uppercase() },
                    selected = mcDifficulty == level,
                    onClick = { onMcDifficulty(level) },
                )
            }
        }

        Spacer(Modifier.height(6.dp))
        ToggleRow("Permitir cuentas no premium", allowNonPremium, onAllowNonPremium)

        if (showJvmMemory) {
            Spacer(Modifier.height(14.dp))
            MemorySection(memory)
        } else {
            Spacer(Modifier.height(8.dp))
            Text(
                "Pumpkin es nativo: usa la última versión de Minecraft y no necesita Java ni memoria JVM.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else {
        Spacer(Modifier.height(14.dp))
        FieldLabel("Tamaño del mundo")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ServerConfig.TERRARIA_SIZES.forEachIndexed { index, label ->
                PillChip(
                    text = label,
                    selected = terrariaSize == index + 1,
                    onClick = { onTerrariaSize(index + 1) },
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        FieldLabel("Dificultad")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ServerConfig.TERRARIA_DIFFICULTIES.forEachIndexed { index, label ->
                PillChip(
                    text = label,
                    selected = terrariaDifficulty == index,
                    onClick = { onTerrariaDifficulty(index) },
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        FieldLabel("Contraseña (opcional)")
        DarkField(
            value = password,
            onValueChange = onPassword,
            placeholder = "sin contraseña",
            modifier = Modifier.fillMaxWidth(),
        )
    }

    Spacer(Modifier.height(14.dp))
    FieldLabel("Semilla del mundo (opcional)")
    DarkField(
        value = seed,
        onValueChange = onSeed,
        placeholder = "aleatoria",
        modifier = Modifier.fillMaxWidth(),
    )

    if (footer != null) {
        Spacer(Modifier.height(24.dp))
        footer()
    }
}

/** Leaf collector for the memory slider: dragging must not recompose the rest of the step. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemorySection(memory: MutableFloatState) {
    val value = memory.floatValue
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FieldLabel("Memoria JVM")
        Text(
            "${(value / 1024f).let { "%.1f".format(it) }} GB",
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleMedium,
        )
    }
    Slider(
        value = value,
        onValueChange = { memory.floatValue = it },
        valueRange = 256f..4096f,
        steps = 14,
        colors = SliderDefaults.colors(
            thumbColor = MaterialTheme.colorScheme.primary,
            activeTrackColor = MaterialTheme.colorScheme.primary,
            inactiveTrackColor = Color(0xFF232623),
        ),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PillChip(text = "Bajo · 0.5 GB", selected = value == 512f, onClick = { memory.floatValue = 512f })
        PillChip(text = "Recomendado · 1 GB", selected = value == 1024f, onClick = { memory.floatValue = 1024f })
        PillChip(text = "Alto · 2 GB", selected = value == 2048f, onClick = { memory.floatValue = 2048f })
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = MaterialTheme.colorScheme.primary,
            ),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun VersionStep(
    vm: AppViewModel,
    wizardId: String,
    isMinecraft: Boolean,
    flavor: ServerFlavor,
    version: String,
    onVersion: (String) -> Unit,
    terrariaBuild: String,
    onTerrariaBuild: (String) -> Unit,
    onInstall: () -> Unit,
) {
    var mcVersions by remember { mutableStateOf<List<String>?>(null) }
    val releases = remember { vm.terrariaReleases() }
    val selectedBuild = terrariaBuild.ifBlank { releases.first().build }
    val terrariaLabels = remember(releases) { releases.map { it.label } }

    LaunchedEffect(flavor) {
        if (isMinecraft) {
            mcVersions = null
            mcVersions = vm.fetchMcVersions(flavor)
        }
    }

    Text(
        "Elige tu versión",
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        if (isMinecraft) "La configuramos por ti en el primer arranque."
        else "Servidor dedicado oficial de Re-Logic.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(18.dp))

    if (isMinecraft) {
        val loaded = mcVersions
        when {
            loaded == null -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "Consultando versiones de ${flavor.label}…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            loaded.isEmpty() -> {
                Text(
                    "No se pudieron cargar las versiones (¿sin conexión?). " +
                        "Se usará la última versión estable.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            else -> {
                FeaturedCard(
                    title = "Minecraft ${loaded.first()}",
                    subtitle = "Última versión, recomendada",
                    selected = version == LATEST,
                    onClick = { onVersion(LATEST) },
                )
                Spacer(Modifier.height(14.dp))
                FieldLabel("Elegir otra versión")
                Spacer(Modifier.height(8.dp))
                VersionGrid(
                    options = remember(loaded) { loaded.drop(1) },
                    selected = version,
                    onSelect = onVersion,
                )
            }
        }
    } else {
        VersionGrid(
            options = terrariaLabels,
            selected = releases.firstOrNull { it.build == selectedBuild }?.label ?: "",
            onSelect = { label ->
                releases.firstOrNull { it.label == label }?.let { onTerrariaBuild(it.build) }
            },
        )
    }

    Spacer(Modifier.height(24.dp))

    InstallFooter(vm = vm, wizardId = wizardId, onInstall = onInstall)
}

/** Leaf collector: only the footer recomposes on install progress ticks. */
@Composable
private fun InstallFooter(vm: AppViewModel, wizardId: String, onInstall: () -> Unit) {
    val install by vm.install.collectAsStateWithLifecycle()
    val installServerId by vm.installServerId.collectAsStateWithLifecycle()
    val scoped = if (installServerId == wizardId) install else AppViewModel.InstallState.Idle
    when (scoped) {
        AppViewModel.InstallState.Idle ->
            InstallButton(onClick = onInstall, label = "INSTALAR  →")
        else ->
            InstallProgressCard(
                state = scoped,
                title = "Instalando tu servidor",
                container = false,
                onRetry = onInstall,
            )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InstallButton(onClick: () -> Unit, label: String) {
    Button(
        onClick = onClick,
        shape = PillShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp),
    ) {
        Text(label, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FeaturedCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        shape = CardShape,
        border = BorderStroke(
            if (selected) 2.dp else 1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) Color(0xFF0F2213) else MaterialTheme.colorScheme.surface,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            RadioDot(selected = selected)
        }
    }
}

@Composable
private fun VersionGrid(options: List<String>, selected: String, onSelect: (String) -> Unit) {
    // Paper/Vanilla can publish dozens of builds; composing them all blocked the step.
    var showAll by remember(options) { mutableStateOf(false) }
    val visible = remember(options, showAll) { if (showAll) options else options.take(MAX_COLLAPSED_VERSIONS) }
    // Chunking is remembered so recompositions do not rebuild the whole grid.
    val rows = remember(visible) { visible.chunked(3) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEach { rowItems ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                rowItems.forEach { option ->
                    VersionButton(
                        text = option,
                        selected = option == selected,
                        onClick = { onSelect(option) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(3 - rowItems.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
        if (!showAll && options.size > MAX_COLLAPSED_VERSIONS) {
            TextButton(onClick = { showAll = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Ver todas (${options.size})", color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

private const val MAX_COLLAPSED_VERSIONS = 30

@Composable
private fun VersionButton(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .height(52.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outline,
                shape = RoundedCornerShape(14.dp),
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontWeight = FontWeight.SemiBold,
            color = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun FieldLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DarkField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    numeric: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(placeholder, color = MaterialTheme.colorScheme.onSurfaceVariant) },
        singleLine = true,
        keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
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
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PillChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = PillShape,
        border = BorderStroke(
            if (selected) 1.5.dp else 1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        ),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
            else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SoftwareStep(
    flavor: ServerFlavor,
    onFlavor: (ServerFlavor) -> Unit,
    packHit: Modrinth.Hit?,
    packVersion: Modrinth.AddonVersion?,
    onExplorePack: () -> Unit,
    onRemovePack: () -> Unit,
    presetDisabled: Set<String>,
    onTogglePreset: (String) -> Unit,
    onRestorePreset: () -> Unit,
    browsed: List<AppViewModel.AddonRequest>,
    onRemoveBrowsed: (String) -> Unit,
    onExploreAddons: () -> Unit,
) {
    Text(
        "Software y mods",
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        "Elige el motor del servidor y, si quieres, añade mods o un modpack.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(18.dp))

    if (packHit != null && packVersion != null) {
        FieldLabel("Modpack seleccionado")
        Card(
            shape = CardShape,
            border = BorderStroke(2.dp, MaterialTheme.colorScheme.primary),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF0F2213)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    packHit.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Spacer(Modifier.height(2.dp))
                val packFlavor = loaderFromName(packVersion.loaders.firstOrNull().orEmpty())
                val packMc = packVersion.gameVersions.firstOrNull().orEmpty()
                Text(
                    listOfNotNull(
                        packMc.ifBlank { null }?.let { "Minecraft $it" },
                        packFlavor?.label ?: packVersion.loaders.firstOrNull()?.replaceFirstChar { it.uppercase() },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "El pack instala su propio loader y sus mods; podrás añadir más después.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onExplorePack) { Text("Cambiar") }
                    TextButton(onClick = onRemovePack) {
                        Text("Quitar pack", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        return
    }

    FieldLabel("Software del servidor")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ServerFlavor.entries.forEach { option ->
            FlavorChip(
                flavor = option,
                selected = option == flavor,
                onClick = { onFlavor(option) },
            )
        }
    }

    if (!Modrinth.supportsAddons(flavor)) {
        Spacer(Modifier.height(14.dp))
        Text(
            "Este software no carga mods ni plugins.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    val isPlugin = Modrinth.isPluginFlavor(flavor)
    val presetRows = if (flavor == ServerFlavor.FABRIC) {
        OPTIMIZATION_MODS.filter { it.slug !in presetDisabled }
    } else {
        emptyList()
    }

    Spacer(Modifier.height(14.dp))
    FieldLabel("Se instalarán (${presetRows.size + browsed.size})")
    if (presetRows.isEmpty() && browsed.isEmpty()) {
        Text(
            "Sin mods, se instalará limpio.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    presetRows.forEach { mod ->
        QueueRow(title = mod.title, subtitle = "Optimización", onRemove = { onTogglePreset(mod.slug) })
    }
    browsed.forEach { addon ->
        QueueRow(title = addon.title, subtitle = "De Modrinth", onRemove = { onRemoveBrowsed(addon.projectId) })
    }
    if (flavor == ServerFlavor.FABRIC && presetRows.size < OPTIMIZATION_MODS.size) {
        TextButton(onClick = onRestorePreset) {
            Text("Recomendar optimización", color = MaterialTheme.colorScheme.primary)
        }
    }

    Spacer(Modifier.height(10.dp))
    OutlinedButton(onClick = onExploreAddons, modifier = Modifier.fillMaxWidth()) {
        Text(if (isPlugin) "Explorar plugins en Modrinth" else "Explorar mods en Modrinth")
    }

    if (!isPlugin) {
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = onExplorePack, modifier = Modifier.fillMaxWidth()) {
            Text("Instalar desde un modpack")
        }
    }
}

@Composable
private fun QueueRow(title: String, subtitle: String, onRemove: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onRemove) {
            Icon(
                Icons.Default.Close,
                contentDescription = "Quitar",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

private enum class WizardStep { GAME, SOFTWARE, CONFIG, VERSION }

private enum class WizardPicker { ADDONS, PACK }

private data class PresetMod(val slug: String, val title: String)

/** Fabric-only optimization stack, resolved to the final loader/version at install time. */
private val OPTIMIZATION_MODS = listOf(
    PresetMod("c2me-fabric", "C2ME"),
    PresetMod("servercore", "ServerCore"),
    PresetMod("fabric-api", "Fabric API"),
    PresetMod("ferritecore", "FerriteCore"),
    PresetMod("krypton", "Krypton"),
    PresetMod("lithium", "Lithium"),
)

private fun loaderFromName(name: String): ServerFlavor? = when (name.lowercase()) {
    "fabric" -> ServerFlavor.FABRIC
    "forge" -> ServerFlavor.FORGE
    "neoforge" -> ServerFlavor.NEOFORGE
    else -> null
}
