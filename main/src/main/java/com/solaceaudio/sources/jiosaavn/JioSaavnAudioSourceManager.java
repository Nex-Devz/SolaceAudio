package com.solaceaudio.sources.jiosaavn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.tools.io.HttpClientTools;
import com.sedmelluq.discord.lavaplayer.tools.io.HttpInterface;
import com.sedmelluq.discord.lavaplayer.tools.io.HttpInterfaceManager;
import com.sedmelluq.discord.lavaplayer.track.*;
import com.solaceaudio.model.SolaceAudioPlaylist;
import org.apache.http.impl.client.HttpClientBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class JioSaavnAudioSourceManager implements AudioSourceManager {

    private static final Logger log = LoggerFactory.getLogger(JioSaavnAudioSourceManager.class);

    public static final String SEARCH_PREFIX = "jssearch:";
    public static final String RECOMMENDATIONS_PREFIX = "jsrec:";

    private static final Pattern JIOSAAVN_URL = Pattern.compile(
            "https?://(?:www\\.)?jiosaavn\\.com/(?<type>song|album|featured|s/playlist|playlist|artist)/[^/]+/(?<id>[^/?#]+)",
            Pattern.CASE_INSENSITIVE
    );

    private final JioSaavnApiHandler api;
    private final HttpInterfaceManager httpInterfaceManager;
    private int playlistLoadLimit = 50;
    private String quality = "320kbps";

    public JioSaavnAudioSourceManager(String apiUrl) {
        this.api = new JioSaavnApiHandler(apiUrl);
        this.httpInterfaceManager = HttpClientTools.createDefaultThreadLocalManager();
    }

    public JioSaavnApiHandler getApi() {
        return api;
    }

    public HttpInterface getHttpInterface() {
        return httpInterfaceManager.getInterface();
    }

    public void setPlaylistLoadLimit(int playlistLoadLimit) {
        this.playlistLoadLimit = playlistLoadLimit;
    }

    public String getQuality() {
        return quality;
    }

    public void setQuality(String quality) {
        if (quality != null && !quality.isBlank()) {
            this.quality = quality.toLowerCase().trim();
        }
    }

    @Override
    public String getSourceName() {
        return "jiosaavn";
    }

    @Override
    public AudioItem loadItem(AudioPlayerManager manager, AudioReference reference) {
        String identifier = reference.identifier;

        try {
            if (identifier.startsWith(SEARCH_PREFIX)) {
                return search(identifier.substring(SEARCH_PREFIX.length()));
            }

            if (identifier.startsWith(RECOMMENDATIONS_PREFIX)) {
                return getRecommendations(identifier.substring(RECOMMENDATIONS_PREFIX.length()));
            }

            Matcher matcher = JIOSAAVN_URL.matcher(identifier);
            if (!matcher.find()) {
                return null;
            }

            String type = matcher.group("type").toLowerCase();
            if (type.contains("song")) {
                return loadSong(identifier);
            } else if (type.contains("album")) {
                return loadAlbum(identifier);
            } else if (type.contains("playlist") || type.contains("featured")) {
                return loadPlaylist(identifier);
            } else if (type.contains("artist")) {
                return loadArtist(identifier);
            }
        } catch (Exception e) {
            if (Thread.currentThread().isInterrupted()) return AudioReference.NO_TRACK;
            log.error("Failed to load JioSaavn identifier {}", identifier, e);
            throw new FriendlyException("Error loading JioSaavn track", FriendlyException.Severity.FAULT, e);
        }

        return null;
    }

    private AudioItem search(String query) throws IOException {
        JsonNode json = api.searchSongs(query, 10);
        if (json == null) return AudioReference.NO_TRACK;

        JsonNode data = json.has("data") ? json.get("data") : json;
        JsonNode results = data.has("results") ? data.get("results") : data;
        if (!results.isArray() || results.isEmpty()) return AudioReference.NO_TRACK;

        List<AudioTrack> tracks = new ArrayList<>();
        for (JsonNode item : results) {
            AudioTrack track = parseTrack(item);
            if (track != null) tracks.add(track);
        }

        if (tracks.isEmpty()) return AudioReference.NO_TRACK;
        return new BasicAudioPlaylist("Search results for: " + query, tracks, null, true);
    }

    private AudioItem loadSong(String url) throws IOException {
        JsonNode json = api.getSongDetails(url);
        if (json == null) return AudioReference.NO_TRACK;

        AudioTrack track = parseTrack(songData(json));
        return track != null ? track : AudioReference.NO_TRACK;
    }

    static JsonNode songData(JsonNode response) {
        JsonNode data = response.has("data") ? response.get("data") : response;
        if (data.has("songs")) data = data.get("songs");
        return data.isArray() ? data.path(0) : data;
    }

    private AudioItem loadAlbum(String url) throws IOException {
        JsonNode json = api.getAlbumDetails(url);
        if (json == null) return AudioReference.NO_TRACK;

        JsonNode data = json.has("data") ? json.get("data") : json;
        String name = data.path("name").asText("Unknown Album");
        String albumUrl = data.path("url").asText(url);
        JsonNode songList = data.has("songs") ? data.get("songs") : data.get("tracks");

        List<AudioTrack> tracks = new ArrayList<>();
        if (songList != null && songList.isArray()) {
            for (JsonNode item : songList) {
                AudioTrack track = parseTrack(item);
                if (track != null) tracks.add(track);
            }
        }

        return new SolaceAudioPlaylist(name, tracks, SolaceAudioPlaylist.Type.ALBUM, albumUrl,
                null, null, tracks.size());
    }

    private AudioItem loadPlaylist(String url) throws IOException {
        JsonNode json = api.getPlaylistDetails(url, playlistLoadLimit);
        if (json == null) return AudioReference.NO_TRACK;

        JsonNode data = json.has("data") ? json.get("data") : json;
        String name = data.path("name").asText(data.path("title").asText("Unknown Playlist"));
        String playlistUrl = data.path("url").asText(url);
        JsonNode songList = data.has("songs") ? data.get("songs") : data.get("tracks");

        List<AudioTrack> tracks = new ArrayList<>();
        if (songList != null && songList.isArray()) {
            for (JsonNode item : songList) {
                AudioTrack track = parseTrack(item);
                if (track != null) tracks.add(track);
            }
        }

        return new SolaceAudioPlaylist(name, tracks, SolaceAudioPlaylist.Type.PLAYLIST, playlistUrl,
                null, null, tracks.size());
    }

    private AudioItem loadArtist(String url) throws IOException {
        JsonNode json = api.getArtistDetails(url);
        if (json == null) return AudioReference.NO_TRACK;

        JsonNode data = json.has("data") ? json.get("data") : json;
        String name = data.path("name").asText("Unknown Artist");
        JsonNode songList = data.has("topSongs") ? data.get("topSongs") : data.get("songs");

        List<AudioTrack> tracks = new ArrayList<>();
        if (songList != null && songList.isArray()) {
            for (JsonNode item : songList) {
                AudioTrack track = parseTrack(item);
                if (track != null) tracks.add(track);
            }
        }

        return new SolaceAudioPlaylist(name, tracks, SolaceAudioPlaylist.Type.ARTIST, url,
                null, name, tracks.size());
    }

    private AudioItem getRecommendations(String songId) throws IOException {
        JsonNode json = api.getRecommendations(songId, 10);
        if (json == null) return AudioReference.NO_TRACK;

        JsonNode data = json.has("data") ? json.get("data") : json;
        if (!data.isArray() || data.isEmpty()) return AudioReference.NO_TRACK;

        List<AudioTrack> tracks = new ArrayList<>();
        for (JsonNode item : data) {
            AudioTrack track = parseTrack(item);
            if (track != null) tracks.add(track);
        }

        return new SolaceAudioPlaylist("JioSaavn Recommendations", tracks,
                SolaceAudioPlaylist.Type.RECOMMENDATIONS, null, null, null, tracks.size());
    }

    private AudioTrack parseTrack(JsonNode node) {
        if (node == null || node.isNull()) return null;

        String id = node.path("id").asText(node.path("identifier").asText(""));
        if (id.isBlank()) return null;
        String title = cleanString(node.path("song").asText(node.path("title").asText(node.path("name").asText("Unknown Track"))));
        
        JsonNode moreInfo = node.path("more_info");
        String artist = null;
        if (moreInfo.has("artistMap") && moreInfo.path("artistMap").has("primary_artists")) {
            JsonNode pa = moreInfo.path("artistMap").path("primary_artists");
            if (pa.isArray() && pa.size() > 0) {
                artist = pa.get(0).path("name").asText(null);
            }
        }
        if (artist == null || artist.isBlank()) {
            artist = cleanString(node.path("primaryArtists").asText(
                    moreInfo.path("singers").asText(
                            node.path("author").asText(
                                    node.path("singers").asText("Unknown Artist")))));
        }

        long duration = moreInfo.path("duration").asLong(
                node.path("duration").asLong(node.path("length").asLong(0))) * 1000L;
        if (duration < 0) duration = 0;

        String url = node.path("perma_url").asText(node.path("url").asText(node.path("uri").asText("")));
        String album = cleanString(moreInfo.path("album").asText(
                node.path("album").path("name").asText(node.path("album").asText(""))));
        
        String artwork = null;
        if (node.path("image").isTextual()) {
            artwork = node.path("image").asText().replace("150x150", "500x500");
        } else if (node.path("image").isArray() && node.path("image").size() > 0) {
            artwork = node.path("image").get(node.path("image").size() - 1).path("link").asText(null);
        } else {
            artwork = node.path("artworkUrl").asText(null);
        }

        AudioTrackInfo info = new AudioTrackInfo(title, artist, duration, id, false, url, artwork, null);
        return new JioSaavnAudioTrack(info, album, null, null, null, this);
    }

    private String cleanString(String text) {
        if (text == null) return "";
        return text.replace("&quot;", "\"")
                .replace("&amp;", "&")
                .replace("&#039;", "'")
                .trim();
    }

    @Override
    public boolean isTrackEncodable(AudioTrack track) {
        return true;
    }

    @Override
    public void encodeTrack(AudioTrack track, DataOutput output) throws IOException {
    }

    @Override
    public AudioTrack decodeTrack(AudioTrackInfo trackInfo, DataInput input) throws IOException {
        return new JioSaavnAudioTrack(trackInfo, this);
    }

    @Override
    public void shutdown() {
        try {
            httpInterfaceManager.close();
        } catch (IOException e) {
            log.error("Failed to close JioSaavn HTTP interface", e);
        }
    }
}
