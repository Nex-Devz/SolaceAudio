# SolaceAudio playback results

## 1.0.40 SponsorBlock checks

The SHA-256 of the tested JAR is `cad96fbee3250a5c037a94e07aab0c4404bca074e1d2586596d78002a389bc06`.

All 146 Gradle checks passed with live tests enabled. The unmodified JAR started on Lavalink 4.2.2 with Java 21.0.13.1. Twenty local REST searches returned results and triggered zero SponsorBlock requests. For five cold and five repeat requests per prefix, median ytsearch latency was 624 ms cold and 23 ms cached, and ytmsearch was 612 ms cold and 13 ms cached. Search timing varies with the network. The 1.0.39 check on the same machine measured 623/26 ms and 566/31 ms respectively.

Playback checks used a disposable copy of the same JAR plus the PlaybackGate runner. The runner consumed actual audio frames through FINISHED and measured each timestamp jump. The PCM nodes used 48 kHz stereo; the Opus nodes used packet contents and timing. Voice delivery to a Discord channel was not tested.

| Lavalink | Format | SponsorBlock | Passed | Result |
|---|---|---|---:|---|
| 4.2.2 | PCM | on | 6/6 | Complete |
| 4.3.0 | PCM | off | 6/6 | Complete |
| 4.3.0 | Opus | on | 6/6 | Complete |
| 4.2.2 | Opus | off | 5/6 | music NO_MATCH |
| 4.2.2 | Opus | off | 5/6 | selfpromo NO_MATCH |
| 4.2.2 | Opus | off | 5/6 | sponsor NO_MATCH |
| 4.2.2 | Opus | off | 6/6 | Complete |

A `NO_MATCH` in the disabled Opus controls means the upstream video had an unknown duration before playback, so the runner rejected the result. The last control used a single player to avoid a simultaneous startup burst.

The sponsor-only video omitted 33.50 seconds, the self-promotion video omitted 3.14 seconds, and the mixed video omitted 60.70 seconds in three ranges. The three regular music checks were Coldplay's Yellow, Billie Eilish's bad guy and The Weeknd's Blinding Lights; no timestamps were omitted from these songs.

Limits: the node sends video IDs to SponsorBlock only for eligible playback, and search or decoding never waits for network responses. Previously buffered frames can play when a response arrives late. Only complete frames within explicitly marked, duration-matched promotions are omitted. Extremely long submissions, missing durations and mismatches over two seconds are ignored. Crowd labels can be wrong, and decoding long promotional segments can briefly exhaust the buffer. A skipped-range counter records decoder activity, not confirmed listener delivery.

## 1.0.39 full playback results

SHA-256 39132ff94c1e2eafd7204a1561f84e7c09a7114d9f23f06b935fcccd3715ee23.

Java 21.0.13.1 on Windows. Each test node used a copy of the same JAR plus only the disposable PlaybackGate class. The unmodified plugin also started separately on both servers using the supplied configuration with loopback, test ports and a temporary password. No production credentials or Discord voice connection were used.

## Full decoding

Each node ran four players concurrently. Each search or link was matched by metadata, encoded, decoded and played to completion. The runner consumed 48 kHz stereo 16-bit PCM as fast as the player provided frames. It checked signal in more than half the frames, total audio duration, final timestamp and FINISHED without exceptions. The timing tolerance is 2.5 seconds. No song audio was saved. Speech was checked separately for signal and a clean finish.

| Lavalink | Songs | Speech | Search or link load, ms | Request to first PCM, ms |
|---|---:|---:|---:|---:|
| 4.2.2 | 54/54 | 1/1 | 554 / 2240 / 3079 | 1667 / 4310 / 6009 |
| 4.3.0 | 54/54 | 1/1 | 535 / 2127 / 3794 | 1743 / 4341 / 5855 |

Latency columns show median / 95th percentile / maximum. This is a local decoding test with several active players. It does not measure Discord delivery or audible quality on a customer device.

## Audio sources by request

Each row shows the observed audio provider and count. An alternate provider supplied a mirror. A catalog name alone does not establish native playback.

