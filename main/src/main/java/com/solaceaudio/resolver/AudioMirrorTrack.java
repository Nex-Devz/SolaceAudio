package com.solaceaudio.resolver;

import com.solaceaudio.model.SolaceAudioTrack;
import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.tools.io.PersistentHttpStream;
import com.sedmelluq.discord.lavaplayer.tools.io.SeekableInputStream;
import com.sedmelluq.discord.lavaplayer.track.*;
import com.sedmelluq.discord.lavaplayer.track.playback.LocalAudioTrackExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.util.concurrent.CompletableFuture;

public abstract class AudioMirrorTrack extends SolaceAudioTrack {

    private static final Logger log = LoggerFactory.getLogger(AudioMirrorTrack.class);

    protected final MirroringSourceManager sourceManager;

    public AudioMirrorTrack(AudioTrackInfo trackInfo, String albumName, String albumUrl, String artistUrl,
                            String artistArtworkUrl, String previewUrl, boolean preview,
                            MirroringSourceManager sourceManager) {
        super(trackInfo, albumName, albumUrl, artistUrl, artistArtworkUrl, previewUrl, preview);
        this.sourceManager = sourceManager;
    }

    protected abstract InternalAudioTrack createInternalTrack(AudioTrackInfo info, SeekableInputStream stream);

    @Override
    public void process(LocalAudioTrackExecutor executor) throws Exception {
        if (this.preview) {
            if (this.previewUrl == null || this.previewUrl.isBlank()) {
                throw new FriendlyException("No preview stream URL available for track", FriendlyException.Severity.COMMON, null);
            }
            try (var httpInterface = this.sourceManager.getHttpInterface()) {
                try (var stream = new PersistentHttpStream(httpInterface, new URI(this.previewUrl), com.sedmelluq.discord.lavaplayer.tools.Units.CONTENT_LENGTH_UNKNOWN)) {
                    processDelegate(createInternalTrack(this.trackInfo, stream), executor);
                }
            }
            return;
        }

        var resolver = this.sourceManager.getResolver();
        if (resolver instanceof TrackResolutionEngine engine) {
            engine.play(this, executor);
            return;
        }
        AudioItem resolved = resolver.apply(this);

        if (resolved instanceof AudioPlaylist playlist) {
            var tracks = playlist.getTracks();
            if (tracks.isEmpty()) {
                throw new TrackResolutionException("Mirror search returned empty results for " + describeTrack());
            }
            CandidateScorer.Decision decision = CandidateScorer.selectBestDecision(this.trackInfo, tracks);
            resolved = decision.selected();
            if (resolved == null) {
                throw new TrackResolutionException("No acceptable version found for " + describeTrack()
                        + (decision.rejected().isEmpty() ? "" : " — rejected: " + String.join("; ", decision.rejected())));
            }
        }

        if (resolved instanceof AudioTrack mirror) {
            if (mirror == this) {
                throw new TrackResolutionException("Mirror resolution returned the source track itself for " + describeTrack());
            }
            mirror.setUserData(this.getUserData());
            log.debug("Mirroring resolved '{}' via {}", this.trackInfo.title, describeSource(mirror));
            if (mirror instanceof InternalAudioTrack internalTrack) {
                processDelegate(internalTrack, executor);
                return;
            }
            // Every lavaplayer/plugin track extends DelegatedAudioTrack and is therefore an
            // InternalAudioTrack; a bare AudioTrack cannot be executed and must fail loudly
            // instead of silently playing nothing.
            throw new TrackResolutionException("Resolved mirror for " + describeTrack() + " from "
                    + describeSource(mirror) + " is not executable (not an InternalAudioTrack)");
        }

        throw new TrackResolutionException("Unable to resolve a playable mirror for " + describeTrack());
    }

    void playResolved(InternalAudioTrack track, LocalAudioTrackExecutor executor) throws Exception {
        track.setUserData(getUserData());
        processDelegate(track, executor);
    }

    private String describeTrack() {
        StringBuilder builder = new StringBuilder("'").append(this.trackInfo.title).append("'");
        if (this.trackInfo.author != null && !this.trackInfo.author.isBlank()) {
            builder.append(" by '").append(this.trackInfo.author).append('\'');
        }
        if (this.trackInfo.isrc != null && !this.trackInfo.isrc.isBlank()) {
            builder.append(" (isrc=").append(this.trackInfo.isrc).append(')');
        }
        return builder.toString();
    }

    private static String describeSource(AudioTrack track) {
        try {
            var manager = track.getSourceManager();
            return manager != null ? manager.getSourceName() : "unknown";
        } catch (Exception ignored) {
            return "unknown";
        }
    }

    public CompletableFuture<AudioItem> resolveFromProviderAsync(String identifier) {
        return load(sourceManager.getAudioPlayerManager(), identifier);
    }

    public static CompletableFuture<AudioItem> load(com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager manager,
                                                    String identifier) {
        return LOOKUPS.execute(new Key(manager, identifier), () -> loadDirect(manager, identifier));
    }

    private record Key(com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager manager, String identifier) {}
    private static final SingleFlightResolver<Key, AudioItem> LOOKUPS = new SingleFlightResolver<>();
    static final class ProviderReference extends AudioReference {
        ProviderReference(String key) { super(key, null); }
    }

    private static CompletableFuture<AudioItem> loadDirect(
            com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager manager, String identifier) {
        var future = new CompletableFuture<AudioItem>();
        var loading = manager.loadItem(new ProviderReference(identifier), new AudioLoadResultHandler() {
            @Override
            public void trackLoaded(AudioTrack track) {
                future.complete(track);
            }

            @Override
            public void playlistLoaded(AudioPlaylist playlist) {
                future.complete(playlist);
            }

            @Override
            public void noMatches() {
                future.complete(AudioReference.NO_TRACK);
            }

            @Override
            public void loadFailed(FriendlyException exception) {
                future.completeExceptionally(exception);
            }
        });

        future.whenComplete((item, failure) -> {
            if (future.isCancelled() && loading != null) loading.cancel(true);
        });
        return future;
    }

    public AudioItem resolveFromProvider(String identifier) {
        var subscription = resolveFromProviderAsync(identifier);
        try {
            return subscription.get(3500, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException |
                 java.util.concurrent.CancellationException failure) {
            log.debug("Provider unavailable ({})", failure.getClass().getSimpleName());
        } finally {
            subscription.cancel(true);
        }
        return AudioReference.NO_TRACK;
    }

    @Override
    public com.sedmelluq.discord.lavaplayer.source.AudioSourceManager getSourceManager() {
        return (com.sedmelluq.discord.lavaplayer.source.AudioSourceManager) this.sourceManager;
    }
}


