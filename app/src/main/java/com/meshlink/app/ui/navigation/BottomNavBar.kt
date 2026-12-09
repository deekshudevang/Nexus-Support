package com.meshlink.app.ui.navigation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute

data class BottomNavItem(
    val screen:         Screen,
    val route:          String,
    val label:          String,
    val selectedIcon:   ImageVector,
    val unselectedIcon: ImageVector,
    val isSos:          Boolean = false,
    val labelRes:       Int? = null
)

val bottomNavItems = listOf(
    BottomNavItem(
        screen         = Screen.Home,
        route          = Screen.Home.route,
        label          = "CHATS",
        selectedIcon   = Icons.Filled.Forum,
        unselectedIcon = Icons.Outlined.Forum,
        labelRes       = com.meshlink.app.R.string.nav_chats
    ),
    BottomNavItem(
        screen         = Screen.Discovery,
        route          = Screen.Discovery.route,
        label          = "DISCOVER",
        selectedIcon   = Icons.Filled.WifiTethering,
        unselectedIcon = Icons.Outlined.WifiTethering,
        labelRes       = com.meshlink.app.R.string.nav_discover
    ),
    BottomNavItem(
        screen         = Screen.Map,
        route          = Screen.Map.route,
        label          = "MAP",
        selectedIcon   = Icons.Filled.Map,
        unselectedIcon = Icons.Outlined.Map,
        labelRes       = com.meshlink.app.R.string.nav_map
    ),
    BottomNavItem(
        screen         = Screen.AiAssistant,
        route          = Screen.AiAssistant.route,
        label          = "AI",
        selectedIcon   = Icons.Filled.AutoAwesome,
        unselectedIcon = Icons.Outlined.AutoAwesome,
        labelRes       = com.meshlink.app.R.string.nav_ai
    ),
    BottomNavItem(
        screen         = Screen.Sos,
        route          = Screen.Sos.route,
        label          = "SOS",
        selectedIcon   = Icons.Filled.Warning,
        unselectedIcon = Icons.Filled.Warning,
        isSos          = true,
        labelRes       = com.meshlink.app.R.string.nav_sos
    )
)

@Composable
fun MeshBottomNavBar(
    currentDestination: NavDestination?,
    onNavigate:         (Screen) -> Unit,
    modifier:           Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Transparent)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(16.dp, RoundedCornerShape(32.dp), ambientColor = MaterialTheme.colorScheme.primary),
            shape = RoundedCornerShape(32.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.95f) // Glassmorphic tint
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp)
                    .selectableGroup(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment     = Alignment.CenterVertically
            ) {
                bottomNavItems.forEach { item ->
                    NavItem(
                        item     = item,
                        selected = currentDestination?.hasRoute(item.screen::class) == true,
                        onClick  = { onNavigate(item.screen) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

/**
 * Backwards-compatible overload for string-based callers and tests.
 */
@Composable
fun MeshBottomNavBar(
    currentRoute: String?,
    onNavigate:   (String) -> Unit,
    modifier:     Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Transparent)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(16.dp, RoundedCornerShape(32.dp), ambientColor = MaterialTheme.colorScheme.primary),
            shape = RoundedCornerShape(32.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.95f)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp)
                    .selectableGroup(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment     = Alignment.CenterVertically
            ) {
                bottomNavItems.forEach { item ->
                    val isSelected = currentRoute == item.route || currentRoute == item.screen::class.qualifiedName
                    NavItem(
                        item     = item,
                        selected = isSelected,
                        onClick  = { onNavigate(item.route) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun NavItem(
    item:     BottomNavItem,
    selected: Boolean,
    onClick:  () -> Unit,
    modifier: Modifier = Modifier
) {
    val iconColor by animateColorAsState(
        targetValue   = when {
            item.isSos -> MaterialTheme.colorScheme.error
            selected   -> MaterialTheme.colorScheme.primary
            else       -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label         = "navIconColor"
    )

    Column(
        modifier            = modifier
            .selectable(selected = selected, onClick = onClick, role = Role.Tab)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        val labelText = item.labelRes?.let { stringResource(it) } ?: item.label
        Box(
            modifier         = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(
                    when {
                        item.isSos && selected -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.2f)
                        selected               -> MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                        else                   -> Color.Transparent
                    }
                )
                .padding(horizontal = 20.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector        = if (selected) item.selectedIcon else item.unselectedIcon,
                contentDescription = null,
                tint               = iconColor,
                modifier           = Modifier.size(24.dp)
            )
        }
        Text(
            text = labelText,
            style = MaterialTheme.typography.labelSmall,
            color = iconColor,
            maxLines = 1,
            softWrap = false
        )
    }
}
