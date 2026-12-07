package com.auralis.music

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.audiofx.Equalizer
import android.os.Build
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

class MusicPlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var equalizer: Equalizer? = null
    private var activeAudioSessionId: Int = 0
    private var eqGains = FloatArray(10)

    private val eqReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val values = intent?.getFloatArrayExtra(EXTRA_EQ_GAINS) ?: return
            eqGains = values.copyOf()
            applyEqualizer()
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
            applyEqualizer()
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

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onDestroy() {
        try { unregisterReceiver(eqReceiver) } catch (_: Exception) {}
        mediaSession?.run {
            player.removeListener(playerListener)
            equalizer?.release()
            equalizer = null
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_EQ_CHANGED = "com.auralis.music.ACTION_EQ_CHANGED"
        const val EXTRA_EQ_GAINS = "extra_eq_gains"
    }
}
