package com.meshlink.app.ui.admin.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Router
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun AdminStatChip(
    label: String,
    value: String,
    icon: ImageVector,
    statusColor: Color,
    onClick: (() -> Unit)? = null,
    gloveFriendly: Boolean = false,
    palette: AdminPalette = DarkAdminPalette,
    modifier: Modifier = Modifier
) {
    val minHeight = if (gloveFriendly) 56.dp else 48.dp
    val paddingHorizontal = if (gloveFriendly) 16.dp else 12.dp

    Row(
        modifier = modifier
            .heightIn(min = minHeight)
            .clip(RoundedCornerShape(6.dp))
            .background(palette.panel)
            .border(1.dp, palette.border, RoundedCornerShape(6.dp))
            .semantics(mergeDescendants = true) {
                contentDescription = "$label: $value"
            }
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        role = Role.Button,
                        onClickLabel = "Filter by $label",
                        onClick = onClick
                    )
                } else Modifier
            )
            .padding(horizontal = paddingHorizontal, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = statusColor,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column {
                Text(
                    text = label.uppercase(),
                    color = palette.textMuted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = value,
                    color = palette.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun AdminStatChipDarkPreview() {
    AdminStatChip(
        label = "Mesh Nodes",
        value = "3/5",
        icon = Icons.Filled.Router,
        statusColor = DarkAdminPalette.okFg,
        onClick = {},
        palette = DarkAdminPalette
    )
}

@Preview(showBackground = true)
@Composable
private fun AdminStatChipSunlightPreview() {
    AdminStatChip(
        label = "Mesh Nodes",
        value = "3/5",
        icon = Icons.Filled.Router,
        statusColor = SunlightAdminPalette.okFg,
        onClick = {},
        gloveFriendly = true,
        palette = SunlightAdminPalette
    )
}
