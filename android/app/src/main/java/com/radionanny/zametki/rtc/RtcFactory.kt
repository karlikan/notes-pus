package com.radionanny.zametki.rtc

import android.content.Context
import android.media.AudioAttributes
import org.webrtc.PeerConnectionFactory
import org.webrtc.audio.JavaAudioDeviceModule

/**
 * Обёртка над PeerConnectionFactory и аудиомодулем WebRTC.
 * Через audio-модуль приходят PCM-отсчёты микрофона: по ним считается уровень звука и ведётся запись.
 */
class RtcFactory(context: Context) {
    @Volatile var onSamples: ((JavaAudioDeviceModule.AudioSamples) -> Unit)? = null
    @Volatile var onMicState: ((Boolean) -> Unit)? = null
    @Volatile var onMicError: ((String) -> Unit)? = null

    private val adm: JavaAudioDeviceModule
    val factory: PeerConnectionFactory

    init {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions()
        )
        adm = JavaAudioDeviceModule.builder(context.applicationContext)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            // Воспроизведение на родительском телефоне как медиа (динамик), а не как телефонный звонок.
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            .setSamplesReadyCallback { s -> onSamples?.invoke(s) }
            .setAudioRecordStateCallback(object : JavaAudioDeviceModule.AudioRecordStateCallback {
                override fun onWebRtcAudioRecordStart() { onMicState?.invoke(true) }
                override fun onWebRtcAudioRecordStop() { onMicState?.invoke(false) }
            })
            .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                override fun onWebRtcAudioRecordInitError(errorMessage: String) { onMicError?.invoke("Микрофон не инициализирован: $errorMessage") }
                override fun onWebRtcAudioRecordStartError(
                    errorCode: JavaAudioDeviceModule.AudioRecordStartErrorCode, errorMessage: String
                ) { onMicError?.invoke("Микрофон недоступен: $errorMessage") }
                override fun onWebRtcAudioRecordError(errorMessage: String) { onMicError?.invoke("Ошибка микрофона: $errorMessage") }
            })
            .createAudioDeviceModule()
        factory = PeerConnectionFactory.builder().setAudioDeviceModule(adm).createPeerConnectionFactory()
    }

    fun dispose() {
        runCatching { factory.dispose() }
        runCatching { adm.release() }
    }
}
