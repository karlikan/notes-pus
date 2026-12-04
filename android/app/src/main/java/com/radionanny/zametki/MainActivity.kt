package com.radionanny.zametki

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.fragment.app.FragmentActivity
import com.radionanny.zametki.ui.AppRoot
import com.radionanny.zametki.ui.LocalGraph

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)
        val g = graph
        setContent {
            CompositionLocalProvider(LocalGraph provides g) { AppRoot() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /** Нажатие на уведомление радионяни всегда ведёт на экран PIN-кода: панель сначала блокируется. */
    private fun handleIntent(i: Intent?) {
        if (i?.getBooleanExtra(EXTRA_FROM_NOTIFICATION, false) == true) {
            graph.session.lock()
            graph.session.openMonitorRequest.value = true
            i.removeExtra(EXTRA_FROM_NOTIFICATION)
        }
    }

    override fun onStart() {
        super.onStart()
        // Если приложение было в фоне дольше 30 секунд — панель радионяни снова требует PIN.
        val s = graph.session
        if (s.lastStop > 0 && System.currentTimeMillis() - s.lastStop > 30_000) s.lock()
    }

    override fun onStop() {
        super.onStop()
        graph.session.lastStop = System.currentTimeMillis()
    }

    companion object { const val EXTRA_FROM_NOTIFICATION = "from_notification" }
}
