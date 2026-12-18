package com.solaceaudio.sources.amazon;

import org.junit.jupiter.api.Test;
import org.jsoup.Jsoup;
import static org.junit.jupiter.api.Assertions.*;

class AmazonLinkTest {
    @Test void matchesOnlyASingleExplicitAsin() {
        String id = "B07VX6H3FD";
        var doc = Jsoup.parse("""
                <input id="ASIN" value="B07VX6H3FD">
                <input class="trackAsin" value="B07VX6H3FD">
                <a aria-label="song, Yellow">Yellow</a><a aria-label="artist, Coldplay">Coldplay</a>
                """);
        assertEquals("Yellow", AmazonMusicApiHandler.embeddedTrack(id, doc).path("title").asText());
        assertNull(AmazonMusicApiHandler.embeddedTrack("B07VW6X8GC", doc));
        doc.body().append("<input class=trackAsin value=OTHER>");
        assertNull(AmazonMusicApiHandler.embeddedTrack(id, doc));
    }
}
