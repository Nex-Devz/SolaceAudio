package com.solaceaudio.sources.youtube;

import com.sedmelluq.discord.lavaplayer.track.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;
import java.util.Map;

/** Share a cold lookup, never the mutable track returned to a player. */
final class YouTubeSearch implements AutoCloseable {
    private final com.solaceaudio.resolver.SingleFlightResolver<String, AudioItem> pending =
            new com.solaceaudio.resolver.SingleFlightResolver<>();
    private final ExecutorService coordinators = new ThreadPoolExecutor(0, 16, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), r -> {
                Thread thread = new Thread(r, "SolaceAudio-SearchCoordinator");
                thread.setDaemon(true);
                return thread;
            });
    private final LongAdder cancelled = new LongAdder(), joined = new LongAdder();
    private final com.solaceaudio.resolver.LatencyWindow times = new com.solaceaudio.resolver.LatencyWindow();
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
                "totalSearchMs", elapsed.sum(), "failures", failures.sum(), "cacheHits", hits.sum(),
                "cancelled", cancelled.sum(), "active", (long) pending.activeRequests(), "joined", joined.sum(),
                "p50Ms", times.percentile(50), "p95Ms", times.percentile(95));
    }

    void hit() { hits.increment(); }

    AudioItem find(String key, Callable<AudioItem> primary, Callable<AudioItem> fallback) {
        if (Thread.currentThread().isInterrupted()) return AudioReference.NO_TRACK;
        boolean[] owner = {false};
        var subscription = pending.execute(key, () -> {
            owner[0] = true;
            var result = new CompletableFuture<AudioItem>();
            var task = coordinators.submit(() -> {
                long start = System.nanoTime();
                searches.increment();
                try {
                    result.complete(race(primary, fallback));
                } catch (Throwable e) {
                    result.completeExceptionally(e);
                    if (e instanceof Error fatal) throw fatal;
                } finally {
                    long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                    elapsed.add(ms);
                    if (!result.isCancelled()) times.add(ms);
                }
            });
            result.whenComplete((v, e) -> { if (result.isCancelled()) task.cancel(true); });
            return result;
        });
        if (!owner[0]) joined.increment();
        try {
            return subscription.get(6, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            cancelled.increment();
            Thread.currentThread().interrupt();
            return AudioReference.NO_TRACK;
        } catch (CancellationException e) {
            cancelled.increment();
            return AudioReference.NO_TRACK;
        } catch (ExecutionException | TimeoutException e) {
            if (e.getCause() instanceof CancellationException) {
                cancelled.increment();
                return AudioReference.NO_TRACK;
            }
            failures.increment();
            throw new IllegalStateException("YouTube search unavailable", e);
        } finally {
            subscription.cancel(true);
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

    @Override public void close() { pending.close(); coordinators.shutdownNow(); pool.shutdownNow(); }
}
