package com.solaceaudio.sources.tidal;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.Base64;
import static org.junit.jupiter.api.Assertions.*;

class TidalManifestTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void acceptsClearJsonAndDirectHttpsOnly() throws Exception {
        String url = "https://example.org/media";
        var data = json.createObjectNode();
        data.putArray("urls").add(url);
        var root = json.createObjectNode();
        assertEquals(url, TidalApiHandler.streamUrl(root.put("manifest", url)));
        assertEquals(url, TidalApiHandler.streamUrl(data));
        for (String type : new String[]{"NONE", "AES"}) {
            data.put("encryptionType", type);
            root.put("manifest", Base64.getEncoder().encodeToString(json.writeValueAsBytes(data)));
            assertEquals(type.equals("NONE") ? url : null, TidalApiHandler.streamUrl(root));
        }
        for (String bad : new String[]{"http://example.org", "https://user@host", "invalid!", "e30="})
            assertNull(TidalApiHandler.streamUrl(root.put("manifest", bad)));
    }
}
