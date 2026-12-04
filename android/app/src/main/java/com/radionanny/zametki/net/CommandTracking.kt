package com.radionanny.zametki.net

/**
 * Приёмная сторона команд: защита от повторного выполнения.
 * Команда с уже виденным id не выполняется повторно — повторно отправляется сохранённый результат.
 * Команды старше [maxAgeMs] считаются устаревшими.
 */
class CommandDeduper(private val now: () -> Long = System::currentTimeMillis, private val maxAgeMs: Long = 30_000) {
    data class Result(val ok: Boolean, val message: String)

    sealed class Verdict {
        data object Execute : Verdict()
        data class Duplicate(val result: Result?) : Verdict()
        data object Stale : Verdict()
    }

    private val results = LinkedHashMap<String, Result?>()

    @Synchronized
    fun check(id: String, sentAt: Long): Verdict {
        if (results.containsKey(id)) return Verdict.Duplicate(results[id])
        if (now() - sentAt > maxAgeMs) return Verdict.Stale
        results[id] = null
        if (results.size > 256) results.remove(results.keys.first())
        return Verdict.Execute
    }

    @Synchronized
    fun complete(id: String, result: Result) { results[id] = result }
}

/**
 * Отправляющая сторона: повторная отправка до подтверждения получения (ack),
 * затем ожидание результата выполнения (done) с тайм-аутом.
 */
class PendingCommands(private val now: () -> Long = System::currentTimeMillis) {
    data class Pending(
        val id: String, val name: String, val sentAt: Long, var lastSend: Long, var attempts: Int,
        var acked: Boolean = false
    )

    private val map = LinkedHashMap<String, Pending>()

    @Synchronized fun add(id: String, name: String): Pending = Pending(id, name, now(), now(), 1).also { map[id] = it }
    @Synchronized fun ack(id: String) { map[id]?.acked = true }
    @Synchronized fun done(id: String): Pending? = map.remove(id)
    @Synchronized fun all(): List<Pending> = map.values.toList()

    /** Возвращает команды, которые нужно отправить повторно и которые просрочены. */
    @Synchronized
    fun tick(ackTimeoutMs: Long = 3_000, doneTimeoutMs: Long = 20_000, maxAttempts: Int = 3): Pair<List<Pending>, List<Pending>> {
        val t = now()
        val resend = ArrayList<Pending>()
        val expired = ArrayList<Pending>()
        for (p in map.values.toList()) {
            if (t - p.sentAt > doneTimeoutMs || (!p.acked && p.attempts >= maxAttempts && t - p.lastSend > ackTimeoutMs)) {
                expired.add(p); map.remove(p.id)
            } else if (!p.acked && t - p.lastSend > ackTimeoutMs) {
                p.attempts++; p.lastSend = t; resend.add(p)
            }
        }
        return resend to expired
    }
}
