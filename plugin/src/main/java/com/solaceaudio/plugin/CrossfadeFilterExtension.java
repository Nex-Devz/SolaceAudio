package com.solaceaudio.plugin;

import com.sedmelluq.discord.lavaplayer.format.AudioDataFormat;
import com.sedmelluq.discord.lavaplayer.filter.FloatPcmAudioFilter;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.solaceaudio.filter.CrossfadeAudioFilter;
import com.solaceaudio.filter.CrossfadeRegistry;
import com.solaceaudio.plugin.config.SolaceAudioConfig;
import dev.arbjerg.lavalink.api.AudioFilterExtension;
import dev.arbjerg.lavalink.api.IPlayer;
import kotlinx.serialization.json.JsonElement;
import kotlinx.serialization.json.JsonObject;
import kotlinx.serialization.json.JsonPrimitive;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Base64;

/**
 * Plugin filter that overlaps the end of the current track with the start of the next one.
 *
 * <p>The bot sends the next track inside {@code filters.pluginFilters.crossfade} before it
 * starts the current one:
 * <pre>
 * {"guildId": 1234, "durationMs": 210000, "crossfadeMs": 5000, "curve": "sinusoidal",
 *  "nextTrack": "<base64 encoded track>"}
 * </pre>
 * Lavalink has no queue, so the bot plays the next track itself once the window closes, with
 * {@code position} set to the crossfade length so the overlapping part is not repeated.
 */
public class CrossfadeFilterExtension implements AudioFilterExtension {

    public static final String NAME = "crossfade";

    private static final Logger log = LoggerFactory.getLogger(CrossfadeFilterExtension.class);

    private final CrossfadeRegistry registry;
    private final SolaceAudioConfig config;

    public CrossfadeFilterExtension(CrossfadeRegistry registry, SolaceAudioConfig config) {
        this.registry = registry;
        this.config = config;
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public boolean isEnabled(JsonElement data) {
        return payload(data) != null;
    }

    @Override
    public FloatPcmAudioFilter build(JsonElement data, AudioDataFormat format, FloatPcmAudioFilter output) {
        Payload payload = payload(data);
        if (payload == null) {
            return null;
        }

        long durationMs = payload.durationMs();
        if (durationMs <= 0) {
            durationMs = currentTrackDuration(payload.guildId());
        }
        if (durationMs <= 0 || durationMs == Long.MAX_VALUE) {
            log.debug("Crossfade: the current track of guild {} has no known duration, skipping", payload.guildId());
            return null;
        }

        CrossfadeRegistry.Entry entry = registry.prepare(payload.guildId(), format, durationMs,
                payload.crossfadeMs(), config.getCrossfade().getPreloadAheadMs(), payload.curve(), payload.law(),
                payload.nextTrack());
        if (entry == null) {
            return null;
        }

        return new CrossfadeAudioFilter(output, entry, format.channelCount, format.sampleRate,
                durationMs, entry.crossfadeMs(), entry.preloadAheadMs(), entry.curve(), entry.law());
    }

    /** Length of the track the player is currently on, or 0 when it is unknown. */
    private long currentTrackDuration(long guildId) {
        CrossfadeRegistry.Entry entry = registry.entry(guildId);
        IPlayer player = entry == null ? null : entry.player();
        if (player == null) {
            return 0;
        }
        AudioTrack track = player.getTrack();
        return track == null || track.getInfo() == null ? 0 : track.getInfo().length;
    }

    private Payload payload(JsonElement data) {
        if (data == null || !(data instanceof JsonObject object)) {
            return null;
        }
        SolaceAudioConfig.Crossfade crossfade = config.getCrossfade();
        if (!crossfade.isEnabled() || config.isPassthrough()) {
            return null;
        }

        long guildId = number(object, "guildId");
        if (guildId <= 0) {
            return null;
        }
        String encoded = text(object, "nextTrack");
        if (encoded == null || encoded.isBlank()) {
            return null;
        }
        byte[] nextTrack;
        try {
            nextTrack = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException e) {
            log.warn("Crossfade: the next track of guild {} is not valid base64", guildId);
            return null;
        }
        if (nextTrack.length == 0) {
            return null;
        }

        long crossfadeMs = number(object, "crossfadeMs");
        if (crossfadeMs <= 0) {
            crossfadeMs = crossfade.getDefaultDurationMs();
        }

        return new Payload(guildId, number(object, "durationMs"), crossfadeMs,
                curve(text(object, "curve"), crossfade.getCurve()), law(crossfade.getMode()), nextTrack);
    }

    private static String text(JsonObject object, String key) {
        JsonElement element = object.get(key);
        if (!(element instanceof JsonPrimitive primitive) || !primitive.isString()) {
            return null;
        }
        return primitive.getContent();
    }

    private static long number(JsonObject object, String key) {
        JsonElement element = object.get(key);
        if (!(element instanceof JsonPrimitive primitive)) {
            return -1;
        }
        try {
            return Long.parseLong(primitive.getContent());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static CrossfadeAudioFilter.Curve curve(String requested, String fallback) {
        String name = requested != null ? requested : fallback;
        if (name != null && "linear".equalsIgnoreCase(name)) {
            return CrossfadeAudioFilter.Curve.LINEAR;
        }
        return CrossfadeAudioFilter.Curve.SINUSOIDAL;
    }

    private static CrossfadeAudioFilter.Law law(String mode) {
        if (mode != null && "equalGain".equalsIgnoreCase(mode)) {
            return CrossfadeAudioFilter.Law.EQUAL_GAIN;
        }
        return CrossfadeAudioFilter.Law.EQUAL_POWER;
    }

    private record Payload(long guildId,
                           long durationMs,
                           long crossfadeMs,
                           CrossfadeAudioFilter.Curve curve,
                           CrossfadeAudioFilter.Law law,
                           byte[] nextTrack) {
    }
}
