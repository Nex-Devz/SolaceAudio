package com.solaceaudio.resolver;

import com.sedmelluq.discord.lavaplayer.track.AudioItem;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioReference;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public class TrackResolutionEngine implements TrackResolutionHandler {

    private static final Logger log = LoggerFactory.getLogger(TrackResolutionEngine.class);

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

    private final SingleFlightResolver<String, AudioItem> singleFlight = new SingleFlightResolver<>();

    @Override
    public AudioItem apply(AudioTrack track) {
        if (!(track instanceof AudioMirrorTrack mirrorTrack)) {
            return AudioReference.NO_TRACK;
        }

        AudioTrackInfo target = track.getInfo();
        AudioTrack bestTrack = null;
        int bestScore = CandidateScorer.REJECTED;
        String bestProvider = null;

        for (String template : providers) {
            if (template == null || template.isBlank()) continue;

            // Avoid resolving a track through its own source (e.g. Spotify via spsearch)
            if (mirrorTrack.getSourceManager() != null) {
                String sourceName = mirrorTrack.getSourceManager().getSourceName();
                if ("spotify".equalsIgnoreCase(sourceName) && template.startsWith("spsearch:")) continue;
                if ("deezer".equalsIgnoreCase(sourceName) && (template.startsWith("dzsearch:") || template.startsWith("dzisrc:"))) continue;
                if ("jiosaavn".equalsIgnoreCase(sourceName) && template.startsWith("jssearch:")) continue;
                if ("amazonmusic".equalsIgnoreCase(sourceName) && (template.startsWith("azsearch:") || template.startsWith("amazonsearch:"))) continue;
                if ("audiomack".equalsIgnoreCase(sourceName) && (template.startsWith("admsearch:") || template.startsWith("audiomack:"))) continue;
                if ("shazam".equalsIgnoreCase(sourceName) && (template.startsWith("shsearch:") || template.startsWith("szsearch:"))) continue;
                if ("qobuz".equalsIgnoreCase(sourceName) && (template.startsWith("qbsearch:") || template.startsWith("qobuz:"))) continue;
                if ("tidal".equalsIgnoreCase(sourceName) && (template.startsWith("tdsearch:") || template.startsWith("tidalsearch:"))) continue;
                if ("applemusic".equalsIgnoreCase(sourceName) && template.startsWith("amsearch:")) continue;
            }

            String candidate = render(template, target);
            if (candidate == null) continue;

            AudioItem loaded;
            try {
                final String searchKey = candidate;
                loaded = singleFlight.execute(searchKey, () ->
                        mirrorTrack.resolveFromProviderAsync(searchKey)
                ).exceptionally(ex -> {
                    log.debug("SingleFlight provider error for [{}]: {}", searchKey, ex.getMessage());
                    return AudioReference.NO_TRACK;
                }).get(20, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Throwable t) {
                log.debug("Mirror provider resolution error for pattern [{}]: {}", candidate, t.getMessage());
                continue;
            }

            List<AudioTrack> candidates = flatten(loaded);
            if (candidates.isEmpty()) {
                continue;
            }

            CandidateScorer.Decision decision = CandidateScorer.selectBestDecision(target, candidates);
            if (!decision.rejected().isEmpty()) {
                log.debug("Rejected {} candidate(s) for '{}': {}", decision.rejected().size(),
                        safe(target.title), decision.rejected());
            }
            if (decision.selected() != null && decision.score() > bestScore) {
                bestScore = decision.score();
                bestTrack = decision.selected();
                bestProvider = template;
            }
            if (decision.isConfident()) {
                log.info("Resolved '{}' by '{}' via [{}] (score {}): {} ({})",
                        safe(target.title), safe(target.author), template, decision.score(),
                        safe(decision.selected().getInfo().title),
                        decision.selected().getSourceManager() != null
                                ? decision.selected().getSourceManager().getSourceName() : "unknown");
                return decision.selected();
            }
        }

        if (bestTrack != null) {
            log.info("Resolved '{}' by '{}' via [{}] with low confidence (score {}): {}",
                    safe(target.title), safe(target.author), bestProvider, bestScore,
                    safe(bestTrack.getInfo().title));
            return bestTrack;
        }

        log.warn("No playable mirror matched '{}' by '{}' (isrc={}, {}ms) across {} provider(s)",
                safe(target.title), safe(target.author), safe(target.isrc), target.length, providers.length);
        return AudioReference.NO_TRACK;
    }

    /**
     * Renders one provider template for the target track, or returns null when the template
     * needs data the track does not have (for example an ISRC provider for a track without one).
     */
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

    private static String safe(String value) {
        if (value == null) return "";
        return value.replace('\n', ' ').replace('\r', ' ');
    }
}
