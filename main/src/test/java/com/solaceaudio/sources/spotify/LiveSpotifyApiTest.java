package com.solaceaudio.sources.spotify;

import com.sedmelluq.discord.lavaplayer.track.AudioItem;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioReference;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import com.solaceaudio.resolver.CandidateScorer;
import com.solaceaudio.sources.deezer.DeezerAudioSourceManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Opt-in checks against the live Spotify and Deezer APIs. Run with
 * {@code ./gradlew :solaceaudio-main:test -Dsolaceaudio.liveTests=true}.
 *
 * <p>These tests call the plugin's own parsing code, not a mock, so they fail when Spotify
 * changes a GraphQL shape, drops the anonymous token flow, or when a provider stops exposing
 * the metadata the resolver depends on.
 */
@EnabledIfSystemProperty(named = "solaceaudio.liveTests", matches = "true")
class LiveSpotifyApiTest {

    private static final String TRACK_ID = "4uLU6hMCjMI75M1A2tKUQC";   // Rick Astley - Never Gonna Give You Up
    private static final String ALBUM_ID = "7qemUq4n71awwVPOaX7jw4";   // Architects - For Those That Wish To Exist
    private static final String PLAYLIST_ID = "37i9dQZF1DXcBWIGoYBM5M"; // Today's Top Hits

    private SpotifyAudioSourceManager spotify() {
        // No AudioPlayerManager is needed for metadata calls; the resolver is never invoked.
        return new SpotifyAudioSourceManager(new String[]{"ytsearch:{query}"}, "US", "", unused -> null);
    }

    @Test
    void resolvesRealTrackWithArtistDurationAndIsrc() throws Exception {
        AudioItem item = spotify().getTrack(TRACK_ID, false);

        assertTrue(item instanceof AudioTrack, "expected a track, got " + item);
        AudioTrackInfo info = ((AudioTrack) item).getInfo();
        assertEquals("Never Gonna Give You Up", info.title);
        assertEquals("Rick Astley", info.author);
        assertEquals(213573L, info.length);
        assertEquals(TRACK_ID, info.identifier);
        assertEquals("GBARL9300135", info.isrc);
        assertTrue(info.uri.contains(TRACK_ID));
    }

    @Test
    void resolvesRealAlbumInOrderWithIsrcs() throws Exception {
        AudioItem item = spotify().getAlbum(ALBUM_ID, false);

        assertTrue(item instanceof AudioPlaylist, "expected a playlist, got " + item);
        AudioPlaylist album = (AudioPlaylist) item;
        assertEquals("For Those That Wish To Exist", album.getName());
        assertEquals(15, album.getTracks().size());

        AudioTrackInfo first = album.getTracks().get(0).getInfo();
        assertEquals("Do You Dream Of Armageddon?", first.title);
        assertEquals("Architects", first.author);
        assertEquals(98874L, first.length);
        assertNotNull(first.isrc, "album tracks must carry ISRCs for exact mirror matching");
        assertEquals(12, first.isrc.length());

        // Every track keeps its own identity and the API order is preserved.
        for (int i = 0; i < album.getTracks().size(); i++) {
            AudioTrackInfo info = album.getTracks().get(i).getInfo();
            assertTrue(info.title != null && !info.title.isBlank(), "track " + i + " has no title");
            assertTrue(info.length > 0, "track " + i + " has no duration");
            assertTrue(info.identifier != null && info.identifier.length() >= 10,
                    "track " + i + " has no id: " + info.identifier);
        }
    }

    @Test
    void resolvesRealPlaylistWithAllEntries() throws Exception {
        AudioItem item = spotify().getPlaylist(PLAYLIST_ID, false);

        assertTrue(item instanceof AudioPlaylist, "expected a playlist, got " + item);
        AudioPlaylist playlist = (AudioPlaylist) item;
        assertEquals("Today’s Top Hits", playlist.getName());
        assertEquals(50, playlist.getTracks().size());

        for (int i = 0; i < playlist.getTracks().size(); i++) {
            AudioTrackInfo info = playlist.getTracks().get(i).getInfo();
            assertTrue(info.title != null && !info.title.isBlank(), "entry " + i + " has no title");
            assertTrue(info.author != null && !info.author.isBlank(), "entry " + i + " has no artist");
            assertTrue(info.length > 0, "entry " + i + " has no duration");
        }

        System.out.println("Live playlist order: "
                + playlist.getTracks().stream().limit(3)
                        .map(t -> t.getInfo().title + " / " + t.getInfo().author)
                        .toList());
    }

    @Test
    void realTrackMetadataDrivesCorrectCandidateSelection() throws Exception {
        AudioTrackInfo requested = ((AudioTrack) spotify().getTrack(TRACK_ID, false)).getInfo();

        AudioTrackInfo original = new AudioTrackInfo(
                "Rick Astley - Never Gonna Give You Up (Official Video)",
                "Rick Astley", 213000, "yt1", false, "https://youtube.com/watch?v=1");
        AudioTrackInfo live = new AudioTrackInfo(
                "Rick Astley - Never Gonna Give You Up (Live at Wembley)",
                "Rick Astley", 213400, "yt2", false, "https://youtube.com/watch?v=2");
        AudioTrackInfo cakeMix = new AudioTrackInfo(
                "Never Gonna Give You Up (Cake Mix)",
                "Rick Astley", 213300, "yt3", false, "https://youtube.com/watch?v=3");

        int originalScore = CandidateScorer.score(requested, original);
        assertTrue(originalScore >= CandidateScorer.CONFIDENT, "original score was " + originalScore);
        assertEquals(CandidateScorer.REJECTED, CandidateScorer.score(requested, live));
        assertEquals(CandidateScorer.REJECTED, CandidateScorer.score(requested, cakeMix));

        AudioTrack best = CandidateScorer.selectBest(requested, List.of(
                new DelegatedTrack(live), new DelegatedTrack(cakeMix), new DelegatedTrack(original)));
        assertNotNull(best);
        assertEquals(original.identifier, best.getInfo().identifier);
    }

    @Test
    void deezerIsrcWithoutArlYieldsNoStreamableTrack() throws Exception {
        DeezerAudioSourceManager deezer = new DeezerAudioSourceManager(
                "https://api.deezer.com", 50, 50, 50);

        AudioItem item = deezer.loadItem("dzisrc:GBARL9300135");

        // The public Deezer API reports readable=false for this ISRC without an authenticated
        // session, so the provider must not hand back a track that would fail mid-playback.
        assertSame(AudioReference.NO_TRACK, item,
                "Deezer must not return a non-readable track: " + item);
    }

    /** Minimal executable track wrapper for selectBest, which only reads getInfo(). */
    private static final class DelegatedTrack extends com.sedmelluq.discord.lavaplayer.track.DelegatedAudioTrack {
        private DelegatedTrack(AudioTrackInfo info) {
            super(info);
        }

        @Override
        public void process(com.sedmelluq.discord.lavaplayer.track.playback.LocalAudioTrackExecutor executor) {
        }

        @Override
        public com.sedmelluq.discord.lavaplayer.source.AudioSourceManager getSourceManager() {
            return null;
        }
    }
}