| Request | 4.2.2 | 4.3.0 |
|---|---|---|
| dzsearch | YouTube × 3 | YouTube × 3 |
| gnsearch | YouTube × 3 | YouTube × 3 |
| qbsearch | YouTube × 3 | YouTube × 3 |
| tdsearch | YouTube × 3 | YouTube × 3 |
| scsearch | YouTube × 3 | YouTube × 3 |
| ytsearch | YouTube × 3 | YouTube × 3 |
| ytmsearch | YouTube × 3 | YouTube × 3 |
| jssearch | JioSaavn × 3 | JioSaavn × 3 |
| admsearch | Audiomack × 1, YouTube × 2 | Audiomack × 1, YouTube × 2 |
| spsearch | YouTube × 1, JioSaavn × 2 | YouTube × 1, JioSaavn × 2 |
| amsearch | YouTube × 1, JioSaavn × 2 | YouTube × 1, JioSaavn × 2 |
| pdsearch | YouTube × 1, JioSaavn × 2 | YouTube × 1, JioSaavn × 2 |
| azsearch | JioSaavn × 3 | JioSaavn × 3 |
| shsearch | YouTube × 3 | YouTube × 3 |
| Deezer | YouTube × 1 | YouTube × 1 |
| Tidal | YouTube × 1 | YouTube × 1 |
| SoundCloud | YouTube × 1 | YouTube × 1 |
| Gaana | YouTube × 1 | YouTube × 1 |
| Qobuz | YouTube × 1 | YouTube × 1 |
| YouTube | YouTube × 1 | YouTube × 1 |
| Spotify | YouTube × 1 | YouTube × 1 |
| Apple | YouTube × 1 | YouTube × 1 |
| JioSaavn | JioSaavn × 1 | JioSaavn × 1 |
| Audiomack | Audiomack × 1 | Audiomack × 1 |
| Amazon | JioSaavn × 1 | JioSaavn × 1 |
| Pandora | YouTube × 1 | YouTube × 1 |
| TTS | Flowery × 1 | Flowery × 1 |

The three keyword fixtures are Coldplay’s Yellow, Billie Eilish’s bad guy and The Weeknd’s Blinding Lights. Metadata matching can include lyric uploads. The test does not fingerprint recordings. Qobuz was exercised through searches including Adele’s Hello. The previously unavailable direct Qobuz URL is outside the pass count. Native account-restricted audio and disabled or unrelated third-party sources are unverified.

### Catalog duration discrepancies

- 4.2.2 jssearch-lights reported 204000 ms. The media container reported 200069 ms and 200060 ms decoded. Both the reference fixture and media duration agreed with decoded duration and last frame within tolerance.
- 4.3.0 jssearch-lights reported 204000 ms. The media container reported 200069 ms and 200060 ms decoded. Both the reference fixture and media duration agreed with decoded duration and last frame within tolerance.

## YouTube REST checks

| Lavalink | 50 simultaneous requests | Shared cold lookups | 10 distinct cold, ms | 10 repeat, ms |
|---|---:|---:|---:|---:|
| 4.2.2 | 1301 / 1361 / 1369 | 1 | 556 / 754 / 754 | 10 / 36 / 36 |
| 4.3.0 | 922 / 1051 / 1072 | 1 | 615 / 697 / 697 | 9 / 90 / 90 |

All 140 requests returned search results. Times are median / 95th percentile / maximum in milliseconds. Separate WebSocket player checks recorded one first-frame sample and STOPPED on each version with no short-end flags.

## Earlier failures and changes

- Both nodes initially rejected two Audiomack streams with HTTP 403. The new build recovered through matched recordings before any frames were delivered.
- JioSaavn returned a song envelope that produced unknown metadata. The parser now reads the song. A different JioSaavn song had conflicting catalog timing as detailed above.
- Amazon returned an unrelated search result for a direct track ID. The corrected lookup checks the exact ASIN. Flowery timed out and now has a separate synthesis timeout.
- An overlap test depended on a fixed sleep. It now waits for every subscriber before completing the upstream request. The full Gradle suite passed 141 tests with zero skipped. The release workflow passed actionlint.

The CSV contains the exact decoder chain and timing for each row. The packaged JAR contains no playback test component.
