package com.solaceaudio.sources.youtube;

import com.sun.net.httpserver.HttpServer;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.solaceaudio.sources.youtube.sponsorblock.SponsorBlockManager;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.sedmelluq.discord.lavaplayer.track.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.net.*;
import java.net.http.HttpClient;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PlaybackRecoveryTest {
    @TempDir Path temp;

    @ParameterizedTest
    @ValueSource(strings = {"webm", "m4a"})
    void decodeSplitMedia(String ext) throws Exception {
        boolean webm = ext.equals("webm");
        byte[] audio;
        try (var fixture = getClass().getResourceAsStream("/audio/test." + ext)) {
            audio = fixture.readAllBytes();
        }
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                String range = exchange.getRequestHeaders().getFirst("Range");
                int start = Integer.parseInt(range.substring(6, range.length() - 1));
                int end = Math.min(audio.length, start + 8192);
                exchange.getResponseHeaders().add("Content-Range", "bytes " + start + "-" + (end - 1) + "/" + audio.length);
                exchange.sendResponseHeaders(206, end - start);
                exchange.getResponseBody().write(audio, start, end - start);
            }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        var manager = new DefaultAudioPlayerManager();
        var proxy = new YouTubeProxyHandler(null) {
            @Override public StreamResult getStream(String id) {
                return new StreamResult(url, webm ? "audio/webm" : "audio/mp4", "fixture", 128000, "test");
            }
        };
        var source = new YouTubeSourceManager(false, false, unused -> manager) {
            @Override public YouTubeProxyHandler getProxyHandler() { return proxy; }
            @Override public SponsorBlockManager getSponsorBlockManager() { return null; }
        };
        var player = manager.createPlayer();
        try {
            var info = new AudioTrackInfo("Fixture", "Test", 4000, "abcdefghijk", false, url);
            player.playTrack(new YouTubeTrack(info, info.identifier, null, source));
            long last = -1;
            int count = 0;
            while (player.getPlayingTrack() != null && count < 250) {
                var frame = player.provide(5, TimeUnit.SECONDS);
                if (frame == null || frame.isTerminator()) break;
                last = frame.getTimecode();
                count++;
            }
            assertTrue(last >= 3900 && last < 4100, "last timecode " + last + " frames " + count);
        } finally {
            player.destroy();
            source.shutdown();
            proxy.shutdown();
            manager.shutdown();
            server.stop(0);
        }
    }

    @Test void distinctVideoIdsNeverShareCachedAudio() {
        var cache = new com.solaceaudio.core.MemoryCacheManager<String>(500, 5000, true);
        cache.put("Abcdefghijk", "one");
        assertNull(cache.get("abcdefghijk"));
        cache.invalidate("Abcdefghijk");
        assertNull(cache.get("Abcdefghijk"));
    }

    @Test void cacheRejectsTruncationRacesAndCorruption() throws Exception {
        Path file = MediaCache.path(temp.toString(), "abcdefghijk", true);
        assertNull(MediaCache.path(temp.toString(), "../outside", true));
        Files.write(file, new byte[2048]);
        assertFalse(MediaCache.valid(file));
        try (var shortBody = new MediaCache(new ByteArrayInputStream(new byte[2048]), file, 4096)) {
            shortBody.readAllBytes();
            assertFalse(shortBody.commit());
        }
        try (var first = new MediaCache(new ByteArrayInputStream(new byte[4096]), file, 4096);
             var second = new MediaCache(new ByteArrayInputStream(new byte[4096]), file, 4096)) {
            second.readAllBytes();
            assertFalse(second.commit());
            first.readAllBytes();
            assertTrue(first.commit());
        }
        assertTrue(MediaCache.valid(file));
        Files.write(file, new byte[4095]);
        assertFalse(MediaCache.valid(file));
    }

    @Test void continuesAtExactByteAndRejectsReplayedPrefix() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> requests = new CopyOnWriteArrayList<>();
        server.createContext("/", exchange -> {
            try (exchange) {
                String range = exchange.getRequestHeaders().getFirst("Range");
                requests.add(range);
                if (exchange.getRequestURI().getPath().equals("/short") && range.equals("bytes=0-")) {
                    exchange.getResponseHeaders().add("Content-Range", "bytes 0-5/6");
                    exchange.sendResponseHeaders(206, 0);
                    exchange.getResponseBody().write("abc".getBytes());
                    return;
                }
                boolean first = range.equals("bytes=0-") || exchange.getRequestURI().getPath().equals("/bad");
                exchange.getResponseHeaders().add("Content-Range", first ? "bytes 0-2/6" : "bytes 3-5/6");
                exchange.sendResponseHeaders(206, 3);
                exchange.getResponseBody().write((first ? "abc" : "def").getBytes());
            }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        try {
            try (var body = new RangeStream(HttpClient.newHttpClient(), url, "test", 6)) {
                body.open();
                assertEquals("abcdef", new String(body.readAllBytes()));
                assertEquals(List.of("bytes=0-", "bytes=3-"), requests);
            }
            try (var body = new RangeStream(HttpClient.newHttpClient(), url + "/short", "test", 6)) {
                body.open();
                assertEquals("abcdef", new String(body.readAllBytes()));
            }
            try (var body = new RangeStream(HttpClient.newHttpClient(), url + "/bad", "test", 6)) {
                body.open();
                assertThrows(IOException.class, body::readAllBytes);
            }
            try (var body = new RangeStream(HttpClient.newHttpClient(), url, "test", 10)) {
                assertThrows(IOException.class, body::open);
            }
        } finally { server.stop(0); }
    }

    static YouTubeTrack song(long duration) {
        var info = new AudioTrackInfo("Title", "Author", duration, "abcdefghijk", false, "https://example.org");
        return new YouTubeTrack(info, info.identifier, null, null);
    }

    @Test void emptyAndSlowOfficialResultsUseFallback() {
        try (var search = new YouTubeSearch()) {
            var hit = song(240000);
            assertSame(hit, search.find("a", () -> AudioReference.NO_TRACK, () -> hit));
            assertSame(hit, search.find("b", () -> {
                Thread.sleep(10000);
                return null;
            }, () -> hit));
            assertEquals(2L, search.stats().get("fallbackStarts"));
        }
    }

    @Test void sharedSearchReturnsIndependentDelegates() throws Exception {
        try (var search = new YouTubeSearch()) {
            var hit = song(200000);
            var wrapped = new YouTubeTrack(hit.getInfo(), hit.getIdentifier(), hit, null);
            assertNotSame(hit, ((YouTubeTrack)wrapped.makeClone()).getOriginalTrack());
            var calls = new AtomicInteger();
            var started = new CountDownLatch(1);
            Callable<AudioItem> load = () -> {
                calls.incrementAndGet();
                started.countDown();
                Thread.sleep(250);
                return hit;
            };
            var first = CompletableFuture.supplyAsync(() -> search.find("same", load, () -> null));
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertSame(hit, search.find("same", load, () -> null));
            assertSame(hit, first.get());
            assertEquals(1, calls.get());
        }
    }

    @Test void interruptingFirstOfFiftyDoesNotCancelOtherSubscribers() throws Exception {
        var pool = Executors.newFixedThreadPool(50);
        var ready = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var owner = new java.util.concurrent.atomic.AtomicReference<Thread>();
        var hit = song(200000);
        try (var search = new YouTubeSearch()) {
            Callable<AudioItem> load = () -> {
                ready.countDown();
                release.await();
                return hit;
            };
            var first = pool.submit(() -> {
                owner.set(Thread.currentThread());
                assertSame(AudioReference.NO_TRACK, search.find("shared", load, load));
                return Thread.currentThread().isInterrupted();
            });
            assertTrue(ready.await(3, TimeUnit.SECONDS));
            var others = new ArrayList<Future<AudioItem>>();
            for (int i = 0; i < 49; i++) others.add(pool.submit(() -> search.find("shared", load, load)));
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (search.stats().get("joined") < 49 && System.nanoTime() < until) Thread.sleep(5);
            assertEquals(49L, search.stats().get("joined"));
            owner.get().interrupt();
            assertTrue(first.get(1, TimeUnit.SECONDS));
            release.countDown();
            for (var other : others) assertSame(hit, other.get(2, TimeUnit.SECONDS));
            assertEquals(1L, search.stats().get("coldSearches"));
            assertEquals(0L, search.stats().get("failures"));
            assertEquals(0L, search.stats().get("active"));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test void loneCancellationStopsWorkerAndAllowsFreshSearch() throws Exception {
        try (var search = new YouTubeSearch()) {
            var running = new CountDownLatch(1);
            var stopped = new CountDownLatch(1);
            var caller = new Thread(() -> search.find("key", () -> {
                running.countDown();
                try { Thread.sleep(10000); } finally { stopped.countDown(); }
                return null;
            }, () -> null));
            caller.start();
            assertTrue(running.await(2, TimeUnit.SECONDS));
            caller.interrupt();
            caller.join(2000);
            assertFalse(caller.isAlive());
            assertTrue(stopped.await(2, TimeUnit.SECONDS));
            var hit = song(200000);
            assertSame(hit, search.find("key", () -> hit, () -> null));
            assertEquals(1L, search.stats().get("cancelled"));
        }
    }
}
