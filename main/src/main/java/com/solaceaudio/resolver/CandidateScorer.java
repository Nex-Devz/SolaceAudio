package com.solaceaudio.resolver;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Ranks mirror candidates against the Spotify track that was requested.
 *
 * <p>Scoring is deliberately conservative: a candidate that describes a different recording
 * edition, or whose title/artist share too little with the target, is rejected outright instead
 * of being down-ranked. A rejected candidate can never win by accumulating duration points,
 * which is what caused remixes and live takes to be selected in the past.
 */
public final class CandidateScorer {

    /** Score assigned to candidates that must never be played for the requested track. */
    public static final int REJECTED = -100;

    /** Score at or above which a candidate is treated as a confident match. */
    public static final int CONFIDENT = 70;

    /** Minimum score accepted by {@link #selectBest(AudioTrackInfo, List)}. */
    public static final int MINIMUM_ACCEPTABLE = 15;

    private static final Set<String> STOPWORDS = Set.of(
            "the", "a", "an", "and", "of", "in", "on", "for", "to", "from", "with", "feat", "ft", "featuring"
    );

    /** Title markers that mean the running time is expected to differ from the studio cut. */
    private static final Set<String> DURATION_VARIANT_MARKERS = Set.of(
            "live", "mix", "extended", "edit", "nightcore", "sped up", "slowed"
    );

    private CandidateScorer() {}

    /** Result of ranking a candidate list, including why the losers lost. */
    public record Decision(AudioTrack selected, int score, List<String> rejected) {
        public boolean isConfident() {
            return selected != null && score >= CONFIDENT;
        }
    }

    public static int score(AudioTrackInfo target, AudioTrackInfo candidate) {
        if (target == null || candidate == null) {
            return REJECTED;
        }

        // ISRC exact match: International Standard Recording Code is authoritative
        if (target.isrc != null && !target.isrc.isBlank() && candidate.isrc != null && !candidate.isrc.isBlank()) {
            String cleanTargetIsrc = target.isrc.replace("-", "").trim();
            String cleanCandIsrc = candidate.isrc.replace("-", "").trim();
            if (cleanTargetIsrc.equalsIgnoreCase(cleanCandIsrc)) {
                return 150; // Exact ISRC match guarantees identical master recording
            }
        }

        EditionProfile targetEdition = EditionProfile.of(target.title);
        EditionProfile candidateEdition = EditionProfile.of(candidate.title);
        String editionConflict = EditionProfile.incompatibility(targetEdition, candidateEdition);
        if (editionConflict != null) {
            return REJECTED;
        }

        Set<String> targetTitleWords = words(TrackNormalizer.normalize(target.title));
        Set<String> candidateTitleWords = words(TrackNormalizer.normalize(candidate.title));
        String normTargetTitle = TrackNormalizer.normalize(target.title);
        String normCandidateTitle = TrackNormalizer.normalize(candidate.title);

        if (targetTitleWords.isEmpty() || candidateTitleWords.isEmpty()) {
            return REJECTED;
        }

        double similarity = similarity(targetTitleWords, candidateTitleWords);
        boolean titleExact = !normTargetTitle.isEmpty() && normTargetTitle.equals(normCandidateTitle);
        boolean titleContained = !normTargetTitle.isEmpty() && !normCandidateTitle.isEmpty()
                && (normCandidateTitle.contains(normTargetTitle) || normTargetTitle.contains(normCandidateTitle));

        boolean authorMatched = authorMatches(target, candidate);

        if (!titleExact && !titleContained && similarity < 0.5) {
            return REJECTED;
        }
        if (!authorMatched && similarity < 0.85 && !titleExact) {
            return REJECTED;
        }

        if (durationMismatch(target, candidate)) {
            return REJECTED;
        }

        int score = 0;
        if (titleExact) {
            score += 40;
        } else if (titleContained) {
            score += 32;
        } else {
            score += (int) Math.round(similarity * 30);
        }

        if (authorMatched) {
            score += 25;
        }

        score += durationScore(target, candidate);
        score += editionScore(targetEdition, candidateEdition);

        return score;
    }

