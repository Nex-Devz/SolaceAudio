# Full playback checks

Use a disposable local instance of each of Lavalink 4.2.2 and 4.3.0 with Java 21, a private password, the configured music sources, the official YouTube plugin and a build of this commit. Bind the instance to loopback. Do not install the test component on a production node. It changes the local test player output format to PCM.

## Running the checks

1. Build the regular JAR with `VERSION=1.0.40` and `./gradlew clean build`. Keep that JAR unmodified.
2. In a scratch directory extract the dependencies using `jar xf Lavalink.jar BOOT-INF/lib`. Put a copy of the plugin JAR in the test instance under `plugins/`. Keep one copy per plugin.
3. Compile `PlaybackGate.java` with `javac -proc:none -encoding UTF-8 -cp "plugins/*:BOOT-INF/lib/*" -d runner PlaybackGate.java` from the scratch directory with the source copied there. Use a semicolon between classpath entries on Windows. Add the resulting class only to the disposable copy using `jar uf plugins/solaceaudio-plugin-1.0.40.jar -C runner .`.
4. Concatenate the two UTF-8 TSV files in this directory into `tracks.tsv` beside the test server JAR. Each row contains label, lookup, title fragment, artist fragment and reference duration in milliseconds. Only use recordings available for playback from the test node.
5. Start `java -jar Lavalink.jar`. Wait for `GATE DONE true` and a PASS for each row, then stop the local instance. Discard the instrumented JAR. A missing row, exception, timeout or false result fails the run.

## Interpretation

The runner selects a matching result, round-trips it through the Lavalink track codec and consumes the full decoded stereo 48 kHz, 16-bit PCM stream. It compares byte count and final frame time with duration, checks for non-silent audio and requires FINISHED without a track exception. A 2.5 second tolerance allows for source rounding and encoder padding. When a provider reports zero length, the TSV duration is used.

The 42 keyword cases cover the enabled SolaceAudio music providers, both YouTube search modes and SoundCloud. The second file adds different recordings via eleven direct links, a Qobuz search and a separate Flowery speech test. The Qobuz direct-link example used during diagnosis returned no metadata and is not counted as passing. Speech requires signal and a clean finish within 15 seconds. Live broadcasts and Discord voice transport are outside these checks.

When catalog timing disagrees, the runner flags catalogMatch=false. A music row can pass in this case only when the measured duration and last timestamp both agree with the container duration and independent fixture to within 2.5 seconds, and those references agree with each other. Review these cases individually.

A START line identifies the returned source. Metadata tracks may themselves delegate to another provider. Search requests can share a cached result but each row uses its own player and decodes its own frames. This is not an acoustic fingerprint or a promise of future availability.

## Verify both nodes

Run `python integration/verify.py node422.log node430.log playback.csv` from the repository root with the two local console captures. It requires the correct Java and server versions, a unique completed playback per fixture and a successful end marker. It writes a compact CSV without queries or URLs. Keep raw node logs private.

## SponsorBlock playback checks for 1.0.40

Build with VERSION=1.0.40 and use a disposable copy as above. Run the same videos twice on each server. For the enabled run, use sponsor-on.tsv as tracks.tsv with the categories sponsor and selfpromo. For the control run, disable SponsorBlock and use sponsor-off.tsv. Do not combine these files with the normal music fixtures. Pass -Dgate.opus=true before -jar to check nonempty Opus packets and timecodes instead of decoded PCM.

The sixth column gives exact expected gaps in milliseconds, rounded inward to whole frames. The gate requires a clean finish and checks the original duration against the output plus the skipped time. Every gap must match, and the normal music fixtures must have none. Check the STATS line for lookup and skip counts. Live submissions can change. Recheck the video ID, duration and SponsorBlock response before updating any fixture.
