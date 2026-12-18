package com.solaceaudio.resolver;

import java.util.HashMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** Only in-flight work is shared. Each caller owns a cancellable subscription. */
public class SingleFlightResolver<K, V> {
    private static final class Entry<V> {
        final CompletableFuture<V> result = new CompletableFuture<>();
        int users;
    }
    private final HashMap<K, Entry<V>> running = new HashMap<>();

    private boolean closed;
    public synchronized int activeRequests() {
        return (int) running.values().stream().filter(e -> !e.result.isDone()).count();
    }

    public synchronized void clear() { running.clear(); }

    public void close() {
        java.util.List<Entry<V>> entries;
        synchronized (this) {
            closed = true;
            entries = java.util.List.copyOf(running.values());
            running.clear();
        }
        entries.forEach(e -> e.result.cancel(true));
    }

    public CompletableFuture<V> execute(K key, Supplier<CompletableFuture<V>> start) {
        if (key == null) return start.get();
        Entry<V> entry;
        boolean first;
        synchronized (this) {
            if (closed) return CompletableFuture.failedFuture(new java.util.concurrent.CancellationException());
            entry = running.compute(key, (k, old) -> old == null || old.result.isDone() ? new Entry<>() : old);
            first = entry.users++ == 0;
        }
        var subscriber = entry.result.thenApply(value -> value);
        subscriber.whenComplete((value, error) -> {
            boolean last;
            synchronized (this) {
                last = --entry.users == 0;
                if (last) running.remove(key, entry);
            }
            if (last) entry.result.cancel(true);
        });
        if (first) {
            try {
                var upstream = start.get();
                entry.result.whenComplete((v, error) -> {
                    if (entry.result.isCancelled()) upstream.cancel(true);
                });
                upstream.whenComplete((v, error) -> {
                    if (error == null) entry.result.complete(v);
                    else entry.result.completeExceptionally(error);
                });
            } catch (Throwable failure) {
                entry.result.completeExceptionally(failure);
                if (failure instanceof Error fatal) throw fatal;
            }
        }
        return subscriber;
    }
}
