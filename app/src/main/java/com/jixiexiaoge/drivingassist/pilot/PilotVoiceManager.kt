package com.jixiexiaoge.drivingassist.pilot

import android.content.Context
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.util.Log
import com.jixiexiaoge.drivingassist.R
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 领航语音与音效统一管理器。
 *
 * - 持久化语音总开关（默认开启），九宫格「语音播报」一键控制。
 * - 门控现有 7 个 res/raw 语音提示（变道/超车/巡航激活/设备连接）。
 * - 为盲区预警等动态提示提供轻量系统 TTS 播报（带防抖冷却，不刷屏）。
 */
object PilotVoiceManager {

    private const val TAG = "PilotVoiceManager"
    private const val PREF_NAME = "pilot_voice_prefs"
    private const val KEY_ENABLED = "voice_enabled"

    private val initialized = AtomicBoolean(false)
    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var enabled: Boolean = true

    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady: Boolean = false
    private val lastSpokenAt = ConcurrentHashMap<String, Long>()

    fun init(context: Context) {
        appContext = context.applicationContext
        if (initialized.compareAndSet(false, true)) {
            val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            enabled = prefs.getBoolean(KEY_ENABLED, true)
            initTts(context.applicationContext)
        }
    }

    fun isEnabled(): Boolean = enabled

    fun setEnabled(context: Context, value: Boolean) {
        init(context)
        enabled = value
        context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, value)
            .apply()
        if (value) {
            playRaw(context, R.raw.sound)
        } else {
            runCatching { tts?.stop() }
        }
    }

    fun toggle(context: Context): Boolean {
        val next = !isEnabled()
        setEnabled(context, next)
        return next
    }

    /** 播放本地 raw MP3（受语音总开关控制）。 */
    fun playRaw(context: Context? = appContext, resId: Int) {
        if (!enabled) return
        val ctx = context?.applicationContext ?: return
        runCatching {
            MediaPlayer.create(ctx, resId)?.apply {
                setOnCompletionListener { release() }
                setOnErrorListener { mp, _, _ ->
                    mp.release()
                    true
                }
                start()
            }
        }.onFailure { e ->
            Log.w(TAG, "playRaw failed: ${e.message}")
        }
    }

    /** 带冷却防抖的语音提示播报（例如盲区有车预警）。 */
    fun speakThrottled(key: String, text: String, cooldownMs: Long = 3_500L) {
        if (!enabled || text.isBlank()) return
        val now = System.currentTimeMillis()
        val prev = lastSpokenAt[key] ?: 0L
        if (now - prev < cooldownMs) return
        lastSpokenAt[key] = now
        val engine = tts
        if (engine != null && ttsReady) {
            runCatching {
                engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "pilot_$key")
            }
        }
    }

    fun release() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ttsReady = false
        initialized.set(false)
    }

    private fun initTts(ctx: Context) {
        runCatching {
            tts = TextToSpeech(ctx) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val engine = tts
                    if (engine != null) {
                        val res = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
                        ttsReady = res != TextToSpeech.LANG_MISSING_DATA &&
                            res != TextToSpeech.LANG_NOT_SUPPORTED
                    }
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "TTS init skipped: ${e.message}")
        }
    }
}
