package com.solaceaudio.resolver;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager;
import java.lang.reflect.Field;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Lavaplayer exposes only a read-only view. Modify the registry once at startup. */
public final class SourceRegistry {
    private static final Logger log = LoggerFactory.getLogger(SourceRegistry.class);
    private SourceRegistry() {}

    @SuppressWarnings("unchecked")
    public static List<AudioSourceManager> mutableSources(AudioPlayerManager manager) {
        Class<?> clazz = manager.getClass();

        while (clazz != null && clazz != Object.class) {
            for (Field field : clazz.getDeclaredFields()) {
                try {
                    if (!List.class.isAssignableFrom(field.getType())) continue;
                    field.setAccessible(true);
                    Object value = field.get(manager);
                    if (value instanceof List) {
                        List<?> list = (List<?>) value;
                        if (!list.isEmpty() && list.get(0) instanceof AudioSourceManager && list.equals(manager.getSourceManagers())) {
                            return (List<AudioSourceManager>) value;
                        }
                        if (list.isEmpty() && field.getName().toLowerCase().contains("source")) {
                            return (List<AudioSourceManager>) value;
                        }
                    }
                } catch (java.lang.reflect.InaccessibleObjectException e) {
                    log.warn("Reflective access denied for field '{}' on '{}'. " +
                            "Source registration failed. Add --add-opens to JVM args if needed: {}",
                            field.getName(), clazz.getName(), e.getMessage());
                    return null;
                } catch (Exception ignored) {
                }
            }
            clazz = clazz.getSuperclass();
        }

        return null;
    }

}
