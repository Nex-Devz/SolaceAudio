# SolaceAudio 1.0.38 playback results

The 18 December 2026 release candidate completed all 19 cases on Lavalink 4.3.0 with Java 17. All ended with FINISHED and no playback exception. The live-enabled Gradle suite passed 133 tests with no skips. The test copy included one extra test runner class. All other JAR entries matched the release file.

Release JAR SHA-256 `0f019f61b49d344a319bb901043982f0a65130a50f1c1d10591a0a1b6753f146`

| Request | Reference | Returned source | Expected ms | Decoded ms | Last frame ms | Active frames |
|---|---|---|---:|---:|---:|---:|
| dzsearch | Coldplay · Yellow | youtube | 267000 | 266740 | 266720 | 13276 |
| gnsearch | Coldplay · Yellow | youtube | 267000 | 266740 | 266720 | 13276 |
| qbsearch | Coldplay · Yellow | youtube | 267000 | 266740 | 266720 | 13276 |
| tdsearch | Coldplay · Yellow | youtube | 267000 | 266740 | 266720 | 13276 |
| scsearch | Coldplay · Yellow | youtube | 267000 | 266740 | 266720 | 13276 |
| ytsearch | Coldplay · Yellow | youtube | 269000 | 268480 | 268460 | 13273 |
| ytmsearch | Coldplay · Yellow | youtube | 267000 | 266740 | 266720 | 13276 |
| jssearch | Coldplay · Yellow | jiosaavn | 266000 | 266760 | 266740 | 13277 |
| admsearch | Coldplay · Yellow | audiomack | 267000 | 266800 | 266780 | 13276 |
| spsearch | Coldplay · Yellow | spotify | 266773 | 266300 | 266280 | 13275 |
| amsearch | Coldplay · Yellow | applemusic | 269208 | 268480 | 268460 | 13273 |
| pdsearch | Coldplay · Yellow | pandora | 267000 | 268480 | 268460 | 13273 |
| azsearch | Coldplay · Yellow | amazonmusic | 266000 | 266760 | 266740 | 13277 |
| shsearch | Coldplay · Yellow | shazam | 269208 | 268480 | 268460 | 13273 |
| Deezer-link | Daft Punk · Harder, Better, Faster, Stronger | youtube | 227000 | 226380 | 226360 | 11128 |
| Tidal-link | Beyoncé · Pray You Catch Me | youtube | 196000 | 195940 | 195920 | 9617 |
| SoundCloud-link | EDEN · sex | youtube | 219000 | 218760 | 218740 | 10844 |
| Gaana-link | Mithoon · Tum Hi Ho | youtube | 263000 | 262320 | 262300 | 13014 |
| Qobuz-alt | Adele · Hello | youtube | 296000 | 295460 | 295440 | 14529 |

The source column identifies the returned track, which can itself use a delegate. All five affected catalog routes used YouTube Music alternatives. The first fourteen rows test the same song via different requests. The last five use different songs. Amazon supplied no duration, so that row uses the independent 266000 ms reference. Active frames contain samples above the silence threshold.

The Qobuz direct URL from the earlier investigation returned no metadata and remains unresolved. The 19 passing checks cover searches and the specific links in the fixtures, not every possible link, native catalog access, lossless quality or a Discord voice connection.
