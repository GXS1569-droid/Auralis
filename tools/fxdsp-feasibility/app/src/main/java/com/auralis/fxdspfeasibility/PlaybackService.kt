package com.auralis.fxdspfeasibility

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class PlaybackState {
    IDLE,
    PREPARING,
    PLAYING,
    PAUSED,
    COMPLETED,
    ERROR
}

data class BandConfig(
    val filterType: Int,
    val freqHz: Double,
    val q: Double,
    val gainDb: Double,
    val enabled: Boolean
)

class PlaybackService : Service() {
    companion object {
        const val ACTION_TOGGLE_PAUSE = "com.auralis.fxdspfeasibility.action.TOGGLE_PAUSE"
        const val ACTION_STOP = "com.auralis.fxdspfeasibility.action.STOP"

        private const val CHANNEL_ID = "stage3a_playback_channel"
        private const val NOTIFICATION_ID = 3001
        private const val RENDER_BLOCK_FRAMES = 512
        private const val BYTES_PER_STEREO_FLOAT_FRAME = 8
        private const val FALLBACK_DIRECT_BUF_BYTES = 262144
        private const val MAX_LOG_ENTRIES = 32
        private const val WAKE_LOCK_TIMEOUT_MS = 4L * 60L * 60L * 1000L

        val DEFAULT_BANDS = arrayOf(
            BandConfig(filterType = 7, freqHz = 60.0, q = 0.707, gainDb = 0.0, enabled = true),    // LowShelf
            BandConfig(filterType = 6, freqHz = 250.0, q = 1.0, gainDb = 0.0, enabled = true),     // PeakingEq
            BandConfig(filterType = 6, freqHz = 1000.0, q = 1.0, gainDb = 0.0, enabled = true),    // PeakingEq
            BandConfig(filterType = 6, freqHz = 4000.0, q = 1.0, gainDb = 0.0, enabled = true),    // PeakingEq
            BandConfig(filterType = 8, freqHz = 12000.0, q = 0.707, gainDb = 0.0, enabled = true)  // HighShelf
        )
    }

    inner class LocalBinder : Binder() {
        fun service(): PlaybackService = this@PlaybackService
    }

    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dateFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private lateinit var audioManager: AudioManager
    private lateinit var powerManager: PowerManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var focusRequest: AudioFocusRequest? = null
    private var receiversRegistered = false

    private val nativeHandle = AtomicLong(0L)
    private val stopRequested = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val decoderEos = AtomicBoolean(false)

    private val playbackState = AtomicReference(PlaybackState.IDLE)
    private val selectedUriRef = AtomicReference<Uri?>(null)
    private val selectedNameRef = AtomicReference("No file selected")
    private val eqEnabledRef = AtomicBoolean(false)
    private val preampDbRef = AtomicReference(0.0)
    private val currentRouteRef = AtomicReference("Unknown")
    private val lastErrorRef = AtomicReference("")
    private val trackBufferFramesRef = AtomicInteger(0)
    private val trackUnderrunsRef = AtomicInteger(0)
    private val trackErrorsRef = AtomicInteger(0)
    private val decoderErrorsRef = AtomicInteger(0)
    private val interruptionsRef = AtomicInteger(0)
    private val outputSampleRateRef = AtomicInteger(0)
    private val outputEncodingNameRef = AtomicReference("PCM_FLOAT")
    private val routeChangeLog = CopyOnWriteArrayList<String>()
    private val eventLog = CopyOnWriteArrayList<String>()

