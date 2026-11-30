package com.openmemo.glasses.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.data.AppTab

private fun AppTab.icon(): ImageVector = when (this) {
    AppTab.HOME -> Icons.Default.Home
    AppTab.DAY -> Icons.Default.Today
    AppTab.AI -> Icons.Default.AutoAwesome
    AppTab.RECORD -> Icons.Default.FiberManualRecord
    AppTab.PROMPTER -> Icons.Default.Subtitles
    AppTab.APPS -> Icons.Default.Apps
    AppTab.NOTIFICATIONS -> Icons.Default.Notifications
}

@Composable
fun OpenMemoRoot(app: OpenMemoApp) {
    val settings by app.settingsStore.settings.collectAsState()
    var selected by rememberSaveable { mutableStateOf(settings.startTab) }
    val pages = remember { mutableStateListOf<SettingsPage>() }
    // A tab reachable from Home can be hidden from the bar; it still opens, the bar just won't highlight it.
    val tabs = settings.tabs

    BackHandler(enabled = pages.isNotEmpty() || selected != AppTab.HOME) {
        if (pages.isNotEmpty()) pages.removeAt(pages.lastIndex) else selected = AppTab.HOME
    }

    if (pages.isNotEmpty()) {
        Box(Modifier.fillMaxSize()) {
            SettingsPageScreen(
                app, pages.last(),
                onOpen = { pages.add(it) },
                onBack = { pages.removeAt(pages.lastIndex) }
            )
        }
        return
    }

    Scaffold(
        containerColor = BgDark,
        bottomBar = {
            NavigationBar(containerColor = SurfaceDark) {
                tabs.forEach { tab ->
                    NavigationBarItem(
                        selected = selected == tab,
                        onClick = { selected = tab },
                        icon = { Icon(tab.icon(), contentDescription = tab.label) },
                        label = { Text(tab.label, fontSize = 11.sp, maxLines = 1) },
                        colors = NavigationBarItemDefaults.colors(indicatorColor = HudGreenDim.copy(alpha = 0.35f))
                    )
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            androidx.compose.runtime.CompositionLocalProvider(LocalOpenSettings provides { pages.add(SettingsPage.HOME) }) {
            when (selected) {
                AppTab.HOME -> HomeScreen(app, onOpenTab = { selected = it })
                AppTab.DAY -> DayScreen(app)
                AppTab.AI -> AiScreen(app)
                AppTab.RECORD -> RecordScreen(app)
                AppTab.PROMPTER -> TeleprompterScreen(app)
                AppTab.APPS -> AppsScreen(app)
                AppTab.NOTIFICATIONS -> Column {
                    ScreenHeader("Notifications")
                    NotificationsScreen(app)
                }
            }
            }
        }
    }
}
