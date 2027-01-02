package com.solaceaudio.resolver;

import com.sedmelluq.discord.lavaplayer.player.*;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager;
import com.sedmelluq.discord.lavaplayer.track.*;
import com.sedmelluq.discord.lavaplayer.track.playback.LocalAudioTrackExecutor;
import com.solaceaudio.sources.jiosaavn.JioSaavnAudioTrack;
import com.solaceaudio.sources.youtube.YouTubeTrack;
import org.junit.jupiter.api.Test;

import java.io.DataInput;
import java.io.DataOutput;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class ProviderRecoveryTest {
    private final YouTubeTrack youtube = BoundedResolverTest.song(200000);
    private final JioSaavnAudioTrack saavn = new JioSaavnAudioTrack(youtube.getInfo(), null);
    private final LocalAudioTrackExecutor executor = new LocalAudioTrackExecutor(
            youtube, new AudioConfiguration(), new AudioPlayerOptions(), false, 1000);

    @Test void mirrorSkipsFailedSoundCloudLookupAndUnplayableYoutube() throws Exception {
        var engine = new TrackResolutionEngine(new String[]{"scsearch:{query}", "ytsearch:{query}", "jssearch:{query}"});
        var attempts = new ArrayList<String>();
        var result = engine.resolve(youtube, key -> {
            if (key.startsWith("scsearch:")) return CompletableFuture.failedFuture(
                    new RuntimeException("Did not detect any supported formats"));
            return CompletableFuture.completedFuture(key.startsWith("ytsearch:") ? youtube : saavn);
        }, track -> {
            attempts.add(track.getClass().getSimpleName());
            if (track instanceof YouTubeTrack) throw new IllegalStateException("No playable YouTube format");
        }, false, executor);
        assertInstanceOf(JioSaavnAudioTrack.class, result);
        assertEquals(List.of("YouTubeTrack", "JioSaavnAudioTrack"), attempts);
    }

    @Test void nativeRecoveryContinuesAfterYoutubeFailureButStopsOnInterrupt() throws Exception {
        var manager = new DefaultAudioPlayerManager();
        try {
            manager.registerSourceManager(new Source("youtube", youtube));
            manager.registerSourceManager(new Source("jiosaavn", saavn));
            var failed = new JioSaavnAudioTrack(youtube.getInfo(), null) {
                @Override public AudioSourceManager getSourceManager() { return new Source("deezer", this); }
            };
            failed.setUserData("request");
            var attempts = new ArrayList<AudioTrack>();
            CatalogFallback.recover(manager, failed, executor, new Exception(), track -> {
                attempts.add(track);
                if (track == youtube) throw new IllegalStateException("No playable YouTube format");
            });
            assertEquals(List.of(youtube, saavn), attempts);
            assertEquals("request", saavn.getUserData());
            assertThrows(InterruptedException.class, () -> CatalogFallback.recover(
                    manager, failed, executor, new Exception(), track -> {
                        assertSame(youtube, track);
                        throw new InterruptedException();
                    }));
            assertFalse(CatalogFallback.recovering());
        } finally {
            manager.shutdown();
        }
    }

    private record Source(String name, AudioTrack result) implements AudioSourceManager {
        public String getSourceName() { return name; }
        public AudioItem loadItem(AudioPlayerManager manager, AudioReference ref) {
            return new BasicAudioPlaylist(name, List.of(result), null, true);
        }
        public boolean isTrackEncodable(AudioTrack track) { return false; }
        public void encodeTrack(AudioTrack track, DataOutput out) { throw new UnsupportedOperationException(); }
        public AudioTrack decodeTrack(AudioTrackInfo info, DataInput in) { throw new UnsupportedOperationException(); }
        public void shutdown() {}
    }
}
