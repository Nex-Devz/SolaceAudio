package com.solaceaudio.sources.youtube;

import com.sedmelluq.discord.lavaplayer.track.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;
import java.util.Map;

/** Share a cold lookup, never the mutable track returned to a player. */
final class YouTubeSearch implements AutoCloseable {
    private final ConcurrentMap<String, CompletableFuture<AudioItem>> pending = new ConcurrentHashMap<>();
    private final ExecutorService pool = new ThreadPoolExecutor(0, 16, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), r -> {
                Thread thread = new Thread(r, "SolaceAudio-Search");
                thread.setDaemon(true);
                return thread;
            });
    private final LongAdder searches = new LongAdder(), fallbackStarts = new LongAdder(),
            elapsed = new LongAdder(), failures = new LongAdder(), hits = new LongAdder();

    Map<String, Long> stats() {
        return Map.of("coldSearches", searches.sum(), "fallbackStarts", fallbackStarts.sum(),
                "totalSearchMs", elapsed.sum(), "failures", failures.sum(), "cacheHits", hits.sum());
    }

    void hit() { hits.increment(); }

    AudioItem find(String key, Callable<AudioItem> primary, Callable<AudioItem> fallback) {
        var result = new CompletableFuture<AudioItem>();
        var running = pending.putIfAbsent(key, result);
        try {
            if (running != null) return running.get(6, TimeUnit.SECONDS);
            long start = System.nanoTime();
            searches.increment();
            try {
                AudioItem found = race(primary, fallback);
                result.complete(found);
                return found;
            } catch (Exception e) {
                failures.increment();
                result.completeExceptionally(e);
                throw e;
            } finally {
                elapsed.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
                pending.remove(key, result);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Search interrupted");
        } catch (Exception e) {
            throw new IllegalStateException("YouTube search unavailable", e);
        }
    }

    static boolean usable(AudioItem item) {
        return item instanceof AudioTrack || (item instanceof AudioPlaylist list && !list.getTracks().isEmpty());
    }

    private AudioItem race(Callable<AudioItem> primary, Callable<AudioItem> fallback) throws Exception {
        var completions = new ExecutorCompletionService<AudioItem>(pool);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        Future<AudioItem> first = completions.submit(primary);
        Future<AudioItem> second = null;
        Exception error = null;
        try {
            var done = completions.poll(650, TimeUnit.MILLISECONDS);
            int remaining = done == null ? 2 : 1;
            if (done != null) {
                try {
                    AudioItem item = done.get();
                    if (usable(item)) return item;
                } catch (ExecutionException e) { error = e; }
            }
            try {
                second = completions.submit(fallback);
                fallbackStarts.increment();
            } catch (RejectedExecutionException busy) {
                if (done != null) throw busy;
                remaining--;
            }
            while (remaining-- > 0) {
                done = completions.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (done == null) throw new TimeoutException("YouTube search deadline exceeded");
                try {
                    AudioItem item = done.get();
                    if (usable(item)) return item;
                } catch (ExecutionException e) { error = e; }
            }
            if (error != null) throw error;
            return AudioReference.NO_TRACK;
        } finally {
            first.cancel(true);
            if (second != null) second.cancel(true);
        }
    }

    @Override public void close() { pool.shutdownNow(); }
}
