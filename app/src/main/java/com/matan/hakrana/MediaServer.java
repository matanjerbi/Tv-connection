package com.matan.hakrana;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Serves one movie file over HTTP, with byte ranges, so the TV can pull and seek in it. */
public class MediaServer implements Closeable {
    static final String DLNA = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000";

    private final FileChannel file;
    private final long size;
    private final String mime, path, subsPath;
    private final Consumer<String> log;
    private final ServerSocket server;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    public final AtomicLong sent = new AtomicLong(), requests = new AtomicLong();

    /** SRT text in UTF-8, or null. */
    public volatile byte[] subs;
    public volatile boolean subsAsked;

    public MediaServer(FileChannel file, long size, String mime, String ext, Consumer<String> log) throws IOException {
        this.file = file; this.size = size; this.mime = mime; this.log = log;
        // The subtitles sit next to the movie under the same name, where some TVs look for them by themselves
        String base = "/" + UUID.randomUUID().toString().replace("-", "") + "/movie";
        path = base + "." + ext;
        subsPath = base + ".srt";
        server = new ServerSocket(0);
        pool.execute(() -> {
            while (!server.isClosed()) {
                try {
                    Socket s = server.accept();
                    pool.execute(() -> handle(s));
                } catch (IOException | RejectedExecutionException e) { /* closing, or one bad connection */ }
            }
        });
    }

    public String url(String host) { return "http://" + host + ":" + server.getLocalPort() + path; }

    public String subsUrl(String host) { return "http://" + host + ":" + server.getLocalPort() + subsPath; }

    private void handle(Socket s) {
        open.add(s);
        try (s) {
            s.setSoTimeout(15000);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.ISO_8859_1));
            String first = in.readLine();
            if (first == null) return;
            String range = null, line;
            while ((line = in.readLine()) != null && !line.isEmpty())
                if (line.toLowerCase(Locale.ROOT).startsWith("range:")) range = line.substring(6).trim();
            String[] p = first.split(" ");
            OutputStream out = s.getOutputStream();
            boolean head = p[0].equals("HEAD");
            byte[] srt = subs;
            if (p.length > 1 && srt != null && p[1].equals(subsPath)) {
                subsAsked = true;
                log.accept(p[0] + " subtitles");
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/x-subrip; charset=utf-8\r\nContent-Length: " + srt.length
                        + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                if (!head) out.write(srt);
                out.flush();
                return;
            }
            if (p.length < 2 || !p[1].equals(path)) { status(out, "404 Not Found", 0, null); return; }
            if (!head && !p[0].equals("GET")) { status(out, "405 Method Not Allowed", 0, null); return; }
            long from = 0, to = size - 1;
            if (range != null) {
                try {
                    String r = range.toLowerCase(Locale.ROOT).replace("bytes=", "").split(",")[0].trim();
                    int d = r.indexOf('-');
                    if (d == 0) from = Math.max(0, size - Long.parseLong(r.substring(1)));
                    else {
                        from = Long.parseLong(r.substring(0, d));
                        if (d < r.length() - 1) to = Math.min(to, Long.parseLong(r.substring(d + 1)));
                    }
                } catch (RuntimeException e) { range = null; from = 0; to = size - 1; }
                if (from > to) { status(out, "416 Range Not Satisfiable", 0, "bytes */" + size); return; }
            }
            requests.incrementAndGet();
            log.accept(p[0] + " " + (range == null ? "all" : range));
            if (srt != null) captions = "\r\nCaptionInfo.sec: " + subsUrl(s.getLocalAddress().getHostAddress());
            status(out, range == null ? "200 OK" : "206 Partial Content", to - from + 1,
                    range == null ? null : "bytes " + from + "-" + to + "/" + size);
            if (head) return;
            ByteBuffer buf = ByteBuffer.allocate(256 * 1024);
            while (from <= to) {
                buf.clear();
                buf.limit((int) Math.min(buf.capacity(), to - from + 1));
                int n = file.read(buf, from);
                if (n <= 0) break;
                out.write(buf.array(), 0, n);
                from += n;
                sent.addAndGet(n);
            }
        } catch (IOException e) {
            // A TV drops connections all the time, for example on every seek
        } finally { open.remove(s); }
    }

    private volatile String captions = "";

    private void status(OutputStream out, String code, long len, String contentRange) throws IOException {
        String h = "HTTP/1.1 " + code + "\r\nContent-Type: " + mime + "\r\nContent-Length: " + len
                + "\r\nAccept-Ranges: bytes\r\nConnection: close\r\ntransferMode.dlna.org: Streaming"
                + "\r\ncontentFeatures.dlna.org: " + DLNA + captions
                + (contentRange == null ? "" : "\r\nContent-Range: " + contentRange) + "\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }

    @Override public void close() {
        try { server.close(); } catch (IOException e) { /* already closed */ }
        for (Socket s : open) try { s.close(); } catch (IOException e) { /* already closed */ }
        pool.shutdown();
    }
}
