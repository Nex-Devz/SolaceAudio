package com.solaceaudio.resolver;

import com.sedmelluq.discord.lavaplayer.track.AudioItem;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioReference;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;

import com.sedmelluq.discord.lavaplayer.track.InternalAudioTrack;
import com.sedmelluq.discord.lavaplayer.track.playback.LocalAudioTrackExecutor;
import com.solaceaudio.model.SolaceAudioTrack;
import com.solaceaudio.sources.youtube.YouTubeTrack;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

import java.util.regex.Pattern;

public class TrackResolutionEngine implements TrackResolutionHandler {

    private static final Set<String> INDIRECT = Set.of("spsearch", "amsearch", "shsearch",
            "azsearch", "qbsearch", "tdsearch");

    public static final String ISRC_PATTERN = "{isrc}";
    public static final String QUERY_PATTERN = "{query}";

    /** ISRCs are 12 characters: 2-letter country, 3 alphanumeric registrant, 7 digits. */
    private static final Pattern VALID_ISRC = Pattern.compile("^[A-Za-z]{2}[A-Za-z0-9]{3}\\d{7}$");

    private static final String[] DEFAULT_PROVIDERS = {
            "spsearch:\"" + ISRC_PATTERN + "\"",
            "spsearch:" + QUERY_PATTERN,
            "dzisrc:" + ISRC_PATTERN,
            "dzsearch:" + QUERY_PATTERN,
            "ytsearch:\"" + ISRC_PATTERN + "\"",
            "ytsearch:" + QUERY_PATTERN,
            "jssearch:\"" + ISRC_PATTERN + "\"",
            "jssearch:" + QUERY_PATTERN,
            "azsearch:" + QUERY_PATTERN,
            "admsearch:" + QUERY_PATTERN,
            "shsearch:" + QUERY_PATTERN,
            "qbsearch:" + QUERY_PATTERN,
            "tdsearch:" + QUERY_PATTERN,
            "scsearch:" + QUERY_PATTERN,
            "bcsearch:" + QUERY_PATTERN
    };

    private final String[] providers;

    public TrackResolutionEngine(String[] configuredProviders) {
        if (configuredProviders != null && configuredProviders.length > 0) {
            this.providers = configuredProviders;
        } else {
            this.providers = DEFAULT_PROVIDERS;
        }
    }

    private final Map<String, Long> cooldown = new ConcurrentHashMap<>();
    private static final long BUDGET_MS = 8000;
    private static final long PROVIDER_MS = 3500;

