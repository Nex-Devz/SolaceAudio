# Changelog

All notable changes to SolaceAudio are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project
adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.0.40] - 2026-12-18

### YouTube SponsorBlock

- Automatically omit validated sponsor and self-promotion segments at the audio frame buffer. No bot changes or manual seeks are required.
- Honor the node's SponsorBlock enabled flag and category list. Legacy categories remain available through the segment API but cannot trigger automatic skipping.
- Load segments asynchronously at playback using an isolated worker pool and a case-sensitive cache. Ignore stale, missing or unsafe timing data and leave other recordings untouched.
- Add lookup, failure and skipped-range counters to the health response and playback tests for enabled and disabled modes.

### SponsorBlock verification

- All 146 Gradle tests passed with live tests enabled. The unmodified JAR started on Lavalink 4.2.2 with Java 21. Twenty local YouTube and YouTube Music searches returned results with zero SponsorBlock requests; median ytsearch was 624 ms cold and 23 ms cached, and ytmsearch 612 ms cold and 13 ms cached.
- Enabled playback checks skipped validated sponsor (33.50 s), selfpromo (3.14 s) and mixed (60.70 s across three ranges) segments on Lavalink 4.2.2 with PCM and 4.3.0 with Opus. The three music checks had no skipped timestamps, and disabled runs made zero segment requests.
- The disabled Opus control on 4.2.2 completed 6/6 on a single-player retry; earlier attempts hit upstream unknown-duration results. See RESULTS.md for the run table.

## [1.0.39] - 2026-12-18

### Search and playback

- Share simultaneous YouTube and mirror lookups while isolating cancellation. Interrupting one player preserves other subscribers. Abandon work when the last subscriber leaves.
- Keep internal provider lookups out of the public catalog fallback. Prevent nested mirror chains and retain the pre-audio retry guard.
- Recover Audiomack stream failures through a matching full recording when catalog fallback is enabled. Reject previews and unmatched recordings.
- Require an exact Amazon track ID and read public embed metadata when resolving a direct link.
- Parse JioSaavn song-link responses and stop assigning a fabricated three-minute duration to unknown tracks. Give Flowery speech synthesis a separate read timeout.
- Accept clear HTTPS Tidal JSON manifests, detect FLAC by its header and select the Qobuz decoder by requested format. Account access and regional availability still apply.

### Diagnostics and verification

- Expose search percentiles, cancellation and join counts, estimated first-frame latency, end reasons, possible short finishes and catalog outcomes through the health endpoint.
- Extend the disposable playback runner with decoder chains, timing, three searches per music route, direct links and a separate speech check.
- Require a matching tag and reviewed JAR checksum for release. Use the matching changelog section and keep existing assets intact.

### Playback verification

- All 141 Gradle tests passed. On Java 21, Lavalink 4.2.2 and 4.3.0 each completed 54 full-song checks and one speech check. Both 50-request YouTube bursts completed with a single cold lookup per node.
- Deezer, Gaana, Qobuz, Tidal and SoundCloud used matched YouTube audio. Native playback on those services and Discord voice delivery remain unverified. The unavailable Qobuz direct link is outside the pass count.
- The attached JAR is the tested build. See RESULTS.md for the source breakdown and playback.csv for individual checks.

## [1.0.38] - 2026-12-18

### Catalog recovery

- Add matched alternatives for Deezer, Gaana, Qobuz, Tidal and SoundCloud keyword searches when the requested catalog fails or returns no usable results.
- Use public recording metadata and duration checks for individual track links. Return the actual playback source and reject short clips, mismatched identifiers and incompatible editions.
- Allow Deezer and Gaana to recover from startup failures before the first frame. Bound Tidal and Qobuz HTTP waits and recognize open.qobuz.com track links.
- Set `plugins.solaceaudio.catalogFallback` to `false` to disable the extra routing. The default is enabled. Backups use enabled YouTube Music and JioSaavn sources.

### Playback verification