    private val bands = Array(DEFAULT_BANDS.size) { idx -> DEFAULT_BANDS[idx] }
    private val sessionLock = Any()
    private var decoderThread: Thread? = null
    private var renderThread: Thread? = null
    @Volatile private var activeAudioTrack: AudioTrack? = null

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            refreshOutputRoute("ADDED")
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            refreshOutputRoute("REMOVED")
        }
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                interruptionsRef.incrementAndGet()
                appendEvent("AUDIO_BECOMING_NOISY: output unplugged, pausing (EQ state kept)")
                pausePlayback()
            }
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                interruptionsRef.incrementAndGet()
                appendEvent("AUDIOFOCUS_LOSS: pausing playback")
                pausePlayback()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                interruptionsRef.incrementAndGet()
                appendEvent("AUDIOFOCUS_LOSS_TRANSIENT: pausing playback")
                pausePlayback()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                interruptionsRef.incrementAndGet()
                appendEvent("AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK observed")
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                appendEvent("AUDIOFOCUS_GAIN")
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        createNotificationChannel()
        if (NativeHarness.isLoaded) {
            val h = NativeHarness.nativeCreatePlayer()
            nativeHandle.set(h)
            if (h != 0L) {
                NativeHarness.nativeSetEqEnabled(h, eqEnabledRef.get())
                NativeHarness.nativeSetOutputProtection(h, 2, 1.0) // SoftLimiter default
            }
        }
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
        registerNoisyReceiver()
        refreshOutputRoute("INIT")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_PAUSE -> {
                if (playbackState.get() == PlaybackState.PLAYING) {
                    pausePlayback()
                } else if (playbackState.get() == PlaybackState.PAUSED) {
                    resumePlayback()
                }
            }
            ACTION_STOP -> stopPlayback()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        stopPlayback()
        try {
            audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
        } catch (_: Throwable) {
        }
        unregisterNoisyReceiver()
        val h = nativeHandle.getAndSet(0L)
        if (h != 0L) {
            NativeHarness.nativeDestroyPlayer(h)
        }
        super.onDestroy()
    }

    fun getSelectedFileName(): String = selectedNameRef.get()
    fun getPlaybackState(): PlaybackState = playbackState.get()
    fun isEqEnabled(): Boolean = eqEnabledRef.get()
    fun getPreampDb(): Double = preampDbRef.get()
    fun getBandConfig(index: Int): BandConfig = synchronized(bands) { bands[index] }

    fun setSelectedFile(uri: Uri, displayName: String) {
        stopPlayback()
        selectedUriRef.set(uri)
        selectedNameRef.set(displayName)
        lastErrorRef.set("")
        playbackState.set(PlaybackState.IDLE)
        appendEvent("Selected file: $displayName")
    }

    fun setEqEnabled(enabled: Boolean) {
        eqEnabledRef.set(enabled)
        val h = nativeHandle.get()
        if (h != 0L) {
            NativeHarness.nativeSetEqEnabled(h, enabled)
        }
        appendEvent(if (enabled) "EQ ENABLED (auralis_eq_proto)" else "TRUE BYPASS (DSP skipped)")
        updateNotificationIfForeground()
    }

    fun setBandConfig(index: Int, config: BandConfig): Int {
        if (index < 0 || index >= bands.size) return -1
        synchronized(bands) {
            bands[index] = config
        }
        val h = nativeHandle.get()
        if (h == 0L) return -2
        return NativeHarness.nativeSetBandParams(
            h, index, config.filterType, config.freqHz, config.q, config.gainDb, config.enabled
        )
    }

    fun setPreampDb(gainDb: Double): Boolean {
        val h = nativeHandle.get()
        if (h == 0L) return false
        val ok = NativeHarness.nativeSetPreampDb(h, gainDb)
        if (ok) {
            preampDbRef.set(gainDb)
        }
        return ok
    }

    fun resetDiagnostics() {
        val h = nativeHandle.get()
        if (h != 0L) {
            NativeHarness.nativeResetDiagnostics(h)
        }
        trackUnderrunsRef.set(0)
        trackErrorsRef.set(0)
        decoderErrorsRef.set(0)
        interruptionsRef.set(0)
        lastErrorRef.set("")
        eventLog.clear()
        appendEvent("Diagnostics reset")
    }

    fun startPlayback(): Boolean {
        val uri = selectedUriRef.get()
        if (uri == null) {
            lastErrorRef.set("No audio file selected")
            playbackState.set(PlaybackState.ERROR)
            return false
        }
        val h = nativeHandle.get()
        if (h == 0L || !NativeHarness.isLoaded) {
            lastErrorRef.set("Native library unavailable: ${NativeHarness.loadError}")
            playbackState.set(PlaybackState.ERROR)
            return false
        }

        stopPlayback()
        if (!requestAudioFocus()) {
            interruptionsRef.incrementAndGet()
            lastErrorRef.set("Audio focus denied")
            playbackState.set(PlaybackState.ERROR)
            return false
        }

        stopRequested.set(false)
        paused.set(false)
        decoderEos.set(false)
        lastErrorRef.set("")
        trackUnderrunsRef.set(0)
        playbackState.set(PlaybackState.PREPARING)
        promoteToForeground()
        acquireWakeLock()

        val startErr = startPipelineThreads(uri, h)
        if (startErr != null) {
            lastErrorRef.set(startErr)
            playbackState.set(PlaybackState.ERROR)
            appendEvent("START ERROR: $startErr")
            stopPlaybackInternal(preserveState = true)
            return false
        }
        return true
    }

    fun pausePlayback() {
        if (playbackState.get() != PlaybackState.PLAYING) return
        paused.set(true)
        try {
            activeAudioTrack?.pause()
        } catch (_: Throwable) {
        }
        releaseWakeLock()
        playbackState.set(PlaybackState.PAUSED)
        appendEvent("Paused (ring buffer & EQ state preserved)")
        updateNotificationIfForeground()
    }

    fun resumePlayback() {
        if (playbackState.get() != PlaybackState.PAUSED) return
        if (!requestAudioFocus()) {
            interruptionsRef.incrementAndGet()
            appendEvent("Resume failed: audio focus denied")
            return
        }
        acquireWakeLock()
        try {
            activeAudioTrack?.play()
        } catch (t: Throwable) {
            trackErrorsRef.incrementAndGet()
            lastErrorRef.set("AudioTrack resume error: ${t.message}")
            playbackState.set(PlaybackState.ERROR)
            return
        }
        paused.set(false)
        playbackState.set(PlaybackState.PLAYING)
        appendEvent("Resumed")
        updateNotificationIfForeground()
    }

    fun stopPlayback() {
        stopPlaybackInternal(preserveState = false)
    }

    private fun stopPlaybackInternal(preserveState: Boolean) {
        stopRequested.set(true)
        paused.set(false)
        synchronized(sessionLock) {
            val dec = decoderThread
            val ren = renderThread
            decoderThread = null
            renderThread = null
            try {
                activeAudioTrack?.pause()
                activeAudioTrack?.flush()
            } catch (_: Throwable) {
            }
            joinQuietly(dec)
            joinQuietly(ren)
            try {
                activeAudioTrack?.release()
            } catch (_: Throwable) {
            }
            activeAudioTrack = null
        }
        val h = nativeHandle.get()
        if (h != 0L) {
            NativeHarness.nativeResetBuffers(h)
        }
        releaseWakeLock()
        abandonAudioFocus()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        if (!preserveState && playbackState.get() != PlaybackState.COMPLETED &&
            playbackState.get() != PlaybackState.ERROR) {
            playbackState.set(PlaybackState.IDLE)
            appendEvent("Stopped")
        } else if (!preserveState) {
            playbackState.set(PlaybackState.IDLE)
        }
    }

    private fun startPipelineThreads(uri: Uri, handle: Long): String? {
        val extractor = MediaExtractor()
        val selectedTrackIndex: Int
        val inputFormat: MediaFormat
        val mime: String
        try {
            extractor.setDataSource(this, uri, null)
            var foundIdx = -1
            var foundFmt: MediaFormat? = null
            var foundMime = ""
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val m = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("audio/")) {
                    foundIdx = i
                    foundFmt = fmt
                    foundMime = m
                    break
                }
            }
            if (foundIdx < 0 || foundFmt == null) {
                extractor.release()
                return "No audio track found in selected file"
            }
            selectedTrackIndex = foundIdx
            inputFormat = foundFmt
            mime = foundMime
            extractor.selectTrack(selectedTrackIndex)
        } catch (t: Throwable) {
            extractor.release()
            decoderErrorsRef.incrementAndGet()
            return "MediaExtractor error: ${t.message}"
        }

        val codec: MediaCodec
        try {
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()
        } catch (t: Throwable) {
            try { extractor.release() } catch (_: Throwable) {}
            decoderErrorsRef.incrementAndGet()
            return "MediaCodec init error ($mime): ${t.message}"
        }

        val initialRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else 48000
        val initialCh = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else 2

        synchronized(sessionLock) {
            val dec = Thread({
                runDecoderLoop(extractor, codec, handle, initialRate, initialCh, mime)
            }, "Stage3A-Decoder")
            decoderThread = dec
            dec.start()
        }
        return null
    }

    private fun runDecoderLoop(
        extractor: MediaExtractor,
        codec: MediaCodec,
        handle: Long,
        initialSampleRate: Int,
        initialChannels: Int,
        mime: String
    ) {
        var currentRate = initialSampleRate
        var currentChannels = initialChannels
        var currentEncoding = AudioFormat.ENCODING_PCM_16BIT
        var configuredNative = false
        var fallbackBuf = ByteBuffer.allocateDirect(FALLBACK_DIRECT_BUF_BYTES).order(ByteOrder.nativeOrder())
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false

        try {
            while (!stopRequested.get() && !outputDone) {
                // Pace decoder so ring buffer never fills wildly or wastes CPU while paused.
                if (paused.get()) {
                    Thread.sleep(15)
                    continue
                }
                if (configuredNative) {
                    val cap = NativeHarness.nativeGetCapacityFrames(handle)
                    val used = NativeHarness.nativeGetBufferedFrames(handle)
                    if (cap > 0 && used >= (cap * 3) / 4) {
                        Thread.sleep(5)
                        continue
                    }
                }

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        val sampleSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(
                                inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        currentRate = if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        } else currentRate
                        currentChannels = if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        } else currentChannels
                        currentEncoding = if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        } else AudioFormat.ENCODING_PCM_16BIT

                        appendEvent("Decoder format: $mime ${currentRate}Hz ${currentChannels}ch enc=$currentEncoding")
                        val err = configureAndLaunchOutput(handle, currentRate, currentChannels, currentEncoding)
                        if (err != null) {
                            lastErrorRef.set(err)
                            decoderErrorsRef.incrementAndGet()
                            playbackState.set(PlaybackState.ERROR)
                            appendEvent("FORMAT ERROR: $err")
                            stopRequested.set(true)
                            break
                        }
                        configuredNative = true
                    }
                    outIdx >= 0 -> {
                        if (!configuredNative && info.size > 0) {
                            val err = configureAndLaunchOutput(handle, currentRate, currentChannels, currentEncoding)
                            if (err != null) {
                                codec.releaseOutputBuffer(outIdx, false)
                                lastErrorRef.set(err)
                                decoderErrorsRef.incrementAndGet()
                                playbackState.set(PlaybackState.ERROR)
                                stopRequested.set(true)
                                break
                            }
                            configuredNative = true
                        }

                        if (info.size > 0 && configuredNative) {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null) {
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                if (outBuf.isDirect) {
                                    NativeHarness.nativePushEncodedPcm(
                                        handle, outBuf, info.offset, info.size,
                                        currentEncoding, currentChannels
                                    )
                                } else {
                                    if (fallbackBuf.capacity() < info.size) {
                                        fallbackBuf = ByteBuffer.allocateDirect(info.size)
                                            .order(ByteOrder.nativeOrder())
                                    }
                                    fallbackBuf.clear()
                                    fallbackBuf.put(outBuf)
                                    fallbackBuf.flip()
                                    NativeHarness.nativePushEncodedPcm(
                                        handle, fallbackBuf, 0, info.size,
                                        currentEncoding, currentChannels
                                    )
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                            decoderEos.set(true)
                        }
                    }
                }
            }
        } catch (_: InterruptedException) {
            // Normal stop
        } catch (t: Throwable) {
            if (!stopRequested.get()) {
                decoderErrorsRef.incrementAndGet()
                lastErrorRef.set("Decoder runtime error: ${t.message}")
                playbackState.set(PlaybackState.ERROR)
                appendEvent("DECODER ERROR: ${t.message}")
            }
        } finally {
            decoderEos.set(true)
            try { codec.stop() } catch (_: Throwable) {}
            try { codec.release() } catch (_: Throwable) {}
            try { extractor.release() } catch (_: Throwable) {}
        }
    }

    private fun configureAndLaunchOutput(
        handle: Long,
        sampleRate: Int,
        channels: Int,
        pcmEncoding: Int
    ): String? {
        val cfgErr = NativeHarness.nativeConfigurePlayer(handle, sampleRate, channels, pcmEncoding)
        if (cfgErr != 0) {
            return "Unsupported native format: rate=${sampleRate}Hz ch=$channels enc=$pcmEncoding (err=$cfgErr)"
        }
        applyAllSavedBands(handle, sampleRate)
        NativeHarness.nativeSetPreampDb(handle, preampDbRef.get())
        NativeHarness.nativeSetEqEnabled(handle, eqEnabledRef.get())
        NativeHarness.nativeResetDiagnostics(handle)
        outputSampleRateRef.set(sampleRate)
        outputEncodingNameRef.set("PCM_FLOAT (stereo)")

        val minBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_FLOAT
        )
        if (minBytes <= 0) {
            trackErrorsRef.incrementAndGet()
            return "AudioTrack rejected ${sampleRate}Hz stereo PCM_FLOAT (minBytes=$minBytes)"
        }

        val blockBytes = RENDER_BLOCK_FRAMES * BYTES_PER_STEREO_FLOAT_FRAME
        val targetBytes = maxOf(minBytes * 2, blockBytes * 8)
        val alignedBytes = ((targetBytes + blockBytes - 1) / blockBytes) * blockBytes

        val track: AudioTrack
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(alignedBytes)
                .build()
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                trackErrorsRef.incrementAndGet()
                return "AudioTrack failed to initialize @ ${sampleRate}Hz"
            }
            trackBufferFramesRef.set(track.bufferSizeInFrames)
        } catch (t: Throwable) {
            trackErrorsRef.incrementAndGet()
            return "AudioTrack init exception: ${t.message}"
        }

        synchronized(sessionLock) {
            val prevRender = renderThread
            if (prevRender != null) {
                try { activeAudioTrack?.pause(); activeAudioTrack?.flush() } catch (_: Throwable) {}
                joinQuietly(prevRender)
                try { activeAudioTrack?.release() } catch (_: Throwable) {}
            }
            activeAudioTrack = track
            val ren = Thread({
                runRenderLoop(track, handle)
            }, "Stage3A-AudioRender")
            renderThread = ren
            ren.start()
        }
        return null
    }

    private fun runRenderLoop(track: AudioTrack, handle: Long) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val blockBytes = RENDER_BLOCK_FRAMES * BYTES_PER_STEREO_FLOAT_FRAME
        // Preallocated reusable DirectByteBuffer — ZERO per-iteration heap allocation.
        val outBuf = ByteBuffer.allocateDirect(blockBytes).order(ByteOrder.nativeOrder())

        try {
            // Brief pre-roll so decoder fills initial frames before first AudioTrack write.
            var waitedMs = 0
            while (!stopRequested.get() && !decoderEos.get() &&
                NativeHarness.nativeGetBufferedFrames(handle) < RENDER_BLOCK_FRAMES * 4 &&
                waitedMs < 250) {
                Thread.sleep(5)
                waitedMs += 5
            }

            if (!stopRequested.get()) {
                track.play()
                playbackState.set(if (paused.get()) PlaybackState.PAUSED else PlaybackState.PLAYING)
                updateNotificationIfForeground()
            }

            while (!stopRequested.get()) {
                if (paused.get()) {
                    Thread.sleep(15)
                    continue
                }

                if (decoderEos.get() && NativeHarness.nativeGetBufferedFrames(handle) == 0) {
                    playbackState.set(PlaybackState.COMPLETED)
                    appendEvent("Playback completed cleanly")
                    updateNotificationIfForeground()
                    break
                }

                NativeHarness.nativeRenderStereoFloat(handle, outBuf, RENDER_BLOCK_FRAMES)
                outBuf.position(0)
                outBuf.limit(blockBytes)

                val written = track.write(outBuf, blockBytes, AudioTrack.WRITE_BLOCKING)
                if (written < 0) {
                    trackErrorsRef.incrementAndGet()
                    lastErrorRef.set("AudioTrack.write error code=$written")
                    playbackState.set(PlaybackState.ERROR)
                    appendEvent("AUDIOTRACK ERROR: write=$written")
                    break
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    trackUnderrunsRef.set(track.underrunCount)
                }
            }
        } catch (_: InterruptedException) {
            // Normal stop
        } catch (t: Throwable) {
            if (!stopRequested.get()) {
                trackErrorsRef.incrementAndGet()
                lastErrorRef.set("AudioRender error: ${t.message}")
                playbackState.set(PlaybackState.ERROR)
                appendEvent("RENDER ERROR: ${t.message}")
            }
        } finally {
            try { track.stop() } catch (_: Throwable) {}
            releaseWakeLock()
        }
    }

    private fun applyAllSavedBands(handle: Long, sampleRate: Int) {
        val snapshot = synchronized(bands) { bands.copyOf() }
        val maxFreq = sampleRate * 0.49
        for (i in snapshot.indices) {
            val b = snapshot[i]
            val clampedFreq = b.freqHz.coerceIn(10.0, maxFreq)
            NativeHarness.nativeSetBandParams(
                handle, i, b.filterType, clampedFreq, b.q, b.gainDb, b.enabled
            )
        }
    }

    fun buildDiagnosticReportText(): String {
        val h = nativeHandle.get()
        val diagJson = if (h != 0L) NativeHarness.nativeGetDiagnosticsJson(h) else "{}"
        val obj = try { JSONObject(diagJson) } catch (_: Throwable) { JSONObject() }
        val sr = obj.optInt("sample_rate_hz", outputSampleRateRef.get())
        val budgetUs = if (sr > 0) (RENDER_BLOCK_FRAMES.toDouble() / sr.toDouble()) * 1e6 else 0.0
        val meanUs = obj.optDouble("render_mean_us", 0.0)
        val maxUs = obj.optDouble("render_max_us", 0.0)
        val lastUs = obj.optDouble("render_last_us", 0.0)
        val trackBufFr = trackBufferFramesRef.get()
        val trackLatMs = if (sr > 0) (trackBufFr.toDouble() / sr.toDouble()) * 1000.0 else 0.0
        val ringCapFr = obj.optInt("ring_capacity_frames", 0)
        val ringBufFr = obj.optInt("ring_buffered_frames", 0)
        val ringLatMs = if (sr > 0) (ringBufFr.toDouble() / sr.toDouble()) * 1000.0 else 0.0
        val eqOn = obj.optBoolean("eq_enabled", eqEnabledRef.get())

        return buildString {
            appendLine("=== AURALIS Stage 3A Listening-Test Diagnostics ===")
            appendLine("Device:       ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})")
            appendLine("Engine:       auralis_eq_proto (Stage 2.1, unmodified) | True Bypass supported")
            appendLine("File:         ${selectedNameRef.get()}")
            appendLine("State:        ${playbackState.get()}")
            appendLine("Mode:         ${if (eqOn) "EQ ENABLED" else "TRUE BYPASS (DSP skipped)"}")
            appendLine("Output Route: ${currentRouteRef.get()}")
            appendLine("Sample Rate:  $sr Hz | Channels: ${obj.optInt("channel_count", 0)}")
            appendLine("Source PCM:   ${obj.optString("source_encoding", "INVALID")}")
            appendLine("Output PCM:   ${outputEncodingNameRef.get()}")
            appendLine("Preamp:       ${fmt(obj.optDouble("preamp_db", preampDbRef.get()), 1)} dB | Protection: SoftLimiter")
            appendLine()
            appendLine("--- Buffers & Latency ---")
            appendLine("Ring Buffer:  $ringBufFr / $ringCapFr frames (${fmt(ringLatMs, 1)} ms current)")
            appendLine("Ring Hi/Lo:   ${obj.optInt("ring_high_water_frames", 0)} / ${obj.optInt("ring_low_water_frames", 0)} frames")
            appendLine("AudioTrack:   $trackBufFr frames (${fmt(trackLatMs, 1)} ms)")
            appendLine()
            appendLine("--- Errors & Underruns ---")
            appendLine("Native Overruns:     ${obj.optLong("ring_overruns", 0)} (${obj.optLong("ring_overrun_frames", 0)} fr)")
            appendLine("Native Underruns:    ${obj.optLong("ring_underruns", 0)} (${obj.optLong("ring_underrun_frames", 0)} fr)")
            appendLine("AudioTrack Underrun: ${trackUnderrunsRef.get()}")
            appendLine("Decoder Errors:      ${decoderErrorsRef.get()} | PCM Conv Errors: ${obj.optLong("pcm_convert_errors", 0)}")
            appendLine("Processing Errors:   ${obj.optLong("processing_errors", 0)} | AudioTrack Errors: ${trackErrorsRef.get()}")
            appendLine("Interruptions:       ${interruptionsRef.get()}")
            appendLine("Limited Samples:     ${obj.optLong("samples_limited", 0)} | Non-Finite Guarded: ${obj.optLong("non_finite_outputs_guarded", 0)}")
            if (lastErrorRef.get().isNotEmpty()) {
                appendLine("Last Error:          ${lastErrorRef.get()}")
            }
            appendLine()
            appendLine("--- DSP / Render Timing (block=$RENDER_BLOCK_FRAMES fr, budget=${fmt(budgetUs, 1)} us) ---")
            appendLine("Render Mean:  ${fmt(meanUs, 2)} us (${if (budgetUs > 0) fmt(meanUs / budgetUs * 100.0, 2) else "0.00"}%)")
            appendLine("Render Last:  ${fmt(lastUs, 2)} us | Max: ${fmt(maxUs, 2)} us (${if (budgetUs > 0) fmt(maxUs / budgetUs * 100.0, 2) else "0.00"}%)")
            appendLine("EQ Frames:    ${obj.optLong("frames_eq_processed", 0)} | Bypass Frames: ${obj.optLong("frames_bypassed", 0)}")
            appendLine()
            appendLine("--- Route Changes ---")
            if (routeChangeLog.isEmpty()) {
                appendLine("(none)")
            } else {
                for (entry in routeChangeLog) appendLine(entry)
            }
            appendLine()
            appendLine("--- Events ---")
            if (eventLog.isEmpty()) {
                appendLine("(none)")
            } else {
                for (entry in eventLog) appendLine(entry)
            }
        }
    }

    private fun refreshOutputRoute(reason: String) {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val preferred = outputs.firstOrNull { isHeadphoneType(it.type) }
            ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            ?: outputs.firstOrNull()
        val label = if (preferred != null) deviceTypeName(preferred.type) else "Unknown"
        val prev = currentRouteRef.getAndSet(label)
        if (prev != label || reason == "INIT") {
            val stamp = synchronized(dateFmt) { dateFmt.format(Date()) }
            boundedAdd(routeChangeLog, "$stamp [$reason] $prev -> $label")
        }
    }

    private fun isHeadphoneType(type: Int): Boolean = when (type) {
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET -> true
        else -> false
    }

    private fun deviceTypeName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Builtin Speaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset (3.5mm)"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired Headphones (3.5mm)"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Headset"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB Audio"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE Audio Headset"
        else -> "DeviceType($type)"
    }

    private fun requestAudioFocus(): Boolean {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusListener, mainHandler)
            .build()
        focusRequest = req
        return audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        val req = focusRequest ?: return
        focusRequest = null
        try {
            audioManager.abandonAudioFocusRequest(req)
        } catch (_: Throwable) {
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            wakeLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "AuralisFxdspFeasibility::Stage3APlayback"
            ).apply {
                setReferenceCounted(false)
            }
        }
        try {
            wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
        } catch (_: Throwable) {
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Throwable) {
        }
    }

    private fun registerNoisyReceiver() {
        if (receiversRegistered) return
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(becomingNoisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(becomingNoisyReceiver, filter)
        }
        receiversRegistered = true
    }

    private fun unregisterNoisyReceiver() {
        if (!receiversRegistered) return
        receiversRegistered = false
        try {
            unregisterReceiver(becomingNoisyReceiver)
        } catch (_: Throwable) {
        }
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            "Stage 3A Playback",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps Stage 3A listening test alive during screen lock"
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, ListeningTestActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val pauseIntent = PendingIntent.getService(
            this, 1,
            Intent(this, PlaybackService::class.java).setAction(ACTION_TOGGLE_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 2,
            Intent(this, PlaybackService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val modeLabel = if (eqEnabledRef.get()) "EQ ON" else "BYPASS"
        val pauseLabel = if (playbackState.get() == PlaybackState.PAUSED) "Resume" else "Pause"

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Stage 3A [$modeLabel] — ${playbackState.get()}")
            .setContentText(selectedNameRef.get())
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, pauseLabel, pauseIntent).build())
            .addAction(Notification.Action.Builder(null, "Stop", stopIntent).build())
            .build()
    }

    private fun promoteToForeground() {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }
    }

    private fun updateNotificationIfForeground() {
        val st = playbackState.get()
        if (st == PlaybackState.PLAYING || st == PlaybackState.PAUSED || st == PlaybackState.PREPARING) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun joinQuietly(thread: Thread?) {
        if (thread == null || thread === Thread.currentThread()) return
        try {
            thread.interrupt()
            thread.join(2000L)
        } catch (_: InterruptedException) {
        }
    }

    private fun appendEvent(msg: String) {
        val stamp = synchronized(dateFmt) { dateFmt.format(Date()) }
        boundedAdd(eventLog, "$stamp $msg")
    }

    private fun boundedAdd(list: CopyOnWriteArrayList<String>, item: String) {
        list.add(item)
        while (list.size > MAX_LOG_ENTRIES) {
            list.removeAt(0)
        }
    }

    private fun fmt(v: Double, dec: Int): String = String.format(Locale.US, "%.${dec}f", v)
}
