package com.solaceaudio.sources.youtube.sponsorblock;

import com.sedmelluq.discord.lavaplayer.player.AudioConfiguration;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import com.sedmelluq.discord.lavaplayer.track.playback.*;
import com.solaceaudio.resolver.PlaybackStats;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * Omit complete frames at the decoder boundary. No remote seeks, audio edits or
 * player markers. The original buffer still owns timing, filters and termination.
 */
public final class SponsorFrameBuffer implements AudioFrameBuffer {
    private final AudioFrameBuffer delegate;
    private volatile Playback current;

    SponsorFrameBuffer(AudioFrameBuffer delegate) { this.delegate = delegate; }

    public static void install(AudioConfiguration config) {
        var factory = config.getFrameBufferFactory();
        config.setFrameBufferFactory((size, format, stopping) -> {
            var buffer = factory.create(size, format, stopping);
            return buffer instanceof SponsorFrameBuffer ? buffer : new SponsorFrameBuffer(buffer);
        });
    }

    public static Playback bind(AudioFrameBuffer buffer, SponsorBlockManager manager,
                                String id, AudioTrackInfo info) {
        if (!(buffer instanceof SponsorFrameBuffer target) || !manager.isEnabled() || info.isStream ||
                info.length <= 0 || info.length == Long.MAX_VALUE) return null;
        var playback = new Playback(target);
        target.current = playback;
        manager.prepare(id, info.length, playback);
        return playback;
    }

    public static final class Playback implements AutoCloseable {
        private final SponsorFrameBuffer owner;
        private volatile List<SponsorBlockManager.Segment> ranges = List.of();
        private BooleanSupplier enabled;
        private int index;
        private long previous = -1;
        private boolean skipping;

        Playback(SponsorFrameBuffer owner) { this.owner = owner; }

        void activate(BooleanSupplier enabled, List<SponsorBlockManager.Segment> ranges) {
            this.enabled = enabled;
            this.ranges = ranges;
        }

        boolean omit(AudioFrame frame) {
            var segments = ranges;
            if (segments.isEmpty() || !enabled.getAsBoolean() || frame.isTerminator()) return false;
            long time = frame.getTimecode();
            if (time < previous) index = 0;
            previous = time;
            while (index < segments.size() && time >= segments.get(index).endMs()) index++;
            boolean inside = false;
            if (index < segments.size()) {
                var range = segments.get(index);
                long frameMs = frame.getFormat().frameDuration();
                inside = frameMs > 0 && time >= range.startMs() && time <= range.endMs() - frameMs;
            }
            if (inside && !skipping) PlaybackStats.count("sponsorBlock.skippedRanges");
            skipping = inside;
            return inside;
        }

        @Override public void close() {
            if (owner.current == this) owner.current = null;
        }
    }

    @Override public void consume(AudioFrame frame) throws InterruptedException {
        var playback = current;
        if (playback != null && !Thread.currentThread().isInterrupted() && playback.omit(frame)) return;
        delegate.consume(frame);
    }

    @Override public void rebuild(AudioFrameRebuilder rebuilder) { delegate.rebuild(rebuilder); }
    @Override public int getRemainingCapacity() { return delegate.getRemainingCapacity(); }
    @Override public int getFullCapacity() { return delegate.getFullCapacity(); }
    @Override public void waitForTermination() throws InterruptedException { delegate.waitForTermination(); }
    @Override public void setTerminateOnEmpty() { delegate.setTerminateOnEmpty(); }
    @Override public void setClearOnInsert() { delegate.setClearOnInsert(); }
    @Override public boolean hasClearOnInsert() { return delegate.hasClearOnInsert(); }
    @Override public void clear() { delegate.clear(); }
    @Override public void lockBuffer() { delegate.lockBuffer(); }
    @Override public boolean hasReceivedFrames() { return delegate.hasReceivedFrames(); }
    @Override public Long getLastInputTimecode() { return delegate.getLastInputTimecode(); }
    @Override public AudioFrame provide() { return delegate.provide(); }
    @Override public boolean provide(MutableAudioFrame frame) { return delegate.provide(frame); }
    @Override public AudioFrame provide(long timeout, TimeUnit unit) throws TimeoutException, InterruptedException {
        return delegate.provide(timeout, unit);
    }
    @Override public boolean provide(MutableAudioFrame frame, long timeout, TimeUnit unit)
            throws TimeoutException, InterruptedException {
        return delegate.provide(frame, timeout, unit);
    }
}
