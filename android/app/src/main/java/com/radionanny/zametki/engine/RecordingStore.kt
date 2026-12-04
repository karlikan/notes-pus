package com.radionanny.zametki.engine

import android.content.Context
import com.radionanny.zametki.data.AppDatabase
import com.radionanny.zametki.data.RecordingEntity
import com.radionanny.zametki.security.SecureFiles
import org.json.JSONObject
import java.io.File

/** Защищённое хранилище записей: на детском телефоне — очередь на отправку, на родительском — архив. */
class RecordingStore(context: Context, private val db: AppDatabase, private val secure: SecureFiles) {
    private val root = context.filesDir
    private val cache = context.cacheDir
    val tmpDir = File(root, "rec_tmp").apply { mkdirs() }
    private val pendingDir = File(root, "rec_pending").apply { mkdirs() }
    private val archiveDir = File(root, "rec_archive").apply { mkdirs() }
    val incomingDir = File(root, "rec_in").apply { mkdirs() }

    data class Pending(val id: String, val createdAt: Long, val durationMs: Long, val size: Long)

    // ---- детская сторона ----
    fun sealPending(id: String, plain: File, createdAt: Long, durationMs: Long) {
        secure.encrypt(plain, File(pendingDir, "$id.enc"))
        File(pendingDir, "$id.json").writeText(
            JSONObject().put("createdAt", createdAt).put("durationMs", durationMs).put("size", plain.length()).toString()
        )
        plain.delete()
    }

    fun pending(): List<Pending> = pendingDir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull { f ->
        runCatching {
            val j = JSONObject(f.readText())
            Pending(f.name.removeSuffix(".json"), j.getLong("createdAt"), j.getLong("durationMs"), j.getLong("size"))
        }.getOrNull()
    }.sortedBy { it.createdAt }

    /** Расшифровывает запись из очереди во временный файл для отправки. */
    fun openPendingPlain(id: String): File {
        val out = File(cache, "send_$id.m4a")
        secure.decrypt(File(pendingDir, "$id.enc"), out)
        return out
    }

    fun deletePending(id: String) {
        File(pendingDir, "$id.enc").delete()
        File(pendingDir, "$id.json").delete()
    }

    // ---- родительская сторона ----
    suspend fun has(id: String) = db.recordings().get(id) != null

    suspend fun saveReceived(id: String, createdAt: Long, durationMs: Long, plain: File) {
        val name = "$id.enc"
        secure.encrypt(plain, File(archiveDir, name))
        db.recordings().insert(RecordingEntity(id, createdAt, durationMs, plain.length(), name))
        plain.delete()
    }

    suspend fun delete(id: String) {
        db.recordings().get(id)?.let { File(archiveDir, it.fileName).delete() }
        db.recordings().delete(id)
    }

    /** Расшифровка во временный файл только на время прослушивания. */
    fun decryptForPlayback(r: RecordingEntity): File {
        val out = File(cache, "play_${r.id}.m4a")
        secure.decrypt(File(archiveDir, r.fileName), out)
        return out
    }

    fun clearPlaybackCache() {
        cache.listFiles { f -> f.name.startsWith("play_") || f.name.startsWith("send_") }?.forEach { it.delete() }
    }

    /** Автоматическое удаление записей старше срока хранения. */
    suspend fun cleanup(retentionDays: Int) {
        if (retentionDays <= 0) return
        val before = System.currentTimeMillis() - retentionDays * 86_400_000L
        db.recordings().olderThan(before).forEach { delete(it.id) }
        incomingDir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 3_600_000L }?.forEach { it.delete() }
    }
}
