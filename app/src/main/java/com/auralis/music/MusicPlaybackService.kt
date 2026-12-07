package com.auralis.music

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.audiofx.Equalizer
import android.media.audiofx.BassBoost
import android.media.audiofx.Virtualizer
import android.media.audiofx.PresetReverb
import android.os.Build
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

class MusicPlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var presetReverb: PresetReverb? = null
    private var bassStrength = 0f
    private var virtualizerStrength = 0f
    private var reverbPreset = PresetReverb.PRESET_NONE.toInt()
    private var activeAudioSessionId: Int = 0
    private var eqGains = FloatArray(10)

    private val eqReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val message = intent ?: return
            val values = message.getFloatArrayExtra(EXTRA_EQ_GAINS)
            if (values != null) eqGains = values.copyOf()
            if (message.hasExtra(EXTRA_BASS_STRENGTH)) bassStrength = message.getFloatExtra(EXTRA_BASS_STRENGTH, bassStrength)
            if (message.hasExtra(EXTRA_VIRTUALIZER_STRENGTH)) virtualizerStrength = message.getFloatExtra(EXTRA_VIRTUALIZER_STRENGTH, virtualizerStrength)
            if (message.hasExtra(EXTRA_REVERB_PRESET)) reverbPreset = message.getIntExtra(EXTRA_REVERB_PRESET, reverbPreset)
            applyEqualizer()
            applyEffects()
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            attachEqualizer(audioSessionId)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this).build()
        player.addListener(playerListener)
        mediaSession = MediaSession.Builder(this, player).build()
        val filter = IntentFilter(ACTION_EQ_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(eqReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else {
            @Suppress("DEPRECATION")
            registerReceiver(eqReceiver, filter)
        }
        attachEqualizer(player.audioSessionId)
    }

    private fun attachEqualizer(audioSessionId: Int) {
        if (audioSessionId <= 0 || audioSessionId == activeAudioSessionId) return
        try {
            equalizer?.release()
            equalizer = Equalizer(0, audioSessionId).also { effect ->
                activeAudioSessionId = audioSessionId
                effect.enabled = true
            }
            try { bassBoost = BassBoost(0, audioSessionId) } catch (_: Exception) { bassBoost = null }
            try { virtualizer = Virtualizer(0, audioSessionId) } catch (_: Exception) { virtualizer = null }
            try { presetReverb = PresetReverb(0, audioSessionId) } catch (_: Exception) { presetReverb = null }
            applyEqualizer()
            applyEffects()
        } catch (_: Exception) {
            equalizer?.release()
            equalizer = null
            activeAudioSessionId = 0
        }
    }

    private fun applyEqualizer() {
        val effect = equalizer ?: return
        try {
            val count = effect.numberOfBands.toInt()
            if (count <= 0) return
            val range = effect.bandLevelRange
            for (band in 0 until count) {
                val sourceIndex = if (count == 1) 0 else band * (eqGains.size - 1) / (count - 1)
                val millibels = (eqGains[sourceIndex] * 100f).toInt()
                    .coerceIn(range[0].toInt(), range[1].toInt())
                effect.setBandLevel(band.toShort(), millibels.toShort())
            }
            effect.enabled = true
        } catch (_: Exception) {
        }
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
            equalizer?.release()
            equalizer = null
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
        const val EXTRA_BASS_STRENGTH = "extra_bass_strength"
        const val EXTRA_VIRTUALIZER_STRENGTH = "extra_virtualizer_strength"
        const val EXTRA_REVERB_PRESET = "extra_reverb_preset"
    }
}
