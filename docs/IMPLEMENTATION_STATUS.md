# AURALIS implementation status

This document tracks code-level scope separately from build and device verification.

## Stage 1 — Stable foundation

- MediaStore local music scanning and permission handling.
- Media3 playback service and background media session.
- Recent history, playlists and saved preferences.
- Unit tests for recent-history, playlist/group queues and safe upcoming-queue removal logic.

**Verification:** Stage 1 was built and its unit tests passed before it was merged to `main`. That result does not validate later feature-branch changes.

## Stage 2 — Complete interface and library

- Six main tabs: Home, Library, Player, Equalizer, Audio Lab and Settings.
- Primary playback toggles, lyrics-seek rows, library play rows, grouped collection play rows and tab navigation expose button semantics and spoken action labels; small-screen interaction and device verification remain outstanding.
- Library views for Songs, Albums, Artists, Folders and Genres.
- Selecting an album, artist, folder or genre queues that group.
- Player queue overview with direct track selection, safe removal of upcoming items and expandable full-queue view, alongside transport controls and playback progress.
- Playlist creation, track assignment/removal, playlist renaming and confirmed deletion (audio files are never deleted).

## Stage 3 — Advanced audio and playback

- 12-band parametric PCM EQ with frequency, gain, Q, filter-type and individual band bypass controls; compressor and Android bass/reverb/virtualizer effects.
- EQ presets: Flat, Bass, Vocal, Bright and Warm; each of the 12 bands can be independently enabled or bypassed.
- Playback-speed controls from 0.75× to 2×, saved in preferences.
- Audio Lab includes a 24-bar live visualizer fed by PCM samples inside the playback audio processor; low-rate package-scoped updates reach the UI without requesting microphone permission. PCM processing now calculates complete frame boundaries and preserves any incomplete trailing bytes instead of reading beyond the buffer.
- Float PCM input and post-DSP samples are checked for NaN/Infinity; non-finite values are silenced so malformed samples cannot contaminate filter state or reach the audio sink. EQ gain, Q, compressor and frequency parameters also replace non-finite values with safe defaults before filter coefficients are rebuilt; pure helper tests cover NaN, infinities, and finite clamping. A pure helper test covers all non-finite cases and a normal finite sample.
- Actual DSP output remains dependent on the device audio path and must be tested on hardware. True crossfade is not implemented.

## Stage 4 — Music management

- Custom playlists, recent history and persistent Favorites filter; the Library tab exposes Recently played (ordered by recency) and Most played (ranked by persisted playback-start counts) smart collections, and both collections queue tracks in their displayed order. Recent history is updated by the playback service on media-item transitions as well as by in-app track selection, so playback initiated by compatible media browsers is reflected too; helpers remove blank, duplicate and unavailable IDs before presenting saved recent items. Most-played ranking is shared with the media-browser collection, uses deterministic tie-breaking, and refreshes while the app is playing; pure ranking and recent-history edge-case tests have been added.
- Per-track lyrics editor; user-supplied LRC-style timestamps are highlighted during playback and can be tapped to seek; malformed timestamps with seconds outside 00–59 are ignored, and plain-text lyrics remain supported.
- Per-track title/artist/album overrides for AURALIS display metadata, plus an explicit user-selected export workflow that writes ID3v2.3 title/artist/album frames into a new MP3 copy. The source file is never overwritten; embedded tag export is currently MP3-only. Existing ID3 headers are validated before replacement; unsupported versions/revisions, reserved flags, v2.4 footer tags (not safely handled by this writer), oversized tags, malformed synchsafe size headers, truncated headers/tag payloads and metadata fields over 16,384 characters are rejected before destination writes. Unit tests cover malformed existing tags and the metadata-size guard.
- Per-track custom artwork picker with persisted document URI access; MP3 tag export embeds selected JPEG/PNG cover art as an ID3v2.3 APIC front-cover frame (16 MB limit), validating image signatures and MIME type before writing any destination bytes. Bounded artwork reads handle zero-progress stream reads safely and have pure regression coverage for progress and size-limit enforcement. MP3 export header inspection uses the same zero-progress fallback, preventing a custom source stream from stalling while the existing ID3 header is read; a regression test verifies the exported audio payload remains intact. The audio-payload copy loop also handles zero-progress bulk reads by falling back to a single-byte read, with a 20 KB regression fixture verifying byte-for-byte payload preservation. Regression coverage checks PNG/JPEG detection, audio-payload preservation and rejection without a partial output.
- Sleep timer owned by the playback service, with quick 15/30/45/60-minute choices plus a custom 5–180-minute duration slider, a persisted deadline, restoration of the remaining duration when the service restarts, cancellation of pending callbacks when cleared, and a UI reset notification. The timer cannot fire while Android has fully stopped the service process; this is not an exact-alarm guarantee. Restored deadlines are treated as expired when invalid/past and capped to the supported 180-minute maximum in both service scheduling and UI restoration, preventing corrupt far-future preferences from creating effectively unbounded timers; boundary tests are authored but not run.

