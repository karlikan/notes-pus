package com.radionanny.zametki.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.radionanny.zametki.data.AppSettings
import com.radionanny.zametki.security.PinManager
import com.radionanny.zametki.ui.monitor.DiagnosticsScreen
import com.radionanny.zametki.ui.monitor.MonitorHome
import com.radionanny.zametki.ui.monitor.MonitorSettingsScreen
import com.radionanny.zametki.ui.monitor.PairingScreen
import com.radionanny.zametki.ui.monitor.RecordingsScreen
import com.radionanny.zametki.ui.notes.NoteEditScreen
import com.radionanny.zametki.ui.notes.NotesListScreen
import com.radionanny.zametki.ui.notes.NotesSettingsScreen
import com.radionanny.zametki.ui.theme.ZametkiTheme

object Routes {
    const val NOTES = "notes"
    const val NOTE = "note/{id}"
    const val NOTES_SETTINGS = "notes_settings"
    const val MONITOR = "monitor"
    const val PAIRING = "monitor/pairing"
    const val RECORDINGS = "monitor/recordings"
    const val DIAGNOSTICS = "monitor/diagnostics"
    const val MONITOR_SETTINGS = "monitor/settings"
}

@Composable
fun AppRoot() {
    val g = LocalGraph.current
    val settings by g.settings.flow.collectAsStateWithLifecycle(AppSettings())
    ZametkiTheme(settings.theme) {
        val nav = rememberNavController()
        val openReq by g.session.openMonitorRequest.collectAsStateWithLifecycle()
        LaunchedEffect(openReq) {
            if (openReq) {
                nav.navigate(Routes.MONITOR) { launchSingleTop = true }
                g.session.openMonitorRequest.value = false
            }
        }
        NavHost(nav, startDestination = Routes.NOTES) {
            composable(Routes.NOTES) {
                NotesListScreen(
                    onOpen = { nav.navigate("note/$it") }, onNew = { nav.navigate("note/0") },
                    onSettings = { nav.navigate(Routes.NOTES_SETTINGS) }, onMonitor = { nav.navigate(Routes.MONITOR) }
                )
            }
            composable(Routes.NOTE, arguments = listOf(navArgument("id") { type = NavType.LongType })) { e ->
                NoteEditScreen(e.arguments?.getLong("id") ?: 0L, onClose = { nav.popBackStack() })
            }
            composable(Routes.NOTES_SETTINGS) { NotesSettingsScreen({ nav.popBackStack() }, { nav.navigate(Routes.MONITOR) }) }
            composable(Routes.MONITOR) { MonitorGate(nav, "Радионяня") { MonitorHome(nav) } }
            composable(Routes.PAIRING) { MonitorGate(nav, "Сопряжение") { PairingScreen(nav) } }
            composable(Routes.RECORDINGS) { MonitorGate(nav, "Записи") { RecordingsScreen(nav) } }
            composable(Routes.DIAGNOSTICS) { MonitorGate(nav, "Диагностика") { DiagnosticsScreen(nav) } }
            composable(Routes.MONITOR_SETTINGS) { MonitorGate(nav, "Настройки радионяни") { MonitorSettingsScreen(nav) } }
        }
    }
}

/** Вход в раздел радионяни: создание PIN при первом запуске, затем проверка PIN при каждом входе. */
@Composable
fun MonitorGate(nav: NavHostController, title: String, content: @Composable () -> Unit) {
    val g = LocalGraph.current
    val unlocked by g.session.unlocked.collectAsStateWithLifecycle()
    var pinSet by remember { mutableStateOf(g.pin.isSet()) }
    when {
        !pinSet -> CreatePinScreen(title, onBack = { nav.popBackStack() }) { pinSet = true; g.session.unlocked.value = true }
        !unlocked -> ScreenScaffold("Вход в радионяню", onBack = { nav.popBackStack(Routes.NOTES, false) }) { padding ->
            Column(Modifier.padding(padding).padding(20.dp).fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Введите PIN-код, чтобы открыть раздел радионяни.")
                PinEntry(g.pin, "Войти", allowBiometric = true) { g.session.unlocked.value = true }
            }
        }
        else -> content()
    }
}

@Composable
fun CreatePinScreen(title: String, onBack: () -> Unit, onCreated: () -> Unit) {
    val g = LocalGraph.current
    var pin by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    ScreenScaffold("Создайте PIN-код", onBack) { padding ->
        Column(Modifier.padding(padding).padding(20.dp).fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Раздел «$title» защищён PIN-кодом (4–8 цифр). PIN нужен для входа, остановки передачи, управления записями, геолокацией и парой. Он хранится только на этом устройстве в зашифрованном виде.")
            PinField(pin, { pin = it }, "Новый PIN")
            PinField(repeat, { repeat = it }, "Повторите PIN")
            error?.let { StatusLine(it, androidx.compose.material3.MaterialTheme.colorScheme.error) }
            ActionButton("Сохранить PIN", onClick = {
                when {
                    !PinManager.isValidFormat(pin) -> error = "PIN должен состоять из 4–8 цифр"
                    pin != repeat -> error = "PIN-коды не совпадают"
                    else -> { g.pin.setPin(pin); onCreated() }
                }
            })
        }
    }
}

private fun Modifier.fillMaxSizeWidth(): Modifier = this.then(Modifier.fillMaxWidth())
