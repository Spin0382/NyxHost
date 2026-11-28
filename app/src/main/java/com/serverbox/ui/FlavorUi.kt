package com.serverbox.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.serverbox.R
import com.serverbox.model.GameType
import com.serverbox.model.ServerConfig
import com.serverbox.model.ServerFlavor

/** Logo oficial del software de servidor de Minecraft. */
@DrawableRes
fun flavorLogoRes(flavor: ServerFlavor): Int = when (flavor) {
    ServerFlavor.PAPER -> R.drawable.ic_paper
    ServerFlavor.PURPUR -> R.drawable.ic_purpur
    ServerFlavor.FOLIA -> R.drawable.ic_folia
    ServerFlavor.VANILLA -> R.drawable.ic_minecraft
    ServerFlavor.FABRIC -> R.drawable.ic_fabric
    ServerFlavor.FORGE -> R.drawable.ic_forge
    ServerFlavor.NEOFORGE -> R.drawable.ic_neoforge
    ServerFlavor.PUMPKIN -> R.drawable.ic_pumpkin
}

/** Logo a mostrar en la tarjeta de un servidor (flavor para MC, árbol para Terraria). */
@DrawableRes
fun serverLogoRes(config: ServerConfig): Int =
    if (config.type == GameType.MINECRAFT) flavorLogoRes(config.flavor)
    else R.drawable.ic_terraria

/** Mosaico cuadrado con el logo, para listas y cabeceras. */
@Composable
fun LogoTile(
    @DrawableRes logoRes: Int,
    size: androidx.compose.ui.unit.Dp = 56.dp,
    highlighted: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size / 3.5f))
            .background(
                if (highlighted) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(logoRes),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(size * 0.72f).padding(4.dp),
        )
    }
}

/** Píldora de selección de software con su logo, al estilo AnvilMC. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlavorChip(
    flavor: ServerFlavor,
    selected: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        // El logo va dentro de label, no en leadingIcon: ese slot esta dimensionado para un
        // icono de 18 dp y meterle un contenedor de 26 dp descuadraba el espaciado interno.
        label = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = painterResource(flavorLogoRes(flavor)),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(flavor.label)
            }
        },
        modifier = Modifier.defaultMinSize(minHeight = 48.dp, minWidth = 48.dp),
    )
}