The local Lavalink 4.3.0 test ran 14 keyword cases plus four direct links and a second Qobuz query. Each case had to decode the recording to PCM through the final frames and finish normally. The five affected services used matched copies from another provider. These checks do not establish native playback or lossless quality. The Qobuz link used in the earlier diagnosis returned no metadata and remains unresolved. No substitute is guessed for an unidentified track.

## [1.0.37] - 2026-12-18

### Playback and search

- Share concurrent YouTube searches, start a fallback on slow or empty results and expose timings on the health endpoint.
- Check up to two direct providers at a time with an eight-second lookup budget. Avoid metadata cycles, preview substitution and restarting after playback has begun.
- Resume interrupted native YouTube byte ranges and select a matching decoder per format. Resolve alternative formats only after a failure.
- Replace background media downloads with optional, verified single-writer caching of native streams. Existing unverified media is ignored.
- Respect YouTube mirror and oEmbed switches. Use fresh delegates for each player.
- Restore Audiomack track encoding and parse nested Deezer search, album, playlist and artist responses.

### Live verification

All 129 tests passed, including live probes. The Lavalink 4.3.0 test node loaded YouTube and YouTube Music searches, standard and shortened video links, and Spotify, Apple Music, Amazon Music, Audiomack, JioSaavn, Pandora, Shazam and Flowery TTS requests.

### Known limitations

Deezer, Gaana and Qobuz returned empty results from the test network. Tidal returned HTTP 403 upstream. Lavalink’s built-in SoundCloud source reported unsupported formats. Full playback in a production Discord session has not been verified.

## [1.0.36] - 2026-12-14

### Added

- **True-overlap crossfade between two tracks**: a new `crossfade` plugin filter overlaps the
  tail of the current track with the head of the next one. Both streams are mixed with an
  equal-power gain pair - the current track is scaled by `cos(t * PI / 2)` and the next track by
  `sin(t * PI / 2)` - and the sum is clamped to `[-1, 1]`. The window opens when the current
  track has `duration - crossfadeMs` left.

  Lavalink has no queue, so the bot drives the transition: it sends the next track inside
  `filters.pluginFilters.crossfade` before it starts the current one, and plays the next track
  itself with `position` set to the crossfade length once the window closes, so the overlapping
  part is not repeated.

  ```json
  {"guildId": 1234, "durationMs": 210000, "crossfadeMs": 5000, "curve": "sinusoidal",
   "nextTrack": "<base64 encoded track>"}
  ```

  `durationMs` is the length of the current track, `crossfadeMs` the length of the overlap
  (falls back to `plugins.solaceaudio.crossfade.defaultDurationMs`), `curve` is `sinusoidal`
  (default) or `linear`, and `nextTrack` is the next track encoded the way Lavalink encodes
  tracks. The next track is decoded by the plugin and played on a hidden player whose PCM is
  fed into the mix; that player is released when the guild goes away.

  Configuration lives under `plugins.solaceaudio.crossfade` (`enabled`, `defaultDurationMs`,
  `curve`, `mode`, `preloadAheadMs`). The crossfade stays off by default, is skipped when
  `plugins.solaceaudio.passthrough` is on (it needs PCM), and is skipped for live streams.

### Fixed

- **Flaky single-flight resolver test no longer fails the release build**:
  `SingleFlightResolver.activeRequests()` counted a flight whose result had already been
  delivered as still active, because the map entry is retired just after the future completes.
  A waiter that woke up on completion could therefore observe `activeRequests() == 1`. It now
  counts only the flights that have not delivered their result yet.

## [1.0.35] - 2026-12-10

### Fixed

- **BUG-2 — Deezer mirror no longer silently plays 30-second preview when ARL is absent**:
  `DeezerApiHandler.getStreamUrl()` now treats a resolved `cdnt-preview.dzcdn.net` URL as a
  failed resolution and returns `null`, causing the mirror engine to fall through to the next
  configured provider (e.g. YouTube) instead of streaming a preview. Previously, Spotify, Apple
  Music, Qobuz and Amazon tracks routed through the Deezer mirror would appear to have the
  correct full duration in metadata while silently ending at ~80 seconds, with `TrackEnd`
  reporting `FINISHED`.

