package com.radionanny.zametki

import android.app.Application
import android.content.Context
import com.radionanny.zametki.data.AppDatabase
import com.radionanny.zametki.data.SettingsRepository
import com.radionanny.zametki.engine.MonitorEngine
import com.radionanny.zametki.engine.Notifier
import com.radionanny.zametki.engine.RecordingStore
import com.radionanny.zametki.pairing.PairStore
import com.radionanny.zametki.security.AndroidSecureKv
import com.radionanny.zametki.security.KeystoreBox
import com.radionanny.zametki.security.PinManager
import com.radionanny.zametki.security.SecureFiles
import com.radionanny.zametki.security.SecureKv
import kotlinx.coroutines.flow.MutableStateFlow

/** Сессия интерфейса: разблокирована ли панель радионяни и запрошен ли вход из уведомления. */
class AppSession {
    val unlocked = MutableStateFlow(false)
    val openMonitorRequest = MutableStateFlow(false)
    @Volatile var lastStop = 0L

    fun lock() { unlocked.value = false }
}

/** Простой контейнер зависимостей (без DI-фреймворка). */
class AppGraph(private val app: Context) {
    val db: AppDatabase by lazy { AppDatabase.create(app) }
    val settings = SettingsRepository(app)
    val kv: SecureKv by lazy { AndroidSecureKv(app) }
    val pin: PinManager by lazy { PinManager(kv) }
    val pairStore: PairStore by lazy { PairStore(kv) }
    val recStore: RecordingStore by lazy { RecordingStore(app, db, SecureFiles(KeystoreBox("zp_files_v1"))) }
    val notifier: Notifier by lazy { Notifier(app) }
    val engine: MonitorEngine by lazy { MonitorEngine(app, settings, pairStore, db, recStore, notifier) }
    val session = AppSession()
}

class App : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        // Инициализация движка сразу определяет, был ли прошлый сеанс прерван системой.
        graph.engine
    }
}

val Context.graph: AppGraph get() = (applicationContext as App).graph
