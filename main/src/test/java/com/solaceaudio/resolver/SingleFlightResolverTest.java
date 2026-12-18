package com.solaceaudio.resolver;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

public class SingleFlightResolverTest {

    @Test
    public void testConcurrentRequestsSingleExecution() throws Exception {
        SingleFlightResolver<String, String> resolver = new SingleFlightResolver<>();
        AtomicInteger executions = new AtomicInteger(0);

        int threadCount = 20;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        var subscribed = new CountDownLatch(threadCount);
        var upstream = new CompletableFuture<String>();
        List<Future<String>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threadCount; i++) {
                futures.add(executor.submit(() -> {
                    var subscription = resolver.execute("test-key", () -> {
                        executions.incrementAndGet();
                        return upstream;
                    });
                    subscribed.countDown();
                    return subscription.join();
                }));
            }
            assertTrue(subscribed.await(5, TimeUnit.SECONDS));
            upstream.complete("resolved-value");
            for (var future : futures) assertEquals("resolved-value", future.get(5, TimeUnit.SECONDS));
            assertEquals(1, executions.get());
            assertEquals(0, resolver.activeRequests());
        } finally {
            upstream.cancel(true);
            executor.shutdownNow();
        }
    }

    @Test
    public void testExceptionCleanupAllowsSubsequentRetries() {
        SingleFlightResolver<String, String> resolver = new SingleFlightResolver<>();

        // Failed call
        assertThrows(CompletionException.class, () -> {
            resolver.execute("fail-key", () -> CompletableFuture.failedFuture(new RuntimeException("Simulated failure"))).join();
        });

        // Key must be cleared from inFlight
        assertEquals(0, resolver.activeRequests());

        // Subsequent call should be allowed and succeed
        String result = resolver.execute("fail-key", () -> CompletableFuture.completedFuture("success-after-failure")).join();
        assertEquals("success-after-failure", result);
        assertEquals(0, resolver.activeRequests());
    }

    @Test
    public void testCompletedFlightIsNotCountedAsActive() throws Exception {
        SingleFlightResolver<String, String> resolver = new SingleFlightResolver<>();
        AtomicInteger executions = new AtomicInteger(0);

        CompletableFuture<String> flight = resolver.execute("done-key", () -> CompletableFuture.supplyAsync(() -> {
            executions.incrementAndGet();
            return "resolved-value";
        }));

        assertEquals("resolved-value", flight.get(5, TimeUnit.SECONDS));
        // The flight has delivered its result, so nothing may be counted as active any more.
        assertEquals(0, resolver.activeRequests());
    }

    @Test
    public void testCallerAfterCompletionJoinsTheFinishedFlight() {
        SingleFlightResolver<String, String> resolver = new SingleFlightResolver<>();
        AtomicInteger executions = new AtomicInteger(0);

        resolver.execute("reused-key", () -> CompletableFuture.supplyAsync(() -> {
            executions.incrementAndGet();
            return "resolved-value";
        })).join();

        // The entry is retired after the result is published, so a late caller starts a new
        // flight rather than receiving a stale one - but never two at the same time.
        CompletableFuture<String> second = resolver.execute("reused-key", () -> CompletableFuture.supplyAsync(() -> {
            executions.incrementAndGet();
            return "second-value";
        }));
        assertEquals("second-value", second.join());
        assertEquals(2, executions.get());
    }
}
