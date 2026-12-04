package com.radionanny.zametki.ui.monitor

import android.Manifest
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.radionanny.zametki.data.AppSettings
import com.radionanny.zametki.data.Role
import com.radionanny.zametki.net.NatAdvisor
import com.radionanny.zametki.net.NetworkDiag
import com.radionanny.zametki.net.ServerUrl
import com.radionanny.zametki.rtc.Route
import com.radionanny.zametki.service.MonitorService
import com.radionanny.zametki.ui.ActionButton
import com.radionanny.zametki.ui.Buttons
import com.radionanny.zametki.ui.InfoRow
import com.radionanny.zametki.ui.LocalGraph
import com.radionanny.zametki.ui.ScreenScaffold
import com.radionanny.zametki.ui.Section
import com.radionanny.zametki.ui.formatDate
import com.radionanny.zametki.ui.theme.OkGreen
import com.radionanny.zametki.ui.theme.WarnOrange
import kotlinx.coroutines.launch

@Composable
fun DiagnosticsScreen(nav: NavHostController) {
    val g = LocalGraph.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by g.engine.state.collectAsStateWithLifecycle()
    val settings by g.settings.flow.collectAsStateWithLifecycle(AppSettings())
    val pair by g.pairStore.pair.collectAsStateWithLifecycle()
    val events by g.db.events().recent().collectAsStateWithLifecycle(emptyList())
    var publicIp by remember { mutableStateOf<String?>(null) }
    var ipChecked by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    val addrs = remember(refresh) { NetworkDiag.localAddresses() }
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    val micPerm = ctx.has(Manifest.permission.RECORD_AUDIO)
    val locPerm = ctx.has(Manifest.permission.ACCESS_FINE_LOCATION) || ctx.has(Manifest.permission.ACCESS_COARSE_LOCATION)
    val notifPerm = Build.VERSION.SDK_INT < 33 || ctx.has(Manifest.permission.POST_NOTIFICATIONS)
    val gpsOn = runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
    val netOn = runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)
    val battOpt = pm.isIgnoringBatteryOptimizations(ctx.packageName)

    @Composable
    fun ok(b: Boolean) = if (b) OkGreen else MaterialTheme.colorScheme.error

    ScreenScaffold("Диагностика", onBack = { nav.popBackStack() }) { padding ->
        Column(Modifier.padding(padding).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Section("Разрешения и служба") {
                InfoRow("Микрофон (RECORD_AUDIO)", if (micPerm) "разрешён" else "не разрешён", ok(micPerm))
                InfoRow("Геолокация", if (locPerm) "разрешена" else "не разрешена", if (locPerm) OkGreen else WarnOrange)
                InfoRow("Уведомления", if (notifPerm) "разрешены" else "не разрешены — уведомление службы может не отображаться", if (notifPerm) OkGreen else WarnOrange)
                InfoRow("Foreground Service", if (MonitorService.running) "работает" else "не запущен", if (MonitorService.running) OkGreen else Color.Unspecified)
                InfoRow("Оптимизация батареи", if (battOpt) "приложение исключено из оптимизации" else "действует (производитель может останавливать фоновую работу)", if (battOpt) OkGreen else WarnOrange)
                Buttons {
                    ActionButton("Настройки батареи", primary = false, onClick = { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) })
                    ActionButton("Настройки приложения", primary = false, onClick = {
                        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    })
                }
            }
            Section("Микрофон, запись, геолокация") {
                InfoRow("Микрофон", when {
                    !micPerm && pair?.selfRole == Role.SENDER -> "нет разрешения"
                    s.micError != null -> s.micError.orEmpty()
                    s.streaming -> "активен"
                    else -> "не используется"
                })
                InfoRow("Запись", if (s.recording) "идёт" else "не ведётся")
                InfoRow("Геолокация", (if (s.locationSharing) "передаётся" else "не передаётся") + " · GPS: ${if (gpsOn) "вкл" else "выкл"} · сеть: ${if (netOn) "вкл" else "выкл"}")
            }
            Section("Сеть и тип соединения") {
                InfoRow("Активная сеть", NetworkDiag.transport(ctx) + if (NetworkDiag.hasInternet(ctx)) " (интернет есть)" else " (интернета нет)")
                InfoRow("Статус соединения", s.link.title)
                InfoRow("Канал управления", if (s.link.name == "CONNECTED") s.linkDetail else "—")
                InfoRow("Тип соединения для звука", when (s.route) {
                    Route.LOCAL -> "локальный (одна сеть)"
                    Route.DIRECT -> "прямой через интернет"
                    Route.RELAY -> "через собственный TURN-сервер"
                    Route.NONE -> "звук не передаётся"
                }, if (s.route == Route.RELAY) WarnOrange else Color.Unspecified)
                InfoRow("Подробности маршрута", s.routeDetail.ifEmpty { "—" })
                InfoRow("TURN используется", if (s.route == Route.RELAY) "да" else "нет")
                InfoRow("Сервер", (ServerUrl.normalize(settings.serverUrl) ?: "не настроен") + " — ${s.serverState}")
                InfoRow("Качество", if (s.streaming) "задержка ${if (s.rttMs >= 0) "${s.rttMs} мс" else "—"}, джиттер ${s.jitterMs} мс, потери ${"%.1f".format(s.lossPercent)}%, ${s.bitrateKbps} кбит/с" else "нет активной передачи")
                InfoRow("Порт приложения", settings.listenPort.toString())
            }
            Section("Адреса и NAT / CGNAT") {
                addrs.forEach { InfoRow(it.iface, "${it.ip} — ${it.cls.title}") }
                if (addrs.isEmpty()) Text("Нет активных адресов")
                InfoRow("Публичный адрес", when {
                    publicIp != null -> publicIp.orEmpty()
                    ipChecked -> "не определён (проверьте адрес сервера и интернет)"
                    else -> "не проверялся"
                })
                Text("Публичный адрес определяется только через ваш собственный сервер (/whoami); сторонние сервисы не используются.", style = MaterialTheme.typography.bodySmall)
                NatAdvisor.advise(addrs, publicIp, settings.listenPort).forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
                Buttons {
                    ActionButton("Определить публичный адрес", primary = false, enabled = ServerUrl.normalize(settings.serverUrl) != null, onClick = {
                        scope.launch { publicIp = NetworkDiag.publicIp(settings.serverUrl); ipChecked = true; refresh++ }
                    })
                    ActionButton("Обновить", primary = false, onClick = { refresh++ })
                }
            }
            Section("История подключений и ошибок") {
                if (events.isEmpty()) Text("Пока пусто")
                events.take(60).forEach { e ->
                    Text("${formatDate(e.ts)} · ${e.text}", style = MaterialTheme.typography.bodySmall,
                        color = if (e.kind == "error" || e.kind == "disconnect") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                }
                if (events.isNotEmpty()) ActionButton("Очистить историю", primary = false, onClick = { scope.launch { g.db.events().clear() } })
            }
        }
    }
}
