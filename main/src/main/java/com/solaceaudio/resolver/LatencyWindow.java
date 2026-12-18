package com.solaceaudio.resolver;

import java.util.Arrays;

public final class LatencyWindow {
    private final long[] samples = new long[512];
    private int next, count;

    public synchronized void add(long ms) {
        samples[next] = ms;
        next = (next + 1) % samples.length;
        count = Math.min(count + 1, samples.length);
    }

    public synchronized long percentile(int percent) {
        if (count == 0) return 0;
        long[] sorted = Arrays.copyOf(samples, count);
        Arrays.sort(sorted);
        return sorted[(percent * count - 1) / 100];
    }
}
