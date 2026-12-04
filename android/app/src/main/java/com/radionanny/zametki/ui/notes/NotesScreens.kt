package com.radionanny.zametki.ui.notes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text

import androidx.compose.material3.TextFieldDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.radionanny.zametki.AppGraph
import com.radionanny.zametki.data.AppSettings
import com.radionanny.zametki.data.Note
import com.radionanny.zametki.data.ThemeMode
import com.radionanny.zametki.ui.ActionButton
import com.radionanny.zametki.ui.ConfirmDialog
import com.radionanny.zametki.ui.LocalGraph
import com.radionanny.zametki.ui.PinGuard
import com.radionanny.zametki.ui.PinGuardHost
import com.radionanny.zametki.ui.ScreenScaffold
import com.radionanny.zametki.ui.Section
import com.radionanny.zametki.ui.formatDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class NotesViewModel(private val g: AppGraph) : ViewModel() {
    val query = MutableStateFlow("")
    val notes = query.flatMapLatest { g.db.notes().search(it.trim()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    suspend fun load(id: Long): Note? = g.db.notes().get(id)

    /** Сохраняет заметку; пустая новая заметка не создаётся. Возвращает id. */
    suspend fun save(id: Long, title: String, body: String): Long {
        val now = System.currentTimeMillis()
        if (id == 0L) {
            if (title.isBlank() && body.isBlank()) return 0L
            return g.db.notes().insert(Note(title = title.trim(), body = body, createdAt = now, updatedAt = now))
        }
        val old = g.db.notes().get(id) ?: return 0L
        if (old.title == title.trim() && old.body == body) return id
        g.db.notes().update(old.copy(title = title.trim(), body = body, updatedAt = now))
        return id
    }

    fun delete(id: Long) { viewModelScope.launch { g.db.notes().delete(id) } }
}

@Composable
fun notesViewModel(): NotesViewModel {
    val g = LocalGraph.current
    return viewModel(factory = viewModelFactory { initializer { NotesViewModel(g) } })
}

@Composable
fun NotesListScreen(onOpen: (Long) -> Unit, onNew: () -> Unit, onSettings: () -> Unit, onMonitor: () -> Unit) {
    val g = LocalGraph.current
    val vm = notesViewModel()
    val notes by vm.notes.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val settings by g.settings.flow.collectAsStateWithLifecycle(AppSettings())
    var searching by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    // Скрытый вход в раздел радионяни: 5 быстрых нажатий на заголовок (затем PIN-код).
    var taps by remember { mutableLongStateOf(0L) }
    var tapCount by remember { mutableStateOf(0) }
    ScreenScaffold(
        title = "Заметки плюс",
        onBack = null,
        actions = {
            IconButton(onClick = { searching = !searching; if (!searching) vm.query.value = "" }) { Icon(Icons.Default.Search, "Поиск") }
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.Settings, "Меню") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Настройки заметок") }, onClick = { menu = false; onSettings() })
                if (settings.showMonitorMenu) DropdownMenuItem(text = { Text("Радионяня") }, onClick = { menu = false; onMonitor() })
            }
        },
        floating = {
            if (!settings.notesLocked) FloatingActionButton(onClick = onNew) { Icon(Icons.Default.Add, "Новая заметка") }
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            // Невидимая область на всю ширину заголовка не нужна: используем отдельную строку-подпись.
            Text(
                if (settings.notesLocked) "Редактирование заблокировано" else "Все заметки: ${notes.size}",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).clickable(
                    interactionSource = remember { MutableInteractionSource() }, indication = null
                ) {
                    val now = System.currentTimeMillis()
                    tapCount = if (now - taps < 3000) tapCount + 1 else 1
                    taps = now
                    if (tapCount >= 5) { tapCount = 0; onMonitor() }
                }
            )
            if (searching) {
                OutlinedTextField(
                    value = query, onValueChange = { vm.query.value = it }, singleLine = true,
                    label = { Text("Поиск по заметкам") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                )
            }
            if (notes.isEmpty()) {
                Text(
                    if (query.isBlank()) "Заметок пока нет. Нажмите «+», чтобы создать первую." else "Ничего не найдено",
                    modifier = Modifier.padding(24.dp), style = MaterialTheme.typography.bodyLarge
                )
            }
            LazyColumn(
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(notes, key = { it.id }) { n ->
                    Card(Modifier.fillMaxWidth().clickable { onOpen(n.id) }) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(n.title.ifBlank { "Без названия" }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (n.body.isNotBlank()) Text(n.body, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                            Text(formatDate(n.updatedAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NoteEditScreen(noteId: Long, onClose: () -> Unit) {
    val g = LocalGraph.current
    val vm = notesViewModel()
    val settings by g.settings.flow.collectAsStateWithLifecycle(AppSettings())
    val scope = rememberCoroutineScope()
    var id by rememberSaveable { mutableStateOf(noteId) }
    var title by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    var loaded by rememberSaveable { mutableStateOf(noteId == 0L) }
    var created by rememberSaveable { mutableLongStateOf(0L) }
    var updated by rememberSaveable { mutableLongStateOf(0L) }
    var confirmDelete by remember { mutableStateOf(false) }
    val locked = settings.notesLocked

    LaunchedEffect(noteId) {
        if (!loaded) vm.load(noteId)?.let { title = it.title; body = it.body; created = it.createdAt; updated = it.updatedAt; loaded = true }
    }
    fun saveNow() { if (loaded && !locked) scope.launch { id = vm.save(id, title, body) } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { saveNow() }
    BackHandler { saveNow(); onClose() }

    ScreenScaffold(
        title = if (id == 0L) "Новая заметка" else "Заметка",
        onBack = { saveNow(); onClose() },
        actions = {
            if (id != 0L && !locked) IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, "Удалить") }
        }
    ) { padding ->
        Column(Modifier.padding(padding).padding(horizontal = 16.dp).fillMaxSize().verticalScroll(rememberScrollState())) {
            OutlinedTextField(
                value = title, onValueChange = { title = it }, readOnly = locked, singleLine = true,
                label = { Text("Заголовок") }, modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = body, onValueChange = { body = it }, readOnly = locked,
                label = { Text("Текст заметки") },
                colors = TextFieldDefaults.colors(),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).androidMinHeight()
            )
            if (created > 0) Text(
                "Создана: ${formatDate(created)}\nИзменена: ${formatDate(updated)}",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 12.dp)
            )
            if (locked) Text("Редактирование заблокировано в настройках заметок.", color = MaterialTheme.colorScheme.error)
        }
    }
    if (confirmDelete) ConfirmDialog("Удалить заметку?", "Заметка будет удалена без возможности восстановления.", "Удалить",
        onDismiss = { confirmDelete = false }, onConfirm = { confirmDelete = false; vm.delete(id); onClose() })
}

private fun Modifier.androidMinHeight(): Modifier = this.then(Modifier.defaultMinSize(minHeight = 240.dp))

@Composable
fun NotesSettingsScreen(onBack: () -> Unit, onMonitor: () -> Unit) {
    val g = LocalGraph.current
    val settings by g.settings.flow.collectAsStateWithLifecycle(AppSettings())
    val scope = rememberCoroutineScope()
    val guard = remember { PinGuard() }
    ScreenScaffold("Настройки заметок", onBack) { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Section("Тема оформления") {
                ThemeMode.entries.forEach { m ->
                    Row(Modifier.fillMaxWidth().clickable { scope.launch { g.settings.update { it.copy(theme = m) } } }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = settings.theme == m, onClick = { scope.launch { g.settings.update { it.copy(theme = m) } } })
                        Text(when (m) { ThemeMode.SYSTEM -> "Как в системе"; ThemeMode.LIGHT -> "Светлая"; ThemeMode.DARK -> "Тёмная" })
                    }
                }
            }
            Section("Защита от случайных правок") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Заблокировать редактирование заметок", Modifier.weight(1f))
                    Switch(checked = settings.notesLocked, onCheckedChange = { on ->
                        if (!on && g.pin.isSet()) guard.require("Разблокировать заметки") { scope.launch { g.settings.update { it.copy(notesLocked = false) } } }
                        else scope.launch { g.settings.update { it.copy(notesLocked = on) } }
                    })
                }
                Text("Блокировка не скрывает работу микрофона: системное уведомление Android остаётся видимым.", style = MaterialTheme.typography.bodySmall)
            }
            Section("Раздел «Радионяня»") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Показывать пункт «Радионяня» в меню заметок", Modifier.weight(1f))
                    Switch(checked = settings.showMonitorMenu, onCheckedChange = { on -> scope.launch { g.settings.update { it.copy(showMonitorMenu = on) } } })
                }
                Text("Если пункт скрыт, раздел открывается пятью быстрыми нажатиями на строку со счётчиком заметок на главном экране. Вход всегда защищён PIN-кодом.", style = MaterialTheme.typography.bodySmall)
                ActionButton("Открыть раздел радионяни", onClick = onMonitor, primary = false)
            }
        }
    }
    PinGuardHost(guard)
}
