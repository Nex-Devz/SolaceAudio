package com.solaceaudio.resolver;

import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CatalogFallbackTest {
    private static AudioTrackInfo track(String title, String author, long duration, String isrc) {
        return new AudioTrackInfo(title, author, duration, "id", false, null, null, isrc);
    }

    @Test void restrictRoutesToRecognizedSourcesAndTrackLinks() {
        assertNull(CatalogFallback.route("https://soundcloud.com.other.net/example/song"));
        assertNull(CatalogFallback.route("https://tidal.com/track/../secret"));
        assertNull(CatalogFallback.route("https://www.deezer.com/playlist/123"));
        assertNull(CatalogFallback.route("ytsearch:Yellow"));
        assertNull(CatalogFallback.route("scsearch:https://example.org"));
        assertEquals("qobuz", CatalogFallback.route("https://open.qobuz.com/track/123").service());
        assertEquals("123", CatalogFallback.route("https://tidal.com/browse/track/123?ref=a").id());
        assertEquals("artist/song", CatalogFallback.route("https://soundcloud.com/artist/song").id());
        for (var prefix : new String[]{"gnsearch","dzsearch","scsearch","qbsearch","tdsearch"})
            assertEquals("Coldplay Yellow", CatalogFallback.route(prefix + ":Coldplay Yellow").query());
    }

    @Test void filtersPreviewsWrongArtistAndWrongEdition() {
        var target = track("Yellow","Coldplay",266000,"GB1234567890");
        assertTrue(CatalogFallback.sameRecording(target, track("Yellow","Coldplay",267000,null)));
        assertFalse(CatalogFallback.sameRecording(target, track("Yellow","Coldplay",30000,target.isrc)));
        assertFalse(CatalogFallback.sameRecording(target, track("Yellow","Coldplay",267000,"GB1234567891")));
        assertFalse(CatalogFallback.sameRecording(target, track("Yellow","Other",266000,null)));
        assertFalse(CatalogFallback.sameRecording(target, track("Yellow (Live)","Coldplay",266000,null)));
        assertFalse(CatalogFallback.matchesQuery("Coldplay Yellow",track("Yellow Cover","Other",266000,null)));

        // Accept soundtrack suffixes, multi-artist credits, and small master-duration differences
        var kesariya = track("Kesariya (From \"Brahmastra\")", "Pritam, Arijit Singh", 268000, null);
        assertTrue(CatalogFallback.sameRecording(kesariya, track("Kesariya", "Arijit Singh", 263000, null)));
        assertTrue(CatalogFallback.sameRecording(track("SIENTE DANCE", "Lowx", 134000, null),
                track("SIENTE DANCE", "Lowx", 139000, null)));
    }

    @Test void parsePublicMetadataWithoutGuessingSlugs() {
        var gaana = Jsoup.parse("<meta property='og:title' content='Title Song|Artist|Album'><meta property='music:duration' content='261'>");
        assertEquals(261000,PublicTrackMetadata.parse("gaana","track",gaana).length);
        var tidal = Jsoup.parse("""
                <script type="application/ld+json">
                {"@type":"MusicRecording","name":"Title","duration":"PT3M16S","byArtist":[{"name":"Singer"}]}
                </script>""");
        assertEquals(196000,PublicTrackMetadata.parse("tidal","1",tidal).length);
        var sc = Jsoup.parse("""
                <script>window.__sc_hydration = [{"hydratable":"sound","data":{
                "permalink_url":"https://soundcloud.com/author/song","title":"Title",
                "user":{"username":"Author"},"full_duration":218000,"duration":30000}}];</script>""");
        assertEquals(218000, PublicTrackMetadata.parse("soundcloud","author/song",sc).length);
        assertNull(PublicTrackMetadata.parse("soundcloud","different/song",sc));
        assertNull(PublicTrackMetadata.parse("qobuz","1",Jsoup.parse("<title>Page not found</title>")));
    }

    @Test void registersOnceAndRespectsDisabledSources() {
        var player = new DefaultAudioPlayerManager();
        try {
            CatalogFallback.install(player);
            CatalogFallback.install(player);
            assertEquals(1, player.getSourceManagers().size());
            assertNull(player.loadItemSync("tdsearch:Yellow"));
        } finally { player.shutdown(); }
    }
}
