package com.serverbox.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serverbox.R
import com.serverbox.download.McDownloaders
import com.serverbox.download.Modrinth
import com.serverbox.model.GameType
import com.serverbox.model.ServerConfig
import com.serverbox.model.ServerFlavor
import com.serverbox.ui.theme.NyxMotion
import com.serverbox.ui.theme.PillShape
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val LATEST = "Última"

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
    val motionScale = NyxMotion.durationScale()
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
        // TopAppBar en vez de una Row propia: fija los 64 dp de alto y reserva el slot de
        // navegacion, asi que el titulo ya no salta de posicion ni de altura al aparecer la
        // flecha atras (antes la fila media lo que ocupara su hijo mas alto, 48 dp del boton
        // contra 28 dp de la linea del titulo, y el hueco con el indicador cambiaba de
        // 8,4 dp a 19,6 dp entre el paso 1 y el 2).
        TopAppBar(
            title = {
                Text(
                    if (creating) "Nuevo servidor" else "Configuración inicial",
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                )
            },
            navigationIcon = {
                if (step > 0 && !installing) {
                    IconButton(onClick = { step-- }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                    }
                }
            },
            actions = {
                if (creating) {
                    IconButton(onClick = onDismiss, enabled = !installing) {
                        Icon(Icons.Default.Close, contentDescription = "Cerrar")
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
                titleContentColor = MaterialTheme.colorScheme.onSurface,
                navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
            modifier = Modifier.statusBarsPadding(),
        )

        // Fuera del scroll: en el paso de configuracion la pagina mide mas de dos pantallas y
        // el indicador de progreso desaparecia justo cuando uno necesita saber en que paso esta.
        if (step > 0) {
            StepIndicator(
                current = step + 1,
                total = steps.size,
                motionScale = motionScale,
                modifier = Modifier.padding(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 16.dp),
            )
        }

        // Eje compartido de Material 3: el paso que entra desacelera desde el borde de
        // avance y el que sale acelera hacia fuera. Sin esto el wizard cortaba de golpe.
        // El scroll va DENTRO de cada paso, no por fuera: AnimatedContent mide a la vez el
        // contenido que entra y el que sale, y dentro de un verticalScroll (altura ilimitada)
        // esa medición salia mal y el paso se pintaba cortado y con el titulo perdido.
        AnimatedContent(
            targetState = step,
            contentAlignment = Alignment.TopStart,
                transitionSpec = {
                    val forward = targetState > initialState
                    if (motionScale <= 0f) {
                        EnterTransition.None togetherWith ExitTransition.None
                    } else {
                        val dir = if (forward) 1 else -1
                        (
                            slideInHorizontally(
                                animationSpec = tween(
                                    durationMillis = NyxMotion.scaled(NyxMotion.DurationEnter, motionScale),
                                    easing = NyxMotion.EmphasizedDecelerate,
                                ),
                            ) { it / 6 * dir } +
                                fadeIn(tween(durationMillis = NyxMotion.scaled(NyxMotion.DurationMedium, motionScale)))
                                ) togetherWith (
                            slideOutHorizontally(
                                animationSpec = tween(
                                    durationMillis = NyxMotion.scaled(NyxMotion.DurationSmall, motionScale),
                                    easing = NyxMotion.EmphasizedAccelerate,
                                ),
                            ) { -it / 6 * dir } +
                                fadeOut(tween(durationMillis = NyxMotion.scaled(NyxMotion.DurationSmall, motionScale)))
                            )
                    }
                },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) { activeStep ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                val current = steps[activeStep]
                when (current) {
                WizardStep.GAME -> GameStep(
                    motionScale = motionScale,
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
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (step < steps.lastIndex) {
                InstallButton(
                    onClick = { step++ },
                    label = "Siguiente",
                    enabled = step != 0 || gameIndex >= 0,
                )
            }
            if (!installing && !creating) {
                TextButton(onClick = { vm.skipSetup() }) {
                    Text("Omitir", color = MaterialTheme.colorScheme.onSurfaceVariant)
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
private fun StepIndicator(
    current: Int,
    total: Int,
    modifier: Modifier = Modifier,
    motionScale: Float = 1f,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(total) { index ->
            val filled by animateColorAsState(
                targetValue = if (index < current) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outlineVariant,
                animationSpec = tween(
                    durationMillis = NyxMotion.scaled(NyxMotion.DurationMedium, motionScale),
                    easing = NyxMotion.Standard,
                ),
                label = "stepFill",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(5.dp)
                    .clip(PillShape)
                    .background(filled),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GameStep(motionScale: Float, selected: Int, onSelect: (Int) -> Unit) {
    Text(
        "Elige un juego",
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Spacer(Modifier.height(16.dp))
    GameCard(
        motionScale = motionScale,
        title = "Minecraft",
        iconRes = R.drawable.ic_minecraft,
        selected = selected == 0,
        onClick = { onSelect(0) },
    )
    Spacer(Modifier.height(12.dp))
    GameCard(
        motionScale = motionScale,
        title = "Terraria",
        iconRes = R.drawable.ic_terraria,
        selected = selected == 1,
        onClick = { onSelect(1) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GameCard(
    motionScale: Float,
    title: String,
    @DrawableRes iconRes: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        border = if (selected) {
            BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        },
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surface,
        ),
        modifier = Modifier.fillMaxWidth(),    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(MaterialTheme.shapes.medium)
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
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurface,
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
        "Configuración",
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Spacer(Modifier.height(16.dp))

    DarkField(
        value = name,
        onValueChange = onName,
        label = "Nombre",
        example = "Mi servidor",
        modifier = Modifier.fillMaxWidth(),
    )

    Spacer(Modifier.height(16.dp))
    DarkField(
        value = players,
        onValueChange = onPlayers,
        label = "Jugadores máx.",
        numeric = true,
        modifier = Modifier.fillMaxWidth(),
    )

    Spacer(Modifier.height(16.dp))
    DarkField(
        value = motd,
        onValueChange = onMotd,
        label = "MOTD",
        example = "¡Bienvenidos!",
        modifier = Modifier.fillMaxWidth(),
    )

    if (isMinecraft) {
        Spacer(Modifier.height(16.dp))
        FieldLabel("Modo de juego")
        FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
            ServerConfig.MC_GAMEMODES.forEach { mode ->
                PillChip(
                    text = mode.replaceFirstChar { it.uppercase() },
                    selected = gameMode == mode,
                    onClick = { onGameMode(mode) },
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        FieldLabel("Dificultad")
        FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
            ServerConfig.MC_DIFFICULTIES.forEach { level ->
                PillChip(
                    text = level.replaceFirstChar { it.uppercase() },
                    selected = mcDifficulty == level,
                    onClick = { onMcDifficulty(level) },
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        ToggleRow("Permitir cuentas no premium", allowNonPremium, onAllowNonPremium)

        if (showJvmMemory) {
            Spacer(Modifier.height(16.dp))
            MemorySection(memory)
        }
    } else {
        Spacer(Modifier.height(16.dp))
        FieldLabel("Tamaño del mundo")
        FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
            ServerConfig.TERRARIA_SIZES.forEachIndexed { index, label ->
                PillChip(
                    text = label,
                    selected = terrariaSize == index + 1,
                    onClick = { onTerrariaSize(index + 1) },
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        FieldLabel("Dificultad")
        FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
            ServerConfig.TERRARIA_DIFFICULTIES.forEachIndexed { index, label ->
                PillChip(
                    text = label,
                    selected = terrariaDifficulty == index,
                    onClick = { onTerrariaDifficulty(index) },
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        DarkField(
            value = password,
            onValueChange = onPassword,
            label = "Contraseña",
            example = "Sin contraseña",
            modifier = Modifier.fillMaxWidth(),
        )
    }

    Spacer(Modifier.height(16.dp))
    DarkField(
        value = seed,
        onValueChange = onSeed,
        label = "Semilla",
        example = "Aleatoria",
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
        FieldLabel("Memoria")
        Text(
            "${(value / 1024f).let { "%.1f".format(it) }} GB",
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.titleMedium,
        )
    }
    AnimatedMemorySlider(
        value = value,
        onValueChange = { memory.floatValue = it },
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PillChip(text = "0.5 GB", selected = value == 512f, onClick = { memory.floatValue = 512f })
        PillChip(text = "1 GB", selected = value == 1024f, onClick = { memory.floatValue = 1024f })
        PillChip(text = "2 GB", selected = value == 2048f, onClick = { memory.floatValue = 2048f })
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
        // Sin override de colores: con el esquema tonal completo, los valores por defecto de
        // Material3 (onPrimary/primary marcado, outline/surfaceContainerHighest sin marcar)
        // ya salen del verde de la app. Sobrescribirlos era tapar los roles que faltaban.
        Switch(checked = checked, onCheckedChange = onCheckedChange)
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
        "Versión",
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Spacer(Modifier.height(16.dp))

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
                    "No se pudieron cargar las versiones. Se usará la última estable.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            else -> {
                FeaturedCard(
                    title = "Minecraft ${loaded.first()}",
                    subtitle = "Recomendada",
                    selected = version == LATEST,
                    onClick = { onVersion(LATEST) },
                )
                Spacer(Modifier.height(16.dp))
                FieldLabel("Otras versiones")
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
            InstallButton(onClick = onInstall, label = "Instalar")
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
private fun InstallButton(
    onClick: () -> Unit,
    label: String,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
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
        // labelLarge lo aporta el propio Button: antes se pisaba con Bold + letterSpacing de
        // 1 sp y la etiqueta iba en mayusculas, que es el patron de botones de Material 2.
        Text(label)
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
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
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(
            if (selected) 2.dp else 1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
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
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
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
            .clip(MaterialTheme.shapes.medium)
            // Seleccion = relleno de contenedor, igual que tarjetas y chips. Antes solo cambio
            // de borde y de color de texto, y quedaba otro lenguaje visual distinto.
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surface
            )
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outline,
                shape = MaterialTheme.shapes.medium,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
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
    label: String,
    example: String? = null,
    modifier: Modifier = Modifier,
    numeric: Boolean = false,
) {
    // Criterio del proyecto: el label dentro del borde solo en campos de seleccion (el valor
    // nunca esta vacio, asi que no se confunde). En un campo editable vacio el label en reposo
    // se lee como si fuera el contenido, y el ejemplo dejaba de verse. Va arriba, y el nombre
    // accesible se declara aparte para que TalkBack lo anuncie.
    Column {
        FieldLabel(label)
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = example?.let { { Text(it) } },
            singleLine = true,
            keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
            shape = MaterialTheme.shapes.medium,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                focusedTextColor = MaterialTheme.colorScheme.onSurface,
                unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                cursorColor = MaterialTheme.colorScheme.primary,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
            modifier = modifier
                .fillMaxWidth()
                .semantics { contentDescription = label },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PillChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val check: @Composable () -> Unit = { Icon(Icons.Filled.Check, contentDescription = null) }
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(text) },
        // null cuando no hay check: reservar el slot dejaba un hueco vacio en cada chip sin
        // seleccionar. Sin slot la etiqueta se desplaza al seleccionar, que es como se
        // comporta el chip de filtro de Material 3.
        leadingIcon = if (selected) check else null,
        // Material3 pinta el chip a 32 dp y no expande el area tactil por si solo (visto en
        // el bytecode de ChipKt de 1.2.1), y 32 dp queda bajo el minimo de accesibilidad.
        modifier = Modifier.defaultMinSize(minHeight = 48.dp, minWidth = 48.dp),
    )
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
        "Software",
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Spacer(Modifier.height(16.dp))

    if (packHit != null && packVersion != null) {
        FieldLabel("Modpack seleccionado")
        Card(
            shape = MaterialTheme.shapes.large,
            border = BorderStroke(2.dp, MaterialTheme.colorScheme.primary),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    packHit.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Spacer(Modifier.height(4.dp))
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
                Spacer(Modifier.height(12.dp))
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

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ServerFlavor.entries.forEach { option ->
            FlavorChip(
                flavor = option,
                selected = option == flavor,
                onClick = { onFlavor(option) },
            )
        }
    }

    if (!Modrinth.supportsAddons(flavor)) {
        return
    }

    val isPlugin = Modrinth.isPluginFlavor(flavor)
    val presetRows = if (flavor == ServerFlavor.FABRIC) {
        OPTIMIZATION_MODS.filter { it.slug !in presetDisabled }
    } else {
        emptyList()
    }

    if (presetRows.isNotEmpty() || browsed.isNotEmpty()) {
        Spacer(Modifier.height(16.dp))
        FieldLabel("Mods")
    }
    presetRows.forEach { mod ->
        QueueRow(title = mod.title, subtitle = "Optimización", onRemove = { onTogglePreset(mod.slug) })
    }
    browsed.forEach { addon ->
        QueueRow(title = addon.title, subtitle = "De Modrinth", onRemove = { onRemoveBrowsed(addon.projectId) })
    }
    if (flavor == ServerFlavor.FABRIC && presetRows.size < OPTIMIZATION_MODS.size) {
        TextButton(onClick = onRestorePreset) {
            Text("Restaurar mods", color = MaterialTheme.colorScheme.primary)
        }
    }

    Spacer(Modifier.height(12.dp))
    OutlinedButton(onClick = onExploreAddons, modifier = Modifier.fillMaxWidth()) {
        Text(if (isPlugin) "Añadir plugins" else "Añadir mods")
    }

    if (!isPlugin) {
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onExplorePack, modifier = Modifier.fillMaxWidth()) {
            Text("Usar un modpack")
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
