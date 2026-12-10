package com.solaceaudio.resolver;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import com.sedmelluq.discord.lavaplayer.track.DelegatedAudioTrack;
import com.sedmelluq.discord.lavaplayer.track.playback.LocalAudioTrackExecutor;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end checks of the candidate ranking used by the resolver, with title shapes taken
 * from real Spotify and YouTube metadata.
 */
class CandidateScorerEditionTest {

    private static AudioTrackInfo target(String title, String author, long length) {
        return new AudioTrackInfo(title, author, length, "target", false, "spotify:track:test");
    }

    private static AudioTrackInfo candidate(String title, String author, long length) {
        return new AudioTrackInfo(title, author, length, "candidate", false, "youtube:test");
    }

    private static AudioTrack track(AudioTrackInfo info) {
        return new DelegatedAudioTrack(info) {
            @Override
            public void process(LocalAudioTrackExecutor executor) {
            }

            @Override
            public com.sedmelluq.discord.lavaplayer.source.AudioSourceManager getSourceManager() {
                return null;
            }
        };
    }

    @Test
    void exactStudioMatchIsConfident() {
        int score = CandidateScorer.score(
                target("Never Gonna Give You Up", "Rick Astley", 213573),
                candidate("Rick Astley - Never Gonna Give You Up (Official Video)", "Rick Astley", 213000));
        assertTrue(score >= CandidateScorer.CONFIDENT, "score was " + score);
    }

    @Test
    void remasterIsAcceptedAsSameRecording() {
        int score = CandidateScorer.score(
                target("Never Gonna Give You Up", "Rick Astley", 213573),
                candidate("Never Gonna Give You Up (Remastered 2011)", "Rick Astley", 213500));
        assertTrue(score >= CandidateScorer.MINIMUM_ACCEPTABLE, "score was " + score);
    }

    @Test
    void liveTakeIsRejectedEvenWithMatchingDuration() {
        int score = CandidateScorer.score(
                target("Never Gonna Give You Up", "Rick Astley", 213573),
                candidate("Never Gonna Give You Up (Live at Wembley)", "Rick Astley", 213573));
        assertEquals(CandidateScorer.REJECTED, score);
    }

    @Test
    void remixIsRejectedEvenWithMatchingDuration() {
        int score = CandidateScorer.score(
                target("Never Gonna Give You Up", "Rick Astley", 213573),
                candidate("Never Gonna Give You Up (Cake Mix)", "Rick Astley", 213573));
        assertEquals(CandidateScorer.REJECTED, score);
    }

    @Test
    void acousticCoverAndKaraokeAreRejected() {
        AudioTrackInfo requested = target("Blinding Lights", "The Weeknd", 200040);
        assertEquals(CandidateScorer.REJECTED, CandidateScorer.score(requested,
                candidate("Blinding Lights (Acoustic)", "The Weeknd", 200000)));
        assertEquals(CandidateScorer.REJECTED, CandidateScorer.score(requested,
                candidate("Blinding Lights (Cover)", "Some Cover Band", 200000)));
        assertEquals(CandidateScorer.REJECTED, CandidateScorer.score(requested,
                candidate("Blinding Lights (Karaoke Version)", "Karaoke Hits", 200000)));
    }

    @Test
    void spedUpAndNightcoreAreRejected() {
        AudioTrackInfo requested = target("Blinding Lights", "The Weeknd", 200040);
        assertEquals(CandidateScorer.REJECTED, CandidateScorer.score(requested,
                candidate("Blinding Lights (Sped Up)", "The Weeknd", 170000)));
        assertEquals(CandidateScorer.REJECTED, CandidateScorer.score(requested,
                candidate("Blinding Lights (Nightcore)", "The Weeknd", 150000)));
    }

    @Test
    void remixTargetAcceptsOnlyTheSameRemix() {
        AudioTrackInfo requested = target("Never Gonna Give You Up (Tiesto Remix)", "Rick Astley", 200000);
        int same = CandidateScorer.score(requested,
                candidate("Never Gonna Give You Up (Tiesto Remix)", "Rick Astley", 200500));
        int other = CandidateScorer.score(requested,
                candidate("Never Gonna Give You Up (Kygo Remix)", "Rick Astley", 200500));
        assertTrue(same >= CandidateScorer.MINIMUM_ACCEPTABLE, "score was " + same);
        assertEquals(CandidateScorer.REJECTED, other);
    }

    @Test
    void unrelatedTrackIsRejectedRegardlessOfDuration() {
        int score = CandidateScorer.score(
                target("Barsaat", "Flow With Reverb", 180000),
                candidate("New pashto 2012 attan video Tando adam Pathan Colony", "Qadus Khan", 180000));
        assertTrue(score < 0, "score was " + score);
    }

    @Test
    void selectBestSkipsWrongEditionsAndKeepsTheStudioVersion() {
        AudioTrackInfo requested = target("Never Gonna Give You Up", "Rick Astley", 213573);
        List<AudioTrack> candidates = List.of(
                track(candidate("Never Gonna Give You Up (Live at Wembley)", "Rick Astley", 213500)),
                track(candidate("Never Gonna Give You Up (Cake Mix)", "Rick Astley", 213500)),
                track(candidate("Rick Astley - Never Gonna Give You Up", "Rick Astley", 213400)),
                track(candidate("Never Gonna Give You Up (Sped Up)", "Rick Astley", 180000)));

        CandidateScorer.Decision decision = CandidateScorer.selectBestDecision(requested, candidates);
        assertNotNull(decision.selected());
        assertTrue(decision.selected().getInfo().title.contains("Rick Astley - Never Gonna Give You Up"));
        assertTrue(decision.isConfident(), "score was " + decision.score());
        assertEquals(3, decision.rejected().size(), "rejected: " + decision.rejected());
    }

    @Test
    void selectBestReturnsNullWhenOnlyWrongEditionsExist() {
        AudioTrackInfo requested = target("Never Gonna Give You Up", "Rick Astley", 213573);
        List<AudioTrack> candidates = List.of(
                track(candidate("Never Gonna Give You Up (Live)", "Rick Astley", 213500)),
                track(candidate("Never Gonna Give You Up (Acoustic)", "Rick Astley", 213500)));

        CandidateScorer.Decision decision = CandidateScorer.selectBestDecision(requested, candidates);
        assertNull(decision.selected());
        assertTrue(decision.rejected().size() >= 2);
    }
}
