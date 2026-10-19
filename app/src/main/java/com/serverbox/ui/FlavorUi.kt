package com.serverbox.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.serverbox.R
import com.serverbox.model.GameType
import com.serverbox.model.ServerConfig
import com.serverbox.model.ServerFlavor

private val PillShape = RoundedCornerShape(50)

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
        Row(
            modifier = Modifier.padding(start = 5.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF0B0D0B)),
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
            Text(
                flavor.label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
