package com.solaceaudio.filter;

import com.sedmelluq.discord.lavaplayer.filter.AudioFilter;
import com.sedmelluq.discord.lavaplayer.filter.FloatPcmAudioFilter;
import com.sedmelluq.discord.lavaplayer.filter.PcmFilterFactory;
import com.sedmelluq.discord.lavaplayer.filter.UniversalPcmAudioFilter;
import com.sedmelluq.discord.lavaplayer.format.AudioDataFormat;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.tools.io.MessageInput;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.DecodedTrackHolder;
import dev.arbjerg.lavalink.api.IPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-guild state for the crossfade: the Lavalink player, the hidden player that decodes the
 * next track, and the PCM of that next track waiting to be mixed in.
 */
public class CrossfadeRegistry {

    private static final Logger log = LoggerFactory.getLogger(CrossfadeRegistry.class);

    private final Map<Long, Entry> entries = new ConcurrentHashMap<>();
    private volatile AudioPlayerManager manager;

    public void setManager(AudioPlayerManager manager) {
        this.manager = manager;
    }

    public void onNewPlayer(IPlayer player) {
        entries.computeIfAbsent(player.getGuildId(), Entry::new).player = player;
    }

    public void onDestroyPlayer(IPlayer player) {
        Entry entry = entries.remove(player.getGuildId());
        if (entry != null) {
            entry.close();
        }
    }

    public Entry entry(long guildId) {
        return entries.get(guildId);
    }

    /**
     * Decodes the next track and arms a hidden player that feeds the crossfade window.
     *
     * @param encodedTrack the next track, encoded the way Lavalink encodes tracks
     * @return the armed entry, or {@code null} when the next track cannot be used
     */
    public Entry prepare(long guildId,
                         AudioDataFormat format,
                         long durationMs,
                         long crossfadeMs,
                         long preloadAheadMs,
                         CrossfadeAudioFilter.Curve curve,
                         CrossfadeAudioFilter.Law law,
                         byte[] encodedTrack) {
        AudioPlayerManager audioManager = this.manager;
        if (audioManager == null || encodedTrack == null || encodedTrack.length == 0) {
            return null;
        }

        AudioTrack nextTrack;
        try {
            DecodedTrackHolder holder = audioManager.decodeTrack(new MessageInput(new ByteArrayInputStream(encodedTrack)));
            nextTrack = holder.decodedTrack;
        } catch (Exception e) {
            log.warn("Crossfade: could not decode the next track for guild {}: {}", guildId, e.toString());
            return null;
        }
        if (nextTrack == null) {
            log.warn("Crossfade: the next track for guild {} could not be decoded", guildId);
            return null;
        }
        long length = nextTrack.getInfo().length;
        if (length <= 0 || length == Long.MAX_VALUE) {
            log.warn("Crossfade: the next track for guild {} is a live stream, skipping", guildId);
            return null;
        }

        int capacityFrames = (int) Math.min(Integer.MAX_VALUE,
                ((crossfadeMs + preloadAheadMs + 500L) * format.sampleRate) / 1000L);
        PcmRing ring = new PcmRing(Math.max(capacityFrames, format.chunkSampleCount * 4), format.channelCount);

        AudioPlayer hidden = audioManager.createPlayer();
        hidden.setFilterFactory(new CaptureFactory(ring));
        // The hidden player must be able to decode at least as far ahead as the ring holds,
        // otherwise it stalls on its own frame buffer before the crossfade window opens.
        hidden.setFrameBufferDuration((int) Math.min(Integer.MAX_VALUE, crossfadeMs + preloadAheadMs + 1000L));

        Entry previous = entries.get(guildId);
        Entry entry = new Entry(guildId);
        if (previous != null) {
            entry.player = previous.player;
        }
        entries.put(guildId, entry);
        if (previous != null) {
            previous.close();
        }

        entry.nextTrack = nextTrack;
        entry.hiddenPlayer = hidden;
        entry.ring = ring;
        entry.durationMs = durationMs;
        entry.crossfadeMs = crossfadeMs;
        entry.preloadAheadMs = preloadAheadMs;
        entry.curve = curve;
        entry.law = law;
        entry.armed = true;
        return entry;
    }

    /** Crossfade state of a single guild. */
    public static final class Entry implements CrossfadeAudioFilter.NextPcmSource {

        private final long guildId;
        private volatile IPlayer player;
        private volatile AudioPlayer hiddenPlayer;
        private volatile AudioTrack nextTrack;
        private volatile PcmRing ring;
        private volatile long durationMs;
        private volatile long crossfadeMs;
        private volatile long preloadAheadMs;
        private volatile CrossfadeAudioFilter.Curve curve = CrossfadeAudioFilter.Curve.SINUSOIDAL;
        private volatile CrossfadeAudioFilter.Law law = CrossfadeAudioFilter.Law.EQUAL_POWER;
        private volatile boolean armed;
        private volatile boolean started;
        private volatile boolean closed;