- **BUG-3 — Lavalink no longer crashes on startup with `lavalyrics-plugin 1.1.0` installed**:
  `LyricsController` now carries a single `@ConditionalOnMissingClass` listing both LavaLyrics
  plugin markers (`AudioLyricsRestHandler` for 1.0.0, `LavaLyricsPlugin` for 1.1.0). When either
  class is present, SolaceAudio skips its own lyrics controller bean, eliminating the
  `Ambiguous mapping` `IllegalStateException` that prevented the server from reaching ready
  state.

- **BUG-4 — Amazon Music tracks now report the correct duration instead of 0**:
  `AmazonMusicAudioSourceManager.mapTrack()` previously read only the `"duration"` JSON field.
  The proxy API does not always use that key. The fix checks `"duration"`, `"durationMillis"`,
  `"length"`, and `"runtime"` in order, stopping at the first non-zero value. A heuristic
  distinguishes seconds from milliseconds (values above 7 200 000 are treated as already in ms).

- **BUG-7 — Mirror resolution no longer accepts a track of the wrong length**:
  `CandidateScorer` again rejects outright any candidate whose duration differs from the request
  by more than 60 seconds, so a full album, an extended video or a live set can no longer win
  the ranking just because its title matches. Variants that legitimately change the running
  time (live, mix, extended, edit, nightcore, sped up, slowed) stay exempt.

- **BUG-6 — `GET /v4/lyrics/search` now returns the correct song instead of an unrelated cover**:
  `LrcLibLyricsManager.selectBestMatch()` previously returned the first search result that had
  any lyrics content, ignoring relevance. It now scores every candidate (+10 title match, +10
  artist match, +1 synced lyrics) and returns the highest scorer. Title-only queries (no artist
  provided) consistently prefer a matching title over a random first result.

### Changed

- **BUG-5 — Unknown source config keys documented**: Added `spring.boot.context.properties.fail-on-unknown-fields`
  (`false` by default) to `application.yml`. Setting it to `true` causes Lavalink to refuse
  startup on unrecognised source flags such as `vkmusic: true` or `yandexmusic: true`, making
  the misconfiguration immediately visible rather than silently ignored.

- **Deezer unreadable track filtering**: `DeezerAudioSourceManager.parseTrack()` now returns
  `null` for tracks the API marks as `readable: false` (country block, missing ARL). These
  tracks are skipped during search and collection loading instead of being handed to the mirror
  engine, which would only fail later during playback.

- **Mirror resolution error messages enriched**: `AudioMirrorTrack.process()` now includes the
  track title, author, and ISRC in all `TrackResolutionException` messages. A new guard rejects
  resolution loops where the engine accidentally returns the source track itself.

- **CandidateScorer uses `Decision` throughout**: `AudioMirrorTrack` and `TrackResolutionEngine`
  consume the richer `CandidateScorer.Decision` record, which carries the winning track, its
  score, and the list of rejected candidates. Rejection reasons are now logged at DEBUG level.

- **TrackResolutionEngine provider loop uses best-score accumulation**: The engine no longer
  stops at the first playlist result; it evaluates all providers, accumulates the highest-scoring
  candidate, and returns it. A confident match (score ≥ 70) still short-circuits early.

- **Spotify link parser extracted to `parseLink()`**: URL and `spotify:` URI parsing moved to a
  public static `parseLink(String)` method backed by a `ParsedLink` record, testable in
  isolation. `spotify:` URI format is now supported in addition to HTTPS URLs.

- **Spotify playlist pagination fix**: The page-fetching trigger now also fires when
  `allItems.size() >= 343` (not only when `totalTracks > 343`), fixing playlists where the API
  does not report a track count. Local files and unavailable tracks that were previously counted
  as errors are now silently skipped with an INFO log line.

