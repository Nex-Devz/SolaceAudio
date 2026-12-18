package com.solaceaudio.sources.jiosaavn;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SongDataTest {
    @Test void acceptsOfficialAndAlternateDetailEnvelopes() throws Exception {
        var json = new ObjectMapper();
        var song = json.createObjectNode().put("id", "test");
        var list = json.createArrayNode().add(song);
        var official = json.createObjectNode();
        official.set("songs", list);
        assertSame(song, JioSaavnAudioSourceManager.songData(official));
        assertSame(song, JioSaavnAudioSourceManager.songData(json.createObjectNode().set("data", list)));
        assertTrue(JioSaavnAudioSourceManager.songData(json.createArrayNode()).isMissingNode());
    }
}
