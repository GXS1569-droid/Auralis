package com.auralis.fxdspfeasibility

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.OpenableColumns
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln

class ListeningTestActivity : Activity() {
    companion object {
        private const val REQ_PICK_AUDIO = 4001
        private const val REQ_EXPORT_REPORT = 4002

        private val FILTER_NAMES = arrayOf(
            "LowPass",
            "HighPass",
            "BandPass (Peak=Q)",
            "BandPass (Peak=0dB)",
            "Notch",
            "AllPass",
            "PeakingEQ",
            "LowShelf",
            "HighShelf"
        )
    }

    private val handler = Handler(Looper.getMainLooper())
    private var service: PlaybackService? = null
    private var bound = false
    private var selectedBand = 2 // Default to 1 kHz PeakingEQ
    private var updatingUi = false

    private lateinit var fileLabel: TextView
    private lateinit var stateBanner: TextView
    private lateinit var bypassSwitch: Switch
    private lateinit var bandSpinner: Spinner
    private lateinit var typeSpinner: Spinner
    private lateinit var bandEnableSwitch: Switch
    private lateinit var freqLabel: TextView
    private lateinit var freqSeek: SeekBar
    private lateinit var gainLabel: TextView
    private lateinit var gainSeek: SeekBar
    private lateinit var qLabel: TextView
    private lateinit var qSeek: SeekBar
    private lateinit var preampLabel: TextView
    private lateinit var preampSeek: SeekBar
    private lateinit var diagView: TextView

    private val pollRunnable = object : Runnable {
        override fun run() {
            refreshStatusAndDiagnostics()
            handler.postDelayed(this, 500L)
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as? PlaybackService.LocalBinder)?.service()
            bound = true
            syncControlsFromService()
            refreshStatusAndDiagnostics()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Keep PlaybackService alive independently across rotation / screen lock.
        val svcIntent = Intent(this, PlaybackService::class.java)
        startService(svcIntent)
        bindService(svcIntent, connection, Context.BIND_AUTO_CREATE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }

        val header = TextView(this).apply {
            text = "Stage 3A — Real Music Listening Test"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
        }
        root.addView(header)

        val subNote = TextView(this).apply {
            text = "Engine: Stage 2.1 auralis_eq_proto (unmodified) | Pinned kdrag0n/fxdsp only has single-ch BiquadFilter"
            textSize = 11f
            setTextColor(Color.parseColor("#475569"))
        }
        root.addView(subNote)

        stateBanner = TextView(this).apply {
            text = "IDLE — select an audio file"
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#334155"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = matchWrap(top = 8, bottom = 6)
        }
        root.addView(stateBanner)

        fileLabel = TextView(this).apply {
            text = "File: (none)"
            textSize = 12f
            setTextColor(Color.parseColor("#0F172A"))
            layoutParams = matchWrap(bottom = 6)
        }
        root.addView(fileLabel)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(body)
        root.addView(scroll)

        // Transport row
        val pickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pickRow.addView(Button(this).apply {
            text = "Pick Audio (SAF)"
            layoutParams = weight1()
            setOnClickListener { openAudioPicker() }
        })
        pickRow.addView(Button(this).apply {
            text = "Reset Diag"
            setOnClickListener { service?.resetDiagnostics() }
        })
        body.addView(pickRow)

        val transportRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        transportRow.addView(Button(this).apply {
            text = "Play"
            layoutParams = weight1()
            setOnClickListener { service?.startPlayback() }
        })
        transportRow.addView(Button(this).apply {
            text = "Pause"
            layoutParams = weight1()
            setOnClickListener { service?.pausePlayback() }
        })
        transportRow.addView(Button(this).apply {
            text = "Resume"
            layoutParams = weight1()
            setOnClickListener { service?.resumePlayback() }
        })
        transportRow.addView(Button(this).apply {
            text = "Stop"
            layoutParams = weight1()
            setOnClickListener { service?.stopPlayback() }
        })
        body.addView(transportRow)

        // True Bypass Switch
        bypassSwitch = Switch(this).apply {
            text = "EQ ENABLED (off = TRUE BYPASS, DSP skipped)"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(8))
            setOnCheckedChangeListener { _, isChecked ->
                if (!updatingUi) {
                    service?.setEqEnabled(isChecked)
                }
            }
        }
        body.addView(bypassSwitch)

