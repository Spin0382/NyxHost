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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.serverbox.R
import com.serverbox.model.ServerConfig
import com.serverbox.tunnel.PlayitManager

private val TunnelGreen = Color(0xFF63E27B)
private val TunnelGray = Color(0xFF6C736C)
private val TunnelAmber = Color(0xFFE2B84A)

private const val PLAYIT_TUNNELS_URL = "https://playit.gg/account/tunnels"

/** Compact header control (Anvil-MC style): shows tunnel state and opens the sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TunnelChip(playit: StateFlow<PlayitManager.PlayitState>, onClick: () -> Unit) {
    // Collected here so playit state changes only recompose the chip, not the whole screen.
    val state by playit.collectAsStateWithLifecycle()
    val dot = when {
        state.address != null -> TunnelGreen
        state.running -> TunnelAmber
        state.installing -> MaterialTheme.colorScheme.primary
        else -> TunnelGray
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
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
                tint = if (state.address != null) TunnelGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "Túnel",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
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
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_playit),
                        contentDescription = "playit.gg",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Túnel",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (!state.configured) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "Juega con tus amigos por internet con playit.gg.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(18.dp))

            if (selected == null) {
                SettingsCard {
                    Text(
                        "Crea un servidor para poder abrir un túnel.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                if (servers.size > 1) {
                    SectionLabel("SERVIDOR")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    state.installing -> InstallingCard(state)

                    state.running && !belongsToSelected -> ForeignTunnelCard(
                        serverName = servers.firstOrNull { it.id == state.serverId }?.name ?: "otro servidor",
                        onStop = { vm.stopTunnel() },
                        onUseHere = {
                            vm.stopTunnel()
                            vm.startTunnel(selected.id)
                        },
                    )

                    state.running -> RunningCard(
                        state = state,
                        port = port,
                        onOpenClaim = { url -> openUrl(context, url) },
                        onRetry = { vm.retryTunnelClaim(selected.id) },
                        onOpenSite = { openUrl(context, PLAYIT_TUNNELS_URL) },
                        onStop = { vm.stopTunnel() },
                        onRelink = { showRelinkConfirm = true },
                        onCopy = { text, message -> copyTunnelAddress(context, text, message) },
                    )

                    else -> IdleCard(
                        port = port,
                        onActivate = { vm.startTunnel(selected.id) },
                    )
                }

                state.error?.let { error ->
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(14.dp),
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
                    Text("REVINCULAR", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRelinkConfirm = false }) { Text("Cancelar") }
            },
        )
    }
}

@Composable
private fun IdleCard(port: Int, onActivate: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.Public,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Listo para activar",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        "Túnel hacia 127.0.0.1:$port",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "Se abrirá una dirección pública para este servidor.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = onActivate,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
            ) {
                Text("ACTIVAR TÚNEL", fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            }
        }
    }
}

@Composable
private fun InstallingCard(state: PlayitManager.PlayitState) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(Modifier.padding(16.dp)) {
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
                    .clip(RoundedCornerShape(50)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
        }
    }
}

@Composable
private fun ForeignTunnelCard(serverName: String, onStop: () -> Unit, onUseHere: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                "Túnel activo en otro servidor",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Ahora mismo el túnel apunta a \"$serverName\". Puedes detenerlo o moverlo a este servidor.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onStop,
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("DETENER")
                }
                Button(
                    onClick = onUseHere,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("USAR AQUÍ", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun RunningCard(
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
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (address != null) TunnelGreen else TunnelAmber),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        address != null -> "TÚNEL ACTIVO"
                        state.configured -> "CONECTANDO"
                        else -> "VINCULANDO CUENTA"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(12.dp))

            when {
                address != null -> AddressBlock(address = address, onCopy = onCopy)

                !state.configured -> {
                    Text(
                        when {
                            state.claimUrl != null -> "Vincula tu cuenta de playit.gg para que se asigne una dirección pública."
                            state.setupRunning -> "Esperando el enlace de vinculación…"
                            else -> "No se pudo iniciar la vinculación. Inténtalo de nuevo."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(14.dp))
                    when {
                        state.claimUrl != null -> Button(
                            onClick = { onOpenClaim(state.claimUrl) },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("VINCULAR CUENTA", fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                        }

                        !state.setupRunning -> OutlinedButton(
                            onClick = onRetry,
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("REINTENTAR")
                        }
                    }
                }

                else -> {
                    Text(
                        "Tu cuenta está vinculada. Crea un túnel en playit.gg que apunte a 127.0.0.1:$port.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = onOpenSite,
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("ABRIR PLAYIT.GG", fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onStop,
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("DETENER")
                }
                if (state.configured) {
                    OutlinedButton(
                        onClick = onRelink,
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("REVINCULAR")
                    }
                }
            }
        }
    }
}

@Composable
private fun AddressBlock(address: String, onCopy: (String, String) -> Unit) {
    val host = address.substringBeforeLast(':', address)
    val port = address.substringAfterLast(':', "")
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(Modifier.fillMaxWidth()) {
            AddressRow(
                label = "IP / Host",
                value = host,
                message = "IP copiada",
                highlight = true,
                onCopy = onCopy,
            )
            if (port.isNotBlank()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(MaterialTheme.colorScheme.outline),
                )
                AddressRow(
                    label = "Puerto",
                    value = port,
                    message = "Puerto copiado",
                    highlight = false,
                    onCopy = onCopy,
                )
            }
        }
    }
}

@Composable
private fun AddressRow(
    label: String,
    value: String,
    message: String,
    highlight: Boolean,
    onCopy: (String, String) -> Unit,
) {
    Row(
        modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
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
        shape = RoundedCornerShape(50),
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
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
private fun SettingsCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(Modifier.padding(16.dp)) { content() }
    }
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
