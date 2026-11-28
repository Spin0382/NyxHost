package com.serverbox.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serverbox.R
import com.serverbox.model.ServerConfig
import com.serverbox.tunnel.PlayitManager
import com.serverbox.ui.theme.GoogleSansCode
import com.serverbox.ui.theme.PillShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

private const val PLAYIT_TUNNELS_URL = "https://playit.gg/account/tunnels"

private val TUNNEL_HELP_TEXT = """
Playit te permite jugar con tus amigos creando una IP para tu servidor mediante la cual tus amigos se podran conectar desde cualquier parte del mundo, sin necesidad de estar en la misma red. Para empezar, deberás:

1. Entrar a playit.gg y crea una Cuenta.
2. Una vez creada la cuenta, vuelve a NyxHost y presiona en "Activar tunel" y luego en "Vincular cuenta", se abrira playit en el navegador para vincular la App con playit.
3. Espera a que la vinculación se concrete, y luego presiona en "Aceptar"
4. Crea un tunel y asignalo a tu dispositivo vinculado.
5. Volver a la App y copiar la IP para compartirla con tus amigos.
""".trimIndent()

/** Compact header control (Anvil-MC style): shows tunnel state and opens the sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TunnelChip(playit: StateFlow<PlayitManager.PlayitState>, onClick: () -> Unit) {
    // Collected here so playit state changes only recompose the chip, not the whole screen.
    val state by playit.collectAsStateWithLifecycle()
    // tertiary = verde de estado (tunel con direccion publica), no color de marca.
    val dot = when {
        state.address != null -> MaterialTheme.colorScheme.tertiary
        state.running -> MaterialTheme.colorScheme.secondary
        state.installing -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outline
    }
    Surface(
        onClick = onClick,
        shape = PillShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.Public,
                contentDescription = null,
                tint = if (state.address != null) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "Túnel",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dot),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TunnelSheet(
    vm: AppViewModel,
    onDismiss: () -> Unit,
    initialServerId: String? = null,
) {
    val state by vm.playit.collectAsStateWithLifecycle()
    val servers by vm.servers.collectAsStateWithLifecycle()
    var selectedId by rememberSaveable { mutableStateOf(initialServerId) }
    val selected = servers.firstOrNull { it.id == selectedId } ?: servers.firstOrNull()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    var showRelinkConfirm by rememberSaveable { mutableStateOf(false) }
    var showHelp by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { vm.refreshPlayitInstalled() }
        // Fetches a fresh status on open so the slower background cadence is not perceived.
        vm.refreshPlayitStatus()
    }

    // The user leaves to the browser and comes back without the sheet leaving composition.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        vm.refreshPlayitStatus()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        // surfaceContainerLow: la hoja debe quedar un peldanio tonal por encima del canvas.
        // La forma se deja la de Material3 (extraLarge) en lugar de reinventar los radios.
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painter = painterResource(R.drawable.playit_logo),
                    contentDescription = "playit.gg",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.height(28.dp),
                )
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { showHelp = true }) {
                    Icon(
                        Icons.AutoMirrored.Filled.HelpOutline,
                        contentDescription = "Ayuda sobre el túnel",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            if (selected == null) {
                Text(
                    "Primero crea un servidor.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                if (servers.size > 1) {
                    SectionLabel("Servidor")
                    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
                        servers.forEach { server ->
                            ServerChip(
                                server = server,
                                selected = server.id == selected.id,
                                onClick = { selectedId = server.id },
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }

                val port = selected.port
                val belongsToSelected = state.serverId == null || state.serverId == selected.id

                when {
                    state.installing -> InstallingContent(state)

                    state.running && !belongsToSelected -> ForeignTunnelContent(
                        serverName = servers.firstOrNull { it.id == state.serverId }?.name ?: "otro servidor",
                        onStop = { vm.stopTunnel() },
                        onUseHere = {
                            vm.stopTunnel()
                            vm.startTunnel(selected.id)
                        },
                    )

                    state.running -> RunningContent(
                        state = state,
                        port = port,
                        onOpenClaim = { url -> openUrl(context, url) },
                        onRetry = { vm.retryTunnelClaim(selected.id) },
                        onOpenSite = { openUrl(context, PLAYIT_TUNNELS_URL) },
                        onStop = { vm.stopTunnel() },
                        onRelink = { showRelinkConfirm = true },
                        onCopy = { text, message -> copyTunnelAddress(context, text, message) },
                    )

                    else -> IdleContent(
                        onActivate = { vm.startTunnel(selected.id) },
                    )
                }

                state.error?.let { error ->
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                    ) {
                        Text(
                            error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }

            }

            Spacer(Modifier.height(24.dp))
        }
    }

    if (showRelinkConfirm) {
        AlertDialog(
            onDismissRequest = { showRelinkConfirm = false },
            title = { Text("¿Revincular la cuenta?") },
            text = {
                Text(
                    "Se olvidará el agente actual de playit.gg y tendrás que aprobar un enlace " +
                        "nuevo en el navegador. Los túneles creados en la web seguirán en tu cuenta.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRelinkConfirm = false
                        selected?.let { vm.relinkTunnel(it.id) }
                    },
                ) {
                    Text("Revincular", color = MaterialTheme.colorScheme.primary)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRelinkConfirm = false }) { Text("Cancelar") }
            },
        )
    }

    if (showHelp) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            title = { Text("Ayuda") },
            text = { Text(TUNNEL_HELP_TEXT) },
            confirmButton = {
                TextButton(onClick = { showHelp = false }) {
                    Text("Entendido", color = MaterialTheme.colorScheme.primary)
                }
            },
        )
    }
}

@Composable
private fun IdleContent(onActivate: () -> Unit) {
    Column {
        Button(
            onClick = onActivate,
            shape = PillShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            Text("Activar túnel")
        }
    }
}

@Composable
private fun InstallingContent(state: PlayitManager.PlayitState) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                state.label.ifBlank { "Preparando playit…" },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.height(12.dp))
        LinearProgressIndicator(
            progress = { state.progress },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(PillShape),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
    }
}

@Composable
private fun ForeignTunnelContent(serverName: String, onStop: () -> Unit, onUseHere: () -> Unit) {
    Column {
        TunnelLead(title = "El túnel apunta a \"$serverName\"")
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onStop,
                shape = PillShape,
                modifier = Modifier.weight(1f),
            ) {
                Text("Detener")
            }
            Button(
                onClick = onUseHere,
                shape = PillShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.weight(1f),
            ) {
                Text("Usar aquí")
            }
        }
    }
}

@Composable
private fun RunningContent(
    state: PlayitManager.PlayitState,
    port: Int,
    onOpenClaim: (String) -> Unit,
    onRetry: () -> Unit,
    onOpenSite: () -> Unit,
    onStop: () -> Unit,
    onRelink: () -> Unit,
    onCopy: (String, String) -> Unit,
) {
    val address = state.address
    Column {
        when {
            address != null -> AddressBlock(address = address, onCopy = onCopy)

            !state.configured -> {
                TunnelLead(
                    title = when {
                        state.claimUrl != null -> "Vinculando cuenta"
                        state.setupRunning -> "Esperando el enlace de vinculación"
                        else -> "No se pudo iniciar la vinculación"
                    },
                )
                Spacer(Modifier.height(20.dp))
                when {
                    state.claimUrl != null -> Button(
                        onClick = { onOpenClaim(state.claimUrl) },
                        shape = PillShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Vincular cuenta")
                    }

                    !state.setupRunning -> OutlinedButton(
                        onClick = onRetry,
                        shape = PillShape,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Reintentar")
                    }
                }
            }

            else -> {
                TunnelLead(title = "Sin túnel")
                Spacer(Modifier.height(8.dp))
                Text(
                    "Crea un túnel en playit.gg que apunte a 127.0.0.1:$port.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = onOpenSite,
                    shape = PillShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Abrir playit.gg")
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onStop,
                shape = PillShape,
                modifier = Modifier.weight(1f),
            ) {
                Text("Detener")
            }
            if (state.configured) {
                OutlinedButton(
                    onClick = onRelink,
                    shape = PillShape,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Revincular")
                }
            }
        }
    }
}

/** Linea de estado de playit. La marca va en la cabecera de la hoja, no aqui. */
@Composable
private fun TunnelLead(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun AddressBlock(address: String, onCopy: (String, String) -> Unit) {
    val host = address.substringBeforeLast(':', address)
    val port = address.substringAfterLast(':', "")
    Column(Modifier.fillMaxWidth()) {
        AddressLine(
            label = "IP / Host",
            value = host,
            message = "IP copiada",
            highlight = true,
            onCopy = onCopy,
        )
        if (port.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            AddressLine(
                label = "Puerto",
                value = port,
                message = "Puerto copiado",
                highlight = false,
                onCopy = onCopy,
            )
        }
    }
}

@Composable
private fun AddressLine(
    label: String,
    value: String,
    message: String,
    highlight: Boolean,
    onCopy: (String, String) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                // Punto seguido de espacio de ancho cero: el host solo puede partirse
                // despues de un punto, nunca dentro de "tun".
                value.replace(".", ".\u200B"),
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = GoogleSansCode,
                color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = { onCopy(value, message) }) {
            Icon(
                Icons.Default.ContentCopy,
                contentDescription = "Copiar $label",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun ServerChip(server: ServerConfig, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = PillShape,
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        border = BorderStroke(
            if (selected) 1.5.dp else 1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        ),
    ) {
        Text(
            server.name,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

/** Opens an external URL, ignoring failures (no browser installed, etc.). */
private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
