package com.solaceaudio.resolver;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager;
import com.sedmelluq.discord.lavaplayer.track.*;
import com.solaceaudio.sources.deezer.DeezerAudioSourceManager;
import com.solaceaudio.sources.gaana.GaanaAudioSourceManager;
import com.sedmelluq.discord.lavaplayer.track.playback.LocalAudioTrackExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Preflight only the registered catalogs below. Retain the native managers for
 * encoding, decoding and typed lookups. A mirror always identifies its real source.
 */
public final class CatalogFallback implements AudioSourceManager {
    private static final Logger log = LoggerFactory.getLogger(CatalogFallback.class);
    private static final Map<String, String> PREFIXES = Map.of(
            "gnsearch", "gaana", "gaanasearch", "gaana", "dzsearch", "deezer",
            "qbsearch", "qobuz", "qobuz", "qobuz", "tdsearch", "tidal",
            "tidalsearch", "tidal", "tidal", "tidal", "scsearch", "soundcloud");
    private static final Map<String, Pattern> LINKS = Map.of(
            "gaana", link("(?:www\\.)?gaana\\.com/song/([a-z0-9_-]+)"),
            "deezer", link("(?:www\\.)?deezer\\.com/(?:[a-z]{2}/)?track/([0-9]+)"),
            "tidal", link("(?:(?:www|listen)\\.)?tidal\\.com/(?:browse/)?track/([0-9]+)"),
            "qobuz", link("(?:(?:www|play|open)\\.)?qobuz\\.com/(?:[a-z]{2}-[a-z]{2}/)?track/((?:[a-z0-9_-]+/)?[0-9]+)"),
            "soundcloud", link("(?:(?:www|m)\\.)?soundcloud\\.com/([a-z0-9_-]+/[a-z0-9_-]+)"));
    private static Pattern link(String pattern) {
        return Pattern.compile("https?://" + pattern + "/?(?:[?#].*)?", Pattern.CASE_INSENSITIVE);
    }

    record Request(String service, String query, String id) {}

    static Request route(String key) {
        if (key == null || key.length() > 2048) return null;
        int colon = key.indexOf(':');
        if (colon < 1) return null;
        String source = PREFIXES.get(key.substring(0, colon));
        if (source != null) {
            String query = key.substring(colon + 1).trim();
            if (query.isEmpty() || query.length() > 300 || query.contains("://")) return null;
            return new Request(source, query, null);
        }
        for (var entry : LINKS.entrySet()) {
            var match = entry.getValue().matcher(key);
            if (match.matches()) return new Request(entry.getKey(), null, match.group(1));
        }
        return null;
    }

    public static void install(AudioPlayerManager manager) {
        var sources = SourceRegistry.mutableSources(manager);
        if (sources == null) {
            log.warn("Catalog fallback unavailable on this player manager");
            return;
        }
        if (sources.stream().noneMatch(CatalogFallback.class::isInstance)) {
            var fallback = new CatalogFallback();
            try {
                sources.add(0, fallback);
            } catch (UnsupportedOperationException unsupported) {
                log.warn("The player registry is read-only, retaining native sources");
                return;
            }
            for (var source : sources) {
                if (source instanceof com.solaceaudio.sources.audiomack.AudiomackAudioSourceManager adm)
                    adm.setFallbackManager(manager);
                if (source instanceof GaanaAudioSourceManager gaana) gaana.setFallbackManager(manager);
                if (source instanceof DeezerAudioSourceManager deezer) deezer.setFallbackManager(manager);
            }
        }
    }

    private static AudioSourceManager source(AudioPlayerManager manager, String name) {
        return manager.getSourceManagers().stream()
                .filter(s -> name.equalsIgnoreCase(s.getSourceName())).findFirst().orElse(null);
    }

