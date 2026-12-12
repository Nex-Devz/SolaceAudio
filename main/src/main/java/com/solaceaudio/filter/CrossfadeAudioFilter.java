package com.solaceaudio.filter;

import com.sedmelluq.discord.lavaplayer.filter.FloatPcmAudioFilter;

/**
 * Overlaps the tail of the current track with the head of the next one.
 *
 * <p>Both streams are mixed with an equal-power gain pair: the current track is scaled by
 * {@code cos(t * PI / 2)} and the next track by {@code sin(t * PI / 2)}, where {@code t} runs
 * from 0 to 1 across the crossfade window. The summed signal is clamped to [-1, 1].
 */
public class CrossfadeAudioFilter implements FloatPcmAudioFilter {

    /** Supplies the PCM of the next track that is faded in. */
    public interface NextPcmSource {

        /** Starts decoding the next track. Called shortly before the window opens. */
        void start();

        /**
         * Reads up to {@code length} frames of the next track into {@code destination}.
         *
         * @return the number of frames actually read; missing frames stay silent
         */
        int read(float[][] destination, int offset, int length);

        /** Releases the underlying resources (the hidden player). */
        void close();
    }

    /** Shape of the fade. */
    public enum Curve {
        /** Equal-power sine/cosine curve - the default. */
        SINUSOIDAL,
        /** Straight line between the two endpoints. */
        LINEAR
    }

    /** Gain law applied on top of the curve. */
    public enum Law {
        /** Keeps the summed power constant: g(current)^2 + g(next)^2 = 1. */
        EQUAL_POWER,
        /** Keeps the summed amplitude constant: g(current) + g(next) = 1. */
        EQUAL_GAIN
    }

    private final FloatPcmAudioFilter downstream;
    private final NextPcmSource nextSource;
    private final int channelCount;
    private final int sampleRate;
    private final long trackDurationMs;
    private final long crossfadeMs;
    private final long preloadAheadMs;
    private final long windowStartMs;
    private final long preloadAtMs;
    private final Curve curve;
    private final Law law;

    private long elapsedMs;
    private boolean nextStarted;
    private float[][] nextBuffer;

    public CrossfadeAudioFilter(FloatPcmAudioFilter downstream,
                                NextPcmSource nextSource,
                                int channelCount,
                                int sampleRate,
                                long trackDurationMs,
                                long crossfadeMs,
                                long preloadAheadMs,
                                Curve curve,
                                Law law) {
        this.downstream = downstream;
        this.nextSource = nextSource;
        this.channelCount = Math.max(1, channelCount);
        this.sampleRate = Math.max(1, sampleRate);
        this.trackDurationMs = trackDurationMs;
        this.crossfadeMs = Math.max(0, crossfadeMs);
        this.preloadAheadMs = Math.max(0, preloadAheadMs);
        this.curve = curve;
        this.law = law;
        this.windowStartMs = trackDurationMs - this.crossfadeMs;
        this.preloadAtMs = this.windowStartMs - this.preloadAheadMs;
    }

    /**
     * Computes the gain pair for a position inside the crossfade window.
     *
     * @param t position inside the window, 0 = window start, 1 = window end
     * @param out receives {gainCurrent, gainNext}
     */
    public static void gains(Curve curve, Law law, double t, float[] out) {
        double gCurrent;
        double gNext;
        if (curve == Curve.LINEAR) {
            gCurrent = 1.0 - t;
            gNext = t;
        } else {
            gCurrent = Math.cos(t * Math.PI / 2.0);
            gNext = Math.sin(t * Math.PI / 2.0);
        }
        double norm = law == Law.EQUAL_GAIN
                ? gCurrent + gNext
                : Math.sqrt(gCurrent * gCurrent + gNext * gNext);
        if (norm > 0) {
            gCurrent /= norm;
            gNext /= norm;
        }
        out[0] = (float) gCurrent;
        out[1] = (float) gNext;
    }

    @Override
    public void process(float[][] input, int offset, int length) throws InterruptedException {
        if (length <= 0 || crossfadeMs <= 0 || trackDurationMs <= 0) {
            downstream.process(input, offset, length);
            return;
        }

        int channels = Math.min(channelCount, input.length);
        int windowFrame = -1;
        for (int i = 0; i < length; i++) {
            long at = elapsedMs + (long) i * 1000L / sampleRate;
            if (!nextStarted && at >= preloadAtMs) {
                nextStarted = true;
                nextSource.start();
            }
            if (at >= windowStartMs) {
                windowFrame = i;
                break;
            }
        }

        if (windowFrame < 0) {
            elapsedMs += (long) length * 1000L / sampleRate;
            downstream.process(input, offset, length);
            return;
        }

        int needed = length - windowFrame;
        if (nextBuffer == null || nextBuffer.length < channels || nextBuffer[0].length < needed) {
            int size = nextBuffer == null ? needed : Math.max(needed, nextBuffer[0].length);
            nextBuffer = new float[channels][size];
        }
        for (int ch = 0; ch < channels; ch++) {
            java.util.Arrays.fill(nextBuffer[ch], 0, needed, 0.0f);
        }
        int read = nextSource.read(nextBuffer, 0, needed);

        float[] gain = new float[2];
        for (int i = windowFrame; i < length; i++) {
            long at = elapsedMs + (long) i * 1000L / sampleRate;
            double t = Math.min(1.0, (at - windowStartMs) / (double) crossfadeMs);
            gains(curve, law, t, gain);
            int nextIndex = i - windowFrame;
            for (int ch = 0; ch < channels; ch++) {
                float current = input[ch][offset + i];
                float next = nextIndex < read ? nextBuffer[ch][nextIndex] : 0.0f;
                float mixed = current * gain[0] + next * gain[1];
                if (mixed > 1.0f) {
                    mixed = 1.0f;
                } else if (mixed < -1.0f) {
                    mixed = -1.0f;
                }
                input[ch][offset + i] = mixed;
            }
        }

        elapsedMs += (long) length * 1000L / sampleRate;
        downstream.process(input, offset, length);
    }

    @Override
    public void seekPerformed(long requestedTime, long providedTime) {
        elapsedMs = providedTime;
        downstream.seekPerformed(requestedTime, providedTime);
    }

    @Override
    public void flush() throws InterruptedException {
        downstream.flush();
    }

    @Override
    public void close() {
        try {
            nextSource.close();
        } finally {
            downstream.close();
        }
    }
}
