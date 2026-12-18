package com.solaceaudio.resolver;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.event.*;
import com.sedmelluq.discord.lavaplayer.track.*;
import com.sedmelluq.discord.lavaplayer.track.playback.LocalAudioTrackExecutor;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;

/** Aggregate diagnostics only. No track names, URLs, guilds or query strings. */
public final class PlaybackStats implements AudioEventListener, AutoCloseable {
    private static final Map<String, LongAdder> counters = new ConcurrentHashMap<>();
    private static final LatencyWindow firstFrame = new LatencyWindow();
    private final Map<AudioPlayer, Start> waiting = new ConcurrentHashMap<>();
    private final Set<AudioPlayer> attached = new HashSet<>();
    private boolean closed;
    private record Start(AudioTrack track, long time) {}
    private final ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "SolaceAudio-FirstFrame");
        thread.setDaemon(true);
        return thread;
    });

    public PlaybackStats() {
        sampler.scheduleWithFixedDelay(() -> waiting.forEach((player, start) -> {
            try {
                if (start.track instanceof InternalAudioTrack track &&
                        track.getActiveExecutor() instanceof LocalAudioTrackExecutor local &&
                        local.getAudioBuffer().hasReceivedFrames() && waiting.remove(player, start)) {
                    firstFrame.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start.time));
                    count("firstFrameSamples");
                }
            } catch (RuntimeException failure) {
                waiting.remove(player, start);
                count("samplingError");
            }
        }), 50, 50, TimeUnit.MILLISECONDS);
    }

    public static void count(String event) {
        counters.computeIfAbsent(event, k -> new LongAdder()).increment();
    }

    public static Map<String, Long> snapshot() {
        Map<String, Long> values = new TreeMap<>();
        counters.forEach((k, v) -> values.put(k, v.sum()));
        values.put("firstFrameP50Ms", firstFrame.percentile(50));
        values.put("firstFrameP95Ms", firstFrame.percentile(95));
        return values;
    }

    public synchronized void attach(AudioPlayer player) {
        if (!closed && attached.add(player)) player.addListener(this);
    }

    public synchronized void detach(AudioPlayer player) {
        attached.remove(player);
        player.removeListener(this);
        waiting.remove(player);
    }

    static boolean shortEnd(AudioTrackInfo info, long position) {
        return !info.isStream && info.length >= 30000 && info.length != Long.MAX_VALUE &&
                position > 0 && info.length - position > Math.max(5000, info.length / 20);
    }

    @Override public void onEvent(AudioEvent event) {
        if (event instanceof TrackStartEvent start) {
            synchronized (this) {
                if (attached.contains(event.player)) waiting.put(event.player, new Start(start.track, System.nanoTime()));
            }
        } else if (event instanceof TrackEndEvent end) {
            waiting.computeIfPresent(event.player, (key, value) -> value.track == end.track ? null : value);
            count("end." + end.endReason.name());
            // Diagnostic only. Filters, intentional clips and seeks may affect the position.
            if (end.endReason == AudioTrackEndReason.FINISHED && shortEnd(end.track.getInfo(), end.track.getPosition()))
                count("possibleShortEnd");
        } else if (event instanceof TrackExceptionEvent) count("playbackError");
        else if (event instanceof TrackStuckEvent) count("stuck");
    }

    @Override public synchronized void close() {
        closed = true;
        for (var player : Set.copyOf(attached)) detach(player);
        sampler.shutdownNow();
        waiting.clear();
    }
}
