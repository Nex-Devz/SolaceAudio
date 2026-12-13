package com.solaceaudio.resolver;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

public class SingleFlightResolver<K, V> {

    private final ConcurrentHashMap<K, CompletableFuture<V>> inFlight = new ConcurrentHashMap<>();

    public CompletableFuture<V> execute(K key, Supplier<CompletableFuture<V>> supplier) {
        if (key == null) {
            return supplier.get();
        }

        while (true) {
            CompletableFuture<V> existing = inFlight.get(key);
            if (existing != null) {
                return existing;
            }

            CompletableFuture<V> future = new CompletableFuture<>();
            CompletableFuture<V> previous = inFlight.putIfAbsent(key, future);
            if (previous != null) {
                return previous;
            }

            try {
                CompletableFuture<V> supplierFuture = supplier.get();
                supplierFuture.whenComplete((result, throwable) -> {
                    try {
                        if (throwable != null) {
                            future.completeExceptionally(throwable);
                        } else {
                            future.complete(result);
                        }
                    } finally {
                        // Retire the entry only after the result is published, so a caller
                        // arriving in between joins this flight instead of starting a second
                        // upstream resolution for the same key.
                        inFlight.remove(key, future);
                    }
                });
            } catch (Throwable t) {
                inFlight.remove(key, future);
                future.completeExceptionally(t);
            }

            return future;
        }
    }

    /**
     * Counts the requests that have not delivered their result yet. A flight whose future is
     * already done is retired even if its map entry has not been removed yet, so a caller that
     * wakes up on completion never sees the finished request counted as active.
     */
    public int activeRequests() {
        int active = 0;
        for (CompletableFuture<V> future : inFlight.values()) {
            if (!future.isDone()) {
                active++;
            }
        }
        return active;
    }

    public void clear() {
        inFlight.clear();
    }
}