    @Override public AudioItem loadItem(AudioPlayerManager manager, AudioReference ref) {
        if (ref instanceof AudioMirrorTrack.ProviderReference) return null;
        Request req = route(ref.identifier);
        if (req == null) return null;
        var nativeSource = source(manager, req.service());
        if (nativeSource == null) return null;
        RuntimeException failure = null;
        AudioItem original = null;
        try {
            original = nativeSource.loadItem(manager, ref);
        } catch (RuntimeException ex) {
            if (Thread.currentThread().isInterrupted()) throw ex;
            failure = ex;
        }
        boolean noSession = nativeSource instanceof DeezerAudioSourceManager dz &&
                !dz.getApiHandler().hasPlaybackConfiguration();
        if (!noSession && (original instanceof AudioTrack ||
                original instanceof AudioPlaylist list && !list.getTracks().isEmpty())) {
            PlaybackStats.count(req.service() + ".nativeResult");
            return original;
        }
        PlaybackStats.count(req.service() + (noSession ? ".noSession" :
                failure == null ? ".empty" : ".lookupFailure"));
        if (original instanceof AudioReference next && next.identifier != null) return original;

        AudioTrackInfo target = null;
        if (req.id() != null) {
            try {
                if (original instanceof AudioTrack track) target = track.getInfo();
                else if (nativeSource instanceof DeezerAudioSourceManager dz)
                    target = PublicTrackMetadata.deezer(dz, req.id());
                else target = PublicTrackMetadata.load(req.service(), req.id());
            } catch (IOException ignored) {
                log.debug("No public track metadata from {}", req.service());
            }
        }
        if (target != null || req.query() != null) {
            var replacement = alternate(manager, req.service(), req.query(), target, ALTERNATES);
            if (replacement != null) return replacement;
        }
        if (failure != null) throw failure;
        return original == null || noSession ? AudioReference.NO_TRACK : original;
    }

    private static final List<String> ALTERNATES = List.of("ytmsearch:", "jssearch:");
    // Do not re-enter playback recovery through a YouTube mirror of this same track.
    private static final ThreadLocal<Boolean> RECOVERING = new ThreadLocal<>();

    static boolean recovering() { return RECOVERING.get() != null; }

    public static void recover(AudioPlayerManager manager, AudioTrack failed, LocalAudioTrackExecutor executor,
                               Exception failure, TrackResolutionEngine.Player player) throws Exception {
        TrackResolutionEngine.checkRetry(executor, failure);
        if (manager == null || recovering() || TrackResolutionEngine.resolving()) throw failure;
        if (failed.getSourceManager() == null) throw failure;
        String service = failed.getSourceManager().getSourceName();
        if (!Set.of("gaana", "deezer", "audiomack").contains(service)) throw failure;
        PlaybackStats.count(service + ".nativeFailure");
        RECOVERING.set(true);
        try {
            Exception last = failure;
            for (String prefix : ALTERNATES) {
                var replacement = alternate(manager, service, null, failed.getInfo(), List.of(prefix));
                if (!(replacement instanceof InternalAudioTrack track) ||
                        !TrackResolutionEngine.eligible(failed.getInfo(), track, false)) continue;
                track.setUserData(failed.getUserData());
                try {
                    player.play(track);
                    return;
                } catch (Exception ex) {
                    TrackResolutionEngine.checkRetry(executor, ex);
                    last = ex;
                }
            }
            throw last;
        } finally {
            RECOVERING.remove();
        }
    }

