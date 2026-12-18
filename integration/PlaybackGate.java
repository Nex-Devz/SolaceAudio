package com.solaceaudio.plugin;

import com.sedmelluq.discord.lavaplayer.format.StandardAudioDataFormats;
import com.sedmelluq.discord.lavaplayer.player.*;
import com.sedmelluq.discord.lavaplayer.player.event.*;
import com.sedmelluq.discord.lavaplayer.track.*;
import com.sedmelluq.discord.lavaplayer.tools.io.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.springframework.stereotype.Component;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;

/** Test-only Spring component. Package exclusively into a disposable local copy. */
@Component
public class PlaybackGate {
    private final SolaceAudioPlugin plugin;
    public PlaybackGate(SolaceAudioPlugin plugin) { this.plugin = plugin; }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        new Thread(() -> {
            var pool = Executors.newFixedThreadPool(4);
            try {
                Thread.sleep(1500);
                var manager = plugin.getPlayerManager();
                manager.getConfiguration().setOutputFormat(StandardAudioDataFormats.DISCORD_PCM_S16_LE);
                var jobs = new ArrayList<Future<Boolean>>();
                for (String row : Files.readAllLines(Path.of("tracks.tsv"))) {
                    if (!row.isBlank()) jobs.add(pool.submit(() -> play(manager, row.split("\\t"))));
                }
                boolean pass = !jobs.isEmpty();
                for (var job : jobs) {
                    try { pass &= job.get(240,TimeUnit.SECONDS); }
                    catch (Exception e) { pass = false; }
                }
                System.out.println("GATE DONE " + pass);
            } catch (Throwable e) { e.printStackTrace(); }
            finally { pool.shutdownNow(); }
        }, "playback-gate").start();
    }

    private boolean play(AudioPlayerManager manager, String[] fields) {
        String label = fields[0];
        var player = manager.createPlayer();
        var end = new AtomicReference<String>("NONE");
        var error = new AtomicBoolean();
        player.addListener(event -> {
            if (event instanceof TrackEndEvent e) end.set(e.endReason.name());
            if (event instanceof TrackExceptionEvent e) {
                error.set(true);
                e.exception.printStackTrace();
            }
        });
        try {
            var item = manager.loadItemSync(fields[1]);
            var tracks = item instanceof AudioPlaylist list ? list.getTracks() :
                    item instanceof AudioTrack one ? List.of(one) : List.<AudioTrack>of();
            var track = tracks.stream().filter(candidate -> {
                var info = candidate.getInfo();
                return info.title.toLowerCase(Locale.ROOT).contains(fields[2].toLowerCase(Locale.ROOT))
                        && (info.author + " " + info.title).toLowerCase(Locale.ROOT).contains(fields[3].toLowerCase(Locale.ROOT))
                        && (info.length == 0 || Math.abs(info.length - Long.parseLong(fields[4])) <= 4000);
            }).findFirst().orElse(null);
            if (track == null) {
                System.out.println("GATE " + label + " NO_MATCH " + tracks.stream().limit(3).map(t -> t.getInfo().title + "/" + t.getInfo().author + "/" + t.getDuration()).toList());
                return false;
            }
            var out = new ByteArrayOutputStream();
            manager.encodeTrack(new MessageOutput(out),track);
            track = manager.decodeTrack(new MessageInput(new ByteArrayInputStream(out.toByteArray()))).decodedTrack;
            System.out.println("GATE " + label + " START " + track.getSourceManager().getSourceName() + " " + track.getInfo().title + " " + track.getInfo().author + " " + track.getDuration());
            player.playTrack(track);
            long bytes = 0, last = -1, loud = 0;
            long expected = track.getInfo().length > 0 ? track.getInfo().length : Long.parseLong(fields[4]);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(50);
            while (player.getPlayingTrack() != null && bytes/192 < expected + 10000) {
                var frame = player.provide();
                if (frame == null) {
                    if (System.nanoTime() > deadline) throw new TimeoutException();
                    Thread.sleep(3);
                    continue;
                }
                if (frame.isTerminator()) break;
                deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
                byte[] data = frame.getData();
                bytes += data.length;
                last = frame.getTimecode();
                for (int i=1; i<data.length; i+=2) {
                    if (Math.abs((int)data[i])>1) { loud++; break; }
                }
            }
            long duration = bytes/192;
            boolean ok = !error.get() && "FINISHED".equals(end.get()) && Math.abs(duration-expected)<2500 &&
                    Math.abs(last-expected)<2500 && loud*20 > duration/2;
            System.out.println("GATE " + label + " " + (ok?"PASS":"FAIL") + " actualMs=" + duration + " last=" + last + " expected=" + expected + " activeFrames=" + loud + " end=" + end.get());
            return ok;
        } catch (Throwable e) {
            System.out.println("GATE " + label + " FAILED " + e.getClass().getSimpleName());
            e.printStackTrace();
            return false;
        } finally { player.destroy(); }
    }
}
