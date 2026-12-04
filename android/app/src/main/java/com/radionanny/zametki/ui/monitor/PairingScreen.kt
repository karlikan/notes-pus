package com.radionanny.zametki.ui.monitor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import androidx.activity.compose.rememberLauncherForActivityResult
import com.radionanny.zametki.data.AppSettings
import com.radionanny.zametki.data.Role
import com.radionanny.zametki.net.IpClass
import com.radionanny.zametki.net.NetworkDiag
import com.radionanny.zametki.net.ServerUrl
import com.radionanny.zametki.pairing.PairPayload
import com.radionanny.zametki.pairing.PairState
import com.radionanny.zametki.service.MonitorService
import com.radionanny.zametki.ui.ActionButton
import com.radionanny.zametki.ui.Buttons
import com.radionanny.zametki.ui.InfoRow
import com.radionanny.zametki.ui.LocalGraph
import com.radionanny.zametki.ui.ScreenScaffold
import com.radionanny.zametki.ui.Section
import com.radionanny.zametki.ui.StatusLine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun qrBitmap(text: String): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 720, 720, mapOf(EncodeHintType.MARGIN to 2))
    val bmp = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888)
    for (x in 0 until m.width) for (y in 0 until m.height) bmp.setPixel(x, y, if (m[x, y]) AColor.BLACK else AColor.WHITE)
    return bmp
}

private fun copyText(ctx: Context, text: String) {
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Заметки плюс", text))
}

private fun pasteText(ctx: Context): String =
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString().orEmpty()

