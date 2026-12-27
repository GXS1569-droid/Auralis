package com.auralis.fxdspfeasibility

object NativeHarness {
    var loadError: String? = null
        private set

    val isLoaded: Boolean = try {
        System.loadLibrary("fxdsp_feasibility")
        true
    } catch (t: Throwable) {
        loadError = "${t::class.java.simpleName}: ${t.message}"
        false
    }

    external fun runSuiteJson(sampleRate: Int, benchIterations: Int): String
    external fun runStage2SuiteJson(sampleRate: Int, benchIterations: Int): String
    external fun getPinnedRevision(): String

    // Stage 3A real-time playback engine (DirectByteBuffer zero-copy path).
    external fun nativeCreatePlayer(): Long
    external fun nativeDestroyPlayer(handle: Long)
    external fun nativeConfigurePlayer(
        handle: Long,
        sampleRate: Int,
        channels: Int,
        pcmEncoding: Int
    ): Int
    external fun nativeResetBuffers(handle: Long)
    external fun nativePushEncodedPcm(
        handle: Long,
        directBuffer: java.nio.ByteBuffer,
        offsetBytes: Int,
        sizeBytes: Int,
        pcmEncoding: Int,
        channels: Int
    ): Int
    external fun nativeRenderStereoFloat(
        handle: Long,
        directOutBuffer: java.nio.ByteBuffer,
        frames: Int
    ): Int
    external fun nativeGetBufferedFrames(handle: Long): Int
    external fun nativeGetCapacityFrames(handle: Long): Int
    external fun nativeSetEqEnabled(handle: Long, enabled: Boolean)
    external fun nativeSetBandParams(
        handle: Long,
        bandIndex: Int,
        filterType: Int,
        freqHz: Double,
        q: Double,
        gainDb: Double,
        enabled: Boolean
    ): Int
    external fun nativeSetPreampDb(handle: Long, gainDb: Double): Boolean
    external fun nativeSetOutputProtection(handle: Long, mode: Int, limit: Double): Boolean
    external fun nativeResetDiagnostics(handle: Long)
    external fun nativeGetDiagnosticsJson(handle: Long): String
}
