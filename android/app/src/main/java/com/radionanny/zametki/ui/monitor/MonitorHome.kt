package com.radionanny.zametki.ui.monitor

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.radionanny.zametki.data.AppSettings
import com.radionanny.zametki.data.Role
import com.radionanny.zametki.engine.EngineState
import com.radionanny.zametki.engine.LinkState
import com.radionanny.zametki.net.NetworkDiag
import com.radionanny.zametki.pairing.PairInfo
import com.radionanny.zametki.pairing.PairState
import com.radionanny.zametki.rtc.Route
import com.radionanny.zametki.service.MonitorService
import com.radionanny.zametki.ui.ActionButton
import com.radionanny.zametki.ui.Buttons
import com.radionanny.zametki.ui.ConfirmDialog
import com.radionanny.zametki.ui.InfoRow
import com.radionanny.zametki.ui.LocalGraph
import com.radionanny.zametki.ui.ProvideGuard
import com.radionanny.zametki.ui.Routes
import com.radionanny.zametki.ui.ScreenScaffold
import com.radionanny.zametki.ui.Section
import com.radionanny.zametki.ui.StatusLine
import com.radionanny.zametki.ui.formatDuration
import com.radionanny.zametki.ui.formatTime
import com.radionanny.zametki.ui.theme.OkGreen
import com.radionanny.zametki.ui.theme.WarnOrange
import org.json.JSONObject

fun Context.has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