@Composable
fun PairingScreen(nav: NavHostController) {
    val g = LocalGraph.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pair by g.pairStore.pair.collectAsStateWithLifecycle()
    val state by g.engine.state.collectAsStateWithLifecycle()
    val settings by g.settings.flow.collectAsStateWithLifecycle(AppSettings())
    var name by rememberSaveable { mutableStateOf("") }
    var role by rememberSaveable { mutableStateOf(Role.SENDER) }
    var joinMode by rememberSaveable { mutableStateOf(false) }
    var pasted by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(settings.deviceName) { if (name.isEmpty()) name = settings.deviceName.ifEmpty { Build.MODEL ?: "Телефон" } }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    val p = pair

    fun leave() {
        if (!MonitorService.running) g.engine.stop(false)
        nav.popBackStack()
    }

    fun create() {
        if (name.isBlank()) { error = "Введите название устройства"; return }
        val server = ServerUrl.normalize(settings.serverUrl) ?: ""
        g.pairStore.create(name.trim(), role, settings.listenPort, server)
        scope.launch { g.settings.update { it.copy(deviceName = name.trim(), role = role) } }
        g.engine.start(false)
    }

    fun join(text: String) {
        if (name.isBlank()) { error = "Введите название устройства"; return }
        val payload = PairPayload.decode(text)
        when {
            payload == null -> error = "Это не данные подключения «Заметки плюс». Проверьте QR-код или текст."
            payload.expiresAt < System.currentTimeMillis() -> error = "Срок действия кода истёк. Попросите создать новую пару."
            else -> {
                error = null
                val info = g.pairStore.join(payload, name.trim())
                scope.launch { g.settings.update { it.copy(deviceName = name.trim(), role = info.selfRole, serverUrl = if (it.serverUrl.isEmpty()) payload.server else it.serverUrl) } }
                g.engine.start(false)
            }
        }
    }

    val scanner = rememberLauncherForActivityResult(ScanContract()) { r -> r.contents?.let { join(it) } }

    ScreenScaffold("Сопряжение", onBack = { leave() }) { padding ->
        Column(Modifier.padding(padding).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            when {
                p == null -> {
                    Section("Это устройство") {
                        OutlinedTextField(name, { name = it }, label = { Text("Название устройства") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        if (!joinMode) {
                            Text("Роль этого устройства (для второго телефона роль назначится автоматически):", style = MaterialTheme.typography.bodyMedium)
                            Role.entries.forEach { r ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(selected = role == r, onClick = { role = r })
                                    Text(if (r == Role.SENDER) "Детская — передаёт звук с микрофона" else "Родитель — слушает и управляет")
                                }
                            }
                        }
                    }
                    if (!joinMode) {
                        Section("Новая пара") {
                            Text("На первом телефоне нажмите «Создать пару» и покажите QR-код второму. Ключи шифрования создаются на устройстве и передаются напрямую — через QR-код или текст.")
                            Buttons {
                                ActionButton("Создать пару", onClick = { create() })
                                ActionButton("Подключиться к устройству", primary = false, onClick = { joinMode = true; error = null })
                            }
                        }
                    } else {
                        Section("Подключение к существующей паре") {
                            Text("Отсканируйте QR-код с первого телефона или вставьте полученный текст. Роль определится автоматически.")
                            ActionButton("Сканировать QR-код", onClick = {
                                scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("Наведите камеру на QR-код").setBeepEnabled(false).setOrientationLocked(false))
                            })
                            OutlinedTextField(pasted, { pasted = it }, label = { Text("Данные подключения (текст)") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
                            Buttons {
                                ActionButton("Вставить из буфера", primary = false, onClick = { pasted = pasteText(ctx) })
                                ActionButton("Подключиться", enabled = pasted.isNotBlank(), onClick = { join(pasted) })
                                ActionButton("Назад", primary = false, onClick = { joinMode = false; error = null })
                            }
                        }
                    }
                    error?.let { StatusLine(it, MaterialTheme.colorScheme.error) }
                }
                p.state == PairState.PENDING && p.isCreator -> {
                    val addrs = NetworkDiag.localAddresses().filter { it.cls == IpClass.PRIVATE_V4 || it.cls == IpClass.PUBLIC_V4 || it.cls == IpClass.GLOBAL_V6 }
                    val payload = PairPayload(p.pairId, p.secret, p.selfId, p.selfName, p.selfRole, addrs.map { it.ip }, settings.listenPort, p.server, p.expiresAt).encode()
                    val bmp = remember(payload) { qrBitmap(payload) }
                    val left = ((p.expiresAt - now) / 1000).coerceAtLeast(0)
                    Section("Покажите этот код второму телефону") {
                        Image(bmp.asImageBitmap(), "QR-код подключения", Modifier.widthIn(max = 360.dp).fillMaxWidth().aspectRatio(1f).background(Color.White))
                        StatusLine(if (left > 0) "Код действует ещё ${left / 60}:${"%02d".format(left % 60)}" else "Срок действия кода истёк — отмените и создайте новую пару", if (left > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
                        Text("На втором телефоне: «Радионяня» → «Подключиться к устройству». Если камера недоступна — скопируйте текст и передайте его сами (мессенджер, заметка).", style = MaterialTheme.typography.bodySmall)
                        Buttons { ActionButton("Копировать данные", primary = false, onClick = { copyText(ctx, payload) }) }
                    }
                    Section("Состояние") {
                        InfoRow("Ожидание второго устройства", state.link.title)
                        InfoRow("Адреса этого телефона", addrs.joinToString("\n") { "${it.ip}  (${it.cls.title})" }.ifEmpty { "нет активной сети" })
                        InfoRow("Порт", settings.listenPort.toString())
                        state.error?.let { StatusLine(it, MaterialTheme.colorScheme.error) }
                    }
                    Buttons { ActionButton("Отменить", primary = false, onClick = { g.engine.stop(false); g.pairStore.clear() }) }
                }
                p.state == PairState.PENDING -> {
                    Section("Подключение к «${p.peerName}»") {
                        InfoRow("Состояние", state.link.title + if (state.reconnectAttempt > 0) " (попытка ${state.reconnectAttempt} из ${state.maxAttempts})" else "")
                        state.pairMessage?.let { StatusLine(it, MaterialTheme.colorScheme.onSurface) }
                        state.error?.let { StatusLine(it, MaterialTheme.colorScheme.error) }
                        Text("Телефоны должны быть в одной Wi-Fi сети либо у «${p.peerName}» должен быть доступен адрес из кода (IPv6, проброс порта) или общий сервер.", style = MaterialTheme.typography.bodySmall)
                        Buttons {
                            ActionButton("Повторить", primary = false, onClick = { g.engine.retryNow() })
                            ActionButton("Отменить", primary = false, onClick = { g.engine.stop(false); g.pairStore.clear() })
                        }
                    }
                }
                else -> {
                    Section("Пара создана") {
                        Text("Устройство «${p.peerName}» добавлено. Роль этого телефона: ${if (p.selfRole == Role.SENDER) "Детская" else "Родитель"}.")
                        Text(if (p.selfRole == Role.SENDER) "Вернитесь в раздел радионяни и нажмите «Включить радионяню»." else "Вернитесь в раздел радионяни и нажмите «Подключиться и слушать».")
                        ActionButton("Готово", onClick = { leave() })
                    }
                }
            }
            state.pairMessage?.takeIf { p == null }?.let { StatusLine(it, MaterialTheme.colorScheme.onSurface) }
        }
    }

    state.pairSas?.let { sas ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Подтвердите сопряжение") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Код должен совпадать на обоих телефонах. Если он отличается — нажмите «Отклонить»: возможно, кто-то пытается подключиться.")
                    Text(sas.chunked(3).joinToString(" "), style = MaterialTheme.typography.displayMedium)
                    if (state.pairSasConfirmedByMe) Text("Ожидание подтверждения на втором устройстве…")
                }
            },
            confirmButton = { TextButton(enabled = !state.pairSasConfirmedByMe, onClick = { g.engine.confirmPairing(true) }) { Text("Совпадает") } },
            dismissButton = { TextButton(onClick = { g.engine.confirmPairing(false) }) { Text("Отклонить") } }
        )
    }
}
