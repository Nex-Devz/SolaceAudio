package com.solaceaudio.resolver;

import com.sedmelluq.discord.lavaplayer.track.*;
import com.solaceaudio.sources.youtube.YouTubeTrack;
import org.junit.jupiter.api.Test;
import java.util.concurrent.CompletableFuture;
import static org.junit.jupiter.api.Assertions.*;

class BoundedResolverTest {
    static YouTubeTrack song(long length) {
        var info = new AudioTrackInfo("Song", "Artist", length, "abcdefghijk", false,
                "https://example.org", null, "USUG11904206");
        return new YouTubeTrack(info, info.identifier, null, null);
    }

    @Test void fullLengthMatchCancelsStalledProviderAndClones() throws Exception {
        var engine = new TrackResolutionEngine(new String[]{"slow:{query}", "fast:{query}"});
        var stalled = new CompletableFuture<AudioItem>();
        var hit = song(200000);
        var result = engine.resolve(song(200000), key -> key.startsWith("slow")
                ? stalled : CompletableFuture.completedFuture(hit), null, false, null);
        assertTrue(stalled.isCancelled());
        assertInstanceOf(YouTubeTrack.class, result);
        assertNotSame(hit, result);
    }

    @Test void rejectCyclesAndShortCopiesEvenWithMatchingIsrc() {
        assertFalse(TrackResolutionEngine.eligible(song(200000).getInfo(), song(30000), false));
        assertFalse(TrackResolutionEngine.eligible(song(200000).getInfo(), song(200000), true));
    }
}
