package com.openmemo.glasses.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Today
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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

    // Settings pages slide in from the side; the tabs fade back in when the last page closes.
    AnimatedContent(
        targetState = pages.toList(),
        transitionSpec = {
            val forward = targetState.size > initialState.size
            (slideInHorizontally(tween(320)) { if (forward) it / 4 else -it / 4 } + fadeIn(tween(320)))
                .togetherWith(slideOutHorizontally(tween(240)) { if (forward) -it / 6 else it / 6 } + fadeOut(tween(200)))
        },
        label = "settingsPages",
        modifier = Modifier.fillMaxSize().background(BgDark)
    ) { stack ->
        if (stack.isNotEmpty()) {
            SettingsPageScreen(
                app, stack.last(),
                onOpen = { pages.add(it) },
                onBack = { pages.removeAt(pages.lastIndex) }
            )
        } else {
            Tabs(app, tabs, selected, onSelect = { selected = it }, openSettings = { pages.add(SettingsPage.HOME) })
        }
    }
}

@Composable
private fun Tabs(app: OpenMemoApp, tabs: List<AppTab>, selected: AppTab, onSelect: (AppTab) -> Unit, openSettings: () -> Unit) {
    Scaffold(
        containerColor = BgDark,
        bottomBar = { FloatingNavBar(tabs, selected, onSelect) }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            CompositionLocalProvider(LocalOpenSettings provides openSettings) {
                AnimatedContent(
                    targetState = selected,
                    transitionSpec = {
                        (fadeIn(tween(280, delayMillis = 60)) + slideInVertically(tween(320)) { it / 40 })
                            .togetherWith(fadeOut(tween(140)))
                    },
                    label = "tabs"
                ) { tab ->
                    when (tab) {
                        AppTab.HOME -> HomeScreen(app, onOpenTab = onSelect)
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
}

/** Rounded floating bar; the selected tab gets an amber pill that springs in. */
@Composable
private fun FloatingNavBar(tabs: List<AppTab>, selected: AppTab, onSelect: (AppTab) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(BgDark)
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(SurfaceCard)
            .border(1.dp, CardLine, RoundedCornerShape(24.dp))
            .height(66.dp),
        horizontalArrangement = Arrangement.SpaceAround,
        verticalAlignment = Alignment.CenterVertically
    ) {
        tabs.forEach { tab -> NavItem(tab, tab == selected, Modifier.weight(1f)) { onSelect(tab) } }
    }
}

@Composable
private fun NavItem(tab: AppTab, isSelected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val tint by animateColorAsState(if (isSelected) Accent else TextFaint, tween(250), label = "navTint")
    val pill by animateColorAsState(if (isSelected) AccentSoft else Color.Transparent, tween(250), label = "navPill")
    val pillScale by animateFloatAsState(
        if (isSelected) 1f else 0.7f, spring(dampingRatio = Spring.DampingRatioMediumBouncy), label = "navScale"
    )
    Column(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.size(width = 46.dp, height = 30.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxSize().scale(pillScale).clip(RoundedCornerShape(12.dp)).background(pill))
            Icon(tab.icon(), contentDescription = tab.label, tint = tint, modifier = Modifier.size(22.dp))
        }
        Text(tab.label, color = tint, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
