package com.auralis.music

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import com.auralis.music.playback.CommandTraceStage
import com.auralis.music.playback.PlaybackBuildInfo
import com.auralis.music.playback.PlaybackCommandTraceEvent
import com.auralis.music.playback.PlaybackControlFeedback
import com.auralis.music.playback.PlaybackDiagnosticsSnapshot
import com.auralis.music.playback.PlaybackStatus
import com.auralis.music.playback.PlaybackTrackSummary
import com.auralis.music.playback.PlaybackUiState
import com.auralis.music.playback.RepeatModeOption
import com.auralis.music.ui.screens.PlayerScreen
import com.auralis.music.ui.screens.PlayerTestTags
import com.auralis.music.ui.theme.AuralisTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PlayerScreenInteractionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val sampleQueue = listOf(
        PlaybackTrackSummary(
            id = "1",
            title = "First Track",
            artist = "Artist One",
            album = "Album One",
            artworkUri = null,
            durationMs = 120_000L
        ),
        PlaybackTrackSummary(
            id = "2",
            title = "Second Track",
            artist = "Artist Two",
            album = "Album Two",
            artworkUri = null,
            durationMs = 180_000L
        ),
        PlaybackTrackSummary(
            id = "3",
            title = "Third Track",
            artist = "Artist Three",
            album = "Album Three",
            artworkUri = null,
            durationMs = 240_000L
        )
    )

    @Test
    fun populatedQueue_allTransportControlsAndSeekBarInvokeCallbacks() {
        var playPauseCount = 0
        var previousCount = 0
        var nextCount = 0
        var shuffleCount = 0
        var repeatCount = 0
        val seeks = mutableListOf<Long>()

        composeTestRule.setContent {
            AuralisTheme {
                PlayerScreen(
                    playbackState = PlaybackUiState(
                        isConnected = true,
                        queue = sampleQueue,
                        currentIndex = 1,
                        isPlaying = false,
                        playWhenReady = false,
                        status = PlaybackStatus.Ready,
                        positionMs = 30_000L,
                        durationMs = 180_000L
                    ),
                    onTogglePlayPause = { playPauseCount++ },
                    onSkipPrevious = { previousCount++ },
                    onSkipNext = { nextCount++ },
                    onSeekTo = { seeks.add(it) },
                    onToggleShuffle = { shuffleCount++ },
                    onCycleRepeat = { repeatCount++ },
                    onSelectQueueIndex = {},
                    onDismissError = {},
                    onOpenLibrary = {}
                )
            }
        }

        composeTestRule.onNodeWithTag(PlayerTestTags.ShuffleButton).assertIsEnabled().performClick()
        composeTestRule.onNodeWithTag(PlayerTestTags.PreviousButton).assertIsEnabled().performClick()
        composeTestRule.onNodeWithTag(PlayerTestTags.PlayPauseButton).assertIsEnabled().performClick()
        composeTestRule.onNodeWithTag(PlayerTestTags.NextButton).assertIsEnabled().performClick()
        composeTestRule.onNodeWithTag(PlayerTestTags.RepeatButton).assertIsEnabled().performClick()

        assertEquals(1, shuffleCount)
        assertEquals(1, previousCount)
        assertEquals(1, playPauseCount)
        assertEquals(1, nextCount)
        assertEquals(1, repeatCount)

        // Tap near the midpoint of the seek bar.
        composeTestRule.onNodeWithTag(PlayerTestTags.SeekBar).performTouchInput {
            click(Offset(x = width * 0.5f, y = height / 2f))
        }
        assertTrue("Expected tap seek callback", seeks.isNotEmpty())
        val tapSeek = seeks.last()
        assertTrue("Tap seek $tapSeek should be near 90_000ms", tapSeek in 75_000L..105_000L)

        // Horizontal drag across the seek bar toward ~80%.
        composeTestRule.onNodeWithTag(PlayerTestTags.SeekBar).performTouchInput {
            swipe(
                start = Offset(x = width * 0.2f, y = height / 2f),
                end = Offset(x = width * 0.8f, y = height / 2f),
                durationMillis = 250L
            )
        }
        assertTrue("Expected drag seek callback", seeks.size >= 2)
        val dragSeek = seeks.last()
        assertTrue("Drag seek $dragSeek should be in upper range", dragSeek in 115_000L..180_000L)
    }

    @Test
    fun emptyQueue_disablesControlsShowsFeedbackAndOpensLibrary() {
        var playPauseCount = 0
        var openLibraryCount = 0

        composeTestRule.setContent {
            AuralisTheme {
                PlayerScreen(
                    playbackState = PlaybackUiState(isConnected = true),
                    onTogglePlayPause = { playPauseCount++ },
                    onSkipPrevious = {},
                    onSkipNext = {},
                    onSeekTo = {},
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    onSelectQueueIndex = {},
                    onDismissError = {},
                    onOpenLibrary = { openLibraryCount++ }
                )
            }
        }

        composeTestRule.onNodeWithTag(PlayerTestTags.ShuffleButton).assertIsNotEnabled()
        composeTestRule.onNodeWithTag(PlayerTestTags.PreviousButton).assertIsNotEnabled()
        composeTestRule.onNodeWithTag(PlayerTestTags.PlayPauseButton).assertIsNotEnabled()
        composeTestRule.onNodeWithTag(PlayerTestTags.NextButton).assertIsNotEnabled()
        composeTestRule.onNodeWithTag(PlayerTestTags.RepeatButton).assertIsNotEnabled()
        composeTestRule.onNodeWithTag(PlayerTestTags.SeekBar).assertIsNotEnabled()

        composeTestRule.onNodeWithText("Load a track from Library to enable playback controls")
            .assertIsDisplayed()

        composeTestRule.onNodeWithTag(PlayerTestTags.PlayPauseButton).performClick()
        assertEquals(0, playPauseCount)

        composeTestRule.onNodeWithTag(PlayerTestTags.EmptyQueueCta).performClick()
        assertEquals(1, openLibraryCount)
    }

    @Test
    fun disconnectedController_showsBannerTriggersReconnectAndKeepsControlsTappable() {
        var reconnectCount = 0
        var playPauseCount = 0

        composeTestRule.setContent {
            AuralisTheme {
                PlayerScreen(
                    playbackState = PlaybackUiState(
                        isConnected = false,
                        isConnecting = false,
                        queue = sampleQueue,
                        currentIndex = 1,
                        isPlaying = false,
                        playWhenReady = false,
                        status = PlaybackStatus.Idle,
                        durationMs = 180_000L
                    ),
                    onTogglePlayPause = { playPauseCount++ },
                    onSkipPrevious = {},
                    onSkipNext = {},
                    onSeekTo = {},
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    onSelectQueueIndex = {},
                    onDismissError = {},
                    onOpenLibrary = {},
                    onReconnect = { reconnectCount++ }
                )
            }
        }

        composeTestRule.onNodeWithTag(PlayerTestTags.StatusBanner).assertIsDisplayed()
        composeTestRule.onNodeWithText("Playback service disconnected").assertIsDisplayed()
        composeTestRule.onNodeWithTag(PlayerTestTags.ReconnectButton).assertIsDisplayed().performClick()
        assertEquals(1, reconnectCount)

        // Controls remain tappable so the client can queue the command and reconnect.
        composeTestRule.onNodeWithTag(PlayerTestTags.PlayPauseButton).assertIsEnabled().performClick()
        assertEquals(1, playPauseCount)
    }

    @Test
    fun bufferingWithPlayWhenReady_showsBufferingAndPauseControlRemainsTappable() {
        var playPauseCount = 0

        composeTestRule.setContent {
            AuralisTheme {
                PlayerScreen(
                    playbackState = PlaybackUiState(
                        isConnected = true,
                        queue = sampleQueue,
                        currentIndex = 0,
                        isPlaying = false,
                        playWhenReady = true,
                        status = PlaybackStatus.Buffering,
                        durationMs = 120_000L
                    ),
                    onTogglePlayPause = { playPauseCount++ },
                    onSkipPrevious = {},
                    onSkipNext = {},
                    onSeekTo = {},
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    onSelectQueueIndex = {},
                    onDismissError = {},
                    onOpenLibrary = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Buffering…").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Pause").assertIsDisplayed()
        composeTestRule.onNodeWithTag(PlayerTestTags.PlayPauseButton).assertIsEnabled().performClick()
        assertEquals(1, playPauseCount)
    }

    @Test
    fun shuffleEnabled_enablesPreviousAtStartAndNextAtEnd() {
        var previousCount = 0
        var nextCount = 0

        composeTestRule.setContent {
            AuralisTheme {
                PlayerScreen(
                    playbackState = PlaybackUiState(
                        isConnected = true,
                        queue = sampleQueue,
                        currentIndex = 0,
                        positionMs = 0L,
                        durationMs = 120_000L,
                        shuffleEnabled = true,
                        repeatMode = RepeatModeOption.Off
                    ),
                    onTogglePlayPause = {},
                    onSkipPrevious = { previousCount++ },
                    onSkipNext = { nextCount++ },
                    onSeekTo = {},
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    onSelectQueueIndex = {},
                    onDismissError = {},
                    onOpenLibrary = {}
                )
            }
        }

        composeTestRule.onNodeWithTag(PlayerTestTags.PreviousButton).assertIsEnabled().performClick()
        composeTestRule.onNodeWithTag(PlayerTestTags.NextButton).assertIsEnabled().performClick()
        assertEquals(1, previousCount)
        assertEquals(1, nextCount)
    }

    @Test
    fun missingDuration_disablesSeekBarAndShowsInlineHint() {
        val seeks = mutableListOf<Long>()

        composeTestRule.setContent {
            AuralisTheme {
                PlayerScreen(
                    playbackState = PlaybackUiState(
                        isConnected = true,
                        queue = sampleQueue,
                        currentIndex = 0,
                        durationMs = 0L,
                        status = PlaybackStatus.Ready
                    ),
                    onTogglePlayPause = {},
                    onSkipPrevious = {},
                    onSkipNext = {},
                    onSeekTo = { seeks.add(it) },
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    onSelectQueueIndex = {},
                    onDismissError = {},
                    onOpenLibrary = {}
                )
            }
        }

        composeTestRule.onNodeWithTag(PlayerTestTags.SeekBar).assertIsNotEnabled()
        composeTestRule.onNodeWithText("Track duration unavailable — seeking disabled").assertIsDisplayed()
        composeTestRule.onNodeWithTag(PlayerTestTags.SeekBar).performTouchInput {
            click(Offset(x = width * 0.5f, y = height / 2f))
        }
        assertTrue(seeks.isEmpty())
    }

    @Test
    fun allSevenControls_emitUiTapTraceAndShowImmediateFeedback() {
        val tracedControls = mutableListOf<String>()

        composeTestRule.setContent {
            AuralisTheme {
                PlayerScreen(
                    playbackState = PlaybackUiState(
                        isConnected = true,
                        queue = sampleQueue,
                        currentIndex = 1,
                        isPlaying = false,
                        playWhenReady = false,
                        status = PlaybackStatus.Ready,
                        positionMs = 15_000L,
                        durationMs = 180_000L
                    ),
                    onTogglePlayPause = {},
                    onSkipPrevious = {},
                    onSkipNext = {},
                    onSeekTo = {},
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    onSelectQueueIndex = {},
                    onDismissError = {},
                    onOpenLibrary = {},
                    onTraceUiTap = { control, _ -> tracedControls.add(control) }
                )
            }
        }

        composeTestRule.onNodeWithTag(PlayerTestTags.ShuffleButton).performClick()
        composeTestRule.onNodeWithTag(PlayerTestTags.ControlFeedbackBanner).assertIsDisplayed()
        composeTestRule.onNodeWithText("Tap received: Shuffle", substring = true).assertIsDisplayed()

        composeTestRule.onNodeWithTag(PlayerTestTags.PreviousButton).performClick()
        composeTestRule.onNodeWithTag(PlayerTestTags.PlayPauseButton).performClick()
        composeTestRule.onNodeWithTag(PlayerTestTags.NextButton).performClick()
        composeTestRule.onNodeWithTag(PlayerTestTags.RepeatButton).performClick()
        composeTestRule.onNodeWithTag(PlayerTestTags.SeekBar).performTouchInput {
            click(Offset(x = width * 0.5f, y = height / 2f))
        }
        composeTestRule.onNodeWithText("Third Track").performScrollTo().performClick()

        assertEquals(
            listOf("Shuffle", "Previous", "Play/Pause", "Next", "Repeat", "Seek bar", "Queue item"),
            tracedControls
        )
    }

    @Test
    fun diagnosticsPanel_displaysBuildInfoCommandsFeedbackTraceAndClearsTrace() {
        var clearCount = 0
        val buildInfo = PlaybackBuildInfo(
            versionName = "1.0.0-diag",
            versionCode = 9,
            buildTimestamp = "2026-12-21T10:00:00Z",
            buildId = "stage3-cmd-trace-v1",
            stage1Marker = "stage1-player-controls-v1"
        )
        val diagnostics = PlaybackDiagnosticsSnapshot(
            serviceConnected = true,
            playbackState = "STATE_READY",
            playWhenReady = true,
            isPlaying = true,
            buildInfo = buildInfo,
            queueSize = 263,
            availableCommandsSummary = "PLAY_PAUSE=true, PREV=false, NEXT=true",
            latestControlFeedback = PlaybackControlFeedback(
                sequence = 2L,
                control = "Previous",
                message = "Unavailable: COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM",
                isWarningOrError = true,
                timestampEpochMs = 1_000L
            ),
            commandTraceEvents = listOf(
                PlaybackCommandTraceEvent(
                    sequence = 1L,
                    timestampEpochMs = 1_000L,
                    control = "Previous",
                    stage = CommandTraceStage.COMMAND_REJECTED,
                    detail = "COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM unavailable",
                    isError = true
                )
            )
        )

        composeTestRule.setContent {
            AuralisTheme {
                PlayerScreen(
                    playbackState = PlaybackUiState(
                        isConnected = true,
                        queue = sampleQueue,
                        currentIndex = 1,
                        isPlaying = true,
                        playWhenReady = true,
                        status = PlaybackStatus.Ready,
                        durationMs = 180_000L
                    ),
                    onTogglePlayPause = {},
                    onSkipPrevious = {},
                    onSkipNext = {},
                    onSeekTo = {},
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    onSelectQueueIndex = {},
                    onDismissError = {},
                    onOpenLibrary = {},
                    diagnostics = diagnostics,
                    buildInfo = buildInfo,
                    onClearCommandTrace = { clearCount++ }
                )
            }
        }

        // Warning feedback banner is visible even before expanding diagnostics.
        composeTestRule.onNodeWithTag(PlayerTestTags.ControlFeedbackBanner).assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Previous: Unavailable: COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM"
        ).assertIsDisplayed()

        // Expand Playback Diagnostics panel.
        composeTestRule.onNodeWithTag(PlayerTestTags.DiagnosticsToggle)
            .performScrollTo()
            .performClick()

        composeTestRule.onNodeWithTag(PlayerTestTags.BuildInfoSection).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("1.0.0-diag").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("stage3-cmd-trace-v1").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("stage1-player-controls-v1").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("263").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("PLAY_PAUSE=true, PREV=false, NEXT=true")
            .performScrollTo()
            .assertIsDisplayed()

        composeTestRule.onNodeWithTag(PlayerTestTags.CommandTraceSection).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("4:REJECTED", substring = true).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag(PlayerTestTags.CommandTraceClearButton).performScrollTo().performClick()
        assertEquals(1, clearCount)
    }
}