    private static AudioItem alternate(AudioPlayerManager manager, String service, String search,
                                       AudioTrackInfo target, List<String> prefixes) {
        String query = target == null ? search : target.author + " " + target.title;
        for (String prefix : prefixes) {
            if (Thread.currentThread().isInterrupted()) break;
            var other = source(manager, prefix.startsWith("yt") ? "youtube" : "jiosaavn");
            if (other == null) continue;
            try {
                AudioItem result = other.loadItem(manager, new AudioReference(prefix + query, null));
                if (!(result instanceof AudioPlaylist list)) continue;
                var matches = new ArrayList<AudioTrack>();
                for (var item : list.getTracks()) {
                    if (item instanceof AudioMirrorTrack || item.getInfo().isStream ||
                            item.getDuration() <= 0 || item.getDuration() == Long.MAX_VALUE ||
                            (item instanceof com.solaceaudio.model.SolaceAudioTrack t && t.isPreview())) continue;
                    if (target != null ? sameRecording(target, item.getInfo()) : matchesQuery(query, item.getInfo()))
                        matches.add(item);
                }
                if (matches.isEmpty()) continue;
                PlaybackStats.count(service + ".alternate." + other.getSourceName());
                if (target != null) return CandidateScorer.selectBest(target, matches);
                return new BasicAudioPlaylist("Search results from " + other.getSourceName(), matches, null, true);
            } catch (RuntimeException ignored) {
                log.debug("Backup search failed on {}", other.getSourceName());
            }
        }
        return null;
    }

    static boolean matchesQuery(String query, AudioTrackInfo info) {
        return EditionProfile.incompatibility(EditionProfile.of(query), EditionProfile.of(info.title)) == null
                && containsWords(query, info);
    }

    private static boolean containsWords(String query, AudioTrackInfo info) {
        String normalized = TrackNormalizer.normalize(query);
        if (normalized.isBlank()) return false;
        Set<String> words = new HashSet<>(Arrays.asList(
                TrackNormalizer.normalize(info.author + " " + info.title).split(" ")));
        return words.containsAll(Arrays.asList(normalized.split(" ")));
    }

    static boolean sameRecording(AudioTrackInfo target, AudioTrackInfo candidate) {
        if (candidate.isStream || target.length <= 0 || candidate.length <= 0 ||
                Math.abs(target.length - candidate.length) > Math.min(5000, target.length / 20)) return false;
        if (target.isrc != null && !target.isrc.isBlank() && candidate.isrc != null && !candidate.isrc.isBlank())
            return target.isrc.replace("-", "").equalsIgnoreCase(candidate.isrc.replace("-", ""));
        if (CandidateScorer.score(target, candidate) < CandidateScorer.CONFIDENT) return false;
        if (containsWords(target.author, candidate) && matchesQuery(target.title, candidate)) return true;

        // Only relax credit lists for the same title and a complete shared artist credit.
        // Do not erase conflicting soundtrack names on both sides.
        if (SOUNDTRACK.matcher(target.title).find() && SOUNDTRACK.matcher(candidate.title).find()
                && !TrackNormalizer.normalize(target.title).equals(TrackNormalizer.normalize(candidate.title))) return false;
        String title = baseTitle(target.title);
        if (title.isBlank() || !title.equals(baseTitle(candidate.title))) return false;
        var artists = credits(target.author);
        return !Collections.disjoint(artists, credits(candidate.author));
    }

    private static final Pattern SOUNDTRACK = Pattern.compile("(?i)\\s*\\(\\s*from\\s+(?:[^()]+\\)|\\\\)\\s*$");

    private static String baseTitle(String title) {
        return title == null ? "" : TrackNormalizer.normalize(SOUNDTRACK.matcher(title).replaceFirst(""));
    }

    private static Set<String> credits(String author) {
        var artists = new HashSet<String>();
        if (author != null) {
            for (String credit : author.split("[,;]")) {
                String name = TrackNormalizer.normalize(credit);
                if (!name.isBlank()) artists.add(name);
            }
        }
        return artists;
    }

    // This source only routes requests. It never creates a track of its own.
    @Override public String getSourceName() { return "solace-catalog-fallback"; }
    @Override public boolean isTrackEncodable(AudioTrack track) { return false; }
    @Override public void encodeTrack(AudioTrack track, DataOutput out) throws IOException {
        throw new IOException("Encode through the resolved source");
    }
    @Override public AudioTrack decodeTrack(AudioTrackInfo info, DataInput in) throws IOException {
        throw new IOException("No catalog fallback track codec");
    }
    @Override public void shutdown() {}
}
