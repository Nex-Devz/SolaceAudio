package com.solaceaudio.sources.youtube;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Cache only entire, successfully decoded streams. Disk errors must not stop playback. */
final class MediaCache extends FilterInputStream {
    private static final Set<Path> WRITING = ConcurrentHashMap.newKeySet();
    private final Path target;
    private Path part;
    private OutputStream output;
    private final long expected;
    private long count;
    private boolean owner;

    static Path path(String directory, String id, boolean webm) {
        if (id == null || !id.matches("[a-zA-Z0-9_-]{11}")) return null;
        return Path.of(directory, "v2-" + id + (webm ? ".webm" : ".m4a")).toAbsolutePath().normalize();
    }

    private static String digest(Path path) throws IOException {
        try (var input = new DigestInputStream(Files.newInputStream(path), MessageDigest.getInstance("SHA-256"))) {
            input.transferTo(OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(input.getMessageDigest().digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static boolean valid(Path path) {
        if (path == null || !Files.isRegularFile(path)) return false;
        try {
            return Files.readString(Path.of(path + ".sha256")).equals(digest(path));
        } catch (IOException e) { return false; }
    }

    MediaCache(InputStream input, Path target, long expected) {
        super(input);
        this.target = target;
        this.expected = expected;
        if (target == null || expected <= 0 || !WRITING.add(target)) return;
        owner = true;
        try {
            Files.createDirectories(target.getParent());
            part = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".part");
            output = new BufferedOutputStream(Files.newOutputStream(part));
        } catch (IOException ignored) { discard(); }
    }

    @Override public int read() throws IOException {
        byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
    }

    @Override public int read(byte[] bytes, int offset, int length) throws IOException {
        int n = in.read(bytes, offset, length);
        if (output != null && n > 0) {
            try {
                output.write(bytes, offset, n);
                count += n;
            } catch (IOException ignored) { discard(); }
        }
        return n;
    }

    @Override public long skip(long count) throws IOException {
        if (output == null || count <= 0) return in.skip(count);
        long skipped = 0;
        byte[] chunk = new byte[8192];
        while (skipped < count) {
            int n = read(chunk, 0, (int)Math.min(count - skipped, chunk.length));
            if (n < 0) break;
            skipped += n;
        }
        return skipped;
    }

    boolean commit() {
        if (output == null || count != expected || Thread.currentThread().isInterrupted()) return false;
        try {
            output.close();
            output = null;
            String hash = digest(part);
            Files.move(part, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(Path.of(target + ".sha256"), hash);
            return true;
        } catch (IOException ignored) { return false; }
    }

    private void discard() {
        if (!owner) return;
        try {
            if (output != null) output.close();
        } catch (IOException ignored) {}
        try {
            if (part != null) Files.deleteIfExists(part);
        } catch (IOException ignored) {}
        output = null;
        owner = false;
        WRITING.remove(target);
    }

    @Override public void close() throws IOException {
        discard();
        super.close();
    }
}