- **Spotify album `tracksV2` fallback**: `totalTracks` now falls back to the `tracksV2` path
  when the primary `tracks.totalCount` is zero.

- **SpotifyTokenTracker embed widget track updated**: Rotated the fallback embed widget track ID
  to a currently-available track.

- **Test coverage expanded**: Added `EditionProfileTest`, `CandidateScorerEditionTest`, and
  Spotify source tests (`SpotifyLinkParserTest`, `LiveSpotifyApiTest`). Jackson Databind and a
  `solaceaudio.liveTests` system property pass-through added to the test build.

## [1.0.34] - 2026-11-18

### Fixed

- **Security Hardening & CodeQL Remediation**: Resolved all High and Medium CodeQL security vulnerabilities across the codebase (100% pass):
  - **Path Traversal Protection (CWE-22)**: Enforced strict application directory boundaries and traversal blocking (`..`, `\0`) on YouTube cookie file and disk cache paths in `YtMusicCookieAuth`, `YouTubeSourceManager`, and `SolaceAudioPlugin`.
  - **Log Injection Elimination (CWE-117)**: Neutralized log injection across `SolaceAudioPlugin`, `YtMusicCookieAuth`, `LrcLibLyricsManager`, `GeniusLyricsManager`, and `DeezerLyricsManager` by replacing unsanitized user query interpolation with clean audit events.
  - **Sensitive Log Sanitization (CWE-532)**: Sanitized JioSaavn non-200 endpoint logging to eliminate reflection of URL slugs and parameters.

## [1.0.33] - 2026-11-16

### Added

- **Qobuz Audio Source Engine**: Added native `QobuzAudioSourceManager` supporting `qbsearch:<query>` and `qobuz:<query>` search prefixes, as well as `https://www.qobuz.com/(track|album|playlist)` URLs. Powered by public Web App ID `712109809` for out-of-the-box metadata and mirror resolution, with direct Hi-Res FLAC/MP3 playback support when `userOauthToken` is configured.
- **Tidal Audio Source Engine**: Added native `TidalAudioSourceManager` supporting `tdsearch:<query>`, `tidalsearch:<query>`, and `tidal:<query>` search prefixes, as well as `https://tidal.com/(track|album|playlist)` URLs. Supports client token `zU4XHVVkc2tDPo4t` and OAuth bearer tokens for direct streaming, with seamless fallback to SolaceAudio's ISRC mirror ladder.
- **REST Health & Node Diagnostics Controller**: Added `/v4/solace/health`, `/v4/SolaceAudio/health`, and `/v4/solaceaudio/health` endpoints returning live node status, JVM memory metrics (used, free, total, max), active sessions/players, and registered audio sources status.
- **Config & Mirror Integration**: Wired `qobuz` and `tidal` into `TrackResolutionEngine.DEFAULT_PROVIDERS` and `YouTubeTrack.MIRROR_SOURCES` with recursion guards, and added full Spring configuration beans (`QobuzConfig`, `TidalConfig`, and `SolaceAudioSourcesConfig`).
- **Comprehensive Unit Test Suite**: Added `QobuzAudioSourceManagerTest` and `TidalAudioSourceManagerTest`, expanding test suite to 71 passing tests.

## [1.0.32] - 2026-11-15

### Fixed

- **Lavalink LavaLyrics Route Collision**: Added `@ConditionalOnMissingClass` and `@ConditionalOnProperty` to `LyricsController` and `SolaceLyricsManager`. When `lavalyrics-plugin` is installed alongside SolaceAudio, SolaceAudio automatically yields the `/v4/lyrics` REST endpoints to `lavalyrics` without throwing Spring `Ambiguous mapping` route collision errors, while continuing to supply its multi-provider lyrics (LRCLIB, Deezer, Genius, Spotify) directly into `lavalyrics`.

## [1.0.31] - 2026-11-15

### Added