        // Band & Filter Type selector
        val bandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = matchWrap(top = 4, bottom = 4)
        }
        bandSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@ListeningTestActivity,
                android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Band 0 (Low)", "Band 1 (Low-Mid)", "Band 2 (Mid)", "Band 3 (High-Mid)", "Band 4 (High)")
            )
            setSelection(selectedBand)
            layoutParams = weight1()
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    selectedBand = position
                    syncSelectedBandControls()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        bandEnableSwitch = Switch(this).apply {
            text = "Band On"
            setOnCheckedChangeListener { _, _ ->
                if (!updatingUi) pushCurrentBandToService()
            }
        }
        bandRow.addView(bandSpinner)
        bandRow.addView(bandEnableSwitch)
        body.addView(bandRow)

        typeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@ListeningTestActivity,
                android.R.layout.simple_spinner_dropdown_item,
                FILTER_NAMES
            )
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (!updatingUi) pushCurrentBandToService()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        body.addView(typeSpinner)

        // Frequency SeekBar (log 20 Hz - 20 kHz)
        freqLabel = TextView(this).apply { textSize = 12f }
        freqSeek = SeekBar(this).apply {
            max = 1000
            setOnSeekBarChangeListener(simpleSeekListener {
                val f = progressToFreq(it)
                freqLabel.text = "Frequency: ${fmt(f, 0)} Hz"
                if (!updatingUi) pushCurrentBandToService()
            })
        }
        body.addView(freqLabel)
        body.addView(freqSeek)

        // Gain SeekBar (-18 to +18 dB)
        gainLabel = TextView(this).apply { textSize = 12f }
        gainSeek = SeekBar(this).apply {
            max = 360 // 0.1 dB steps
            setOnSeekBarChangeListener(simpleSeekListener {
                val g = (it - 180) / 10.0
                gainLabel.text = "Gain: ${fmt(g, 1)} dB"
                if (!updatingUi) pushCurrentBandToService()
            })
        }
        body.addView(gainLabel)
        body.addView(gainSeek)

        // Q SeekBar (0.2 to 12.0)
        qLabel = TextView(this).apply { textSize = 12f }
        qSeek = SeekBar(this).apply {
            max = 118 // 0.1 steps from 0.2 to 12.0
            setOnSeekBarChangeListener(simpleSeekListener {
                val q = 0.2 + it / 10.0
                qLabel.text = "Q: ${fmt(q, 2)}"
                if (!updatingUi) pushCurrentBandToService()
            })
        }
        body.addView(qLabel)
        body.addView(qSeek)

        // Preamp SeekBar (-18 to +6 dB)
        preampLabel = TextView(this).apply { textSize = 12f }
        preampSeek = SeekBar(this).apply {
            max = 240 // 0.1 dB steps
            setOnSeekBarChangeListener(simpleSeekListener {
                val p = (it - 180) / 10.0
                preampLabel.text = "Preamp: ${fmt(p, 1)} dB"
                if (!updatingUi) service?.setPreampDb(p)
            })
        }
        body.addView(preampLabel)
        body.addView(preampSeek)

        // Copy / Export Report buttons
        val reportBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = matchWrap(top = 8, bottom = 6)
        }
        reportBtnRow.addView(Button(this).apply {
            text = "Copy Report"
            layoutParams = weight1()
            setOnClickListener { copyDiagnosticsToClipboard() }
        })
        reportBtnRow.addView(Button(this).apply {
            text = "Export Report"
            layoutParams = weight1()
            setOnClickListener { exportDiagnosticsSaf() }
        })
        body.addView(reportBtnRow)

        diagView = TextView(this).apply {
            textSize = 10.8f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#0F172A"))
            setBackgroundColor(Color.WHITE)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            text = "Waiting for PlaybackService..."
        }
        body.addView(diagView)

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        handler.post(pollRunnable)
    }

    override fun onPause() {
        handler.removeCallbacks(pollRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(pollRunnable)
        if (bound) {
            unbindService(connection)
            bound = false
        }
        super.onDestroy()
    }

    @Deprecated("Uses startActivityForResult to avoid adding AndroidX ActivityResult dependencies.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data ?: return
        when (requestCode) {
            REQ_PICK_AUDIO -> {
                try {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Throwable) {
                }
                val name = queryDisplayName(uri)
                service?.setSelectedFile(uri, name)
                refreshStatusAndDiagnostics()
            }
            REQ_EXPORT_REPORT -> {
                val report = service?.buildDiagnosticReportText() ?: "No service attached"
                try {
                    contentResolver.openOutputStream(uri)?.use { stream ->
                        stream.write(report.toByteArray(Charsets.UTF_8))
                    }
                    Toast.makeText(this, "Diagnostics exported", Toast.LENGTH_SHORT).show()
                } catch (t: Throwable) {
                    Toast.makeText(this, "Export failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun openAudioPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_PICK_AUDIO)
    }

    private fun exportDiagnosticsSaf() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "auralis_stage3a_report.txt")
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_EXPORT_REPORT)
    }

    private fun copyDiagnosticsToClipboard() {
        val text = service?.buildDiagnosticReportText() ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Stage 3A Diagnostics", text))
        Toast.makeText(this, "Report copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun syncControlsFromService() {
        val svc = service ?: return
        updatingUi = true
        bypassSwitch.isChecked = svc.isEqEnabled()
        val preamp = svc.getPreampDb()
        preampSeek.progress = ((preamp + 18.0) * 10.0).toInt().coerceIn(0, 240)
        preampLabel.text = "Preamp: ${fmt(preamp, 1)} dB"
        updatingUi = false
        syncSelectedBandControls()
    }

    private fun syncSelectedBandControls() {
        val svc = service ?: return
        val cfg = svc.getBandConfig(selectedBand)
        updatingUi = true
        bandEnableSwitch.isChecked = cfg.enabled
        typeSpinner.setSelection(cfg.filterType.coerceIn(0, FILTER_NAMES.lastIndex))
        freqSeek.progress = freqToProgress(cfg.freqHz)
        freqLabel.text = "Frequency: ${fmt(cfg.freqHz, 0)} Hz"
        gainSeek.progress = ((cfg.gainDb + 18.0) * 10.0).toInt().coerceIn(0, 360)
        gainLabel.text = "Gain: ${fmt(cfg.gainDb, 1)} dB"
        qSeek.progress = ((cfg.q - 0.2) * 10.0).toInt().coerceIn(0, 118)
        qLabel.text = "Q: ${fmt(cfg.q, 2)}"
        updatingUi = false
    }

    private fun pushCurrentBandToService() {
        val svc = service ?: return
        val cfg = BandConfig(
            filterType = typeSpinner.selectedItemPosition,
            freqHz = progressToFreq(freqSeek.progress),
            q = 0.2 + qSeek.progress / 10.0,
            gainDb = (gainSeek.progress - 180) / 10.0,
            enabled = bandEnableSwitch.isChecked
        )
        svc.setBandConfig(selectedBand, cfg)
    }

    private fun refreshStatusAndDiagnostics() {
        val svc = service ?: return
        val st = svc.getPlaybackState()
        val mode = if (svc.isEqEnabled()) "EQ ON" else "TRUE BYPASS"
        stateBanner.text = "$st — $mode"
        stateBanner.setBackgroundColor(
            when (st) {
                PlaybackState.PLAYING -> if (svc.isEqEnabled()) Color.parseColor("#15803D") else Color.parseColor("#0284C7")
                PlaybackState.PAUSED -> Color.parseColor("#B45309")
                PlaybackState.ERROR -> Color.parseColor("#B91C1C")
                else -> Color.parseColor("#334155")
            }
        )
        fileLabel.text = "File: ${svc.getSelectedFileName()}"
        diagView.text = svc.buildDiagnosticReportText()
    }

    private fun queryDisplayName(uri: Uri): String {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            } ?: (uri.lastPathSegment ?: uri.toString())
        } catch (_: Throwable) {
            uri.lastPathSegment ?: uri.toString()
        }
    }

    private fun progressToFreq(progress: Int): Double {
        val minLog = ln(20.0)
        val maxLog = ln(20000.0)
        return exp(minLog + (progress / 1000.0) * (maxLog - minLog))
    }

    private fun freqToProgress(freqHz: Double): Int {
        val f = freqHz.coerceIn(20.0, 20000.0)
        val minLog = ln(20.0)
        val maxLog = ln(20000.0)
        return (((ln(f) - minLog) / (maxLog - minLog)) * 1000.0).toInt().coerceIn(0, 1000)
    }

    private fun simpleSeekListener(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            onChange(progress)
        }
        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
    }

    private fun matchWrap(top: Int = 0, bottom: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply {
        topMargin = dp(top)
        bottomMargin = dp(bottom)
    }

    private fun weight1() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    private fun fmt(v: Double, dec: Int): String = String.format(Locale.US, "%.${dec}f", v)
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