## Stage 5 — Android integration and release readiness

- MediaLibraryService exposes a paged Songs/Albums/Artists/Genres/Folders/Playlists/Favorites/Recently played/Most played browse hierarchy, title/artist/album search, media-ID resolution and saved-queue playback resumption to compatible media browsers. Browser page sizes are clamped to 500 items to bound per-request allocations; pure tests cover negative, zero and oversized requests. Favorites and recent items are derived from the same saved IDs used by the in-app library; recent-ID preference parsing is bounded by character and item limits before splitting/lookup, including playback history updates; media-browser search notifications share the same normalized query validation as result retrieval; Favorites and playlist membership/name sets are filtered and capped before collection construction; media-browser playlist/folder IDs validate their prefixes and encoded payload lengths before Base64 decoding; generic browser IDs and incoming media-item batches are capped to avoid oversized requests; Most played is ranked by persisted track-start counts. Folder entries use MediaStore relative paths on Android 10+ and file paths on older supported versions. Folder-path sorting retains only the bounded earliest entries while iterating instead of materializing and sorting every distinct path; regression coverage checks deterministic ordering, case ties and the configured cap. Saved playlists expose their current track membership to compatible media browsers. Browser search, media-item resolution and playback-resumption callbacks now complete their futures with empty/error results on failures instead of leaving pending requests unresolved; search completion now always attempts a result-changed notification with a zero-result fallback if library lookup fails, and its callback future is completed even if the controller disconnects; all six library-executor submissions also fail their futures explicitly if service teardown has already shut the executor down, while already-accepted tasks are drained instead of being discarded. Persisted favorite, playlist-membership and playlist-name normalization also retains only bounded deterministic entries while iterating, rather than sorting/materializing a second collection proportional to oversized preference sets; regression tests cover large-set caps and stable case-insensitive playlist-name selection.
- Android Auto media-app descriptor and media-browser search metadata are declared in the manifest/resources.
- Media browsers receive the app's saved title, artist, album and artwork overrides.
- Saved HTTPS streams are also listed for compatible media browsers, including when local audio permission has not been granted; their stable negative media IDs use a 64-bit FNV-1a hash to reduce collisions between different stream URLs. The saved collection is capped at 200 entries and normalized on app load; the bounded selection retains only the lexicographically earliest entries while iterating, avoiding a full-size sorted intermediate collection; both app and media-browser readers reject oversized encoded entries, titles, and URLs before creating stream items.
- Media3 media-button receiver is registered for system and headset resumption requests.
- Shuffle, repeat and playback speed are restored during media-session resumption on ExoPlayer's application looper (the media-library query executor only resolves saved queue data). Saved resume queues filter unavailable IDs, preserve intentional repeated tracks and order, and are capped at 5,000 entries to protect against oversized/corrupt preference data; if the service looper rejects the posted restoration task during shutdown, the callback future completes exceptionally rather than remaining pending. Queue edits and seek positions are checkpointed immediately in addition to periodic saves; clearing the active queue also clears stale resume metadata so an old queue is not unexpectedly restored.
- Media session notification tap-through, audio focus handling and pause-on-headset-disconnect.
- Home-screen widget with app launch and play/pause controls, including a live Play/Pause label refreshed from session state; the displayed title is cleared when the active media item/queue becomes empty.
- Cleartext network traffic is disabled; the in-app stream form accepts HTTPS URLs only.
- Android 13+ notification permission is declared and requested only after the user's first explicit playback action; playback continues if permission is denied. The pending play request is saved in instance state as primitive request data (index, playlist, and optional queue IDs), so Activity recreation during the permission prompt does not discard the action. Notification visibility and grant/denial behavior still need device verification.

## Remaining work and verification

- Build and run unit tests for the current feature branch before merging; the new queue-removal tests have been added but not executed.
- Test Android Auto/media-browser browsing, widget actions, notification/lock-screen controls, Bluetooth/headset behavior and audio effects on real devices.
- Embedded tag export is limited to MP3/ID3v2.3 and creates a separate copy, including supported JPEG/PNG cover art; other audio formats are not writable yet. Source streams are scoped so they are closed even when destination creation fails. True crossfade remains unfinished. The live PCM visualizer and MP3 tag writer need runtime/build verification.
- A signed release build and store/distribution checks are still separate release tasks.
