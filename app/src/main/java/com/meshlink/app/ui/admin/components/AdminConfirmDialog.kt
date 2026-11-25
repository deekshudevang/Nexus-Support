package com.meshlink.app.ui.admin.components

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun AdminConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String = "CONFIRM",
    dismissLabel: String = "CANCEL",
    isDestructive: Boolean = false,
    gloveFriendly: Boolean = false,
    palette: AdminPalette = DarkAdminPalette,
    icon: ImageVector = Icons.Filled.Warning,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val confirmBg = if (isDestructive) palette.criticalButtonBg else palette.primaryButtonBg
    val minHeight = if (gloveFriendly) 56.dp else 48.dp

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        titleContentColor = palette.textPrimary,
        textContentColor = palette.textSecondary,
        icon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isDestructive) palette.criticalFg else palette.accent
            )
        },
        title = {
            Text(
                text = title.uppercase(),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp
            )
        },
        text = {
            Text(
                text = message,
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                shape = RoundedCornerShape(4.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = confirmBg,
                    contentColor = Color.White
                ),
                modifier = Modifier.heightIn(min = minHeight)
            ) {
                Text(
                    text = confirmLabel,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier.heightIn(min = minHeight)
            ) {
                Text(
                    text = dismissLabel,
                    color = palette.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp
                )
            }
        }
    )
}

@Preview(showBackground = true)
@Composable
private fun AdminConfirmDialogPreview() {
    AdminConfirmDialog(
        title = "Lock Console?",
        message = "Immediately terminates admin session and returns to PIN gate.",
        isDestructive = true,
        onConfirm = {},
        onDismiss = {}
    )
}
