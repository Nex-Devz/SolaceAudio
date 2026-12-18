package com.solaceaudio.sources.youtube.sponsorblock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.solaceaudio.core.MemoryCacheManager;
import com.solaceaudio.resolver.PlaybackStats;
import com.solaceaudio.resolver.SingleFlightResolver;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/**
 * Handles automated querying and tracking of YouTube non-music and sponsorship segments
 * via the public SponsorBlock API.
 */
public class SponsorBlockManager implements AutoCloseable {

    private static final String API_URL = "https://sponsor.ajay.app/api/skipSegments";

    private final HttpClient httpClient;
    private final ObjectMapper mapper;
    private final MemoryCacheManager<List<Segment>> cache =
            new MemoryCacheManager<>(500, Duration.ofMinutes(15).toMillis(), true);
    private final SingleFlightResolver<String, List<Segment>> pending = new SingleFlightResolver<>();
    private final ExecutorService workers = new ThreadPoolExecutor(3, 3, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(12), task -> {
                var thread = new Thread(task, "SolaceAudio-SponsorBlock");
                thread.setDaemon(true);
                return thread;
            });
    static final Set<String> AUTOMATIC = Set.of("sponsor", "selfpromo");
    private final String endpoint;
    private volatile Settings settings;
    private record Settings(boolean enabled, Set<String> categories, long generation) {}

    public record Segment(long startMs, long endMs, String category, String uuid, long durationMs) {
        public Segment(long startMs, long endMs, String category, String uuid) {
            this(startMs, endMs, category, uuid, 0);
        }
    }

    public SponsorBlockManager() {
        this(true);
    }

    public SponsorBlockManager(boolean enabled) {
        this(enabled, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build());
    }

    public SponsorBlockManager(boolean enabled, HttpClient httpClient) {
        this(enabled, httpClient, API_URL);
    }

    SponsorBlockManager(boolean enabled, HttpClient client, String endpoint) {
        this.endpoint = endpoint;
        this.httpClient = client;
        this.mapper = new ObjectMapper();
        settings = new Settings(enabled, AUTOMATIC, 0);
    }

    public boolean isEnabled() { return settings.enabled; }
    public Set<String> getEnabledCategories() { return settings.categories; }

    public synchronized void configure(boolean enabled, Collection<?> categories) {
        var allowed = new TreeSet<String>();
        if (categories != null) for (Object category : categories) {
            if (category instanceof String name && name.matches("[a-z_]{1,32}")) allowed.add(name);
        }
        if (enabled == settings.enabled && allowed.equals(settings.categories)) return;
        settings = new Settings(enabled, Set.copyOf(allowed), settings.generation + 1);
        clearCache();
    }

    public synchronized void setEnabled(boolean enabled) { configure(enabled, settings.categories); }
    public synchronized void setEnabledCategories(Collection<String> categories) {
        configure(settings.enabled, categories);
    }
    public void clearCache() { cache.clear(); }

