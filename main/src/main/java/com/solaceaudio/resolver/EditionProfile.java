package com.solaceaudio.resolver;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Describes the edition/version of a recording from its display title.
 *
 * <p>The distinction that matters for a Spotify-to-mirror resolver is between a different
 * <em>recording</em> (live take, remix, acoustic re-recording, cover, karaoke, sped up) and a
 * different <em>master</em> of the same recording (remaster, mono/stereo fold-down, explicit
 * marker). Only the first kind must block a match: swapping a studio track for a live take is
 * exactly the silent wrong-version failure this class exists to prevent, while a 2011 remaster
 * of the same performance is an acceptable stand-in.
 */
public final class EditionProfile {

    /** Markers that mean the audio is a different performance or production of the song. */
    private static final List<String> IDENTITY_MARKERS = List.of(
            "live", "unplugged", "concert", "session", "sessions", "bbc",
            "remix", "rmx", "mix", "bootleg", "mashup", "medley", "flip",
            "acoustic", "piano version", "orchestral", "string quartet", "symphonic",
            "instrumental", "karaoke", "backing track", "minus one",
            "cover", "tribute", "in the style of", "made famous by",
            "demo", "re-recorded", "rerecorded", "re-record", "new recording",
            "sped up", "speed up", "slowed", "nightcore", "daycore", "8d", "8d audio",
            "bass boosted", "reverb", "chipmunk",
            "extended", "club mix", "radio edit", "single edit", "short edit", "edit",
            "vip mix", "dub mix", "dance mix", "remode"
    );

    /** Markers that only describe how the same recording was mastered and can be ignored. */
    private static final List<String> MASTERING_MARKERS = List.of(
            "remaster", "remastered", "digitally remastered", "mono", "stereo",
            "explicit", "clean", "album version", "lp version", "original mix",
            "deluxe", "anniversary", "edition", "bonus track", "expanded"
    );

    private static final List<String> NOISE_MARKERS = List.of(
            "official", "music video", "lyric video", "lyrics", "lyric", "audio",
            "visualizer", "visualiser", "hd", "hq", "4k", "8k", "mv", "m/v",
            "topic", "provided to youtube", "out now", "premiere"
    );

    /** Words that describe packaging rather than a specific recording. */
    private static final Set<String> GENERIC_DETAIL_WORDS = Set.of(
            "version", "versions", "mix", "mixes", "track", "tracks", "full",
            "original", "album", "single", "bonus", "special", "deluxe"
    );

