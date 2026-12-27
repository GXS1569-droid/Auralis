package com.auralis.fxdspfeasibility

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONObject
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private data class SuiteUiResult(
        val nativeAbi: String,
        val bannerText: String,
        val bannerColor: Int,
        val reportText: String
    )

    private val executor = Executors.newSingleThreadExecutor()
    private val sampleRates = listOf(44100, 48000, 96000, 192000)

    private lateinit var statusBanner: TextView
    private lateinit var metaView: TextView
    private lateinit var reportView: TextView
    private lateinit var runButton: Button
    private var selectedSampleRate: Int = 48000

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        selectedSampleRate = detectPreferredSampleRate()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }

        val header = TextView(this).apply {
            text = "AURALIS — FXDSP BiquadFilter Feasibility Harness"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
        }
        root.addView(header)

        statusBanner = TextView(this).apply {
            text = if (NativeHarness.isLoaded) "READY — tap Run Tests" else "LOAD ERROR"
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setTextColor(Color.WHITE)
            setBackgroundColor(
                if (NativeHarness.isLoaded) Color.parseColor("#334155")
                else Color.parseColor("#B91C1C")
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        root.addView(statusBanner)

        metaView = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#334155"))
            setPadding(0, dp(10), 0, dp(10))
            text = buildDeviceMetaText(nativeAbi = "pending", revision = safeRevision())
        }
        root.addView(metaView)

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }

        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                sampleRates.map { "${it} Hz" }
            )
            setSelection(sampleRates.indexOf(selectedSampleRate).takeIf { it >= 0 } ?: 1)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    selectedSampleRate = sampleRates[position]
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        controls.addView(spinner)

        runButton = Button(this).apply {
            text = "Run Tests"
            isEnabled = NativeHarness.isLoaded
            setOnClickListener { runFeasibilitySuite() }
        }
        controls.addView(runButton)
        root.addView(controls)

        reportView = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#0F172A"))
            setBackgroundColor(Color.WHITE)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            text = if (NativeHarness.isLoaded) {
                "Waiting to run deterministic native BiquadFilter test suite on this device.\n" +
                    "No device results have been recorded yet."
            } else {
                "Native library libfxdsp_feasibility.so failed to load:\n${NativeHarness.loadError}"
            }
        }

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            addView(reportView)
        }
        root.addView(scroll)

        setContentView(root)
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdownNow()
    }

    private fun detectPreferredSampleRate(): Int {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val reported = am?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
        return if (reported != null && reported in sampleRates) reported else 48000
    }

    private fun safeRevision(): String {
        return if (NativeHarness.isLoaded) {
            try {
                NativeHarness.getPinnedRevision()
            } catch (t: Throwable) {
                "error: ${t.message}"
            }
        } else {
            "unavailable"
        }
    }

    private fun buildDeviceMetaText(nativeAbi: String, revision: String): String {
        val deviceAbis = Build.SUPPORTED_ABIS.joinToString(", ")
        return buildString {
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Device ABIs: $deviceAbis | Native ABI: $nativeAbi")
            appendLine("Bench Sample Rate: $selectedSampleRate Hz")
            appendLine("Pinned FXDSP: $revision")
        }
    }

    private fun runFeasibilitySuite() {
        val sr = selectedSampleRate
        runButton.isEnabled = false
        statusBanner.text = "RUNNING native suite @ $sr Hz..."
        statusBanner.setBackgroundColor(Color.parseColor("#0284C7"))
        reportView.text = "Executing correctness, frequency response (44.1/48/96/192 kHz), " +
            "stability, stereo, transition, RT-safety, and benchmark tests..."

        executor.execute {
            val result = try {
                val jsonStr = NativeHarness.runSuiteJson(sr, 200)
                val obj = JSONObject(jsonStr)
                val pass = obj.getBoolean("overall_pass")
                val passed = obj.getInt("passed_checks")
                val total = obj.getInt("total_checks")
                val nativeAbi = obj.optString("abi", "unknown")
                val bannerText = if (pass) {
                    "PASS — $passed/$total checks passed"
                } else {
                    "FAIL — $passed/$total checks passed"
                }
                val bannerColor = if (pass) {
                    Color.parseColor("#15803D")
                } else {
                    Color.parseColor("#B91C1C")
                }
                val reportText = formatSuiteReport(obj)
                SuiteUiResult(
                    nativeAbi = nativeAbi,
                    bannerText = bannerText,
                    bannerColor = bannerColor,
                    reportText = reportText
                )
            } catch (t: Throwable) {
                SuiteUiResult(
                    nativeAbi = "unknown",
                    bannerText = "ERROR — ${t::class.java.simpleName}",
                    bannerColor = Color.parseColor("#B91C1C"),
                    reportText = "Exception running native suite:\n${t.stackTraceToString()}"
                )
            }

            runOnUiThread {
                metaView.text = buildDeviceMetaText(
                    nativeAbi = result.nativeAbi,
                    revision = safeRevision()
                )
                statusBanner.text = result.bannerText
                statusBanner.setBackgroundColor(result.bannerColor)
                reportView.text = result.reportText
                runButton.isEnabled = NativeHarness.isLoaded
            }
        }
    }

    private fun formatSuiteReport(obj: JSONObject): String = buildString {
        appendLine("Compiler: ${obj.optString("compiler")}")
        appendLine("License:  ${obj.optString("fxdsp_license")}")
        appendLine()

        appendLine("=== FILTER & SUITE TESTS ===")
        val tests = obj.getJSONArray("tests")
        for (i in 0 until tests.length()) {
            val t = tests.getJSONObject(i)
            val mark = if (t.getBoolean("passed")) "PASS" else "FAIL"
            appendLine("[$mark] ${t.getString("category")} :: ${t.getString("name")}")
            appendLine("       ${t.getString("detail")}")
        }
        appendLine()

        appendLine("=== PARAMETER TRANSITIONS (NO SMOOTHING) ===")
        val trans = obj.getJSONArray("transitions")
        for (i in 0 until trans.length()) {
            val tr = trans.getJSONObject(i)
            appendLine("* ${tr.getString("scenario")}")
            appendLine(
                "  base=${fmt(tr.getDouble("baseline_step_delta"), 4)} " +
                    "peak=${fmt(tr.getDouble("peak_step_delta"), 4)} " +
                    "ratio=${fmt(tr.getDouble("jump_ratio"), 2)}x"
            )
            appendLine("  ${tr.getString("note")}")
        }
        appendLine()

        appendLine("=== REAL-TIME SAFETY (HEAP ALLOCS) ===")
        val rts = obj.getJSONArray("rt_safety")
        for (i in 0 until rts.length()) {
            val rt = rts.getJSONObject(i)
            appendLine(
                "* ${rt.getString("operation")}: " +
                    "new=${rt.getLong("new_calls")} " +
                    "del=${rt.getLong("delete_calls")} " +
                    "bytes=${rt.getLong("bytes_allocated")}"
            )
            appendLine("  ${rt.getString("note")}")
        }
        appendLine()

        appendLine("=== STEREO BENCHMARKS ===")
        val benches = obj.getJSONArray("benchmarks")
        for (i in 0 until benches.length()) {
            val b = benches.getJSONObject(i)
            appendLine(
                "${b.getInt("filter_count")}f x ${b.getInt("block_size_frames")}fr: " +
                    "mean=${fmt(b.getDouble("mean_us"), 2)}us " +
                    "p95=${fmt(b.getDouble("p95_us"), 2)}us " +
                    "max=${fmt(b.getDouble("max_us"), 2)}us / " +
                    "budget=${fmt(b.getDouble("budget_us"), 1)}us " +
                    "(${fmt(b.getDouble("mean_budget_pct"), 2)}%)"
            )
        }
        appendLine()

        appendLine("=== ERRORS & LIMITATIONS ===")
        val findings = obj.getJSONArray("findings")
        for (i in 0 until findings.length()) {
            val f = findings.getJSONObject(i)
            appendLine("[${f.getString("severity")}] ${f.getString("area")}: ${f.getString("message")}")
        }
    }

    private fun fmt(value: Double, decimals: Int): String = "%.${decimals}f".format(value)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