        Entry(long guildId) {
            this.guildId = guildId;
        }

        public long guildId() {
            return guildId;
        }

        public IPlayer player() {
            return player;
        }

        public AudioTrack nextTrack() {
            return nextTrack;
        }

        public AudioPlayer hiddenPlayer() {
            return hiddenPlayer;
        }

        public boolean isArmed() {
            return armed;
        }

        public long durationMs() {
            return durationMs;
        }

        public long crossfadeMs() {
            return crossfadeMs;
        }

        public long preloadAheadMs() {
            return preloadAheadMs;
        }

        public CrossfadeAudioFilter.Curve curve() {
            return curve;
        }

        public CrossfadeAudioFilter.Law law() {
            return law;
        }

        @Override
        public void start() {
            if (started || closed) {
                return;
            }
            started = true;
            AudioPlayer hidden = this.hiddenPlayer;
            AudioTrack track = this.nextTrack;
            if (hidden == null || track == null) {
                return;
            }
            try {
                hidden.startTrack(track, false);
            } catch (Exception e) {
                log.warn("Crossfade: could not start the next track for guild {}: {}", guildId, e.toString());
            }
        }

        @Override
        public int read(float[][] destination, int offset, int length) {
            PcmRing current = this.ring;
            return current == null ? 0 : current.read(destination, offset, length);
        }

        @Override
        public void close() {
            closeHiddenPlayer();
        }

        private synchronized void closeHiddenPlayer() {
            AudioPlayer hidden = this.hiddenPlayer;
            PcmRing current = this.ring;
            this.hiddenPlayer = null;
            this.nextTrack = null;
            this.ring = null;
            this.armed = false;
            this.started = false;
            if (current != null) {
                current.close();
            }
            if (hidden != null) {
                try {
                    hidden.destroy();
                } catch (Exception ignored) {
                    // The hidden player is already gone - nothing to release.
                }
            }
        }
    }

    /** Feeds the decoded PCM of the hidden player into a ring buffer. */
    private static final class CaptureFactory implements PcmFilterFactory {

        private final PcmRing ring;

        CaptureFactory(PcmRing ring) {
            this.ring = ring;
        }

        @Override
        public List<AudioFilter> buildChain(AudioTrack track, AudioDataFormat format, UniversalPcmAudioFilter output) {
            return List.of(new CaptureFilter(output, ring));
        }
    }

    private static final class CaptureFilter implements FloatPcmAudioFilter {

        private final FloatPcmAudioFilter downstream;
        private final PcmRing ring;

        CaptureFilter(FloatPcmAudioFilter downstream, PcmRing ring) {
            this.downstream = downstream;
            this.ring = ring;
        }

        @Override
        public void process(float[][] input, int offset, int length) throws InterruptedException {
            if (input.length == ring.channelCount()) {
                ring.write(input, offset, length);
            }
            downstream.process(input, offset, length);
        }

        @Override
        public void flush() throws InterruptedException {
            downstream.flush();
        }

        @Override
        public void seekPerformed(long requestedTime, long providedTime) {
            downstream.seekPerformed(requestedTime, providedTime);
        }

        @Override
        public void close() {
            downstream.close();
        }
    }

    /**
     * Bounded FIFO of interleaved PCM frames. The hidden player blocks once the buffer is full,
     * which keeps the next track decoded exactly as far ahead as the crossfade needs it.
     */
    private static final class PcmRing {

        private final float[] data;
        private final int channelCount;
        private final int capacityFrames;
        private int readPos;
        private int writePos;
        private int size;
        private boolean closed;

        PcmRing(int capacityFrames, int channelCount) {
            this.capacityFrames = capacityFrames;
            this.channelCount = channelCount;
            this.data = new float[capacityFrames * channelCount];
        }

        int channelCount() {
            return channelCount;
        }

        synchronized boolean write(float[][] source, int offset, int length) throws InterruptedException {
            if (closed || length <= 0) {
                return false;
            }
            while (size + length > capacityFrames && !closed) {
                wait();
            }
            if (closed) {
                return false;
            }
            for (int frame = 0; frame < length; frame++) {
                int base = writePos * channelCount;
                for (int ch = 0; ch < channelCount; ch++) {
                    data[base + ch] = source[ch][offset + frame];
                }
                writePos = (writePos + 1) % capacityFrames;
            }
            size += length;
            notifyAll();
            return true;
        }

        synchronized int read(float[][] destination, int offset, int maxFrames) {
            int frames = Math.min(size, maxFrames);
            int channels = Math.min(channelCount, destination.length);
            for (int frame = 0; frame < frames; frame++) {
                int base = readPos * channelCount;
                for (int ch = 0; ch < channels; ch++) {
                    destination[ch][offset + frame] = data[base + ch];
                }
                readPos = (readPos + 1) % capacityFrames;
            }
            size -= frames;
            notifyAll();
            return frames;
        }

        synchronized void close() {
            closed = true;
            notifyAll();
        }
    }
}
