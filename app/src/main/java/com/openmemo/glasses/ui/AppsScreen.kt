package com.openmemo.glasses.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.plugins.Plugins

/** Apps tab: plugins (plugins/ and, in the personal build, local-plugins/), then the user's web mini-apps. */
@Composable
fun AppsScreen(app: OpenMemoApp) {
    var openPlugin by rememberSaveable { mutableStateOf<String?>(null) }
    val plugin = Plugins.all.firstOrNull { it.title == openPlugin }
    if (plugin != null) {
        BackHandler { openPlugin = null }
        Column(Modifier.fillMaxSize()) {
            ScreenHeader(plugin.title, onBack = { openPlugin = null })
            plugin.Screen(app)
        }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("Apps")
        Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            GroupCard {
                Plugins.all.forEachIndexed { i, p ->
                    if (i > 0) RowDivider()
                    NavRow(p.title, p.subtitle, p.icon) { openPlugin = p.title }
                }
            }
            SectionLabel("My web apps")
            CustomMiniAppsSection(app)
            Spacer(Modifier.height(16.dp))
        }
    }
}
