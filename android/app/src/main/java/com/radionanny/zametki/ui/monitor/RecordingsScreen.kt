package com.radionanny.zametki.ui.monitor

import android.media.MediaPlayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.radionanny.zametki.data.RecordingEntity
import com.radionanny.zametki.ui.ActionButton
import com.radionanny.zametki.ui.Buttons
import com.radionanny.zametki.ui.ConfirmDialog
import com.radionanny.zametki.ui.LocalGraph
import com.radionanny.zametki.ui.ProvideGuard
import com.radionanny.zametki.ui.ScreenScaffold
import com.radionanny.zametki.ui.StatusLine
import com.radionanny.zametki.ui.formatDate
import com.radionanny.zametki.ui.formatDuration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RecordingsScreen(nav: NavHostController) {
    val g = LocalGraph.current
    val scope = rememberCoroutineScope()
    val recs by g.db.recordings().all().collectAsStateWithLifecycle(emptyList())
    var playing by remember { mutableStateOf<String?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var toDelete by remember { mutableStateOf<RecordingEntity?>(null) }

    fun stopPlayback() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null; playing = null
        g.recStore.clearPlaybackCache()
    }
    DisposableEffect(Unit) { onDispose { stopPlayback() } }

    fun play(r: RecordingEntity) {
        stopPlayback()
        scope.launch {
            try {
                // Запись расшифровывается во временный файл только на время прослушивания.
                val f = withContext(Dispatchers.IO) { g.recStore.decryptForPlayback(r) }
                val mp = MediaPlayer()
                mp.setDataSource(f.path)
                mp.setOnCompletionListener { stopPlayback() }
                mp.prepare(); mp.start()
                player = mp; playing = r.id; error = null
            } catch (e: Exception) {
                error = "Не удалось воспроизвести запись: ${e.message}"
                stopPlayback()
            }
        }
    }

    ScreenScaffold("Сохранённые записи", onBack = { nav.popBackStack() }) { padding ->
        ProvideGuard { guard ->
            Column(Modifier.padding(padding).padding(16.dp).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Записи хранятся в зашифрованном виде в памяти приложения и автоматически удаляются по истечении срока хранения (настройки радионяни).", style = MaterialTheme.typography.bodySmall)
                error?.let { StatusLine(it, MaterialTheme.colorScheme.error) }
                if (recs.isEmpty()) Text("Записей пока нет. Начните запись в панели радионяни во время передачи звука.")
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(recs, key = { it.id }) { r ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(formatDate(r.createdAt), style = MaterialTheme.typography.titleMedium)
                                Text("Длительность ${formatDuration(r.durationMs)} · ${r.sizeBytes / 1024} КБ", style = MaterialTheme.typography.bodyMedium)
                                Buttons {
                                    if (playing == r.id) ActionButton("Остановить", primary = false, onClick = { stopPlayback() })
                                    else ActionButton("Слушать", onClick = { play(r) })
                                    ActionButton("Удалить", primary = false, onClick = { guard.require("Удалить запись") { toDelete = r } })
                                }
                            }
                        }
                    }
                }
            }
            toDelete?.let { r ->
                ConfirmDialog("Удалить запись?", "Запись от ${formatDate(r.createdAt)} будет удалена без возможности восстановления.", "Удалить",
                    onDismiss = { toDelete = null }, onConfirm = {
                        if (playing == r.id) stopPlayback()
                        toDelete = null
                        scope.launch { g.recStore.delete(r.id) }
                    })
            }
        }
    }
}
