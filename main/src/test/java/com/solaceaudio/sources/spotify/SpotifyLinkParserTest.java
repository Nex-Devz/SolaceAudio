package com.solaceaudio.sources.spotify;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Every link shape Spotify hands out has to reach the same track/album/playlist id,
 * including the localized, embed and legacy user-URL variants and spotify: URIs.
 */
class SpotifyLinkParserTest {

    private static final String TRACK_ID = "4uLU6hMCjMI75M1A2tKUQC";
    private static final String ALBUM_ID = "7qemUq4n71awwVPOaX7jw4";
    private static final String PLAYLIST_ID = "37i9dQZF1DXcBWIGoYBM5M";

    private static void assertLink(String input, String type, String id) {
        SpotifyAudioSourceManager.ParsedLink parsed = SpotifyAudioSourceManager.parseLink(input);
        assertEquals(type, parsed == null ? null : parsed.type(), input);
        assertEquals(id, parsed == null ? null : parsed.id(), input);
    }

    @Test
    void plainWebUrls() {
        assertLink("https://open.spotify.com/track/" + TRACK_ID, "track", TRACK_ID);
        assertLink("https://open.spotify.com/album/" + ALBUM_ID, "album", ALBUM_ID);
        assertLink("https://open.spotify.com/playlist/" + PLAYLIST_ID, "playlist", PLAYLIST_ID);
    }

    @Test
    void shareParametersAndTrailingTextAreIgnored() {
        assertLink("https://open.spotify.com/track/" + TRACK_ID + "?si=abc123&utm_source=copy-link",
                "track", TRACK_ID);
        assertLink("https://open.spotify.com/playlist/" + PLAYLIST_ID + "#fragment", "playlist", PLAYLIST_ID);
    }

    @Test
    void localizedRegionSegment() {
        assertLink("https://open.spotify.com/intl-de/track/" + TRACK_ID, "track", TRACK_ID);
        assertLink("https://open.spotify.com/intl-pt/album/" + ALBUM_ID, "album", ALBUM_ID);
    }

    @Test
    void embedUrls() {
        assertLink("https://open.spotify.com/embed/track/" + TRACK_ID, "track", TRACK_ID);
        assertLink("https://open.spotify.com/embed/playlist/" + PLAYLIST_ID, "playlist", PLAYLIST_ID);
    }

    @Test
    void legacyUserUrls() {
        assertLink("https://open.spotify.com/user/spotify/playlist/" + PLAYLIST_ID, "playlist", PLAYLIST_ID);
        assertLink("https://open.spotify.com/user/someone/playlist/" + PLAYLIST_ID, "playlist", PLAYLIST_ID);
    }

    @Test
    void spotifyUris() {
        assertLink("spotify:track:" + TRACK_ID, "track", TRACK_ID);
        assertLink("spotify:album:" + ALBUM_ID, "album", ALBUM_ID);
        assertLink("spotify:playlist:" + PLAYLIST_ID, "playlist", PLAYLIST_ID);
    }

    @Test
    void artistLinksAreSupported() {
        assertLink("https://open.spotify.com/artist/0gxyHStUsqpMadRV0Di1Qt", "artist", "0gxyHStUsqpMadRV0Di1Qt");
        assertLink("spotify:artist:0gxyHStUsqpMadRV0Di1Qt", "artist", "0gxyHStUsqpMadRV0Di1Qt");
    }

    @Test
    void unsupportedOrMalformedLinksAreRejected() {
        assertNull(SpotifyAudioSourceManager.parseLink(null));
        assertNull(SpotifyAudioSourceManager.parseLink(""));
        assertNull(SpotifyAudioSourceManager.parseLink("   "));
        assertNull(SpotifyAudioSourceManager.parseLink("https://example.com/track/" + TRACK_ID));
        assertNull(SpotifyAudioSourceManager.parseLink("https://open.spotify.com/episode/abc123"));
        assertNull(SpotifyAudioSourceManager.parseLink("https://open.spotify.com/show/abc123"));
        assertNull(SpotifyAudioSourceManager.parseLink("spotify:episode:abc123"));
        assertNull(SpotifyAudioSourceManager.parseLink("spotify:local:artist:album:song:180"));
        assertNull(SpotifyAudioSourceManager.parseLink("not a link at all"));
    }
}