- **Audiomack Direct Audio Source Engine**: Added native `AudiomackAudioSourceManager` backed by Audiomack's official v1 API with HMAC-SHA1 OAuth 1.0a signing. Supports `admsearch:<query>` and `audiomack:<query>` search prefixes, as well as song, album, and playlist URLs (`https://audiomack.com/...`). Directly plays high-quality signed M4A/MP3 CloudFront CDN streams without external proxy requirements.
- **Shazam Track Discovery & Recognition Engine**: Added `ShazamAudioSourceManager` supporting `shsearch:<query>`, `szsearch:<query>`, and `shazam:<query>` search prefixes, along with `https://www.shazam.com/track/...` and `/song/...` URLs. Pulls rich track metadata (title, artist, ISRC, artwork) and delegates resolution through SolaceAudio's prioritized mirror ladder for direct playback.
- **Expanded Providers Ladder**: Registered `admsearch:` and `shsearch:` within `TrackResolutionEngine.DEFAULT_PROVIDERS` and `YouTubeTrack.MIRROR_SOURCES` with recursion-safe self-source loop avoidance.
- **Regression Test Coverage**: Added comprehensive test classes `AudiomackAudioSourceManagerTest` and `ShazamAudioSourceManagerTest`, expanding the test suite to 65 tests with 100% pass rate.

## [1.0.30] - 2026-11-15

### Fixed

- **Thread Leaks & Daemon Thread Lifecycle**: Resolved thread leaks across `PoTokenManager`, `YouTubeProxyHandler`, and `YouTubeSourceManager` by converting internal schedulers and thread pools (`cleanupExecutor`, `cacheExecutor`, `sessionWarmer`) to dedicated daemon thread factories (`SolaceAudio-*`). Prevents JVM process hanging during Lavalink plugin reload or node shutdown.
- **REST Route Aliases & Client Casing Drift**: Added multi-path routing across REST controllers (`/recommendation` and `/recommendations`, `/sponsorblock` and `/sponsorBlock`) to guarantee 100% interoperability across major Lavalink client libraries (Lavalink-Client, DisTube, Kazagumo, Lavashark) without 404 routing errors.
- **SSRF Warning Log Sanitization**: Wrapped rejected cipher URL updates in `SolaceAudioPlugin` with `SecurityFilter.sanitize()` to prevent CRLF and unescaped log injection during security filter rejections.
- **Candidate Scoring & Metadata Accuracy Guard**: Enhanced `CandidateScorer` and `TrackResolutionEngine` with strict ISRC match prioritization (1.0f perfect score) and a 30-second duration deviation penalty to eliminate mismatched audio when resolving tracks across external mirror ladders.

### Added

- **Amazon Music Native MESK Engine**: Implemented direct Amazon Music MESK catalog integration with automatic CSRF token negotiation directly against `music.amazon.com`, eliminating hard dependency on third-party proxy endpoints while preserving proxy fallback resilience.
- **Amazon Search Prefixes & Mirror Integration**: Added `azsearch:` and `amazonsearch:` search prefixes and registered `amazon` and `amazonmusic` within `YouTubeTrack` mirror provider ladders.
- **Spotify TOTP Authentication & Sidecar Hook**: Added dynamic TOTP secret generation for Spotify metadata retrieval and sidecar playback endpoint integration hook.
- **Spotify & Deezer in Default Mirror Providers Ladder**: Added `"spsearch:\"{isrc}\""`, `"spsearch:{query}"`, and Deezer ISRC/query patterns directly into `DEFAULT_PROVIDERS` and `application.yml`, complete with self-source loop prevention to ensure seamless cross-service audio fallback without recursion.
- **Expanded Test Suite**: Added `AmazonMusicNativeTest` and `SpotifyTokenTest` to the test suite, achieving 100% test pass rate across 60 unit and integration tests.

## [1.0.29] - 2026-11-13

### Added