    // Only the explicit REST endpoint waits. Playback never waits for HTTP.
    public List<Segment> getSegments(String videoId) {
        try {
            return lookup(videoId, settings).get(4, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException | CancellationException ignored) {
            return List.of();
        }
        return List.of();
    }

    void prepare(String videoId, long duration, SponsorFrameBuffer.Playback playback) {
        Settings snapshot = settings;
        if (!snapshot.enabled || Collections.disjoint(snapshot.categories, AUTOMATIC)
                || duration <= 0 || duration == Long.MAX_VALUE) return;
        lookup(videoId, snapshot).thenAccept(segments -> {
            var ranges = validated(segments, duration);
            if (!ranges.isEmpty()) playback.activate(() -> settings == snapshot, ranges);
        });
    }

    private CompletableFuture<List<Segment>> lookup(String id, Settings snapshot) {
        if (!snapshot.enabled || snapshot.categories.isEmpty() || id == null || !id.matches("[a-zA-Z0-9_-]{11}"))
            return CompletableFuture.completedFuture(List.of());
        String key = snapshot.generation + ":" + id;
        var cached = cache.get(key);
        if (cached != null) return CompletableFuture.completedFuture(cached);
        return pending.execute(key, () -> CompletableFuture.supplyAsync(() -> {
            if (settings != snapshot) return List.<Segment>of();
            var found = cache.get(key);
            if (found != null) return found;
            var segments = fetchSegments(id, snapshot.categories);
            if (segments == null) throw new IllegalStateException("SponsorBlock unavailable");
            if (settings == snapshot) cache.put(key, segments);
            return segments;
        }, workers)).exceptionally(error -> {
            PlaybackStats.count("sponsorBlock.lookupFailure");
            return List.of();
        });
    }

    @Override public void close() {
        setEnabled(false);
        pending.close();
        workers.shutdownNow();
    }

    private List<Segment> fetchSegments(String videoId, Set<String> enabledCategories) {
        try {
            String categoriesParam = mapper.writeValueAsString(enabledCategories);
            String url = endpoint + "?videoID=" + URLEncoder.encode(videoId, StandardCharsets.UTF_8)
                    + "&categories=" + URLEncoder.encode(categoriesParam, StandardCharsets.UTF_8)
                    + "&actionTypes=%5B%22skip%22%5D";

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("User-Agent", "SolaceAudio/1.0.40 (+https://github.com/Nex-Devz/SolaceAudio)")
                    .timeout(Duration.ofSeconds(3))
                    .GET()
                    .build();

            PlaybackStats.count("sponsorBlock.lookups");
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 404) return List.of();
            if (response.statusCode() != 200) return null;
            return parse(mapper.readTree(response.body()), enabledCategories);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (java.io.IOException failure) {
            return null;
        }
    }

    static List<Segment> parse(JsonNode root, Set<String> categories) {
        if (root == null || !root.isArray() || root.size() > 512) return List.of();
        var result = new ArrayList<Segment>();
        for (var item : root) {
            String category = item.path("category").asText("");
            var range = item.path("segment");
            if (!"skip".equals(item.path("actionType").asText()) || !categories.contains(category)
                    || !range.isArray() || range.size() != 2 || !range.get(0).isNumber() || !range.get(1).isNumber())
                continue;
            double start = range.get(0).asDouble(), end = range.get(1).asDouble();
            if (!(start >= 0 && end > start && Double.isFinite(end))) continue;
            var duration = item.path("videoDuration");
            long videoMs = duration.isNumber() ? Math.round(duration.asDouble() * 1000) : 0;
            result.add(new Segment((long) Math.ceil(start * 1000), (long) Math.floor(end * 1000),
                    category, item.path("UUID").asText(null), videoMs));
        }
        result.sort(Comparator.comparingLong(Segment::startMs));
        return List.copyOf(result);
    }

    // Legacy categories remain available through REST. Never auto-skip music sections.
    static List<Segment> validated(List<Segment> segments, long duration) {
        var safe = new ArrayList<Segment>();
        long total = 0;
        for (var s : segments) {
            if (!AUTOMATIC.contains(s.category) || s.durationMs <= 0 || Math.abs(duration - s.durationMs) > 2000
                    || s.startMs < 0 || s.endMs <= s.startMs || s.endMs > duration) continue;
            if (!safe.isEmpty() && s.startMs <= safe.get(safe.size() - 1).endMs) {
                var previous = safe.remove(safe.size() - 1);
                total -= previous.endMs - previous.startMs;
                s = new Segment(previous.startMs, Math.max(previous.endMs, s.endMs), s.category, null, duration);
            }
            total += s.endMs - s.startMs;
            if (total > Math.min(300000, duration / 4)) return List.of();
            safe.add(s);
        }
        return List.copyOf(safe);
    }

    /**
     * Checks whether current playback position falls within a skip segment.
     *
     * @param videoId video identifier
     * @param positionMs current player position in milliseconds
     * @param marginMs margin threshold in milliseconds
     * @return target timestamp to seek forward to, or empty if no skip is needed
     */
    public OptionalLong findSkipTarget(String videoId, long positionMs, long marginMs) {
        if (!isEnabled()) {
            return OptionalLong.empty();
        }
        List<Segment> segments = getSegments(videoId);
        for (Segment seg : segments) {
            long effectiveStart = Math.max(0, seg.startMs - marginMs);
            if (positionMs >= effectiveStart && positionMs < seg.endMs) {
                return OptionalLong.of(seg.endMs);
            }
        }
        return OptionalLong.empty();
    }
}
