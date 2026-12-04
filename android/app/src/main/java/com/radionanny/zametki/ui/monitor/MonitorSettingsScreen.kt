package com.radionanny.zametki.ui.monitor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.radionanny.zametki.data.AppSettings
import com.radionanny.zametki.data.Quality
import com.radionanny.zametki.data.Role
import com.radionanny.zametki.net.ServerUrl
import com.radionanny.zametki.security.PinManager
import com.radionanny.zametki.service.MonitorService
import com.radionanny.zametki.ui.ActionButton
import com.radionanny.zametki.ui.LocalGraph
import com.radionanny.zametki.ui.PinField
import com.radionanny.zametki.ui.ProvideGuard
import com.radionanny.zametki.ui.ScreenScaffold
import com.radionanny.zametki.ui.Section
import com.radionanny.zametki.ui.StatusLine
import kotlinx.coroutines.launch

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f)); Switch(checked, onChange)
    }
}

@Composable
private fun NumberField(label: String, value: Int, range: IntRange, onSave: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(
        text, { t ->
            if (t.length <= 6 && t.all { it.isDigit() }) { text = t; t.toIntOrNull()?.takeIf { it in range }?.let(onSave) }
        },
        label = { Text(label) }, singleLine = true, supportingText = { Text("Допустимо: ${range.first}–${range.last}") },
        isError = text.toIntOrNull()?.let { it !in range } ?: true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth()
    )
}

@Composable
fun MonitorSettingsScreen(nav: NavHostController) {
    val g = LocalGraph.current
    val scope = rememberCoroutineScope()
    val s by g.settings.flow.collectAsStateWithLifecycle(AppSettings())
    val pair by g.pairStore.pair.collectAsStateWithLifecycle()
    fun upd(f: (AppSettings) -> AppSettings) { scope.launch { g.settings.update(f) } }
    var oldPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var pinMsg by remember { mutableStateOf<String?>(null) }
    var server by remember(s.serverUrl) { mutableStateOf(s.serverUrl) }
    var manual by remember(s.manualHost) { mutableStateOf(s.manualHost) }
    var name by remember(s.deviceName) { mutableStateOf(s.deviceName) }

    ScreenScaffold("Настройки радионяни", onBack = { nav.popBackStack() }) { padding ->
        ProvideGuard { guard ->
            Column(Modifier.padding(padding).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Изменения подключения применяются после перезапуска радионяни.", style = MaterialTheme.typography.bodySmall)
                Section("Устройство") {
                    OutlinedTextField(name, { name = it; if (it.isNotBlank()) { upd { s0 -> s0.copy(deviceName = it.trim()) }; g.pairStore.updateSelf(name = it.trim()) } },
                        label = { Text("Название устройства") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    pair?.let { p ->
                        val other = if (p.selfRole == Role.SENDER) Role.RECEIVER else Role.SENDER
                        Text("Роль: ${if (p.selfRole == Role.SENDER) "Детская" else "Родитель"}")
                        ActionButton("Сменить роль на «${if (other == Role.SENDER) "Детская" else "Родитель"}»", primary = false, enabled = !MonitorService.running, onClick = {
                            guard.require("Сменить роль устройства") { g.pairStore.updateSelf(role = other); upd { it.copy(role = other) } }
                        })
                        Text("Роль нужно сменить и на втором телефоне: у устройств в паре роли должны быть разными. Остановите радионяню перед сменой.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Section("Подключение") {
                    OutlinedTextField(server, { server = it }, label = { Text("Адрес вашего сервера (wss://…)") }, singleLine = true,
                        supportingText = { Text("Пример: radio.example.com:8443. Пусто — только локальный режим и прямое подключение.") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
                    val normalized = ServerUrl.normalize(server)
                    if (server.isNotBlank() && normalized == null) StatusLine("Допускается только защищённое подключение (wss://)", MaterialTheme.colorScheme.error)
                    ActionButton("Сохранить адрес сервера", primary = false, enabled = server.isBlank() || normalized != null, onClick = { upd { it.copy(serverUrl = normalized ?: "") } })
                    NumberField("Порт этого устройства (TCP)", s.listenPort, 1024..65535) { v -> upd { it.copy(listenPort = v) } }
                    OutlinedTextField(manual, { manual = it; upd { s0 -> s0.copy(manualHost = it.trim()) } }, label = { Text("Ручной адрес второго устройства (IP или IP:порт)") },
                        singleLine = true, supportingText = { Text("Для IPv6 с портом: [2001:db8::1]:47831. Используется, если автоматическое обнаружение не работает.") },
                        modifier = Modifier.fillMaxWidth())
                }
                Section("Качество звука (Opus, 48 кГц, моно)") {
                    Quality.entries.forEach { q ->
                        Row(Modifier.fillMaxWidth().clickable { upd { it.copy(quality = q) } }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = s.quality == q, onClick = { upd { it.copy(quality = q) } }); Text(q.title)
                        }
                    }
                    SwitchRow("Автоматическая регулировка усиления микрофона", s.agc) { v -> upd { it.copy(agc = v) } }
                    Text("Битрейт дополнительно подстраивается под качество интернета.", style = MaterialTheme.typography.bodySmall)
                }
                Section("Восстановление связи") {
                    SwitchRow("Автоматически переподключаться", s.autoReconnect) { v -> upd { it.copy(autoReconnect = v) } }
                    NumberField("Максимум попыток подряд", s.maxReconnectAttempts, 1..50) { v -> upd { it.copy(maxReconnectAttempts = v) } }
                }
                Section("Записи") {
                    NumberField("Срок хранения записей, дней (0 — не удалять)", s.retentionDays, 0..3650) { v -> upd { it.copy(retentionDays = v) } }
                }
                Section("Местоположение") {
                    listOf(10, 30, 60, 300).forEach { sec ->
                        Row(Modifier.fillMaxWidth().clickable { upd { it.copy(locationIntervalSec = sec) } }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = s.locationIntervalSec == sec, onClick = { upd { it.copy(locationIntervalSec = sec) } })
                            Text(if (sec < 60) "каждые $sec с (больше расход батареи)" else "каждые ${sec / 60} мин")
                        }
                    }
                }
                Section("Батарея") {
                    NumberField("Предупреждать при заряде второго устройства ниже, %", s.lowBatteryWarnPct, 0..90) { v -> upd { it.copy(lowBatteryWarnPct = v) } }
                    NumberField("Останавливать передачу на детской при заряде ниже, % (0 — выкл.)", s.stopAtBatteryPct, 0..50) { v -> upd { it.copy(stopAtBatteryPct = v) } }
                }
                Section("PIN-код") {
                    PinField(oldPin, { oldPin = it }, "Текущий PIN")
                    PinField(newPin, { newPin = it }, "Новый PIN (4–8 цифр)")
                    pinMsg?.let { StatusLine(it, MaterialTheme.colorScheme.onSurface) }
                    ActionButton("Изменить PIN", primary = false, enabled = oldPin.length >= 4 && PinManager.isValidFormat(newPin), onClick = {
                        pinMsg = when (val r = g.pin.changePin(oldPin, newPin)) {
                            PinManager.Result.Ok -> "PIN изменён"
                            is PinManager.Result.Wrong -> "Неверный текущий PIN. Осталось попыток: ${r.attemptsBeforeLock}"
                            is PinManager.Result.Locked -> "Слишком много попыток. Подождите ${(r.untilMs - System.currentTimeMillis()) / 1000 + 1} с"
                            PinManager.Result.NotSet -> "PIN не задан"
                        }
                        oldPin = ""; newPin = ""
                    })
                }
            }
        }
    }
}
