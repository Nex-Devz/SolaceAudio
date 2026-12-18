package com.solaceaudio.resolver;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import com.solaceaudio.sources.deezer.DeezerAudioSourceManager;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.io.IOException;
import java.time.Duration;

/** Parse public track descriptions only. Never follow a user-supplied host or redirect. */
final class PublicTrackMetadata {
    private static final ObjectMapper JSON = new ObjectMapper();

    private PublicTrackMetadata() {}

    static AudioTrackInfo deezer(DeezerAudioSourceManager source, String id) throws IOException {
        JsonNode track = source.getApiHandler().getTrack(id);
        if (track == null || !id.equals(track.path("id").asText())) return null;
        return info(track.path("title").asText(), track.path("artist").path("name").asText(),
                track.path("duration").asLong() * 1000, id, track.path("isrc").asText(null));
    }

    static AudioTrackInfo load(String service, String id) throws IOException {
        String base = switch (service) {
            case "tidal" -> "https://tidal.com/track/";
            case "gaana" -> "https://gaana.com/song/";
            case "qobuz" -> "https://www.qobuz.com/us-en/track/";
            case "soundcloud" -> "https://soundcloud.com/";
            default -> null;
        };
        if (base == null || !id.matches("[a-zA-Z0-9_-]+(/[a-zA-Z0-9_-]+)?")) return null;
        var response = Jsoup.connect(base + id).followRedirects(false).timeout(4500)
                .maxBodySize(2_000_000).execute();
        if (response.statusCode() != 200) return null;
        return parse(service, id, response.parse());
    }

    static AudioTrackInfo parse(String service, String id, Document doc) {
        if ("gaana".equals(service)) {
            String[] parts = doc.select("meta[property=og:title]").attr("content").split("\\|");
            String duration = doc.select("meta[property=music:duration]").attr("content");
            if (parts.length >= 2 && duration.matches("[0-9]{1,6}")) {
                return info(parts[0].replaceFirst("(?i) Song$", ""), parts[1],
                        Long.parseLong(duration) * 1000, id, null);
            }
        }
        for (var script : doc.select("script")) {
            String raw = script.data().trim();
            try {
                if ("soundcloud".equals(service) && raw.startsWith("window.__sc_hydration")) {
                    var nodes = JSON.readTree(raw.substring(raw.indexOf('=') + 1));
                    for (var node : nodes) {
                        if (!"sound".equals(node.path("hydratable").asText())) continue;
                        var track = node.path("data");
                        if (!track.path("permalink_url").asText().endsWith("/" + id)) continue;
                        var publisher = track.path("publisher_metadata");
                        return info(track.path("title").asText(),
                                publisher.path("artist").asText(track.path("user").path("username").asText()),
                                track.path("full_duration").asLong(track.path("duration").asLong()),
                                id, publisher.path("isrc").asText(null));
                    }
                }
                if (!"application/ld+json".equals(script.attr("type"))) continue;
                var track = JSON.readTree(raw);
                if (track == null || !"MusicRecording".equals(track.path("@type").asText())) continue;
                var artist = track.path("byArtist");
                if (artist.isArray()) artist = artist.path(0);
                return info(track.path("name").asText(), artist.path("name").asText(),
                        Duration.parse(track.path("duration").asText()).toMillis(), id,
                        track.path("isrcCode").asText(null));
            } catch (IOException | java.time.DateTimeException | ArithmeticException ignored) {
                // A page may include multiple independent metadata blocks.
            }
        }
        return null;
    }

    private static AudioTrackInfo info(String title, String artist, long ms, String id, String isrc) {
        if (title.isBlank() || artist.isBlank() || ms <= 0 || ms > 86400000) return null;
        return new AudioTrackInfo(title.trim(), artist.trim(), ms, id, false, null, null, isrc);
    }
}
