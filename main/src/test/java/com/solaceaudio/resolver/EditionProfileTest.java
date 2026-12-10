package com.solaceaudio.resolver;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the rule that decides whether a mirror candidate is the same recording as the
 * Spotify track. Getting this wrong is what makes a resolver silently play a live take or a
 * remix instead of the studio version.
 */
class EditionProfileTest {

    private static final String SONG = "Never Gonna Give You Up";

    @Test
    void remasterIsTheSameRecording() {
        assertNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG),
                EditionProfile.of(SONG + " (Remastered 2011)")));
        assertNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG + " - Remastered"),
                EditionProfile.of(SONG)));
    }

    @Test
    void videoAndAudioWrappersAreNoiseNotEditions() {
        assertNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG),
                EditionProfile.of(SONG + " (Official Music Video)")));
        assertNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG),
                EditionProfile.of(SONG + " [Official Audio]")));
        assertFalse(EditionProfile.of(SONG + " (Official Video)").hasIdentityMarkers());
    }

    @Test
    void liveTakeIsRejectedAgainstStudioVersion() {
        String reason = EditionProfile.incompatibility(
                EditionProfile.of(SONG),
                EditionProfile.of(SONG + " (Live at Wembley)"));
        assertNotNull(reason);
        assertTrue(reason.contains("live"), reason);
    }

    @Test
    void studioVersionIsRejectedAgainstLiveTarget() {
        assertNotNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG + " (Live)"),
                EditionProfile.of(SONG)));
    }

    @Test
    void acousticAndInstrumentalAreDifferentRecordings() {
        assertNotNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG), EditionProfile.of(SONG + " (Acoustic)")));
        assertNotNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG), EditionProfile.of(SONG + " (Instrumental)")));
    }

    @Test
    void coverAndKaraokeAreRejected() {
        assertNotNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG), EditionProfile.of(SONG + " (Cover)")));
        assertNotNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG), EditionProfile.of(SONG + " (Karaoke Version)")));
    }

    @Test
    void spedUpSlowedAndNightcoreAreRejected() {
        assertNotNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG), EditionProfile.of(SONG + " (Sped Up)")));
        assertNotNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG), EditionProfile.of(SONG + " (Slowed + Reverb)")));
        assertNotNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG), EditionProfile.of(SONG + " (Nightcore)")));
    }

    @Test
    void differentRemixIsRejected() {
        String reason = EditionProfile.incompatibility(
                EditionProfile.of(SONG + " (Tiesto Remix)"),
                EditionProfile.of(SONG + " (Kygo Remix)"));
        assertNotNull(reason);
        assertTrue(reason.contains("tiesto") || reason.contains("kygo"), reason);
    }

    @Test
    void sameRemixIsAccepted() {
        assertNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG + " (Tiesto Remix)"),
                EditionProfile.of("Rick Astley - " + SONG + " (Tiesto Remix)")));
    }

    @Test
    void sameLiveVenueIsAccepted() {
        assertNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG + " (Live at Wembley)"),
                EditionProfile.of("Rick Astley - " + SONG + " (Live at Wembley)")));
    }

    @Test
    void liveTargetWithUnnamedVenueIsRejectedWhenCandidateAddsOne() {
        assertNotNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG + " (Live)"),
                EditionProfile.of(SONG + " (Live at Glastonbury)")));
    }

    @Test
    void radioEditAndExtendedMixAreDifferent() {
        assertNotNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG + " (Radio Edit)"),
                EditionProfile.of(SONG + " (Extended Mix)")));
        assertNull(EditionProfile.incompatibility(
                EditionProfile.of(SONG + " (Radio Edit)"),
                EditionProfile.of(SONG + " - Radio Edit")));
    }

    @Test
    void plainTitlesNeverConflict() {
        assertNull(EditionProfile.incompatibility(
                EditionProfile.of("Blinding Lights"),
                EditionProfile.of("The Weeknd - Blinding Lights")));
    }

    @Test
    void wordsThatMerelyContainMarkerSubstringsAreNotEditions() {
        assertFalse(EditionProfile.of("Delivery").hasIdentityMarkers());
        assertFalse(EditionProfile.of("Alive").hasIdentityMarkers());
        assertFalse(EditionProfile.of("Credit").hasIdentityMarkers());
    }
}
