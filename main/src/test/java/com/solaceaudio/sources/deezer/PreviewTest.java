package com.solaceaudio.sources.deezer;

import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PreviewTest {
    @Test void acceptsOfficialSearchAndAlbumEnvelopes() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var items = mapper.createArrayNode().add(123);
        var search = mapper.createObjectNode();
        search.set("data", items);
        var album = mapper.createObjectNode();
        album.set("tracks", search);
        assertSame(items, DeezerAudioSourceManager.getTracksArray(items));
        assertSame(items, DeezerAudioSourceManager.getTracksArray(search));
        assertSame(items, DeezerAudioSourceManager.getTracksArray(album));
        assertNull(DeezerAudioSourceManager.getTracksArray(null));
    }

    @Test void previewsRequireExplicitRequest() {
        String clip = "https://cdnt-preview.dzcdn.net/test.mp3";
        assertThrows(FriendlyException.class, () -> DeezerAudioTrack.requireStream(false, null));
        assertThrows(FriendlyException.class, () -> DeezerAudioTrack.requireStream(false, clip));
        assertEquals(clip, DeezerAudioTrack.requireStream(true, clip));
    }
}
