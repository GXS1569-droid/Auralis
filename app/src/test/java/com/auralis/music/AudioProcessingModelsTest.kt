package com.auralis.music

import com.auralis.music.audio.dsp.AudioProcessingCodec
import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingSharedPreferencesStore
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.AudioProcessingStore
import com.auralis.music.audio.dsp.CustomEqualizerSettings
import com.auralis.music.audio.dsp.EqualizerPresets
import com.auralis.music.audio.dsp.EqualizerSpec
import com.auralis.music.playback.KeyValueStore
import com.auralis.music.ui.navigation.AuralisEqualizerSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioProcessingModelsTest {

    private class CountingKeyValueStore : KeyValueStore {
        private val map = mutableMapOf<String, String>()
        var putCount: Int = 0
        var removeCount: Int = 0

        override fun getString(key: String): String? = map[key]

        override fun putString(key: String, value: String) {
            putCount++
            map[key] = value
        }

        override fun remove(key: String) {
            removeCount++
            map.remove(key)
        }
    }

    @Test
    fun spec_definesTwelveExactBandsMatchingFrequenciesLabelsAndQFactors() {
        assertEquals(12, EqualizerSpec.BAND_COUNT)
        assertEquals(12, EqualizerSpec.BAND_SPECS.size)
        assertEquals((0..11).toList(), EqualizerSpec.BAND_SPECS.map { it.index })
        assertEquals(
            listOf(31, 63, 125, 250, 500, 1000, 2000, 4000, 6000, 8000, 12000, 16000),
            EqualizerSpec.BAND_FREQUENCIES_HZ
        )
        assertEquals(AuralisEqualizerSpec.bandFrequencies, EqualizerSpec.BAND_LABELS)
        assertEquals(
            listOf(1.41, 1.41, 1.41, 1.41, 1.41, 1.41, 1.41, 1.80, 2.87, 2.87, 2.87, 2.87),
            EqualizerSpec.BAND_SPECS.map { it.qFactor }
        )
        assertEquals(-12.0f, EqualizerSpec.MIN_BAND_GAIN_DB, 0.0f)
        assertEquals(12.0f, EqualizerSpec.MAX_BAND_GAIN_DB, 0.0f)
        assertEquals(-12.0f, EqualizerSpec.MIN_PREAMP_DB, 0.0f)
        assertEquals(6.0f, EqualizerSpec.MAX_PREAMP_DB, 0.0f)
        assertEquals(List(12) { 0.0f }, EqualizerSpec.FLAT_BANDS_DB)
        assertEquals("auralis_audio_processing", AudioProcessingSharedPreferencesStore.PREFS_NAME)
    }

    @Test
    fun presets_matchExactNamesCurvesAndSuggestedPreampValues() {
        assertEquals(AuralisEqualizerSpec.presets, EqualizerPresets.ALL_NAMES)
        assertEquals(7, EqualizerPresets.ALL.size)

        val expected = mapOf(
            "Flat" to (0.0f to listOf(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f)),
            "Acoustic" to (-2.0f to listOf(2.0f, 2.0f, 1.5f, 0.5f, 0.0f, 0.5f, 1.5f, 2.0f, 2.0f, 1.5f, 1.5f, 1.0f)),
            "Bass Boost" to (-5.0f to listOf(5.5f, 5.0f, 4.0f, 2.0f, 0.0f, -0.5f, -0.5f, 0.0f, 0.5f, 1.0f, 1.0f, 0.5f)),
            "Vocal" to (-3.5f to listOf(-3.0f, -2.5f, -1.5f, -0.5f, 1.5f, 3.5f, 4.0f, 3.0f, 1.5f, 0.5f, 0.0f, -0.5f)),
            "Electronic" to (-4.0f to listOf(4.5f, 4.0f, 2.5f, 0.0f, -1.5f, -1.0f, 0.5f, 2.0f, 2.5f, 3.0f, 3.5f, 2.5f)),
            "Late Night" to (-2.0f to listOf(2.5f, 2.0f, 1.5f, 1.0f, 0.5f, 0.0f, -0.5f, -1.5f, -2.5f, -3.0f, -3.5f, -4.0f)),
            "Studio" to (-1.5f to listOf(0.5f, 0.5f, 0.0f, -0.5f, -0.5f, 0.0f, 0.5f, 1.0f, 1.0f, 1.0f, 1.5f, 1.0f))
        )

        for (preset in EqualizerPresets.ALL) {
            val (expectedPreamp, expectedBands) = expected.getValue(preset.name)
            assertEquals(12, preset.bandsDb.size)
            assertEquals(expectedPreamp, preset.preampDb, 0.0f)
            assertEquals(expectedBands, preset.bandsDb)
        }
    }

    @Test
    fun defaultState_isSafeNeutralBypassedWithLimiterEnabled() {
        val defaults = AudioProcessingState.DEFAULT
        assertFalse(defaults.eqEnabled)
        assertTrue(defaults.limiterEnabled)
        assertEquals("Flat", defaults.activePresetName)
        assertEquals(0.0f, defaults.preampDb, 0.0f)
        assertEquals(List(12) { 0.0f }, defaults.bandsDb)
        assertNull(defaults.savedCustomSettings)
        assertFalse(defaults.hasSavedCustom)
        assertFalse(defaults.isCustom)
        assertEquals(0L, defaults.updatedAtEpochMs)
        assertEquals("EQ bypassed · Limiter on", defaults.statusLabel)
    }

    @Test
    fun normalization_clampsRangesNormalizesNonFiniteValuesAndEnforcesTwelveBands() {
        assertEquals(-12.0f, EqualizerSpec.normalizeBandGain(-99.0f), 0.0f)
        assertEquals(12.0f, EqualizerSpec.normalizeBandGain(42.0f), 0.0f)
        assertEquals(0.0f, EqualizerSpec.normalizeBandGain(Float.NaN), 0.0f)
        assertEquals(0.0f, EqualizerSpec.normalizeBandGain(Float.POSITIVE_INFINITY), 0.0f)
        assertEquals(0.0f, EqualizerSpec.normalizeBandGain(Float.NEGATIVE_INFINITY), 0.0f)
        assertEquals(0.0f, EqualizerSpec.normalizeBandGain(-0.0f), 0.0f)
        assertEquals(0, EqualizerSpec.normalizeBandGain(-0.0f).toRawBits())

        assertEquals(-12.0f, EqualizerSpec.normalizePreampDb(-20.0f), 0.0f)
        assertEquals(6.0f, EqualizerSpec.normalizePreampDb(12.0f), 0.0f)
        assertEquals(0.0f, EqualizerSpec.normalizePreampDb(Float.NaN), 0.0f)
        assertEquals(0.0f, EqualizerSpec.normalizePreampDb(Float.POSITIVE_INFINITY), 0.0f)
        assertEquals(0.0f, EqualizerSpec.normalizePreampDb(Float.NEGATIVE_INFINITY), 0.0f)

        assertNull(EqualizerSpec.validateBandGainOrNull(Float.NaN))
        assertNull(EqualizerSpec.validateBandGainOrNull(Float.POSITIVE_INFINITY))
        assertNull(EqualizerSpec.validateBandGainOrNull(Float.NEGATIVE_INFINITY))
        assertEquals(12.0f, EqualizerSpec.validateBandGainOrNull(18.0f))

        assertNull(EqualizerSpec.validatePreampOrNull(Float.NaN))
        assertNull(EqualizerSpec.validatePreampOrNull(Float.POSITIVE_INFINITY))
        assertEquals(6.0f, EqualizerSpec.validatePreampOrNull(9.0f))

        val unnormalized = AudioProcessingState(
            activePresetName = "NonExistentPreset",
            preampDb = Float.NaN,
            bandsDb = listOf(-20.0f, Float.NaN, Float.POSITIVE_INFINITY, 15.0f),
            savedCustomSettings = CustomEqualizerSettings(
                preampDb = 11.0f,
                bandsDb = List(20) { if (it == 0) -18.0f else 3.0f }
            ),
            updatedAtEpochMs = -500L
        )
        val normalized = AudioProcessingOperations.normalize(unnormalized)
        assertNull(normalized.activePresetName)
        assertEquals(0.0f, normalized.preampDb, 0.0f)
        assertEquals(12, normalized.bandsDb.size)
        assertEquals(
            listOf(-12.0f, 0.0f, 0.0f, 12.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f),
            normalized.bandsDb
        )
        assertNotNull(normalized.savedCustomSettings)
        assertEquals(6.0f, normalized.savedCustomSettings!!.preampDb, 0.0f)
        assertEquals(12, normalized.savedCustomSettings!!.bandsDb.size)
        assertEquals(-12.0f, normalized.savedCustomSettings!!.bandsDb[0], 0.0f)
        assertEquals(0L, normalized.updatedAtEpochMs)
    }

    @Test
    fun applyPreset_appliesEveryNamedPresetAndIgnoresUnknownNames() {
        var state = AudioProcessingState.DEFAULT
        for (preset in EqualizerPresets.ALL) {
            state = AudioProcessingOperations.applyPreset(state, preset.name, nowEpochMs = 100L)
            assertEquals(preset.name, state.activePresetName)
            assertEquals(preset.preampDb, state.preampDb, 0.0f)
            assertEquals(preset.bandsDb, state.bandsDb)
            assertEquals(12, state.bandsDb.size)
        }

        val unchanged = AudioProcessingOperations.applyPreset(state, "Unknown Preset", nowEpochMs = 200L)
        assertEquals(state, unchanged)
    }

    @Test
    fun customSettings_areMarkedOnEditPreservedAcrossPresetsRestoredAndKeptOnReset() {
        var state = AudioProcessingOperations.applyPreset(
            AudioProcessingState.DEFAULT,
            EqualizerPresets.ACOUSTIC_NAME,
            nowEpochMs = 10L
        )
        assertFalse(state.hasSavedCustom)

        // No-op restore before any custom edits
        assertEquals(state, AudioProcessingOperations.restoreCustom(state, nowEpochMs = 20L))

        // No-op edit with same value keeps preset intact
        val unchangedBand = AudioProcessingOperations.setBandGain(state, 0, 2.0f, nowEpochMs = 25L)
        assertEquals(EqualizerPresets.ACOUSTIC_NAME, unchangedBand.activePresetName)
        assertFalse(unchangedBand.hasSavedCustom)

        // Edit band -> becomes Custom and captures saved custom curve
        state = AudioProcessingOperations.setBandGain(state, 0, 4.5f, nowEpochMs = 30L)
        state = AudioProcessingOperations.setPreampDb(state, -3.0f, nowEpochMs = 40L)
        val expectedCustomBands = EqualizerPresets.ACOUSTIC.bandsDb.toMutableList().apply {
            this[0] = 4.5f
        }.toList()

        assertNull(state.activePresetName)
        assertTrue(state.isCustom)
        assertTrue(state.hasSavedCustom)
        assertEquals(-3.0f, state.preampDb, 0.0f)
        assertEquals(expectedCustomBands, state.bandsDb)
        assertEquals(
            CustomEqualizerSettings(preampDb = -3.0f, bandsDb = expectedCustomBands),
            state.savedCustomSettings
        )

        // Switching to a named preset must preserve saved custom settings
        val onVocal = AudioProcessingOperations.applyPreset(state, EqualizerPresets.VOCAL_NAME, nowEpochMs = 50L)
        assertEquals(EqualizerPresets.VOCAL_NAME, onVocal.activePresetName)
        assertEquals(EqualizerPresets.VOCAL.bandsDb, onVocal.bandsDb)
        assertEquals(EqualizerPresets.VOCAL.preampDb, onVocal.preampDb, 0.0f)
        assertEquals(
            CustomEqualizerSettings(preampDb = -3.0f, bandsDb = expectedCustomBands),
            onVocal.savedCustomSettings
        )

        // Switching again between named presets must not overwrite saved custom settings
        val onStudio = AudioProcessingOperations.applyPreset(onVocal, EqualizerPresets.STUDIO_NAME, nowEpochMs = 60L)
        assertEquals(
            CustomEqualizerSettings(preampDb = -3.0f, bandsDb = expectedCustomBands),
            onStudio.savedCustomSettings
        )

        // Restore Custom recovers exact curve and preamp
        val restored = AudioProcessingOperations.restoreCustom(onStudio, nowEpochMs = 70L)
        assertNull(restored.activePresetName)
        assertEquals(-3.0f, restored.preampDb, 0.0f)
        assertEquals(expectedCustomBands, restored.bandsDb)

        // Reset to Flat zeroes active curve & preamp while keeping custom curve recoverable
        val reset = AudioProcessingOperations.resetToFlat(restored, nowEpochMs = 80L)
        assertEquals(EqualizerPresets.FLAT_NAME, reset.activePresetName)
        assertEquals(0.0f, reset.preampDb, 0.0f)
        assertEquals(List(12) { 0.0f }, reset.bandsDb)
        assertEquals(
            CustomEqualizerSettings(preampDb = -3.0f, bandsDb = expectedCustomBands),
            reset.savedCustomSettings
        )

        val restoredAfterReset = AudioProcessingOperations.restoreCustom(reset, nowEpochMs = 90L)
        assertNull(restoredAfterReset.activePresetName)
        assertEquals(-3.0f, restoredAfterReset.preampDb, 0.0f)
        assertEquals(expectedCustomBands, restoredAfterReset.bandsDb)
    }

    @Test
    fun setBandGain_ignoresInvalidBandIndicesAndIsDeterministic() {
        val base = AudioProcessingOperations.applyPreset(
            AudioProcessingState.DEFAULT,
            EqualizerPresets.ELECTRONIC_NAME,
            nowEpochMs = 100L
        )
        assertEquals(base, AudioProcessingOperations.setBandGain(base, -1, 5.0f, nowEpochMs = 101L))
        assertEquals(base, AudioProcessingOperations.setBandGain(base, 12, 5.0f, nowEpochMs = 102L))

        val firstRun = AudioProcessingOperations.setBandGain(base, 5, 3.5f, nowEpochMs = 200L)
        val secondRun = AudioProcessingOperations.setBandGain(base, 5, 3.5f, nowEpochMs = 200L)
        assertEquals(firstRun, secondRun)
    }

    @Test
    fun bypassAndLimiterPreferences_remainIndependentAndPreserveAllSettings() {
        val custom = AudioProcessingOperations.setBandGain(
            AudioProcessingOperations.setPreampDb(
                AudioProcessingState.DEFAULT,
                -2.5f,
                nowEpochMs = 10L
            ),
            2,
            4.0f,
            nowEpochMs = 20L
        )
        val enabled = AudioProcessingOperations.setEqEnabled(custom, true, nowEpochMs = 30L)
        assertTrue(enabled.eqEnabled)
        assertTrue(enabled.limiterEnabled)
        assertEquals("Active (Custom)", enabled.statusLabel)

        // Bypassing EQ preserves curve, preamp, preset state, saved custom, and limiter preference
        val bypassed = AudioProcessingOperations.setEqEnabled(enabled, false, nowEpochMs = 40L)
        assertFalse(bypassed.eqEnabled)
        assertTrue(bypassed.limiterEnabled)
        assertNull(bypassed.activePresetName)
        assertEquals(-2.5f, bypassed.preampDb, 0.0f)
        assertEquals(enabled.bandsDb, bypassed.bandsDb)
        assertEquals(enabled.savedCustomSettings, bypassed.savedCustomSettings)
        assertEquals("EQ bypassed · Limiter on", bypassed.statusLabel)

        // Toggling limiter off leaves EQ bypass and all EQ settings untouched
        val limiterOff = AudioProcessingOperations.setLimiterEnabled(bypassed, false, nowEpochMs = 50L)
        assertFalse(limiterOff.eqEnabled)
        assertFalse(limiterOff.limiterEnabled)
        assertEquals(bypassed.bandsDb, limiterOff.bandsDb)
        assertEquals(bypassed.preampDb, limiterOff.preampDb, 0.0f)
        assertEquals(bypassed.savedCustomSettings, limiterOff.savedCustomSettings)
        assertEquals("Inactive", limiterOff.statusLabel)

        // Enabling EQ while limiter is off keeps limiter off
        val eqOnLimiterOff = AudioProcessingOperations.setEqEnabled(limiterOff, true, nowEpochMs = 60L)
        assertTrue(eqOnLimiterOff.eqEnabled)
        assertFalse(eqOnLimiterOff.limiterEnabled)
        assertEquals("Active (Custom, limiter off)", eqOnLimiterOff.statusLabel)
    }

    @Test
    fun codec_roundTripsAllFieldsIncludingNullPresetAndNullOrPresentCustomState() {
        val withNullCustom = AudioProcessingState(
            eqEnabled = true,
            limiterEnabled = true,
            activePresetName = EqualizerPresets.BASS_BOOST_NAME,
            preampDb = -5.0f,
            bandsDb = EqualizerPresets.BASS_BOOST.bandsDb,
            savedCustomSettings = null,
            updatedAtEpochMs = 1_700_000_000_000L
        )
        assertEquals(withNullCustom, AudioProcessingCodec.decode(AudioProcessingCodec.encode(withNullCustom)))

        val withCustomAndNullPreset = AudioProcessingState(
            eqEnabled = true,
            limiterEnabled = false,
            activePresetName = null,
            preampDb = -3.25f,
            bandsDb = listOf(1.5f, -2.0f, 3.5f, 0.0f, -0.5f, 2.25f, 4.0f, -1.5f, 0.5f, 1.0f, -3.0f, 6.5f),
            savedCustomSettings = CustomEqualizerSettings(
                preampDb = -1.75f,
                bandsDb = listOf(-1.0f, 0.0f, 1.0f, 2.0f, 3.0f, 4.0f, -4.0f, -3.0f, -2.0f, -1.0f, 0.5f, 1.5f)
            ),
            updatedAtEpochMs = 1_700_000_123_456L
        )
        assertEquals(
            withCustomAndNullPreset,
            AudioProcessingCodec.decode(AudioProcessingCodec.encode(withCustomAndNullPreset))
        )
    }

    @Test
    fun codec_rejectsCorruptTruncatedUnknownVersionWrongBandCountAndNonFiniteValues() {
        assertNull(AudioProcessingCodec.decode(null))
        assertNull(AudioProcessingCodec.decode(""))
        assertNull(AudioProcessingCodec.decode("garbage"))

        val valid = AudioProcessingCodec.encode(AudioProcessingState.DEFAULT)
        // Truncated payload
        assertNull(AudioProcessingCodec.decode(valid.dropLast(5)))
        // Trailing garbage
        assertNull(AudioProcessingCodec.decode(valid + "S1:x;"))

        // Unknown schema version ("2")
        val unknownVersion = valid.replaceFirst("S1:1;", "S1:2;")
        assertNull(AudioProcessingCodec.decode(unknownVersion))

        // Incorrect band count (10 instead of 12)
        val wrongBandCountPayload = buildString {
            appendField("1")
            appendField("false")
            appendField("true")
            appendField("Flat")
            appendField("0.0")
            appendField("10")
            repeat(10) { appendField("0.0") }
            append("N;")
            appendField("0")
        }
        assertNull(AudioProcessingCodec.decode(wrongBandCountPayload))

        // Incorrect saved custom band count (11 instead of 12)
        val wrongCustomBandCountPayload = buildString {
            appendField("1")
            appendField("true")
            appendField("true")
            append("N;")
            appendField("0.0")
            appendField("12")
            repeat(12) { appendField("0.0") }
            appendField("1")
            appendField("0.0")
            appendField("11")
            repeat(11) { appendField("0.0") }
            appendField("0")
        }
        assertNull(AudioProcessingCodec.decode(wrongCustomBandCountPayload))

        // Invalid numeric values: NaN, Infinity, non-numeric
        assertNull(AudioProcessingCodec.decode(valid.replaceFirst("S3:0.0;", "S3:NaN;")))
        assertNull(AudioProcessingCodec.decode(valid.replaceFirst("S3:0.0;", "S8:Infinity;")))
        assertNull(AudioProcessingCodec.decode(valid.replaceFirst("S3:0.0;", "S9:-Infinity;")))
        assertNull(AudioProcessingCodec.decode(valid.replaceFirst("S3:0.0;", "S3:abc;")))

        // Unknown custom marker
        val badCustomMarker = valid.replaceFirst("N;", "S1:9;")
        assertNull(AudioProcessingCodec.decode(badCustomMarker))
    }

    @Test
    fun store_recoversFromCorruptDataAndAvoidsUnnecessaryWrites() {
        val backing = CountingKeyValueStore()
        val store = AudioProcessingStore(backing)

        assertNull(store.loadOrNull())
        assertEquals(AudioProcessingState.DEFAULT, store.load())

        val configured = AudioProcessingOperations.setEqEnabled(
            AudioProcessingOperations.applyPreset(
                AudioProcessingState.DEFAULT,
                EqualizerPresets.LATE_NIGHT_NAME,
                nowEpochMs = 500L
            ),
            enabled = true,
            nowEpochMs = 505L
        )
        assertTrue(store.save(configured))
        assertEquals(1, backing.putCount)

        // Saving identical payload skips redundant disk write
        assertFalse(store.save(configured))
        assertEquals(1, backing.putCount)

        assertEquals(configured, store.load())

        // Corrupt persisted string recovers safely to DEFAULT without throwing
        backing.putString(AudioProcessingStore.KEY_AUDIO_PROCESSING_STATE, "corrupt-payload")
        assertNull(store.loadOrNull())
        assertEquals(AudioProcessingState.DEFAULT, store.load())

        // Clear removes persisted state
        store.clear()
        assertEquals(1, backing.removeCount)
        assertNull(store.loadOrNull())
    }

    private fun StringBuilder.appendField(value: String) {
        append('S')
        append(value.length)
        append(':')
        append(value)
        append(';')
    }
}
