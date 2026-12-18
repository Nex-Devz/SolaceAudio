package com.solaceaudio.plugin;

import com.solaceaudio.filter.CrossfadeRegistry;
import dev.arbjerg.lavalink.api.IPlayer;
import dev.arbjerg.lavalink.api.ISocketContext;
import dev.arbjerg.lavalink.api.PluginEventHandler;

/**
 * Keeps the crossfade state in sync with the players: every guild gets one entry, and the
 * hidden player that decodes the next track is released when its guild goes away.
 */
public class CrossfadePluginEventHandler extends PluginEventHandler implements AutoCloseable {
    private final com.solaceaudio.resolver.PlaybackStats stats = new com.solaceaudio.resolver.PlaybackStats();

    @Override public void close() { stats.close(); }

    private final CrossfadeRegistry registry;

    public CrossfadePluginEventHandler(CrossfadeRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void onNewPlayer(ISocketContext context, IPlayer player) {
        stats.attach(player.getAudioPlayer());
        registry.onNewPlayer(player);
    }

    @Override
    public void onDestroyPlayer(ISocketContext context, IPlayer player) {
        stats.detach(player.getAudioPlayer());
        registry.onDestroyPlayer(player);
    }
}
