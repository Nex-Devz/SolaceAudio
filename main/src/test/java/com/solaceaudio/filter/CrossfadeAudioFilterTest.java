package com.solaceaudio.filter;

import com.sedmelluq.discord.lavaplayer.filter.FloatPcmAudioFilter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrossfadeAudioFilterTest {

    private static final int RATE = 48000;
    private static final int CHANNELS = 2;
    private static final float EPSILON = 1e-5f;

    @Test
    void gainCurveStartsOnTheCurrentTrack() {
        float[] gains = new float[2];
        CrossfadeAudioFilter.gains(CrossfadeAudioFilter.Curve.SINUSOIDAL,
                CrossfadeAudioFilter.Law.EQUAL_POWER, 0.0, gains);

        assertEquals(1.0f, gains[0], EPSILON);
        assertEquals(0.0f, gains[1], EPSILON);
    }

    @Test
    void gainCurveEndsOnTheNextTrack() {
        float[] gains = new float[2];
        CrossfadeAudioFilter.gains(CrossfadeAudioFilter.Curve.SINUSOIDAL,
                CrossfadeAudioFilter.Law.EQUAL_POWER, 1.0, gains);

        assertEquals(0.0f, gains[0], EPSILON);
        assertEquals(1.0f, gains[1], EPSILON);
    }

    @Test
    void gainCurveIsEqualPowerInTheMiddle() {
        float[] gains = new float[2];
        CrossfadeAudioFilter.gains(CrossfadeAudioFilter.Curve.SINUSOIDAL,
                CrossfadeAudioFilter.Law.EQUAL_POWER, 0.5, gains);

        assertEquals((float) Math.sqrt(0.5), gains[0], EPSILON);
        assertEquals((float) Math.sqrt(0.5), gains[1], EPSILON);
    }

    @Test
    void mixesBothStreamsAcrossTheWindow() throws Exception {
        FakeSource source = new FakeSource(0.2f);
        CapturingFilter downstream = new CapturingFilter();
        CrossfadeAudioFilter filter = new CrossfadeAudioFilter(downstream, source, CHANNELS, RATE,
                1200, 500, 0, CrossfadeAudioFilter.Curve.SINUSOIDAL, CrossfadeAudioFilter.Law.EQUAL_POWER);

        float[][] input = new float[CHANNELS][60000];
        for (float[] channel : input) {
            java.util.Arrays.fill(channel, 0.6f);
        }
        filter.process(input, 0, 60000);

        assertTrue(source.started, "the next track must be started before the window opens");
        assertEquals(0.6f, downstream.value(33599), EPSILON, "before the window the current track plays alone");
        assertEquals(0.6f, downstream.value(33600), EPSILON, "the window starts on the current track");
        assertEquals(0.70710678f * 0.8f, downstream.value(45600), EPSILON, "both streams are mixed in the middle");
        assertEquals(0.2f, downstream.value(59999), EPSILON, "the window ends on the next track");
    }

    @Test
    void clampsTheMixedSignalToTheUnitRange() throws Exception {
        FakeSource source = new FakeSource(1.0f);
        CapturingFilter downstream = new CapturingFilter();
        CrossfadeAudioFilter filter = new CrossfadeAudioFilter(downstream, source, CHANNELS, RATE,
                1000, 500, 0, CrossfadeAudioFilter.Curve.SINUSOIDAL, CrossfadeAudioFilter.Law.EQUAL_POWER);

        float[][] input = new float[CHANNELS][RATE];
        for (float[] channel : input) {
            java.util.Arrays.fill(channel, 1.0f);
        }
        filter.process(input, 0, RATE);

        assertEquals(1.0f, downstream.value(36000), EPSILON);
    }

    private static final class FakeSource implements CrossfadeAudioFilter.NextPcmSource {

        private final float value;
        private boolean started;

        FakeSource(float value) {
            this.value = value;
        }

        @Override
        public void start() {
            started = true;
        }

        @Override
        public int read(float[][] destination, int offset, int length) {
            for (float[] channel : destination) {
                java.util.Arrays.fill(channel, offset, offset + length, value);
            }
            return length;
        }

        @Override
        public void close() {
        }
    }

    private static final class CapturingFilter implements FloatPcmAudioFilter {

        private float[][] captured;

        @Override
        public void process(float[][] input, int offset, int length) {
            captured = input;
        }

        float value(int frame) {
            return captured[0][frame];
        }

        @Override
        public void seekPerformed(long requestedTime, long providedTime) {
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }
}