    private static final Pattern BRACKETS = Pattern.compile("[\\[(（【]([^\\]）)】]*)[\\]）)】]");
    private static final Pattern TRAILING_SEGMENT = Pattern.compile("\\s+[-–—]\\s+([^-–—]+)$");
    private static final Pattern YEAR = Pattern.compile("\\b(19|20)\\d{2}\\b");
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{M}\\p{N}\\s]");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private final Set<String> identityTokens;
    private final String qualifierText;

    private EditionProfile(Set<String> identityTokens, String qualifierText) {
        this.identityTokens = identityTokens;
        this.qualifierText = qualifierText;
    }

    public static EditionProfile of(String title) {
        if (title == null || title.isBlank()) {
            return new EditionProfile(Set.of(), "");
        }

        String lower = Normalizer.normalize(title, Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}", "")
                .toLowerCase(Locale.ROOT);

        List<String> segments = new ArrayList<>();
        Matcher brackets = BRACKETS.matcher(lower);
        while (brackets.find()) {
            segments.add(brackets.group(1));
        }
        // The dash suffix is only interesting when it is not already a bracketed qualifier:
        // "Song - Live at Wembley" yes, "Rick Astley - Never Gonna Give You Up (Live)" no,
        // because the bracket scan already captured "live" and the rest is the song title.
        Matcher trailing = TRAILING_SEGMENT.matcher(BRACKETS.matcher(lower).replaceAll(" "));
        if (trailing.find()) {
            segments.add(trailing.group(1));
        }

        Set<String> identity = new LinkedHashSet<>();
        StringBuilder qualifier = new StringBuilder();
        for (String raw : segments) {
            String segment = YEAR.matcher(raw).replaceAll(" ");
            segment = NON_WORD.matcher(segment).replaceAll(" ");
            segment = SPACES.matcher(segment).replaceAll(" ").trim();
            if (segment.isEmpty()) {
                continue;
            }
            boolean noise = false;
            boolean mastering = false;
            boolean identified = false;
            for (String marker : NOISE_MARKERS) {
                if (containsMarker(segment, marker)) {
                    noise = true;
                    break;
                }
            }
            if (!noise) {
                for (String marker : MASTERING_MARKERS) {
                    if (containsMarker(segment, marker)) {
                        mastering = true;
                        break;
                    }
                }
            }
            if (!noise && !mastering) {
                for (String marker : IDENTITY_MARKERS) {
                    if (containsMarker(segment, marker)) {
                        identity.add(marker);
                        identified = true;
                    }
                }
            }
            // Only identity segments contribute to the qualifier; mastering and noise segments
            // ("remastered", "official video") say nothing about which recording this is.
            if (!noise && !mastering && identified) {
                if (qualifier.length() > 0) {
                    qualifier.append(' ');
                }
                qualifier.append(segment);
            }
        }

        return new EditionProfile(identity, qualifier.toString().trim());
    }

    /**
     * Whole-phrase match on a space-normalized segment, so "live" does not match "delivery"
     * and "8d" still matches "8d audio".
     */
    private static boolean containsMarker(String segment, String marker) {
        return (" " + segment + " ").contains(" " + marker + " ");
    }

    public boolean hasIdentityMarkers() {
        return !identityTokens.isEmpty();
    }

    public Set<String> identityTokens() {
        return identityTokens;
    }

    public String qualifier() {
        return qualifierText;
    }

    /**
     * @return null when the candidate is an acceptable stand-in, otherwise a human-readable
     *         reason why it is a different version of the song.
     */
    public static String incompatibility(EditionProfile target, EditionProfile candidate) {
        if (target == null || candidate == null) {
            return null;
        }

        boolean targetIdentified = target.hasIdentityMarkers();
        boolean candidateIdentified = candidate.hasIdentityMarkers();

        if (!targetIdentified && !candidateIdentified) {
            return null;
        }

        if (!targetIdentified) {
            return "candidate is a different version (" + String.join(", ", candidate.identityTokens) + ")";
        }

        if (!candidateIdentified) {
            return "target requires " + String.join(", ", target.identityTokens)
                    + " but candidate is the standard version";
        }

        boolean sharedMarker = false;
        for (String marker : target.identityTokens) {
            if (candidate.identityTokens.contains(marker)) {
                sharedMarker = true;
                break;
            }
        }
        if (!sharedMarker) {
            return "different edition (" + String.join(", ", target.identityTokens) + " vs "
                    + String.join(", ", candidate.identityTokens) + ")";
        }

        // Sharing the generic marker ("remix", "live") is not enough: two different remixes or
        // two different live takes are different recordings. Compare what remains once the
        // marker words themselves are removed ("tiesto remix" -> "tiesto").
        Set<String> targetDetail = detailWords(target);
        Set<String> candidateDetail = detailWords(candidate);

        if (targetDetail.isEmpty() && candidateDetail.isEmpty()) {
            return null;    
        }
        if (targetDetail.isEmpty() || candidateDetail.isEmpty()) {
            // One side adds a venue/producer/edit detail the other does not name, so identity
            // cannot be established. Refusing is the only safe outcome.
            return "different edition detail ('" + target.qualifierText + "' vs '" + candidate.qualifierText + "')";
        }
        if (overlap(targetDetail, candidateDetail) >= 0.5) {
            return null;
        }
        return "different edition (" + target.qualifierText + " vs " + candidate.qualifierText + ")";
    }

    private static Set<String> detailWords(EditionProfile profile) {
        String text = profile.qualifierText;
        for (String marker : profile.identityTokens) {
            text = text.replace(marker, " ");
        }
        Set<String> out = words(text);
        out.removeAll(GENERIC_DETAIL_WORDS);
        return out;
    }

    private static double overlap(Set<String> left, Set<String> right) {
        if (left.isEmpty() || right.isEmpty()) {
            return 0;
        }
        int shared = 0;
        for (String word : left) {
            if (right.contains(word)) {
                shared++;
            }
        }
        return (double) shared / Math.max(left.size(), right.size());
    }

    private static Set<String> words(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        for (String word : SPACES.split(text.trim())) {
            if (word.length() > 2 && !MASTERING_MARKERS.contains(word) && !NOISE_MARKERS.contains(word)) {
                out.add(word);
            }
        }
        return out;
    }

    @Override
    public String toString() {
        return "EditionProfile{identity=" + identityTokens + ", qualifier='" + qualifierText + "'}";
    }

    /** Visible for tests. */
    static List<String> identityMarkerVocabulary() {
        return Arrays.asList(IDENTITY_MARKERS.toArray(new String[0]));
    }
}
