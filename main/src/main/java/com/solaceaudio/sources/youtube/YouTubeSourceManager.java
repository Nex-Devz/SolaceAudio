package com.solaceaudio.sources.youtube;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager;
import com.sedmelluq.discord.lavaplayer.track.*;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import com.solaceaudio.resolver.TrackResolutionEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class YouTubeSourceManager implements AudioSourceManager {

    private final YouTubeSearch searches = new YouTubeSearch();

    public java.util.Map<String, Long> searchStats() { return searches.stats(); }

    private static final Logger log = LoggerFactory.getLogger(YouTubeSourceManager.class);
    private static final String oembedUrl = "https://www.youtube.com/oembed?url=";
    private static final java.util.regex.Pattern VIDEO_ID_PATTERN = java.util.regex.Pattern.compile(
            "(?i)(?:v=|vi=|v/|vi/|youtu\\.be/|embed/|shorts/)([a-zA-Z0-9_-]{11})"
    );
    private static final java.util.regex.Pattern PLAYLIST_ID_PATTERN = java.util.regex.Pattern.compile(
            "(?i)[?&]list=([a-zA-Z0-9_-]+)"
    );
    private final Function<Void, AudioPlayerManager> audioPlayerManager;
    private AudioSourceManager originalYouTubeSource;
    /** The official source manager that was replaced when the built-in source took over. */
    private AudioSourceManager replacedYouTubeSource;
    private volatile boolean oembed;
    private volatile boolean mirror;
    private volatile String[] mirrorProviders;
    private volatile boolean localDiskCache;
    private volatile String diskCachePath;
    private volatile long maxDiskCacheMb;
    private volatile String cipherUrl;
    private final YouTubeProxyHandler proxyHandler;
    private final com.solaceaudio.sources.youtube.sponsorblock.SponsorBlockManager sponsorBlockManager = new com.solaceaudio.sources.youtube.sponsorblock.SponsorBlockManager(true);
    private final com.solaceaudio.core.MemoryCacheManager<AudioPlaylist> searchCache = new com.solaceaudio.core.MemoryCacheManager<>(500, Duration.ofMinutes(15).toMillis());
    private final HttpClient httpClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final ObjectMapper mapper = new ObjectMapper();
    void watch(RangeStream stream) {
        stream.watch(cleanupExecutor);
    }

    private final ScheduledExecutorService cleanupExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "SolaceAudio-YouTube-Cleanup");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService cacheExecutor = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "SolaceAudio-YouTube-CacheWorker");
        t.setDaemon(true);
        return t;
    });

    public YouTubeSourceManager(
            boolean oembed,
            boolean mirror,
            Function<Void, AudioPlayerManager> audioPlayerManager) {
        this(oembed, mirror, null, false, "youtube-cache", "https://cipher.kikkia.dev", 0, audioPlayerManager);
    }

    public YouTubeSourceManager(
            boolean oembed,
            boolean mirror,
            List<String> mirrorProviders,
            boolean localDiskCache,
            String diskCachePath,
            String cipherUrl,
            Function<Void, AudioPlayerManager> audioPlayerManager) {
        this(oembed, mirror, mirrorProviders, localDiskCache, diskCachePath, cipherUrl, 0, audioPlayerManager);
    }

    public YouTubeSourceManager(
            boolean oembed,
            boolean mirror,
            List<String> mirrorProviders,
            boolean localDiskCache,
            String diskCachePath,
            String cipherUrl,
            long maxDiskCacheMb,
            Function<Void, AudioPlayerManager> audioPlayerManager) {
        this(oembed, mirror, mirrorProviders, localDiskCache, diskCachePath, cipherUrl, maxDiskCacheMb, null, null, null, audioPlayerManager);
    }

    public YouTubeSourceManager(
            boolean oembed,
            boolean mirror,
            List<String> mirrorProviders,
            boolean localDiskCache,
            String diskCachePath,
            String cipherUrl,
            long maxDiskCacheMb,
            String potokenUrl,
            String potokenVisitorData,
            String potoken,
            Function<Void, AudioPlayerManager> audioPlayerManager) {
        this(oembed, mirror, mirrorProviders, localDiskCache, diskCachePath, cipherUrl, maxDiskCacheMb, potokenUrl, potokenVisitorData, potoken, null, null, audioPlayerManager);
    }

    private static File getSafeCacheDirectory(String path) {
        String cleanPath = (path != null && !path.isBlank()) ? path : "youtube-cache";
        if (cleanPath.contains("..") || cleanPath.contains("\0")) {
            cleanPath = "youtube-cache";
        }
        try {
            Path basePath = Paths.get(".").toAbsolutePath().normalize();
            Path targetPath = basePath.resolve(cleanPath).normalize().toAbsolutePath();
            if (!targetPath.startsWith(basePath)) {
                targetPath = basePath.resolve("youtube-cache").normalize().toAbsolutePath();
            }
            return targetPath.toFile();
        } catch (Exception e) {
            return new File("youtube-cache").getAbsoluteFile();
        }
    }

    public YouTubeSourceManager(
            boolean oembed,
            boolean mirror,
            List<String> mirrorProviders,
            boolean localDiskCache,
            String diskCachePath,
            String cipherUrl,
            long maxDiskCacheMb,
            String potokenUrl,
            String potokenVisitorData,
            String potoken,
            String cookie,
            String cookieFile,
            Function<Void, AudioPlayerManager> audioPlayerManager) {
        this.oembed = oembed;
        this.mirror = mirror;
        this.audioPlayerManager = audioPlayerManager;
        this.localDiskCache = localDiskCache;
        File safeDir = getSafeCacheDirectory(diskCachePath);
        this.diskCachePath = safeDir.getPath();
        this.cipherUrl = cipherUrl != null && !cipherUrl.isEmpty() ? cipherUrl : "https://cipher.kikkia.dev";
        this.maxDiskCacheMb = Math.max(0L, Math.min(maxDiskCacheMb, 1_000_000L));
        this.proxyHandler = new YouTubeProxyHandler(this.cipherUrl, potokenUrl, potokenVisitorData, potoken, cookie, cookieFile);

        setMirrorProviders(mirrorProviders);

        if (this.localDiskCache) {
            if (!safeDir.exists()) {
                safeDir.mkdirs();
            }
            startCacheCleanupTask(safeDir);
        }
    }

    private void startCacheCleanupTask(File cacheDir) {
        cleanupExecutor.scheduleAtFixedRate(() -> {
            try {
                long expirationTime = System.currentTimeMillis() - Duration.ofDays(7).toMillis();
                File[] files = cacheDir.listFiles();
                int deletedCount = 0;
                if (files != null) {
                    for (File file : files) {
                        if (file.isFile() && file.lastModified() < expirationTime) {
                            if (file.delete()) {
                                deletedCount++;
                            }
                        }
                    }
                }
                if (deletedCount > 0) {
                    log.info("Cleared {} tracks from local cache, inactive from last 7 days.", deletedCount);
                }
                enforceLruDiskCacheQuota(cacheDir);
            } catch (Exception ignored) {
            }
        }, 1, 24, TimeUnit.HOURS);
    }

    public void enforceLruDiskCacheQuota(File cacheDir) {
        long safeMaxMb = Math.max(0L, Math.min(maxDiskCacheMb, 1_000_000L));
        if (safeMaxMb <= 0 || cacheDir == null || !cacheDir.exists()) {
            return;
        }

        try {
            File[] files = cacheDir.listFiles();
            if (files == null || files.length == 0) return;

            long totalBytes = 0;
            for (File file : files) {
                if (file.isFile()) {
                    totalBytes += file.length();
                }
            }

            long maxBytes = safeMaxMb * 1024L * 1024L;
            if (totalBytes <= maxBytes) {
                return;
            }

            long targetBytes = (long) (maxBytes * 0.90);
            java.util.Arrays.sort(files, java.util.Comparator.comparingLong(File::lastModified));

            int deletedFiles = 0;
            for (File file : files) {
                if (!file.isFile() || file.getName().endsWith(".part")) continue;
                long len = file.length();
                String name = file.getName();
                if (file.delete()) {
                    totalBytes -= len;
                    deletedFiles++;
                    if (name.endsWith(".webm") || name.endsWith(".m4a")) {
                        String base = name.substring(0, name.lastIndexOf('.'));
                        String safeBase = base.replaceAll("[^a-zA-Z0-9_-]", "");
                        if (!safeBase.isEmpty()) {
                            File sidecar = new File(cacheDir, safeBase + ".json");
                            if (sidecar.exists() && sidecar.isFile() && sidecar.getParentFile().equals(cacheDir)) {
                                totalBytes -= sidecar.length();
                                sidecar.delete();
                            }
                        }
                    }
                }
                if (totalBytes <= targetBytes) {
                    break;
                }
            }

            if (deletedFiles > 0) {
                log.info("Disk cache quota exceeded. Evicted {} oldest files down to {} MB (quota: {} MB).",
                        deletedFiles, totalBytes / (1024 * 1024), maxDiskCacheMb);
            }
        } catch (Exception e) {
            log.debug("Error while enforcing LRU disk cache quota: {}", e.getMessage());
        }
    }

    /**
     * Resolves the mirror providers to use.
     *
     * <p>An empty result means "no explicitly configured providers", in which case the built-in
     * cross-service mirror list is used instead (Spotify, Deezer, JioSaavn, Apple Music). Those
     * are the only providers that can rescue a track when YouTube itself is unreachable from this
     * host, because they are served by completely different providers. A YouTube-prefixed
     * provider is not a mirror at all: if YouTube is blocked, re-searching YouTube fails the
     * same way.
     *
     * @param configured the configured providers, may be null or empty
     * @return the providers to use, never null
     */
    static String[] resolveMirrorProviders(List<String> configured) {
        if (configured == null || configured.isEmpty()) {
            return new String[0];
        }
        List<String> cleaned = new ArrayList<>();
        for (String provider : configured) {
            if (provider != null && !provider.isBlank()) {
                cleaned.add(provider.trim());
            }
        }
        return cleaned.toArray(new String[0]);
    }

    public static class OembedData {
        public String title;
        public String authorName;
        public int width;
        public int height;
        public String type;
    }

    public Function<Void, AudioPlayerManager> getAudioPlayerManager() {
        return audioPlayerManager;
    }

    public boolean isMirror() {
        return mirror;
    }

    public void setMirror(boolean mirror) {
        this.mirror = mirror;
    }

    public boolean isOembed() {
        return oembed;
    }

    public void setOembed(boolean oembed) {
        this.oembed = oembed;
    }

    public boolean isLocalDiskCache() {
        return localDiskCache;
    }

    public void setLocalDiskCache(boolean localDiskCache) {
        this.localDiskCache = localDiskCache;
        if (localDiskCache) {
            File cacheDir = getSafeCacheDirectory(this.diskCachePath);
            if (!cacheDir.exists()) {
                cacheDir.mkdirs();
            }
        }
    }

    public String getDiskCachePath() {
        return diskCachePath;
    }

    public void setDiskCachePath(String diskCachePath) {
        if (diskCachePath != null && !diskCachePath.isBlank()) {
            File safeDir = getSafeCacheDirectory(diskCachePath);
            this.diskCachePath = safeDir.getPath();
            if (this.localDiskCache) {
                if (!safeDir.exists()) {
                    safeDir.mkdirs();
                }
            }
        }
    }

    public String getCipherUrl() {
        return cipherUrl;
    }

    public void setCipherUrl(String cipherUrl) {
        if (cipherUrl != null && !cipherUrl.isEmpty()) {
            this.cipherUrl = cipherUrl;
            if (this.proxyHandler != null) {
                this.proxyHandler.setCipherUrl(cipherUrl);
            }
        }
    }

    public long getMaxDiskCacheMb() {
        return maxDiskCacheMb;
    }

    public void setMaxDiskCacheMb(long maxDiskCacheMb) {
        this.maxDiskCacheMb = maxDiskCacheMb;
        if (this.localDiskCache && this.maxDiskCacheMb > 0) {
            enforceLruDiskCacheQuota(new File(this.diskCachePath));
        }
    }

    public String[] getMirrorProviders() {
        return mirrorProviders;
    }

    private volatile TrackResolutionEngine mirrors;

    TrackResolutionEngine mirrorEngine() { return mirrors; }

    public void setMirrorProviders(List<String> providers) {
        this.mirrorProviders = resolveMirrorProviders(providers);
        String[] templates = mirrorProviders.length == 0
                ? new String[]{"jssearch:{query}", "dzsearch:{query}", "admsearch:{query}", "scsearch:{query}"}
                : java.util.Arrays.stream(mirrorProviders)
                    .map(p -> p.replace("%QUERY%", "{query}").replace("%ISRC%", "{isrc}"))
                    .map(p -> p.endsWith(":") ? p + "{query}" : p).toArray(String[]::new);
        mirrors = new TrackResolutionEngine(templates);
    }

    public YouTubeProxyHandler getProxyHandler() {
        return proxyHandler;
    }

    public ExecutorService getCacheExecutor() {
        return cacheExecutor;
    }

    public com.solaceaudio.sources.youtube.sponsorblock.SponsorBlockManager getSponsorBlockManager() {
        return sponsorBlockManager;
    }

    public AudioSourceManager getOriginalYouTubeSource() {
        return originalYouTubeSource;
    }

    /**
     * Wraps the official YouTube source: the official source becomes the delegate that does the
     * actual loading, and this manager takes its place so that the oEmbed metadata repair,
     * mirror fallback and disk cache apply to every track.
     *
     * @param manager the Lavalink player manager
     * @return true when the official source was found and wrapped
     */
    public boolean attachToYouTube(AudioPlayerManager manager) {
        return replaceYouTubeSource(manager, true);
    }

    /**
     * Takes over the official YouTube source without delegating to it.
     *
     * <p>Used when the built-in source is forced by configuration: the official source is removed
     * from Lavalink's source list and replaced by this one, so exactly one source named
     * "youtube" remains registered.
     *
     * @param manager the Lavalink player manager
     * @return true when the official source was found and replaced
     */
    public boolean takeOverYouTubeSource(AudioPlayerManager manager) {
        return replaceYouTubeSource(manager, false);
    }

    @SuppressWarnings("unchecked")
    private boolean replaceYouTubeSource(AudioPlayerManager manager, boolean delegate) {
        List<AudioSourceManager> sources = findSourceList(manager);
        if (sources == null)
            return false;

        for (int i = 0; i < sources.size(); i++) {
            AudioSourceManager source = sources.get(i);
            if (source instanceof YouTubeSourceManager)
                continue;

            boolean isYouTube = "youtube".equalsIgnoreCase(source.getSourceName());
            if (!isYouTube) {
                String className = source.getClass().getName().toLowerCase();
                isYouTube = className.contains("youtube") || className.contains("youtubeaudiosource");
            }

            if (isYouTube) {
                if (delegate) {
                    this.originalYouTubeSource = source;
                } else {
                    // The official source is dropped from Lavalink's list, so Lavalink will
                    // never shut it down. Keep the reference and shut it down ourselves,
                    // otherwise its threads and HTTP client outlive the node.
                    this.replacedYouTubeSource = source;
                }
                sources.set(i, this);
                return true;
            }
        }

        return false;
    }

    @SuppressWarnings("unchecked")
    private List<AudioSourceManager> findSourceList(AudioPlayerManager manager) {
        Class<?> clazz = manager.getClass();

        while (clazz != null && clazz != Object.class) {
            for (Field field : clazz.getDeclaredFields()) {
                try {
                    field.setAccessible(true);
                    Object value = field.get(manager);
                    if (value instanceof List) {
                        List<?> list = (List<?>) value;
                        if (!list.isEmpty() && list.get(0) instanceof AudioSourceManager) {
                            return (List<AudioSourceManager>) value;
                        }
                        if (list.isEmpty() && field.getName().toLowerCase().contains("source")) {
                            return (List<AudioSourceManager>) value;
                        }
                    }
                } catch (java.lang.reflect.InaccessibleObjectException e) {
                    log.warn("[YouTubeSourceManager] Reflective access denied for field '{}' on '{}'. " +
                            "YouTube attachment failed. Add --add-opens to JVM args if needed: {}",
                            field.getName(), clazz.getName(), e.getMessage());
                    return null;
                } catch (Exception ignored) {
                }
            }
            clazz = clazz.getSuperclass();
        }

        return null;
    }

    @Override
    public String getSourceName() {
        return "youtube";
    }

    private boolean isYouTubeUrl(String url) {
        return url != null && (url.startsWith("http://") || url.startsWith("https://")) 
            && (url.contains("youtube.com") || url.contains("youtu.be"));
    }

    public String extractVideoId(String url) {
        if (url == null || url.isEmpty()) return null;
        url = url.trim();
        if (url.length() == 11 && !url.contains("/") && !url.contains(".") && !url.contains(":")) {
            return url;
        }
        java.util.regex.Matcher matcher = VIDEO_ID_PATTERN.matcher(url);
        if (matcher.find()) {
            return matcher.group(1);
        }
        return null;
    }

    public String extractPlaylistId(String url) {
        if (url == null || url.isEmpty()) return null;
        java.util.regex.Matcher matcher = PLAYLIST_ID_PATTERN.matcher(url);
        if (matcher.find()) {
            return matcher.group(1);
        }
        return null;
    }

    public OembedData fetchOembedData(String url) throws Exception {
        if (!oembed) return null;
        String reqUrl = oembedUrl + java.net.URLEncoder.encode(url, java.nio.charset.StandardCharsets.UTF_8);
        if (!reqUrl.contains("format=json")) {
            reqUrl += "&format=json";
        }
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(reqUrl))
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .timeout(Duration.ofSeconds(3))
                .GET()
                .build();
        HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() == 200 && res.body() != null) {
            JsonNode json = mapper.readTree(res.body());
            OembedData data = new OembedData();
            data.title = json.has("title") ? json.get("title").asText() : null;
            data.authorName = json.has("author_name") ? json.get("author_name").asText() : null;
            data.width = json.has("width") ? json.get("width").asInt() : 0;
            data.height = json.has("height") ? json.get("height").asInt() : 0;
            data.type = data.width > data.height ? "video" : "short";
            return data;
        }
        return null;
    }

    @Override
    public AudioItem loadItem(AudioPlayerManager manager, AudioReference reference) {
        if (reference == null || reference.identifier == null) {
            return null;
        }

        boolean isSearch = reference.identifier.startsWith("ytsearch:") || reference.identifier.startsWith("ytmsearch:");
        if (isSearch) {
            String key = reference.identifier.trim();
            AudioPlaylist cached = searchCache.get(key);
            if (cached != null) {
                searches.hit();
                return copySearch(cached);
            }
            AudioItem found = searches.find(key,
                    () -> originalYouTubeSource == null ? null : originalYouTubeSource.loadItem(manager, reference),
                    () -> fallbackLoadItem(reference));
            if (found instanceof AudioPlaylist list) {
                searchCache.put(key, list);
                return copySearch(list);
            }
            return found instanceof AudioTrack track ? wrapTrack(track.makeClone()) : found;
        }

        AudioItem result = null;
        Exception loadException = null;

        if (originalYouTubeSource != null) {
            try {
                result = originalYouTubeSource.loadItem(manager, reference);
                if (result == AudioReference.NO_TRACK && isYouTubeUrl(reference.identifier)) result = null;
            } catch (Exception e) {
                loadException = e;
            }
        }

        if (oembed && result == null && isYouTubeUrl(reference.identifier)) {
            try {
                OembedData data = fetchOembedData(reference.identifier);
                if (data != null && data.title != null) {
                    String videoId = extractVideoId(reference.identifier);
                    if (videoId != null) {
                        AudioTrackInfo trackInfo = new AudioTrackInfo(
                                data.title,
                                data.authorName != null && !data.authorName.isBlank() ? data.authorName : "YouTube",
                                Long.MAX_VALUE,
                                videoId,
                                false,
                                "https://www.youtube.com/watch?v=" + videoId,
                                "https://img.youtube.com/vi/" + videoId + "/mqdefault.jpg",
                                null
                        );
                        result = fromMetadata(trackInfo);
                    }
                }
            } catch (Exception ignored) {
            }
        }

        if (result == null && proxyHandler != null) {
            result = fallbackLoadItem(reference);
        }

        if (result != null) {
            if (result instanceof AudioTrack) {
                return wrapTrack((AudioTrack) result);
            }
            if (result instanceof AudioPlaylist) {
                AudioPlaylist original = (AudioPlaylist) result;
                List<AudioTrack> fixedTracks = new ArrayList<>();
                for (AudioTrack track : original.getTracks()) {
                    fixedTracks.add(wrapTrack(track));
                }
                AudioTrack selectedTrack = original.getSelectedTrack() != null
                        ? wrapTrack(original.getSelectedTrack())
                        : null;
                BasicAudioPlaylist playlist = new BasicAudioPlaylist(original.getName(), fixedTracks, selectedTrack, original.isSearchResult());
                return playlist;
            }
            return result;
        }

        if (loadException != null && loadException instanceof RuntimeException) {
            throw (RuntimeException) loadException;
        }

        if (loadException != null) {
            throw new RuntimeException("YouTube source load failed", loadException);
        }

        return null;
    }

    private AudioItem fallbackLoadItem(AudioReference reference) {
        String id = reference.identifier;
        if (id == null) {
            return null;
        }

        if (id.startsWith("ytsearch:") || id.startsWith("ytmsearch:")) {
            String query = id.substring(id.indexOf(':') + 1);
            List<YouTubeProxyHandler.VideoInfo> results = proxyHandler.search(query, id.startsWith("ytm"));
            if (results != null && !results.isEmpty()) {
                List<AudioTrack> tracks = new ArrayList<>();
                for (YouTubeProxyHandler.VideoInfo info : results) {
                    tracks.add(buildProxyTrack(info));
                }
                return new BasicAudioPlaylist("Search results for: " + query, tracks, null, true);
            }
        } else {
            String playlistId = extractPlaylistId(id);
            if (playlistId != null) {
                YouTubeProxyHandler.PlaylistInfo playlist = proxyHandler.getPlaylist(playlistId);
                if (playlist != null && !playlist.tracks.isEmpty()) {
                    List<AudioTrack> tracks = new ArrayList<>();
                    for (YouTubeProxyHandler.VideoInfo info : playlist.tracks) {
                        tracks.add(buildProxyTrack(info));
                    }
                    return new BasicAudioPlaylist(playlist.title, tracks, null, false);
                }
            }

            String videoId = extractVideoId(id);
            if (videoId != null) {
                YouTubeProxyHandler.VideoInfo info = proxyHandler.getVideoInfo(videoId);
                if (info != null) {
                    return buildProxyTrack(info);
                } else {
                    try {
                        OembedData data = fetchOembedData("https://www.youtube.com/watch?v=" + videoId);
                        if (data != null && data.title != null && !data.title.isBlank()) {
                            AudioTrackInfo trackInfo = new AudioTrackInfo(
                                    data.title,
                                    data.authorName != null && !data.authorName.isBlank() ? data.authorName : "YouTube",
                                    Long.MAX_VALUE,
                                    videoId,
                                    false,
                                    "https://www.youtube.com/watch?v=" + videoId,
                                    "https://img.youtube.com/vi/" + videoId + "/mqdefault.jpg",
                                    null
                            );
                            return fromMetadata(trackInfo);
                        }
                    } catch (Exception ignored) {
                    }

                    AudioTrackInfo trackInfo = new AudioTrackInfo(
                            "YouTube Track (" + videoId + ")",
                            "YouTube",
                            Long.MAX_VALUE,
                            videoId,
                            false,
                            "https://www.youtube.com/watch?v=" + videoId,
                            "https://img.youtube.com/vi/" + videoId + "/mqdefault.jpg",
                            null
                    );
                    return fromMetadata(trackInfo);
                }
            }
        }
        return null;
    }

    private AudioTrack buildProxyTrack(YouTubeProxyHandler.VideoInfo info) {
        AudioTrackInfo trackInfo = new AudioTrackInfo(
                info.title, info.author, info.durationMs, info.videoId,
                info.isStream, info.uri, info.thumbnail, info.isrc);
        return fromMetadata(trackInfo);
    }

    // The official YouTube codec stores all data in AudioTrackInfo. Reconstruct
    // its delegate without an extra network lookup for a native search result.
    private YouTubeTrack fromMetadata(AudioTrackInfo info) {
        AudioTrack delegate = null;
        if (originalYouTubeSource != null) {
            try {
                delegate = originalYouTubeSource.decodeTrack(info,
                        new java.io.DataInputStream(java.io.InputStream.nullInputStream()));
            } catch (Exception unsupportedCodec) {
                log.debug("External YouTube codec requires additional data");
            }
        }
        return new YouTubeTrack(info, info.identifier, delegate, this);
    }

    private AudioPlaylist copySearch(AudioPlaylist list) {
        var tracks = new ArrayList<AudioTrack>();
        AudioTrack selected = null;
        for (AudioTrack item : list.getTracks()) {
            AudioTrack copy = wrapTrack(item.makeClone());
            if (item == list.getSelectedTrack()) selected = copy;
            tracks.add(copy);
        }
        return new BasicAudioPlaylist(list.getName(), tracks, selected, list.isSearchResult());
    }

    private AudioTrack wrapTrack(AudioTrack original) {
        if (original instanceof YouTubeTrack) return original;
        return new YouTubeTrack(original.getInfo(), original.getInfo().identifier, original, this);
    }

    @Override
    public boolean isTrackEncodable(AudioTrack track) {
        if (track instanceof YouTubeTrack) {
            AudioTrack original = ((YouTubeTrack) track).getOriginalTrack();
            if (original != null && originalYouTubeSource != null) {
                return originalYouTubeSource.isTrackEncodable(original);
            }
            return true;
        }
        return originalYouTubeSource != null ? originalYouTubeSource.isTrackEncodable(track) : true;
    }

    @Override
    public void encodeTrack(AudioTrack track, DataOutput output) throws IOException {
        if (track instanceof YouTubeTrack) {
            AudioTrack original = ((YouTubeTrack) track).getOriginalTrack();
            if (original != null && originalYouTubeSource != null) {
                output.writeBoolean(true);
                originalYouTubeSource.encodeTrack(original, output);
            } else {
                output.writeBoolean(false);
            }
        } else if (originalYouTubeSource != null) {
            output.writeBoolean(true);
            originalYouTubeSource.encodeTrack(track, output);
        } else {
            output.writeBoolean(false);
        }
    }

    @Override
    public AudioTrack decodeTrack(AudioTrackInfo trackInfo, DataInput input) throws IOException {
        AudioTrack original = null;
        try {
            boolean hasOriginal = input.readBoolean();
            if (hasOriginal && originalYouTubeSource != null) {
                original = originalYouTubeSource.decodeTrack(trackInfo, input);
            }
        } catch (Exception ignored) {
        }

        return original == null ? fromMetadata(trackInfo) : new YouTubeTrack(trackInfo, trackInfo.identifier, original, this);
    }

    @Override
    public void shutdown() {
        searches.close();
        cleanupExecutor.shutdownNow();
        cacheExecutor.shutdownNow();
        if (proxyHandler != null) {
            proxyHandler.shutdown();
        }
        if (originalYouTubeSource != null)
            originalYouTubeSource.shutdown();
        if (replacedYouTubeSource != null)
            replacedYouTubeSource.shutdown();
    }
}