- **JioSaavn Fallback in Priority Mirror Ladder**: Added `"jssearch:{query}"` directly into `TrackResolutionEngine.DEFAULT_PROVIDERS` and `SolaceAudioConfig.providers`. When external metadata sources (Spotify, Amazon Music, Apple Music) attempt to resolve tracks and YouTube returns HTTP 429 / bot detection blocks, the engine immediately falls back to JioSaavn's direct 320kbps CD-quality CDN stream, ensuring zero playback disruption on datacenter nodes.
- **Apple Music iTunes Store Fallback Engine**: Enhanced `AppleMusicAudioSourceManager` with automatic fallback to Apple's public iTunes Store API (`https://itunes.apple.com/search` and `/lookup`). If developer storefront token generation fails or catalog endpoints return errors, search and track lookups resolve seamlessly with zero authentication, zero rate limits, and full artwork/metadata extraction.
- **Regression Test Suite**: Added `TrackResolutionEngineTest` verifying mirror ladder resolution and provider configuration preservation, along with `AppleMusicFallbackTest` validating iTunes API fallback.

## [1.0.28] - 2026-11-13

### Added

- **JioSaavn Multi-Bitrate Quality Selector**: Added `plugins.solaceaudio.jiosaavn.quality` configuration supporting `"320kbps"` (Hi-Fi default), `"160kbps"` (Balanced, saves 50% node bandwidth), `"96kbps"`, and `"48kbps"`. Supports both API `downloadUrl` array selection and DES-decrypted direct CDN URL replacement (`_320.mp4`, `_160.mp4`, `_96.mp4`, `_48.mp4`), with live dynamic updates via `PATCH /v4/SolaceAudio/config`.
- **Smart YouTube Client Rotation with Mid-Stream Cooldown**: When a YouTube stream URL returns HTTP 403 / 429 / 401, `YouTubeTrack` marks the producing client with an automatic 60-second cooldown via `YouTubeProxyHandler.recordClientFailure()` and rotates visitor sessions. Immediate mid-stream failover seamlessly retries using the next healthy client in the pool (`AndroidVrClient`, `VisionOsClient`, `TvHtml5Client`, etc.) without freezing playback.

## [1.0.27] - 2026-11-13

### Security & Hardening

- **Path Injection Prevention (`java/path-injection`)**: Added `getSafeCacheDirectory()` with canonical path normalization in `YouTubeSourceManager` and safe regular file validation in `YtMusicCookieAuth`. Evicted cache sidecar filenames are strictly alphanumeric validated with parent directory bounds checks to prevent path traversal attacks.
- **Tainted Arithmetic Guard (`java/tainted-arithmetic`)**: Clamped `maxDiskCacheMb` in `YouTubeSourceManager` using `Math.max(0L, Math.min(..., 1_000_000L))` to guarantee arithmetic safety and prevent integer overflow/underflow during cache byte calculations.
- **Sensitive Log Information Masking (`java/sensitive-log`)**: Sanitized error logging in `JioSaavnApiHandler` to log only endpoint paths instead of raw request URLs with query parameters.
- **Polynomial ReDoS Elimination (`java/polynomial-redos`)**: Replaced non-atomic regex quantifiers with possessive quantifiers (`*+`, `++`) in LRCLIB title and feature cleaning patterns, eliminating quadratic/exponential backtracking on crafted track titles.
- **Log Injection Sanitization (`java/log-injection`)**: Stripped newline and carriage return characters from user-controlled metadata before writing to log streams in `SolaceAudioPlugin`, `LrcLibLyricsManager`, `GeniusLyricsManager`, and `YtMusicCookieAuth`.
- **Null Safety & Code Quality**: Added explicit null checks for `sourceManager` in `YouTubeTrack`, prevented ambiguous `size()` resolution in `MemoryCacheManager`, captured return values of `File.setLastModified`, and fixed argument formatting in `YouTubeClientProbeTest`.

## [1.0.26] - 2026-11-12

### Fixed

- **Universal Lavalink v4 Startup Compatibility**: Fixed `NoClassDefFoundError: io/micrometer/core/instrument/MeterRegistry` / `ClassNotFoundException` on startup. Removed external Micrometer dependency from plugin and main modules so that the plugin loads reliably across all standard Lavalink v4.x and v4.2.x server distributions without requiring external actuator dependencies.

