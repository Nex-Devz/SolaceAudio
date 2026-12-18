package com.solaceaudio.sources.youtube;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.regex.Pattern;

/** Resume the same representation at the next unread byte, never at zero. */
final class RangeStream extends InputStream {
    private static final Pattern RANGE = Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+)");
    private final HttpClient client;
    private final URI uri;
    private final String agent;
    private volatile InputStream body;
    private volatile long readStarted;
    private java.util.concurrent.ScheduledFuture<?> watchdog;

    void watch(java.util.concurrent.ScheduledExecutorService scheduler) {
        watchdog = scheduler.scheduleWithFixedDelay(() -> {
            InputStream current = body;
            long started = readStarted;
            if (current != null && started != 0 && System.nanoTime() - started > 8_000_000_000L) {
                try { current.close(); } catch (IOException ignored) {}
            }
        }, 1, 1, java.util.concurrent.TimeUnit.SECONDS);
    }

    private long position, total, end;
    private int retries;
    private String etag;
    private boolean closed;
    int status;

    RangeStream(HttpClient client, String url, String agent, long expected) {
        this.client = client;
        this.uri = URI.create(url);
        this.agent = agent;
        total = expected;
    }

    void open() throws IOException {
        var builder = HttpRequest.newBuilder(uri).header("User-Agent", agent)
                .header("Range", "bytes=" + position + "-").timeout(Duration.ofSeconds(10));
        if (etag != null && position > 0) builder.header("If-Range", etag);
        HttpResponse<InputStream> res;
        try {
            res = client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Media request interrupted");
        }
        body = res.body();
        status = res.statusCode();
        String tag = res.headers().firstValue("ETag").orElse(null);
        if (etag != null && !etag.equals(tag)) throw new IOException("Media changed");
        etag = tag;
        long length = res.headers().firstValueAsLong("Content-Length").orElse(-1);
        if (status == 206) {
            var range = RANGE.matcher(res.headers().firstValue("Content-Range").orElse(""));
            if (!range.matches() || Long.parseLong(range.group(1)) != position)
                throw new IOException("Non-contiguous media range");
            end = Long.parseLong(range.group(2)) + 1;
            long size = Long.parseLong(range.group(3));
            if (end <= position || end > size || (total > 0 && total != size)
                    || (length >= 0 && length != end - position)) throw new IOException("Invalid range length");
            total = size;
        } else if (status == 200 && position == 0) {
            if (length >= 0 && total > 0 && total != length) throw new IOException("Invalid media length");
            if (length >= 0) total = length;
            end = total;
        } else {
            throw new IOException("Invalid media response " + status);
        }
    }

    @Override public int read() throws IOException {
        byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
    }

    @Override public int read(byte[] b, int off, int len) throws IOException {
        if (len == 0) return 0;
        while (true) {
            if (closed || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if (total >= 0 && position == total) return -1;
            if (end < 0 || position < end) {
                try {
                    int n;
                    readStarted = System.nanoTime();
                    try {
                        n = body.read(b, off, end < 0 ? len : (int)Math.min(len, end - position));
                    } finally {
                        readStarted = 0;
                    }
                    if (n > 0) {
                        position += n;
                        return n;
                    }
                    if (total < 0) return -1;
                    throw new EOFException("Short media response");
                } catch (IOException e) {
                    if (Thread.currentThread().isInterrupted() || retries++ >= 2) throw e;
                }
            }
            body.close();
            open();
        }
    }

    @Override public void close() throws IOException {
        closed = true;
        if (watchdog != null) watchdog.cancel(false);
        if (body != null) body.close();
    }
}
