package com.solaceaudio.sources.youtube;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.*;
import com.sedmelluq.discord.lavaplayer.track.playback.LocalAudioTrackExecutor;
import com.sedmelluq.discord.lavaplayer.container.matroska.MatroskaAudioTrack;
import com.sedmelluq.discord.lavaplayer.container.mpeg.MpegAudioTrack;
import com.sedmelluq.discord.lavaplayer.tools.io.NonSeekableInputStream;
import com.solaceaudio.resolver.AudioMirrorTrack;
import com.solaceaudio.resolver.TrackResolutionEngine;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.net.http.HttpClient;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class YouTubeTrack extends DelegatedAudioTrack {

    private static final Logger log = LoggerFactory.getLogger(YouTubeTrack.class);
    private static final String DEFAULT_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private final YouTubeSourceManager sourceManager;
    private final String videoId;
    private final AudioTrack originalTrack;

    public YouTubeTrack(AudioTrackInfo trackInfo, String videoId, AudioTrack originalTrack,
            YouTubeSourceManager sourceManager) {
        super(trackInfo);
        this.videoId = videoId;
        this.originalTrack = originalTrack;
        this.sourceManager = sourceManager;
    }

    public AudioTrack getOriginalTrack() {
        return originalTrack;
    }

    public String getVideoId() {
        return videoId;
    }

    @Override
    public void process(LocalAudioTrackExecutor executor) throws Exception {
        if (sourceManager != null && sourceManager.getSponsorBlockManager() != null) {
            try {
                sourceManager.getCacheExecutor().submit(() -> sourceManager.getSponsorBlockManager().getSegments(videoId));
            } catch (Exception ignored) {}
        }

        if (tryCachedPlayback(executor)) {
            return;
        }

        Exception directException = null;

        if (originalTrack instanceof InternalAudioTrack fallback) {
            try {
                processDelegate(fallback, executor);
                return;
            } catch (Exception e) {
                TrackResolutionEngine.checkRetry(executor, e);
                directException = e;
            }
        }

        if (sourceManager != null && sourceManager.getProxyHandler() != null) {
            try {
                if (tryProxyStream(executor)) {
                    return;
                }
            } catch (Exception e) {
                TrackResolutionEngine.checkRetry(executor, e);
                directException = e;
            }
        }

        if (sourceManager.isMirror() && !trackInfo.isStream && tryMirrorFallback(executor)) {
            return;
        }

        throw new FriendlyException(
                "All playback attempts failed for YouTube track " + videoId,
                FriendlyException.Severity.SUSPICIOUS,
                directException != null ? directException : new RuntimeException("Video " + videoId));
    }

    private void decode(InputStream input, boolean webm, LocalAudioTrackExecutor executor) throws Exception {
        try (var stream = new NonSeekableInputStream(input)) {
            if (webm) processDelegate(new MatroskaAudioTrack(trackInfo, stream), executor);
            else processDelegate(new MpegAudioTrack(trackInfo, stream), executor);
        }
    }

    private boolean tryCachedPlayback(LocalAudioTrackExecutor executor) throws Exception {
        if (!sourceManager.isLocalDiskCache() || trackInfo.isStream) return false;
        for (boolean webm : new boolean[]{true, false}) {
            Path file = MediaCache.path(sourceManager.getDiskCachePath(), videoId, webm);
            if (!MediaCache.valid(file)) continue;
            try (var input = Files.newInputStream(file)) {
                decode(input, webm, executor);
                return true;
            } catch (Exception e) {
                TrackResolutionEngine.checkRetry(executor, e);
                try { Files.deleteIfExists(Path.of(file + ".sha256")); } catch (java.io.IOException ignored) {}
            }
        }
        return false;
    }

    private boolean tryProxyStream(LocalAudioTrackExecutor executor) throws Exception {
        YouTubeProxyHandler.StreamResult stream = sourceManager.getProxyHandler().getStream(videoId);
        if (stream == null || stream.url == null || stream.url.isEmpty()) {
            return false;
        }

        HttpClient client = sourceManager.getProxyHandler().getHttpClient();
        boolean played = attemptStream(client, stream, executor);
        if (!played) {
            // Mid-stream or initial failure on cached stream: invalidate and retry once with fresh stream
            sourceManager.getProxyHandler().invalidateStream(videoId);
            YouTubeProxyHandler.StreamResult freshStream = sourceManager.getProxyHandler().getStream(videoId);
            if (freshStream != null && freshStream.url != null && !freshStream.url.equals(stream.url)) {
                log.debug("Retrying track {} with fresh stream after fallback exhaustion", videoId);
                played = attemptStream(client, freshStream, executor);
            }
        }
        return played;
    }

    private boolean attemptStream(HttpClient client, YouTubeProxyHandler.StreamResult first,
                                  LocalAudioTrackExecutor executor) throws Exception {
        for (int index = -1; index < first.alternatives.size(); index++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            var format = index < 0 ? first : first.alternatives.get(index).get();
            if (format == null) continue;
            boolean webm = format.mimeType.startsWith("audio/webm");
            if (!webm && !format.mimeType.startsWith("audio/mp4")) continue;
            boolean known = trackInfo.length > 0 && trackInfo.length != Long.MAX_VALUE && !trackInfo.isStream;
            if (known && format.duration > 0 && Math.abs(format.duration - trackInfo.length) > 5000) continue;
            String agent = format.userAgent == null || format.userAgent.isBlank() ? DEFAULT_UA : format.userAgent;
            var media = new RangeStream(client, format.url, agent, format.length);
            try (media) {
                media.open();
                sourceManager.watch(media);
                Path destination = sourceManager.isLocalDiskCache() && known && format.duration > 0
                        ? MediaCache.path(sourceManager.getDiskCachePath(), videoId, webm) : null;
                try (var cache = new MediaCache(media, destination, format.length)) {
                    // Keep ownership of the tee until the decoder returns normally.
                    decode(new java.io.FilterInputStream(cache) {
                        @Override public void close() {}
                    }, webm, executor);
                    if (cache.commit()) sourceManager.enforceLruDiskCacheQuota(destination.getParent().toFile());
                    return true;
                }
            } catch (Exception e) {
                TrackResolutionEngine.checkRetry(executor, e);
                log.debug("Media failure on {} at {} bps, status {}", format.source, format.bitrate, media.status);
                if (media.status == 403 || media.status == 429 || media.status == 401) {
                    sourceManager.getProxyHandler().recordClientFailure(format.source, 60_000L);
                    if (media.status == 429) break;
                }
            }
        }
        return false;
    }

    private boolean tryMirrorFallback(LocalAudioTrackExecutor executor) throws Exception {
        if (sourceManager.getAudioPlayerManager() == null) return false;
        AudioPlayerManager manager = sourceManager.getAudioPlayerManager().apply(null);
        if (manager == null) return false;
        return sourceManager.mirrorEngine().resolve(this, key -> AudioMirrorTrack.load(manager, key),
                candidate -> {
                    candidate.setUserData(getUserData());
                    processDelegate(candidate, executor);
                }, true, executor) != AudioReference.NO_TRACK;
    }

    @Override
    public AudioSourceManager getSourceManager() {
        return sourceManager;
    }

    @Override
    protected AudioTrack makeShallowClone() {
        return new YouTubeTrack(trackInfo, videoId, originalTrack == null ? null : originalTrack.makeClone(), sourceManager);
    }
}