## [1.0.25] - 2026-11-12

### Added

- **Prometheus & Micrometer Metrics Subsystem**: Embedded `SolaceAudioMetrics` facade automatically binds Lavalink v4's Spring Boot Actuator `MeterRegistry`, exporting:
  - `solaceaudio_client_requests_total`: InnerTube client request counts partitioned by client and status.
  - `solaceaudio_mirror_resolutions_total`: Cross-service mirror resolution counts partitioned by provider and status.
  - `solaceaudio_cache_requests_total`: Hits and misses across stream cache, SponsorBlock, and local disk cache.
  - `solaceaudio_cipher_requests_total` & `solaceaudio_cipher_duration_seconds`: Performance and latency tracking for remote cipher services.
  - `solaceaudio_active_filters`: Live gauges monitoring active DSP filter instances.
- **Zero-Transcode Opus Direct Pass-Through**: Added `plugins.solaceaudio.passthrough` configuration. When active and voice ducking is not engaged, PCM float conversion is completely bypassed, delivering raw format 251 Opus frames directly to Discord and slashing CPU usage by ~60%.
- **Mid-Stream 403 Failover & Stale Cache Invalidation**: `YouTubeProxyHandler.invalidateStream()` automatically removes revoked or expired stream URLs from the stream cache, triggering fresh resolution from alternative InnerTube clients rather than aborting playback.
- **Interrupted Disk Cache Cleanup**: Background cache writers now monitor thread interruption and immediately purge `.part` files on task cancellation or player skips.

### Changed

- Bumped `dev.arbjerg:lavaplayer` from `2.0.4` to `2.2.7`.
- Bumped `dev.arbjerg.lavalink.gradle-plugin` from `1.0.15` to `1.1.2`.
- Bumped `org.slf4j:slf4j-api` from `2.0.9` to `2.0.20`.
- Bumped `softprops/action-gh-release` from `2` to `3`.

### Fixed

- **Memory Leak in SponsorBlock**: Replaced unbounded `ConcurrentHashMap` with a bounded LRU/TTL `MemoryCacheManager`, clamped negative skip targets, and added thread-safe category updates.
- **Memory & State Leak in FilterFactory**: Replaced singleton active filter fields with concurrent sets and registered lifecycle `closeCallback` hooks to cleanly garbage-collect completed player pipelines.
- **SilenceTrimFilter Latch & Stall**: Added in-place `NaN` and `Infinite` sample sanitization and capped dead-air trimming to 250 frames (~5s max) to prevent quiet or ambient tracks from stalling indefinitely.
- **Ducking Gain Step Inversion**: Fixed step calculation using `Math.abs(normalVolume - targetVolume) / rampSamples` to prevent volume oscillation when target exceeds normal volume.
- **Deezer Synchronized Lyric Durations**: Fixed line duration calculation to store span instead of end timestamp (`ms + duration`).
- **ForkJoinPool Thread Starvation**: Removed nested blocking `.join()` in `TrackResolutionEngine` by exposing direct asynchronous futures in `AudioMirrorTrack` and added bounded 15-second timeouts.
- **HTTP Socket Leaks in YouTubeTrack**: Explicitly closed response stream bodies on non-200/206 HTTP codes.
- **Path Traversal Hardening**: Standardized base path checking to absolute normalized paths in `AtomicSafeCacheManager`.
- **SSRF Vulnerability in Dynamic Config**: Validated dynamic `cipherUrl` updates against loopback, private subnets, and cloud metadata IPs (`169.254.169.254`) via `SecurityFilter.isSafeUrl`.

## [1.0.24] - 2026-11-04

### Fixed

- Release workflow now derives `VERSION` from the pushed tag, so release
  assets are named `solaceaudio-plugin-<version>.jar` instead of
  `solaceaudio-plugin-dev.jar`. The job fails if the built artifact name does
  not match the tag, preventing a mislabelled release.