    public static AudioTrack selectBest(AudioTrackInfo target, List<AudioTrack> candidates) {
        Decision decision = selectBestDecision(target, candidates);
        return decision.selected();
    }

    public static Decision selectBestDecision(AudioTrackInfo target, List<AudioTrack> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return new Decision(null, REJECTED, List.of());
        }

        AudioTrack bestTrack = null;
        int highestScore = Integer.MIN_VALUE;
        List<String> rejected = new ArrayList<>();

        for (AudioTrack current : candidates) {
            int currentScore = score(target, current.getInfo());
            if (currentScore <= REJECTED) {
                rejected.add(current.getInfo().title + " — different version or unrelated");
                continue;
            }
            if (currentScore > highestScore) {
                highestScore = currentScore;
                bestTrack = current;
            } else if (currentScore < MINIMUM_ACCEPTABLE) {
                rejected.add(current.getInfo().title + " — low similarity");
            }
        }

        if (bestTrack == null || highestScore < MINIMUM_ACCEPTABLE) {
            return new Decision(null, highestScore == Integer.MIN_VALUE ? REJECTED : highestScore, rejected);
        }
        return new Decision(bestTrack, highestScore, rejected);
    }

    private static boolean authorMatches(AudioTrackInfo target, AudioTrackInfo candidate) {
        Set<String> targetAuthor = words(TrackNormalizer.normalize(target.author));
        if (targetAuthor.isEmpty()) {
            return false;
        }
        Set<String> haystack = words(TrackNormalizer.normalize(candidate.author));
        haystack.addAll(words(TrackNormalizer.normalize(candidate.title)));
        for (String word : targetAuthor) {
            if (haystack.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static int durationScore(AudioTrackInfo target, AudioTrackInfo candidate) {
        if (target.length <= 0 || target.length == Long.MAX_VALUE
                || candidate.length <= 0 || candidate.length == Long.MAX_VALUE) {
            return 0;
        }
        long deltaMs = Math.abs(target.length - candidate.length);
        if (deltaMs <= 2000) {
            return 35;
        }
        if (deltaMs <= 5000) {
            return 25;
        }
        if (deltaMs <= 10000) {
            return 10;
        }
        if (deltaMs <= 30000) {
            return -10;
        }
        return -40;
    }

    /**
     * A candidate whose length differs by more than a minute is a different recording — a full
     * album, an extended video, a live set — no matter how well the title matches. Variants
     * that legitimately change the running time (live takes, edits, mixes) are exempt, because
     * their length is expected to differ from the studio cut.
     */
    private static boolean durationMismatch(AudioTrackInfo target, AudioTrackInfo candidate) {
        if (target.length <= 0 || target.length == Long.MAX_VALUE
                || candidate.length <= 0 || candidate.length == Long.MAX_VALUE) {
            return false;
        }
        if (Math.abs(target.length - candidate.length) <= 60000) {
            return false;
        }
        for (String marker : DURATION_VARIANT_MARKERS) {
            if (TrackNormalizer.containsMarker(target.title, marker)) {
                return false;
            }
        }
        return true;
    }

    private static int editionScore(EditionProfile target, EditionProfile candidate) {
        int score = 0;
        for (String marker : target.identityTokens()) {
            if (candidate.identityTokens().contains(marker)) {
                score += 10;
            }
        }
        return score;
    }

    private static double similarity(Set<String> target, Set<String> candidate) {
        int shared = 0;
        for (String word : target) {
            if (candidate.contains(word)) {
                shared++;
            }
        }
        if (shared == 0) {
            return 0;
        }
        double jaccard = (double) shared / (target.size() + candidate.size() - shared);
        double coverage = (double) shared / target.size();
        return Math.max(jaccard, coverage * 0.9);
    }

    private static Set<String> words(String normalized) {
        Set<String> out = new LinkedHashSet<>();
        if (normalized == null || normalized.isBlank()) {
            return out;
        }
        for (String word : normalized.toLowerCase(Locale.ROOT).split("\\s+")) {
            if (word.length() > 2 && !STOPWORDS.contains(word)) {
                out.add(word);
            }
        }
        return out;
    }
}