    @Override
    public AudioItem apply(AudioTrack track) {
        if (!(track instanceof AudioMirrorTrack mirror)) return AudioReference.NO_TRACK;
        try {
            return resolve(track, mirror::resolveFromProviderAsync, null, false, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TrackResolutionException("Resolution interrupted", e);
        } catch (Exception e) {
            throw new TrackResolutionException("Resolution failed", e);
        }
    }

    @FunctionalInterface
    public interface Player {
        void play(InternalAudioTrack track) throws Exception;
    }

    void play(AudioMirrorTrack track, LocalAudioTrackExecutor executor) throws Exception {
        if (resolve(track, track::resolveFromProviderAsync,
                candidate -> track.playResolved(candidate, executor), false, executor) == AudioReference.NO_TRACK) {
            throw new TrackResolutionException("No full-length source available");
        }
    }

    public static void checkRetry(LocalAudioTrackExecutor executor, Exception e) throws Exception {
        if (e instanceof InterruptedException || Thread.currentThread().isInterrupted()
                || executor.getAudioBuffer().hasReceivedFrames()) throw e;
    }

    private record Pending(String key, String prefix, CompletableFuture<AudioItem> future, long expires) {}

    // Automatic mirrors must terminate in a direct stream. Metadata-only tracks
    // can start a fresh resolver, so never hand them back to a delegate.
    static boolean eligible(AudioTrackInfo target, AudioTrack track, boolean fromYoutube) {
        if (!(track instanceof InternalAudioTrack) || track instanceof AudioMirrorTrack
                || (track instanceof SolaceAudioTrack s && s.isPreview())) return false;
        if (fromYoutube && (track instanceof YouTubeTrack || (track.getSourceManager() != null
                && "youtube".equalsIgnoreCase(track.getSourceManager().getSourceName())))) return false;
        long expected = target.length;
        long actual = track.getInfo().length;
        return expected <= 0 || expected == Long.MAX_VALUE ||
                (!track.getInfo().isStream && actual > 0 && actual != Long.MAX_VALUE &&
                        Math.abs(actual - expected) <= Math.max(5000, expected / 20));
    }

    public AudioItem resolve(AudioTrack track, Function<String, CompletableFuture<AudioItem>> load,
                             Player player, boolean fromYoutube, LocalAudioTrackExecutor executor) throws Exception {
        // The outer resolver owns all alternatives and their single lookup deadline.
        if (resolving() || CatalogFallback.recovering()) return AudioReference.NO_TRACK;
        RESOLVING.set(true);
        try {
            return resolveOnce(track, load, player, fromYoutube, executor);
        } finally {
            RESOLVING.remove();
        }
    }

    private static final ThreadLocal<Boolean> RESOLVING = new ThreadLocal<>();
    static boolean resolving() { return RESOLVING.get() != null; }

    private AudioItem resolveOnce(AudioTrack track, Function<String, CompletableFuture<AudioItem>> load,
                                   Player player, boolean fromYoutube, LocalAudioTrackExecutor executor) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(BUDGET_MS);
        var keys = new LinkedHashSet<String>();
        for (String template : providers) {
            if (template == null || template.isBlank()) continue;
            String key = render(template.trim(), track.getInfo());
            if (key == null) continue;
            String prefix = key.split(":", 2)[0];
            if (INDIRECT.contains(prefix)
                    || (fromYoutube && (prefix.equals("ytsearch") || prefix.equals("ytmsearch")))) continue;
            keys.add(key);
        }
        var todo = new ArrayDeque<>(keys);
        var active = new ArrayList<Pending>();
        var matches = new ArrayList<CandidateScorer.Decision>();
        var tried = new HashSet<String>();
        Exception last = null;
        try {
            while (true) {
                long now = System.nanoTime();
                while (!todo.isEmpty() && active.size() < 2 && now < deadline) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    String key = todo.removeFirst();
                    String prefix = key.split(":", 2)[0];
                    if (cooldown.getOrDefault(prefix, now) > now) continue;
                    try {
                        active.add(new Pending(key, prefix, load.apply(key),
                                now + TimeUnit.MILLISECONDS.toNanos(PROVIDER_MS)));
                    } catch (RuntimeException e) {
                        last = e;
                    }
                }
                now = System.nanoTime();
                long wake = deadline;
                for (var it = active.iterator(); it.hasNext();) {
                    Pending pending = it.next();
                    var future = pending.future();
                    if (!future.isDone() && now < pending.expires() && now < deadline) {
                        wake = Math.min(wake, pending.expires());
                        continue;
                    }
                    it.remove();
                    if (!future.isDone()) {
                        future.cancel(true);
                        PlaybackStats.count("providerTimeout");
                        cooldown.put(pending.prefix(), now + TimeUnit.SECONDS.toNanos(10));
                        continue;
                    }
                    try {
                        var results = flatten(future.join());
                        results.removeIf(item -> !eligible(track.getInfo(), item, fromYoutube));
                        var decision = CandidateScorer.selectBestDecision(track.getInfo(), results);
                        if (decision.selected() != null) matches.add(decision);
                    } catch (CompletionException | CancellationException e) {
                        last = e;
                    }
                }
                matches.sort(Comparator.comparingInt(CandidateScorer.Decision::score).reversed());
                boolean exhausted = now >= deadline || (todo.isEmpty() && active.isEmpty());
                if (!matches.isEmpty() && (exhausted || matches.get(0).isConfident())) {
                    var selected = matches.remove(0).selected();
                    if (!tried.add(selected.getClass().getName() + ":" + selected.getIdentifier())) continue;
                    var clone = (InternalAudioTrack) selected.makeClone();
                    if (player == null) return clone;
                    // Never keep a losing request active throughout a song.
                    for (Pending losing : active) {
                        losing.future().cancel(true);
                        todo.addFirst(losing.key());
                    }
                    active.clear();
                    try {
                        PlaybackStats.count("mirrorAttempt");
                        player.play(clone);
                        return clone;
                    } catch (InterruptedException e) {
                        throw e;
                    } catch (Exception e) {
                        checkRetry(executor, e);
                        if (System.nanoTime() >= deadline) throw e;
                        last = e;
                        continue;
                    }
                }
                if (exhausted) break;
                if (active.size() < 2 && !todo.isEmpty()) continue;
                var futures = active.stream().map(Pending::future).toArray(CompletableFuture[]::new);
                try {
                    CompletableFuture.anyOf(futures).get(Math.max(1, wake - System.nanoTime()), TimeUnit.NANOSECONDS);
                } catch (ExecutionException | TimeoutException ignored) {
                    // Inspect outcomes and timeouts in the next iteration.
                }
            }
        } finally {
            active.forEach(p -> p.future().cancel(true));
        }
        if (last != null && player != null) throw last;
        return AudioReference.NO_TRACK;
    }

    private String render(String template, AudioTrackInfo target) {
        String candidate = template;

        if (candidate.contains(ISRC_PATTERN)) {
            String isrc = normalizeIsrc(target.isrc);
            if (isrc == null) {
                return null;
            }
            candidate = candidate.replace(ISRC_PATTERN, isrc);
        }

        if (candidate.contains(QUERY_PATTERN)) {
            String query = buildSearchQuery(target);
            if (query.isBlank()) {
                return null;
            }
            candidate = candidate.replace(QUERY_PATTERN, query);
        }
        return candidate;
    }

    private static String normalizeIsrc(String isrc) {
        if (isrc == null || isrc.isBlank()) {
            return null;
        }
        String cleaned = isrc.replace("-", "").replace(" ", "").trim();
        return VALID_ISRC.matcher(cleaned).matches() ? cleaned : null;
    }

    private static List<AudioTrack> flatten(AudioItem item) {
        List<AudioTrack> tracks = new ArrayList<>();
        if (item == null || item == AudioReference.NO_TRACK) {
            return tracks;
        }
        if (item instanceof AudioPlaylist playlist) {
            if (playlist.getTracks() != null) {
                tracks.addAll(playlist.getTracks());
            }
            return tracks;
        }
        if (item instanceof AudioTrack track) {
            tracks.add(track);
        }
        return tracks;
    }

    private String buildSearchQuery(AudioTrackInfo track) {
        String title = track.title;
        String author = track.author;

        if (author != null && !author.equalsIgnoreCase("Unknown Artist") && !author.isBlank()) {
            return author + " - " + title;
        }
        return title != null ? title : "";
    }

}