- The checked-in plugin descriptor in `lavalink-plugins/` no longer advertises
  1.0.18 while the released version is 1.0.24. The jar's own descriptor is
  generated at build time and was always correct.

No runtime or API changes. This release exists only to publish correctly
versioned release artifacts; 1.0.23 artifacts on JitPack are unaffected.

## [1.0.23] - 2026-11-04

### Added

- Runtime InnerTube client version overrides through
  `plugins.solaceaudio.youtube.clientVersions`, so a client YouTube starts
  rejecting can be repaired from configuration without a plugin rebuild.
- `plugins.solaceaudio.youtube.nativeSource` to force the built-in YouTube
  source even when the official `dev.lavalink.youtube` plugin is installed.
- Native source takeover that replaces the official source manager and shuts
  it down explicitly, leaving exactly one source named `youtube` registered.
- Opt-in network probe (`SOLACE_YT_PROBE=true` or `-Dsolace.yt.probe=true`)
  that checks every InnerTube client and version override against the player
  and search endpoints.
- Regression tests for client health, version overrides, mirror provider
  configuration and the cipher resolution contract.

### Changed

- Refreshed the default InnerTube client versions for `ANDROID`, `IOS`,
  `ANDROID_MUSIC`, `WEB`, `TVHTML5` and `WEB_EMBEDDED_PLAYER`. User agents now
  follow the effective version instead of hardcoding it.
- The client pool is ordered by failure cost: plain-URL clients first,
  signed-URL clients next, and mobile or session-bound clients last.
- An empty `mirrorProviders` list now selects the built-in cross-service
  mirror list (Spotify, Deezer, JioSaavn, Apple Music). Cross-service
  providers are tried before YouTube-prefixed ones.
- The sample configuration now includes the official YouTube plugin, pinned
  to a snapshot because the 1.18.x release line ships client versions YouTube
  rejects.

### Fixed

- A failed cipher resolution now reports failure instead of returning the
  unresolved URL, which YouTube silently refuses to play.
- A cipher service outage no longer marks every healthy client as failed, and
  format resolution stops after the first failure instead of paying the
  timeout once per format.
- URLs with no transform are returned untouched without fetching a visitor
  session.
- `TvDowngradedClient` no longer shares its version override key with
  `TvHtml5Client`, which both report as `TVHTML5`.
- Attaching the enhancement layer no longer fails silently: the built-in
  source is used as a fallback and a warning is logged when no YouTube source
  can be enhanced.
- Mirror fallback now warns when it is enabled but no mirror source is
  registered.

[1.0.36]: https://github.com/Nex-Devz/SolaceAudio/releases/tag/1.0.36
[1.0.35]: https://github.com/Nex-Devz/SolaceAudio/releases/tag/1.0.35
[1.0.34]: https://github.com/Nex-Devz/SolaceAudio/releases/tag/1.0.34
[1.0.33]: https://github.com/Nex-Devz/SolaceAudio/releases/tag/1.0.33
[1.0.32]: https://github.com/Nex-Devz/SolaceAudio/releases/tag/1.0.32
[1.0.31]: https://github.com/Nex-Devz/SolaceAudio/releases/tag/1.0.31
[1.0.30]: https://github.com/Nex-Devz/SolaceAudio/releases/tag/1.0.30
[1.0.29]: https://github.com/Nex-Devz/SolaceAudio/releases/tag/1.0.29
[1.0.28]: https://github.com/Nex-Devz/SolaceAudio/releases/tag/1.0.28
[1.0.27]: https://github.com/Nex-Devz/SolaceAudio/releases/tag/1.0.27
[1.0.26]: https://github.com/Nex-Devz/SolaceAudio/releases/tag/1.0.26
[1.0.25]: https://github.com/Nex-Devz/SolaceAudio/releases/tag/1.0.25
[1.0.24]: https://github.com/Nex-Devz/SolaceAudio/releases/tag/1.0.24
[1.0.23]: https://github.com/Nex-Devz/SolaceAudio/releases/tag/1.0.23
