package com.solaceaudio.sources.youtube.sponsorblock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sedmelluq.discord.lavaplayer.format.StandardAudioDataFormats;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import com.sedmelluq.discord.lavaplayer.track.playback.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static org.junit.jupiter.api.Assertions.*;

class SponsorSkipTest {
    private static final String ID = "abcDEF12345";
    private static final String DATA = """
            [
              {"category":"selfpromo","actionType":"skip","segment":[2,3],"videoDuration":60},
              {"category":"sponsor","actionType":"skip","segment":[1,2.5],"videoDuration":60},
              {"category":"intro","actionType":"skip","segment":[4,5],"videoDuration":60},
              {"category":"music_offtopic","actionType":"skip","segment":[5,10],"videoDuration":60},
              {"category":"sponsor","actionType":"mute","segment":[10,12],"videoDuration":60},
              {"category":"sponsor","segment":[15,20],"videoDuration":60},
              {"category":"sponsor","actionType":"skip","segment":[25,30]},
              {"category":"selfpromo","actionType":"skip","segment":[30,40],"videoDuration":70},
              {"category":"sponsor","actionType":"skip","segment":[59,60.01],"videoDuration":60}
            ]
            """;
    private static final AudioTrackInfo INFO = new AudioTrackInfo("song", "author", 60000, ID, false, null);

    @Test void strictCategoriesOverlapDurationAndAction() throws Exception {
        var parsed = SponsorBlockManager.parse(new ObjectMapper().readTree(DATA),
                Set.of("sponsor", "selfpromo", "intro", "music_offtopic"));
        var safe = SponsorBlockManager.validated(parsed, 60000);
        assertEquals(1, safe.size());
        assertEquals(1000, safe.get(0).startMs());
        assertEquals(3000, safe.get(0).endMs());
        assertTrue(SponsorBlockManager.validated(List.of(
                new SponsorBlockManager.Segment(0, 60000, "sponsor", "test", 60000)), 60000).isEmpty());
    }

    private static AudioFrame frame(long time) {
        return new ImmutableAudioFrame(time, new byte[3840], 100, StandardAudioDataFormats.DISCORD_PCM_S16_LE);
    }

    private static SponsorFrameBuffer buffer() {
        return new SponsorFrameBuffer(new AllocatingAudioFrameBuffer(1000,
                StandardAudioDataFormats.DISCORD_PCM_S16_LE, new AtomicBoolean()));
    }

    @Test void frameBoundariesSeekAndCleanup() throws Exception {
        var buffer = buffer();
        var playback = new SponsorFrameBuffer.Playback(buffer);
        playback.activate(() -> true, List.of(new SponsorBlockManager.Segment(1010, 2010, "sponsor", null)));
        assertFalse(playback.omit(frame(1000)));
        assertTrue(playback.omit(frame(1020)));
        assertTrue(playback.omit(frame(1980)));
        assertFalse(playback.omit(frame(2000)));
        assertFalse(playback.omit(frame(2040)));
        assertTrue(playback.omit(frame(1200)));
        playback.close();
    }

    @Test void heldLookupDoesNotBlockAudioAndDisablingInvalidatesActivePlan() throws Exception {
        var requests = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            entered.countDown();
            try { release.await(2, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            var bytes = DATA.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try (var manager = new SponsorBlockManager(true, HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort() + "/")) {
            var buffer = buffer();
            assertNull(SponsorFrameBuffer.bind(buffer, manager, ID,
                    new AudioTrackInfo("live", "author", 60000, ID, true, null)));
            try (var playback = SponsorFrameBuffer.bind(buffer, manager, ID, INFO)) {
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                buffer.consume(frame(0));
                assertEquals(0, buffer.provide().getTimecode());
                try (var second = SponsorFrameBuffer.bind(buffer(), manager, ID, INFO)) {
                    release.countDown();
                    assertFalse(manager.getSegments(ID).isEmpty());
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                    while (!playback.omit(frame(1000)) && System.nanoTime() < deadline) Thread.sleep(5);
                    buffer.consume(frame(1200));
                    assertNull(buffer.provide());
                    buffer.consume(frame(3000));
                    assertEquals(3000, buffer.provide().getTimecode());
                    assertEquals(1, requests.get());
                    manager.setEnabled(false);
                    buffer.consume(frame(1600));
                    assertEquals(1600, buffer.provide().getTimecode());
                    assertNull(SponsorFrameBuffer.bind(buffer(), manager, ID, INFO));
                }
            }
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test void caseSensitiveMissCacheFailureRecoveryAndCategoryChanges() throws Exception {
        var requests = new AtomicInteger();
        var status = new AtomicInteger(404);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            var bytes = DATA.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try (var manager = new SponsorBlockManager(false, HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort() + "/")) {
            assertTrue(manager.getSegments(ID).isEmpty());
            assertEquals(0, requests.get());
            manager.setEnabled(true);
            assertTrue(manager.getSegments(ID).isEmpty());
            assertTrue(manager.getSegments(ID).isEmpty());
            assertEquals(1, requests.get());
            status.set(503);
            assertTrue(manager.getSegments(ID.toUpperCase(Locale.ROOT)).isEmpty());
            assertEquals(2, requests.get());
            status.set(200);
            assertFalse(manager.getSegments(ID.toUpperCase(Locale.ROOT)).isEmpty());
            assertEquals(3, requests.get());
            manager.setEnabledCategories(List.of("selfpromo"));
            assertTrue(manager.getSegments(ID).stream().allMatch(s -> "selfpromo".equals(s.category())));
            assertEquals(4, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test void neverDropAnUnmarkedFrameOrModifyItsContents() throws Exception {
        var buffer = buffer();
        for (int i = 0; i < 15000; i++) {
            var original = frame(20L * i);
            buffer.consume(original);
            assertSame(original, buffer.provide());
        }
    }
}
