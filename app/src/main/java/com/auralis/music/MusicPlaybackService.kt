package com.auralis.music

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.audiofx.BassBoost
import android.media.audiofx.Virtualizer
import android.media.audiofx.PresetReverb
import android.os.Build
import android.app.PendingIntent
import androidx.media3.common.Player
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

@UnstableApi
class MusicPlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var presetReverb: PresetReverb? = null
    private var bassStrength = 0f
    private var virtualizerStrength = 0f
    private var reverbPreset = PresetReverb.PRESET_NONE.toInt()
    private var activeAudioSessionId: Int = 0
    private val parametricEq = ParametricEqAudioProcessor()
    private var eqGains = FloatArray(12)
    private var eqFrequencies = floatArrayOf(31.5f, 63f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 6000f, 8000f, 12000f, 16000f)
    private var eqQs = FloatArray(12) { 1f }
    private var eqTypes = Array(12) { ParametricEqAudioProcessor.TYPE_PEAKING }
    private var eqEnabled = BooleanArray(12) { true }
    private var compressorStrength = 0f

    private val eqReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val message = intent ?: return
            val values = message.getFloatArrayExtra(EXTRA_EQ_GAINS)
            if (values != null) eqGains = values.copyOf()
            message.getFloatArrayExtra(EXTRA_EQ_QS)?.let { eqQs = it.copyOf() }
            message.getFloatArrayExtra(EXTRA_EQ_FREQUENCIES)?.let { eqFrequencies = it.copyOf() }
            message.getStringArrayExtra(EXTRA_EQ_TYPES)?.let { eqTypes = it }
            message.getBooleanArrayExtra(EXTRA_EQ_ENABLED)?.let { eqEnabled = it }
            if (message.hasExtra(EXTRA_COMPRESSOR_STRENGTH)) compressorStrength = message.getFloatExtra(EXTRA_COMPRESSOR_STRENGTH, compressorStrength)
            parametricEq.setParameters(eqGains, eqQs, eqTypes, eqEnabled, compressorStrength, eqFrequencies)
            if (message.hasExtra(EXTRA_BASS_STRENGTH)) bassStrength = message.getFloatExtra(EXTRA_BASS_STRENGTH, bassStrength)
            if (message.hasExtra(EXTRA_VIRTUALIZER_STRENGTH)) virtualizerStrength = message.getFloatExtra(EXTRA_VIRTUALIZER_STRENGTH, virtualizerStrength)
            if (message.hasExtra(EXTRA_REVERB_PRESET)) reverbPreset = message.getIntExtra(EXTRA_REVERB_PRESET, reverbPreset)
            applyEffects()
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            attachEffects(audioSessionId)
        }

        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            val title = mediaItem?.mediaMetadata?.title?.toString() ?: return
            getSharedPreferences("auralis_preferences", MODE_PRIVATE)
                .edit().putString("widget_track_title", title).apply()
            val manager = AppWidgetManager.getInstance(this@MusicPlaybackService)
            val component = android.content.ComponentName(this@MusicPlaybackService, AuralisWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isNotEmpty()) {
                sendBroadcast(Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                    .setComponent(component)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids))
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this, AuralisRenderersFactory(this, parametricEq)).build()
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            true
        )
        player.setHandleAudioBecomingNoisy(true)
        player.addListener(playerListener)
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivity = PendingIntent.getActivity(
            this, 0, openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivity)
            .build()
        val filter = IntentFilter(ACTION_EQ_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(eqReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else {
            @Suppress("DEPRECATION")
            registerReceiver(eqReceiver, filter)
        }
        attachEffects(player.audioSessionId)
    }

    private fun attachEffects(audioSessionId: Int) {
        if (audioSessionId <= 0 || audioSessionId == activeAudioSessionId) return
        activeAudioSessionId = audioSessionId
        bassBoost?.release()
        virtualizer?.release()
        presetReverb?.release()
        bassBoost = null
        virtualizer = null
        presetReverb = null
        try { bassBoost = BassBoost(0, audioSessionId) } catch (_: Exception) {}
        try { virtualizer = Virtualizer(0, audioSessionId) } catch (_: Exception) {}
        try { presetReverb = PresetReverb(0, audioSessionId) } catch (_: Exception) {}
        applyEffects()
    }

    private fun applyEffects() {
        try { bassBoost?.let { it.setStrength((bassStrength * 1000f).toInt().coerceIn(0, 1000).toShort()); it.enabled = bassStrength > 0f } } catch (_: Exception) {}
        try { virtualizer?.let { it.setStrength((virtualizerStrength * 1000f).toInt().coerceIn(0, 1000).toShort()); it.enabled = virtualizerStrength > 0f } } catch (_: Exception) {}
        try { presetReverb?.let { it.preset = reverbPreset.toShort(); it.enabled = reverbPreset != PresetReverb.PRESET_NONE.toInt() } } catch (_: Exception) {}
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onDestroy() {
        try { unregisterReceiver(eqReceiver) } catch (_: Exception) {}
        mediaSession?.run {
            player.removeListener(playerListener)
            bassBoost?.release()
            bassBoost = null
            virtualizer?.release()
            virtualizer = null
            presetReverb?.release()
            presetReverb = null
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_EQ_CHANGED = "com.auralis.music.ACTION_EQ_CHANGED"
        const val EXTRA_EQ_GAINS = "extra_eq_gains"
        const val EXTRA_EQ_QS = "extra_eq_qs"
        const val EXTRA_EQ_FREQUENCIES = "extra_eq_frequencies"
        const val EXTRA_EQ_TYPES = "extra_eq_types"
        const val EXTRA_EQ_ENABLED = "extra_eq_enabled"
        const val EXTRA_COMPRESSOR_STRENGTH = "extra_compressor_strength"
        const val EXTRA_BASS_STRENGTH = "extra_bass_strength"
        const val EXTRA_VIRTUALIZER_STRENGTH = "extra_virtualizer_strength"
        const val EXTRA_REVERB_PRESET = "extra_reverb_preset"
    }
}