@Composable
fun MonitorHome(nav: NavHostController) {
    val g = LocalGraph.current
    val ctx = LocalContext.current
    val state by g.engine.state.collectAsStateWithLifecycle()
    val pair by g.pairStore.pair.collectAsStateWithLifecycle()
    val settings by g.settings.flow.collectAsStateWithLifecycle(AppSettings())
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var signal by remember { mutableStateOf<Int?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var confirmUnpair by remember { mutableStateOf(false) }
    val serviceRunning = MonitorService.running
    LaunchedEffect(Unit) {
        while (true) { now = System.currentTimeMillis(); signal = NetworkDiag.signalDbm(ctx); kotlinx.coroutines.delay(1000) }
    }
    val p = pair

    // Запрос разрешений: запуск сервиса возможен только после явного действия и при выданных разрешениях.
    val startAfterPerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val sender = p?.selfRole == Role.SENDER
        if (sender && !ctx.has(Manifest.permission.RECORD_AUDIO)) notice = "Без доступа к микрофону детская не может работать. Разрешите микрофон в настройках Android."
        else MonitorService.start(ctx)
    }
    val locPerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (ctx.has(Manifest.permission.ACCESS_FINE_LOCATION) || ctx.has(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            // Тип сервиса «location» объявляется при запуске: перезапускаем объявление типа.
            if (MonitorService.running) MonitorService.start(ctx)
            g.engine.startLocationLocal { notice = it }
        } else notice = "Геолокация не разрешена. Включите разрешение в настройках Android."
    }
    fun startService() {
        val need = buildList {
            if (p?.selfRole == Role.SENDER) add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { !ctx.has(it) }
        if (need.isEmpty()) MonitorService.start(ctx) else startAfterPerms.launch(need.toTypedArray())
    }

    ScreenScaffold("Радионяня", onBack = { nav.popBackStack(Routes.NOTES, false) }) { padding ->
        ProvideGuard { guard ->
            Column(
                Modifier.padding(padding).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (p == null) {
                    Section("Начало работы") {
                        Text("Объедините два телефона в пару: на одном нажмите «Создать пару», на втором — «Подключиться к устройству».")
                        ActionButton("Создать или подключить пару", onClick = { nav.navigate(Routes.PAIRING) })
                    }
                    LinksSection(nav)
                    return@Column
                }
                if (p.state == PairState.PENDING) {
                    Section("Сопряжение не завершено") {
                        Text("Пара ещё не подтверждена на обоих устройствах.")
                        ActionButton("Продолжить сопряжение", onClick = { nav.navigate(Routes.PAIRING) })
                    }
                }
                if (state.unexpectedStop && p.selfRole == Role.SENDER) {
                    Section("Радионяня была остановлена") {
                        StatusLine("Прошлый сеанс завершился неожиданно: устройство перезагружено, приложение остановлено системой или принудительно. Микрофон сам не включается — запустите радионяню заново.", WarnOrange)
                        ActionButton("Понятно", primary = false, onClick = { g.engine.acknowledgeUnexpectedStop() })
                    }
                }
                StatusSection(p, state, serviceRunning, now, signal)
                if (p.state == PairState.TRUSTED) {
                    ServiceSection(p, state, serviceRunning, onStart = { startService() },
                        onStop = { guard.require("Выключить радионяню") { MonitorService.stop(ctx) } },
                        onRetry = { g.engine.retryNow() })
                    AudioSection(p, state, serviceRunning, settings, guard,
                        onVolume = { g.engine.setVolume(it) })
                    RecordingSection(p, state, serviceRunning, guard, nav)
                    LocationSection(p, state, serviceRunning, settings, guard, onLocalStart = {
                        if (ctx.has(Manifest.permission.ACCESS_FINE_LOCATION) || ctx.has(Manifest.permission.ACCESS_COARSE_LOCATION))
                            g.engine.startLocationLocal { notice = it }
                        else locPerms.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    }, onMap = { fix -> openMap(ctx, fix.lat, fix.lon) { notice = it } })
                }
                PairSection(p, state, onUnpair = { guard.require("Удалить устройство из пары") { confirmUnpair = true } })
                state.commandStatus?.let { StatusLine(it, if (it.startsWith("✗")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) }
                notice?.let { StatusLine(it, MaterialTheme.colorScheme.error) }
                LinksSection(nav)
            }
            if (confirmUnpair) ConfirmDialog(
                "Удалить пару?",
                "Ключи пары будут стёрты на этом устройстве. Старый QR-код перестанет работать. Для нового подключения создайте новую пару.",
                "Удалить",
                onDismiss = { confirmUnpair = false },
                onConfirm = {
                    confirmUnpair = false
                    MonitorService.stop(ctx)
                    g.engine.stop(true)
                    g.pairStore.clear()
                }
            )
        }
    }
}

private fun openMap(ctx: Context, lat: Double, lon: Double, onError: (String) -> Unit) {
    val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon(Детская)")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try { ctx.startActivity(geo) } catch (_: ActivityNotFoundException) {
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/?mlat=$lat&mlon=$lon#map=17/$lat/$lon")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) { onError("На устройстве нет приложения для карт или браузера") }
    }
}

@Composable
private fun linkColor(l: LinkState): Color = when (l) {
    LinkState.CONNECTED -> OkGreen
    LinkState.FAILED -> MaterialTheme.colorScheme.error
    LinkState.STOPPED -> MaterialTheme.colorScheme.onSurfaceVariant
    else -> WarnOrange
}

@Composable
private fun StatusSection(p: PairInfo, s: EngineState, serviceRunning: Boolean, now: Long, signal: Int?) {
    Section("Состояние") {
        InfoRow("Это устройство", "${p.selfName} · ID ${p.shortSelfId}")
        InfoRow("Роль", if (p.selfRole == Role.SENDER) "Детская (передаёт звук)" else "Родитель (слушает)")
        p.peerName?.let { InfoRow("Второе устройство", it + (p.peerId?.let { id -> " · ID ${id.take(8)}" } ?: "")) }
        InfoRow("Соединение", s.link.title + if (s.link == LinkState.RECONNECTING || s.link == LinkState.CONNECTING) " (попытка ${s.reconnectAttempt} из ${s.maxAttempts})" else "", linkColor(s.link))
        if (s.link == LinkState.CONNECTED) {
            InfoRow("Канал", s.linkDetail)
            val (txt, col) = when (s.route) {
                Route.RELAY -> "Через собственный TURN-сервер (ретрансляция)" to WarnOrange
                Route.LOCAL -> "Прямое, в локальной сети" to OkGreen
                Route.DIRECT -> "Прямое соединение через интернет" to OkGreen
                Route.NONE -> (if (s.streaming) "Определяется…" else "Звук не передаётся") to MaterialTheme.colorScheme.onSurface
            }
            InfoRow("Маршрут звука", txt + if (s.routeDetail.isNotEmpty() && s.route != Route.NONE) " — ${s.routeDetail}" else "", col)
        }
        InfoRow("Сеть этого устройства", s.netTransport.ifEmpty { "—" } + (signal?.let { " · сигнал $it дБм" } ?: ""))
        InfoRow("Служба в фоне", if (serviceRunning) "работает (уведомление активно)" else "не запущена", if (serviceRunning) OkGreen else MaterialTheme.colorScheme.onSurface)
        val micText = when {
            p.selfRole == Role.SENDER -> if (s.micError != null) "недоступен: ${s.micError}" else if (s.streaming) "активен, звук передаётся" else "не используется"
            s.peer == null -> "нет данных"
            !s.peer.micOk -> "недоступен на детском устройстве"
            s.peer.streaming -> "активен"
            else -> "не используется"
        }
        InfoRow("Микрофон", micText, if (s.micError != null || s.peer?.micOk == false) MaterialTheme.colorScheme.error else Color.Unspecified)
        if (s.streaming && s.sessionStart > 0) InfoRow("Время сеанса", formatDuration(now - s.sessionStart))
        if (s.lastActivity > 0) InfoRow("Последняя активность", formatTime(s.lastActivity))
        s.peer?.let { pe ->
            if (pe.battery >= 0) InfoRow("Заряд второго устройства", "${pe.battery}%" + if (pe.charging) " (заряжается)" else "",
                if (pe.battery < 15 && !pe.charging) MaterialTheme.colorScheme.error else Color.Unspecified)
            if (pe.note.isNotEmpty()) StatusLine(pe.note, WarnOrange)
        }
        if (s.weakNetwork) StatusLine("Слабое интернет-соединение: возможны прерывания звука (потери ${"%.0f".format(s.lossPercent)}%, задержка ${s.rttMs} мс).", WarnOrange)
        s.error?.let { StatusLine(it, MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun ServiceSection(p: PairInfo, s: EngineState, running: Boolean, onStart: () -> Unit, onStop: () -> Unit, onRetry: () -> Unit) {
    val sender = p.selfRole == Role.SENDER
    Section(if (sender) "Режим готовности" else "Подключение") {
        Text(
            if (sender) "В режиме готовности запущена служба, телефон принимает команды родителя. Микрофон при этом не используется, пока не начата передача."
            else "Запустите приём, чтобы слушать детскую даже при свёрнутом приложении.",
            style = MaterialTheme.typography.bodyMedium
        )
        Buttons {
            ActionButton(if (sender) "Включить радионяню" else "Подключиться и слушать", onClick = onStart, enabled = !running)
            ActionButton(if (sender) "Выключить радионяню" else "Отключиться", onClick = onStop, enabled = running, primary = false)
            if (running) ActionButton("Переподключить", onClick = onRetry, primary = false)
        }
    }
}

@Composable
private fun LevelBar(level: Float) {
    LinearProgressIndicator(progress = { kotlin.math.sqrt(level.coerceIn(0f, 1f)) }, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun AudioSection(p: PairInfo, s: EngineState, running: Boolean, settings: AppSettings, guard: com.radionanny.zametki.ui.PinGuard, onVolume: (Float) -> Unit) {
    val g = LocalGraph.current
    val sender = p.selfRole == Role.SENDER
    var notice by remember { mutableStateOf<String?>(null) }
    var volume by remember(settings.volume) { mutableStateOf(settings.volume) }
    Section("Управление звуком") {
        InfoRow("Передача звука", if (s.streaming) "идёт" else "остановлена", if (s.streaming) OkGreen else Color.Unspecified)
        Text("Уровень звука", style = MaterialTheme.typography.labelMedium)
        LevelBar(s.level)
        if (s.streaming) InfoRow("Качество канала", "задержка ${if (s.rttMs >= 0) "${s.rttMs} мс" else "—"} · потери ${"%.1f".format(s.lossPercent)}% · ${s.bitrateKbps} кбит/с")
        Buttons {
            if (sender) {
                ActionButton("Начать передачу", enabled = running && !s.streaming, onClick = { g.engine.startStreamLocal { notice = it } })
                ActionButton("Остановить передачу", enabled = s.streaming, primary = false,
                    onClick = { guard.require("Остановить передачу звука") { g.engine.stopStreamLocal() } })
            } else {
                ActionButton("Запустить передачу", enabled = running && s.link == LinkState.CONNECTED && !s.streaming, onClick = { g.engine.sendCommand("START_STREAM") })
                ActionButton("Остановить передачу", enabled = running && s.link == LinkState.CONNECTED, primary = false,
                    onClick = { guard.require("Остановить передачу звука") { g.engine.sendCommand("STOP_STREAM") } })
            }
        }
        if (!sender) {
            Buttons {
                ActionButton("Проверить микрофон", enabled = running && s.link == LinkState.CONNECTED, primary = false, onClick = { g.engine.sendCommand("MIC_CHECK") })
                ActionButton("Проверить соединение", enabled = running, primary = false, onClick = { g.engine.checkConnection() })
                ActionButton("Состояние устройства", enabled = running && s.link == LinkState.CONNECTED, primary = false, onClick = { g.engine.sendCommand("STATUS") })
            }
            Row2("Выключить звук (соединение сохраняется)") {
                Switch(checked = s.muted, onCheckedChange = { g.engine.setMuted(it) })
            }
            Text("Громкость: ${(volume * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
            @Suppress("DEPRECATION") // перегрузка со SliderState в этой версии Material3 нестабильна по API
            Slider(value = volume, onValueChange = { volume = it }, onValueChangeFinished = { onVolume(volume) }, valueRange = 0f..2f)
        }
        notice?.let { StatusLine(it, MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun Row2(label: String, control: @Composable () -> Unit) {
    androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f)); control()
    }
}

@Composable
private fun RecordingSection(p: PairInfo, s: EngineState, running: Boolean, guard: com.radionanny.zametki.ui.PinGuard, nav: NavHostController) {
    val g = LocalGraph.current
    val sender = p.selfRole == Role.SENDER
    var notice by remember { mutableStateOf<String?>(null) }
    Section("Запись звука") {
        InfoRow("Запись", if (s.recording) "идёт" else "не ведётся", if (s.recording) WarnOrange else Color.Unspecified)
        Text("Запись начинается только по явной команде и только во время передачи звука. На детском устройстве при этом показывается отдельное уведомление. Сообщите всем, кого записываете (например, няне), и соблюдайте законы о записи разговоров.", style = MaterialTheme.typography.bodySmall)
        Buttons {
            ActionButton("Начать запись", enabled = running && !s.recording && (if (sender) s.streaming else s.link == LinkState.CONNECTED), onClick = {
                if (sender) g.engine.startRecordingLocal { notice = it } else g.engine.sendCommand("REC_START")
            })
            ActionButton("Остановить запись", enabled = s.recording, primary = false, onClick = {
                guard.require("Остановить запись") { if (sender) g.engine.stopRecordingLocal() else g.engine.sendCommand("REC_STOP") }
            })
            if (!sender) ActionButton("Сохранённые записи", primary = false, onClick = { nav.navigate(Routes.RECORDINGS) })
        }
        s.recordingsNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        notice?.let { StatusLine(it, MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun LocationSection(
    p: PairInfo, s: EngineState, running: Boolean, settings: AppSettings, guard: com.radionanny.zametki.ui.PinGuard,
    onLocalStart: () -> Unit, onMap: (com.radionanny.zametki.engine.LocationFix) -> Unit
) {
    val g = LocalGraph.current
    val sender = p.selfRole == Role.SENDER
    Section("Местоположение") {
        InfoRow("Передача местоположения", if (s.locationSharing) "включена" else "выключена", if (s.locationSharing) WarnOrange else Color.Unspecified)
        s.location?.let { f ->
            InfoRow("Координаты", "%.6f, %.6f".format(f.lat, f.lon))
            InfoRow("Точность", "±${f.accuracy.toInt()} м (${f.provider})")
            InfoRow("Обновлено", formatTime(f.ts))
        } ?: if (!sender) Text("Координат пока нет", style = MaterialTheme.typography.bodyMedium) else Unit
        Text("Интервал обновления: ${settings.locationIntervalSec} с (меняется в настройках, влияет на заряд).", style = MaterialTheme.typography.bodySmall)
        Buttons {
            ActionButton("Включить местоположение", enabled = running && !s.locationSharing && (sender || s.link == LinkState.CONNECTED), onClick = {
                if (sender) onLocalStart() else g.engine.sendCommand("LOC_START", JSONObject().put("interval", settings.locationIntervalSec))
            })
            ActionButton("Отключить", enabled = s.locationSharing, primary = false, onClick = {
                guard.require("Отключить передачу местоположения") { if (sender) g.engine.stopLocationLocal() else g.engine.sendCommand("LOC_STOP") }
            })
            if (s.location != null) ActionButton("Открыть на карте", primary = false, onClick = { onMap(s.location) })
        }
    }
}

@Composable
private fun PairSection(p: PairInfo, s: EngineState, onUnpair: () -> Unit) {
    Section("Пара устройств") {
        InfoRow("Идентификатор пары", p.pairId.take(8) + "…")
        InfoRow("Статус", if (p.state == PairState.TRUSTED) "подтверждена" else "ожидает подтверждения")
        InfoRow("Сервер (удалённый режим)", s.serverState)
        s.nsdFound?.let { InfoRow("Найдено в локальной сети", it) }
        Buttons { ActionButton("Удалить пару / заменить телефон", onClick = onUnpair, primary = false) }
    }
}

@Composable
private fun LinksSection(nav: NavHostController) {
    Section("Ещё") {
        Buttons {
            ActionButton("Диагностика", primary = false, onClick = { nav.navigate(Routes.DIAGNOSTICS) })
            ActionButton("Настройки радионяни", primary = false, onClick = { nav.navigate(Routes.MONITOR_SETTINGS) })
        }
    }
}
