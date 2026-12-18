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
                if (!Boolean.getBoolean("gate.opus"))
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
                System.out.println("STATS " + com.solaceaudio.resolver.PlaybackStats.snapshot());
                System.out.println("GATE DONE " + pass);
            } catch (Throwable e) { e.printStackTrace(); }
            finally { pool.shutdownNow(); }
        }, "playback-gate").start();
    }

    // Inspect the actual decoder chain on the disposable test node only.
    private String delegates(AudioTrack track) throws Exception {
        var field = DelegatedAudioTrack.class.getDeclaredField("delegate");
        field.setAccessible(true);
        var names = new StringJoiner(">");
        for (int i = 0; track != null && i < 10; i++) {
            names.add(track.getClass().getSimpleName());
            track = track instanceof DelegatedAudioTrack ? (AudioTrack) field.get(track) : null;
        }
        return names.toString();
    }

    private boolean play(AudioPlayerManager manager, String[] fields) {
        String label = fields[0];
        var player = manager.createPlayer();
        boolean speech = label.equals("TTS");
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
            long start = System.nanoTime();
            var item = manager.loadItemSync(fields[1]);
            long lookup = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            var tracks = item instanceof AudioPlaylist list ? list.getTracks() :
                    item instanceof AudioTrack one ? List.of(one) : List.<AudioTrack>of();
            var track = tracks.stream().filter(candidate -> {
                var info = candidate.getInfo();
                return info.title.toLowerCase(Locale.ROOT).contains(fields[2].toLowerCase(Locale.ROOT))
                        && (info.author + " " + info.title).toLowerCase(Locale.ROOT).contains(fields[3].toLowerCase(Locale.ROOT))
                        && (speech || info.length == 0 || Math.abs(info.length - Long.parseLong(fields[4])) <= 4000);
            }).findFirst().orElse(null);
            if (track == null) {
                System.out.println("GATE " + label + " NO_MATCH " + tracks.stream().limit(3).map(t -> t.getInfo().title + "/" + t.getInfo().author + "/" + t.getDuration()).toList());
                return false;
            }
            var out = new ByteArrayOutputStream();
            manager.encodeTrack(new MessageOutput(out),track);
            track = manager.decodeTrack(new MessageInput(new ByteArrayInputStream(out.toByteArray()))).decodedTrack;
            System.out.println("GATE " + label + " START " + track.getSourceManager().getSourceName() + " " + track.getInfo().title + " " + track.getInfo().author + " " + track.getDuration());
            long first = -1;
            String route = "";
            player.playTrack(track);
            long bytes = 0, last = -1, loud = 0;
            var gaps = new ArrayList<String>();
            long omitted = 0;
            long expected = track.getInfo().length > 0 ? track.getInfo().length : Long.parseLong(fields[4]);
            if (speech) expected = 15000;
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
                if (first < 0) {
                    first = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                    route = delegates(track);
                }
                byte[] data = frame.getData();
                if (Boolean.getBoolean("gate.opus")) {
                    if (data.length == 0 || !frame.getFormat().equals(StandardAudioDataFormats.DISCORD_OPUS))
                        throw new IllegalStateException("Expected a nonempty Opus packet");
                    bytes += frame.getFormat().frameDuration() * 192;
                } else bytes += data.length;
                long next = frame.getTimecode();
                if (last >= 0 && next - last > 21) {
                    gaps.add((last + 20) + "-" + next);
                    omitted += next - last - 20;
                }
                last = next;
                if (Boolean.getBoolean("gate.opus")) {
                    if (!Arrays.equals(data, frame.getFormat().silenceBytes())) loud++;
                } else for (int i=1; i<data.length; i+=2) {
                    if (Math.abs((int)data[i])>1) { loud++; break; }
                }
            }
            long duration = bytes/192;
            long media = track.getDuration();
            long reference = Long.parseLong(fields[4]);
            boolean catalogMatch = Math.abs(duration-expected)<2500 && Math.abs(last-expected)<2500;
            // A discrepant catalog needs two independent checks: container and fixture.
            boolean mediaMatch = media > 0 && Math.abs(media-reference)<2500 &&
                    Math.abs(duration-media)<2500 && Math.abs(last-media)<2500 &&
                    Math.abs(duration-reference)<2500 && Math.abs(last-reference)<2500;
            if (fields.length == 6) {
                String observed = gaps.isEmpty() ? "none" : String.join(",", gaps);
                System.out.println("SEGMENTS " + label + " omittedMs=" + omitted + " gaps=" + observed);
                catalogMatch = observed.equals(fields[5]) && Math.abs(duration + omitted - expected) < 2500
                        && Math.abs(last - expected) < 2500;
                mediaMatch = false;
            }
            boolean ok = !error.get() && "FINISHED".equals(end.get()) &&
                    (speech ? duration > 300 && duration < 15000 : catalogMatch || mediaMatch) &&
                    loud*20 > duration/2;
            System.out.println("GATE " + label + " " + (ok?"PASS":"FAIL") + " actualMs=" + duration + " last=" + last + " expected=" + expected + " activeFrames=" + loud + " end=" + end.get() + " lookupMs=" + lookup + " firstMs=" + first + " mediaMs=" + media + " catalogMatch=" + catalogMatch + " route=" + route);
            return ok;
        } catch (Throwable e) {
            System.out.println("GATE " + label + " FAILED " + e.getClass().getSimpleName());
            e.printStackTrace();
            return false;
        } finally { player.destroy(); }
    }
}
