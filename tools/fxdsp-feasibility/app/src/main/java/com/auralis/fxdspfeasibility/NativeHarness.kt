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
}
