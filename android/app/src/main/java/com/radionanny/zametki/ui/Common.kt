package com.radionanny.zametki.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshotFlow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.radionanny.zametki.AppGraph
import com.radionanny.zametki.security.PinManager
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

val LocalGraph = staticCompositionLocalOf<AppGraph> { error("AppGraph не предоставлен") }

private val ruLocale = Locale.forLanguageTag("ru-RU")
fun formatDate(ts: Long): String = SimpleDateFormat("d MMM yyyy, HH:mm", ruLocale).format(Date(ts))
fun formatTime(ts: Long): String = SimpleDateFormat("HH:mm:ss", ruLocale).format(Date(ts))
fun formatDuration(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
}

tailrec fun Context.findActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Карточка-раздел с заголовком: визуально разделяет звук, запись, геолокацию и т. д. */
@Composable
fun Section(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

/** Строка «название — значение»: значение переносится на следующую строку при большом шрифте. */
@Composable
fun InfoRow(label: String, value: String, valueColor: Color = Color.Unspecified) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = valueColor)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Buttons(content: @Composable RowScope.() -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

@Composable
fun ActionButton(text: String, onClick: () -> Unit, enabled: Boolean = true, primary: Boolean = true) {
    if (primary) Button(onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) { Text(text) }
    else OutlinedButton(onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) { Text(text) }
}

@Composable
fun StatusLine(text: String, color: Color) {
    Text(text, color = color, style = MaterialTheme.typography.bodyMedium)
}

// ------------------------------------------------------------------ PIN

private fun biometricAvailable(ctx: Context) =
    BiometricManager.from(ctx).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

fun promptBiometric(ctx: Context, onOk: () -> Unit) {
    val act = ctx.findActivity() ?: return
    val prompt = BiometricPrompt(act, ContextCompat.getMainExecutor(ctx), object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { onOk() }
    })
    prompt.authenticate(
        BiometricPrompt.PromptInfo.Builder().setTitle("Заметки плюс").setSubtitle("Подтвердите доступ к радионяне")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG).setNegativeButtonText("Ввести PIN").build()
    )
}

/** Скрытое поле для PIN: только цифры, не более 8. */
@Composable
fun PinField(value: String, onValue: (String) -> Unit, label: String, enabled: Boolean = true) {
    val state = rememberTextFieldState(value)
    LaunchedEffect(value) { if (state.text.toString() != value) state.setTextAndPlaceCursorAtEnd(value) }
    LaunchedEffect(state) { snapshotFlow { state.text.toString() }.collect { if (it != value) onValue(it) } }
    OutlinedSecureTextField(
        state = state, label = { Text(label) }, enabled = enabled,
        inputTransformation = InputTransformation { if (length > 8 || !asCharSequence().all { it.isDigit() }) revertAllChanges() },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = Modifier.fillMaxWidth()
    )
}

/** Поле ввода и проверка PIN: используется и на экране входа, и в диалоге подтверждения действий. */
@Composable
fun PinEntry(pin: PinManager, confirmLabel: String, allowBiometric: Boolean, onSuccess: () -> Unit) {
    val ctx = LocalContext.current
    var value by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var lockedUntil by remember { mutableLongStateOf(pin.lockedUntil()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(lockedUntil) {
        while (lockedUntil > System.currentTimeMillis()) { now = System.currentTimeMillis(); delay(500) }
        now = System.currentTimeMillis()
    }
    val locked = lockedUntil > now
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PinField(value, { value = it }, "PIN-код", enabled = !locked)
        if (locked) StatusLine("Слишком много попыток. Повторите через ${(lockedUntil - now) / 1000 + 1} с", MaterialTheme.colorScheme.error)
        else error?.let { StatusLine(it, MaterialTheme.colorScheme.error) }
        Buttons {
            ActionButton(confirmLabel, enabled = !locked && value.length >= 4, onClick = {
                when (val r = pin.verify(value)) {
                    PinManager.Result.Ok -> { value = ""; onSuccess() }
                    is PinManager.Result.Wrong -> { error = "Неверный PIN. Осталось попыток: ${r.attemptsBeforeLock}"; value = "" }
                    is PinManager.Result.Locked -> { lockedUntil = r.untilMs; error = null; value = "" }
                    PinManager.Result.NotSet -> onSuccess()
                }
            })
            if (allowBiometric && biometricAvailable(ctx)) ActionButton("Отпечаток", primary = false, onClick = { promptBiometric(ctx, onSuccess) })
        }
    }
}

/** Диалог подтверждения PIN перед опасным действием (остановка, удаление, смена пары). */
@Composable
fun PinDialog(pin: PinManager, title: String, onDismiss: () -> Unit, onSuccess: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { PinEntry(pin, "Подтвердить", allowBiometric = true, onSuccess = { onSuccess() }) },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}

/** Хранитель запроса PIN: action выполняется только после правильного ввода. */
class PinGuard {
    var title by mutableStateOf<String?>(null)
        private set
    private var action: (() -> Unit)? = null

    fun require(title: String, action: () -> Unit) { this.title = title; this.action = action }

    fun dismiss() { title = null; action = null }

    fun complete() { val a = action; dismiss(); a?.invoke() }
}

@Composable
fun PinGuardHost(guard: PinGuard) {
    val g = LocalGraph.current
    val t = guard.title
    if (t != null) PinDialog(g.pin, t, onDismiss = { guard.dismiss() }, onSuccess = { guard.complete() })
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}

@Composable
fun ProvideGuard(content: @Composable (PinGuard) -> Unit) {
    val guard = remember { PinGuard() }
    CompositionLocalProvider {
        content(guard)
        PinGuardHost(guard)
    }
}
