package studio.vlog

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import studio.vlog.ui.*

fun main() = application {
    val state = remember { AppState() }
    Window(
        onCloseRequest = ::exitApplication,
        title = "Vlog Studio",
        state = rememberWindowState(width = 1440.dp, height = 920.dp),
    ) {
        MaterialTheme(colorScheme = darkColorScheme(primary = Sun, onPrimary = Ink, secondary = Sun)) {
            Surface(Modifier.fillMaxSize()) { App(state) }
        }
    }
}

private val icons: Map<Screen, ImageVector> = mapOf(
    Screen.DASHBOARD to Icons.Filled.Dashboard,
    Screen.PROJECT to Icons.Filled.Folder, Screen.CUT to Icons.Filled.ContentCut, Screen.PRIVACY to Icons.Filled.Face,
    Screen.MUSIC to Icons.Filled.MusicNote, Screen.EXPORT to Icons.Filled.Movie, Screen.SHORTS to Icons.Filled.Smartphone,
    Screen.PUBLISH to Icons.Filled.Upload, Screen.SETTINGS to Icons.Filled.Settings,
)

@Composable
fun App(state: AppState) {
    val settings by state.settings.collectAsState()
    val message by state.message.collectAsState()
    Column(Modifier.fillMaxSize()) {
        TopBar(state)
        UpdateBanner(state)
        Box(Modifier.weight(1f)) {
            if (settings.advancedMode) AdvancedApp(state)
            else Box(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 16.dp)) { GuidedRoot(state) }
        }
        message?.let {
            Row(Modifier.fillMaxWidth().background(Color(0xFF33302A)).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(it, Modifier.weight(1f))
                TextButton({ state.message.value = null }) { Text("OK") }
            }
        }
        if (settings.advancedMode) JobsPanel(state)
    }
}

@Composable
fun TopBar(state: AppState) {
    val settings by state.settings.collectAsState()
    val project by state.project.collectAsState()
    Surface(tonalElevation = 2.dp) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Movie, null, tint = Sun); Spacer(Modifier.width(8.dp))
            Text("Vlog Studio", fontSize = 17.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            project?.let { Text("  ·  ${it.name}", color = Color.Gray) }
            Spacer(Modifier.weight(1f))
            val gmode by state.gmode.collectAsState()
            if (!settings.advancedMode && gmode != GMode.HOME) {
                OutlinedButton({ state.gmode.value = GMode.HOME }) { Icon(Icons.Filled.Home, null); Spacer(Modifier.width(6.dp)); Text("Home") }
                Spacer(Modifier.width(16.dp))
            }
            Text("Guided", color = if (!settings.advancedMode) Sun else Color.Gray, fontSize = 14.sp)
            Switch(settings.advancedMode, { state.saveSettings(settings.copy(advancedMode = it)) }, Modifier.padding(horizontal = 8.dp))
            Text("Advanced", color = if (settings.advancedMode) Sun else Color.Gray, fontSize = 14.sp)
            Spacer(Modifier.width(12.dp))
            IconButton({ state.saveSettings(settings.copy(advancedMode = true)); state.screen.value = Screen.SETTINGS }) {
                Icon(Icons.Filled.Settings, "Settings")
            }
        }
    }
}

@Composable
fun AdvancedApp(state: AppState) {
    val screen by state.screen.collectAsState()
    val project by state.project.collectAsState()
    Row(Modifier.fillMaxSize()) {
        NavigationRail {
            Spacer(Modifier.height(8.dp))
            Screen.entries.forEach { s ->
                NavigationRailItem(
                    selected = s == screen, onClick = { state.screen.value = s },
                    enabled = s == Screen.DASHBOARD || s == Screen.PROJECT || s == Screen.SETTINGS || project != null,
                    icon = { Icon(icons.getValue(s), s.title) }, label = { Text(s.title) },
                )
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(20.dp)) {
                when (screen) {
                    Screen.DASHBOARD -> DashboardScreen(state)
                    Screen.PROJECT -> ProjectScreen(state)
                    Screen.CUT -> CutScreen(state)
                    Screen.PRIVACY -> PrivacyScreen(state)
                    Screen.MUSIC -> MusicScreen(state)
                    Screen.EXPORT -> ExportScreen(state)
                    Screen.SHORTS -> ShortsScreen(state)
                    Screen.PUBLISH -> PublishScreen(state)
                    Screen.SETTINGS -> SettingsScreen(state)
                }
            }
        }
    }
}

@Composable
fun JobsPanel(state: AppState) {
    val jobs by state.jobs.collectAsState()
    if (jobs.isEmpty()) return
    var expanded by remember { mutableStateOf<String?>(null) }
    Surface(tonalElevation = 3.dp) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp).padding(horizontal = 16.dp, vertical = 8.dp)) {
            items(jobs, key = { it.id }) { j ->
                Column(Modifier.padding(vertical = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val color = when (j.status) {
                            JobStatus.RUNNING -> Sun; JobStatus.DONE -> Color(0xFF7BD88F)
                            JobStatus.FAILED -> Color(0xFFFF6B6B); JobStatus.CANCELLED -> Color.Gray
                        }
                        Text(j.title, Modifier.width(260.dp), color = color)
                        LinearProgressIndicator({ j.progress }, Modifier.weight(1f).padding(horizontal = 12.dp))
                        Text(j.step, Modifier.width(380.dp), maxLines = 1, fontSize = 12.sp)
                        if (j.status == JobStatus.RUNNING) TextButton({ state.cancel(j.id) }) { Text("Cancel") }
                        TextButton({ expanded = if (expanded == j.id) null else j.id }) { Text("Log") }
                    }
                    if (expanded == j.id) Text(j.log.takeLast(12).joinToString("\n").ifBlank { "(no log yet)" },
                        fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Color.LightGray)
                }
            }
        }
    }
}

@Composable
fun UpdateBanner(state: AppState) {
    val upd by state.update.collectAsState()
    var hidden by remember { mutableStateOf<String?>(null) }
    val r = upd ?: return
    if (hidden == r.version) return
    Row(Modifier.fillMaxWidth().background(Color(0xFF2B2618)).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.SystemUpdate, null, tint = Sun); Spacer(Modifier.width(10.dp))
        Text("Vlog Studio ${r.version} is ready (you have ${studio.vlog.engine.Updater.currentVersion}).", Modifier.weight(1f))
        TextButton({ hidden = r.version }) { Text("Later") }
        Button({ state.installUpdate() }) { Text("Update & restart") }
    }
}
