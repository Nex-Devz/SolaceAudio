package com.solaceaudio.resolver;

import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SharedLookupTest {
    @Test void onlyLastSubscriberCancelsAndRejectionDoesNotPoisonKey() {
        var loads = new SingleFlightResolver<String, String>();
        var upstream = new CompletableFuture<String>();
        var a = loads.execute("a", () -> upstream);
        var b = loads.execute("a", () -> fail("duplicate"));
        a.cancel(true);
        assertFalse(upstream.isCancelled());
        b.cancel(true);
        assertTrue(upstream.isCancelled());
        assertEquals(0, loads.activeRequests());
        assertTrue(loads.execute("a", () -> { throw new RejectedExecutionException(); }).isCompletedExceptionally());
        assertEquals("ok", loads.execute("a", () -> CompletableFuture.completedFuture("ok")).join());
        assertEquals(0, loads.activeRequests());
    }

    @Test void shortEndIsDiagnosticOnlyForFiniteSongs() {
        var info = new AudioTrackInfo("title", "artist", 200000, "id", false, null);
        assertTrue(PlaybackStats.shortEnd(info, 60000));
        assertFalse(PlaybackStats.shortEnd(info, 199980));
        assertFalse(PlaybackStats.shortEnd(new AudioTrackInfo("live", "artist", 200000, "id", true, null), 50000));
    }

    @Test void percentilesDiscardOldSamples() {
        var window = new LatencyWindow();
        for (int i = 0; i < 1024; i++) window.add(i);
        assertEquals(767, window.percentile(50));
        assertEquals(998, window.percentile(95));
    }
}
