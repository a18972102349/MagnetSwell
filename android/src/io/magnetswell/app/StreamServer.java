package io.magnetswell.app;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A single, revocable local media URL. The request path never becomes a file path. */
public final class StreamServer implements Closeable {
    public interface Pieces {
        /** Wait for verified bytes in this file. Return false to end the response. */
        boolean await(long offset, int length) throws IOException;
    }

    private static final int MAX_CLIENTS = 8;
    private static final int BLOCK = 64 * 1024;
    private static final int HEADER_LIMIT = 16 * 1024;
    private static final Pattern RANGE =
            Pattern.compile("bytes[ \\t]*=[ \\t]*([0-9]*)-([0-9]*)", Pattern.CASE_INSENSITIVE);
    private static final Pattern MIME =
            Pattern.compile("[a-zA-Z0-9.+_-]+/[a-zA-Z0-9.+_-]+");

    private final ServerSocket listener;
    private final String authority;
    private final Set<Client> clients = new HashSet<>();
    private volatile Media current;
    private volatile boolean closed;

    private static final class Media {
        final String path = "/" + UUID.randomUUID().toString().replace("-", "");
        final File file;
        final long length;
        final String type;
        final Pieces pieces;

        Media(File file, long length, String mime, Pieces pieces) throws IOException {
            this.file = file.getCanonicalFile();
            this.length = length;
            this.type = mime != null && MIME.matcher(mime).matches() ? mime : "application/octet-stream";
            this.pieces = pieces;
        }
    }

    public StreamServer() throws IOException {
        InetAddress loopback = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
        listener = new ServerSocket(0, MAX_CLIENTS, loopback);
        authority = "127.0.0.1:" + listener.getLocalPort();
        Thread acceptor = new Thread(this::accept, "Swell-local-player");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    /** Replaces the previous URL and interrupts previous readers, including pending seeks. */
    public synchronized String open(File file, long length, String mime, Pieces pieces) throws IOException {
        if (closed) throw new IOException("Server closed");
        if (file == null || pieces == null || length < 0) throw new IOException("Invalid media");
        current = new Media(file, length, mime, pieces);
        cancelReaders();
        return "http://" + authority + current.path;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        current = null;
        quietlyClose(listener);
        cancelReaders();
    }

    private void cancelReaders() {
        for (Client c : clients) {
            quietlyClose(c.socket);
            c.interrupt();
        }
    }

    private static void quietlyClose(Closeable c) {
        try { c.close(); } catch (IOException ignored) { }
    }

    private void accept() {
        while (!closed) {
            try {
                Socket s = listener.accept();
                synchronized (this) {
                    if (closed || clients.size() >= MAX_CLIENTS || !s.getInetAddress().isLoopbackAddress()) {
                        quietlyClose(s);
                    } else {
                        Client c = new Client(s, current);
                        clients.add(c);
                        c.start();
                    }
                }
            } catch (IOException e) {
                if (!closed) close();
                return;
            }
        }
    }

    private final class Client extends Thread {
        final Socket socket;
        final Media media;

        Client(Socket socket, Media media) {
            super("Swell-media-read");
            this.socket = socket;
            this.media = media;
            setDaemon(true);
        }

        @Override public void run() {
            try {
                socket.setSoTimeout(5000);
                socket.setTcpNoDelay(true);
                handle(new BufferedInputStream(socket.getInputStream()), socket.getOutputStream());
            } catch (IOException | RuntimeException ignored) {
                // A seek, network error, or removal of this torrent may cancel a response.
            } finally {
                quietlyClose(socket);
                synchronized (StreamServer.this) { clients.remove(this); }
            }
        }

        private void handle(InputStream input, OutputStream output) throws IOException {
            String header = readHeader(input);
            if (header == null) {
                reply(output, "400 Bad Request", "", 0);
                return;
            }
            String[] lines = header.split("\\r\\n");
            if (lines.length == 0) {
                reply(output, "400 Bad Request", "", 0);
                return;
            }
            String[] request = lines[0].split(" ", -1);
            if (request.length != 3 || !("HTTP/1.1".equals(request[2]) || "HTTP/1.0".equals(request[2]))) {
                reply(output, "400 Bad Request", "", 0);
                return;
            }
            if (media == null || media != current || !media.path.equals(request[1])) {
                reply(output, "404 Not Found", "", 0);
                return;
            }
            boolean head = "HEAD".equals(request[0]);
            if (!head && !"GET".equals(request[0])) {
                reply(output, "405 Method Not Allowed", "Allow: GET, HEAD\r\n", 0);
                return;
            }
            String range = null;
            boolean hostSeen = false;
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon < 1 || lines[i].charAt(0) <= ' ') {
                    reply(output, "400 Bad Request", "", 0);
                    return;
                }
                String key = lines[i].substring(0, colon).trim();
                String value = lines[i].substring(colon + 1).trim();
                if ("Host".equalsIgnoreCase(key)) {
                    if (hostSeen || !authority.equals(value)) {
                        reply(output, "400 Bad Request", "", 0);
                        return;
                    }
                    hostSeen = true;
                } else if ("Range".equalsIgnoreCase(key)) {
                    if (range != null) {
                        reply(output, "400 Bad Request", "", 0);
                        return;
                    }
                    range = value;
                } else if ("Transfer-Encoding".equalsIgnoreCase(key)
                        || ("Content-Length".equalsIgnoreCase(key) && !"0".equals(value))) {
                    reply(output, "400 Bad Request", "", 0);
                    return;
                }
            }
            long size = media.length;
            long start = 0;
            long end = size - 1;
            String fields = "Content-Type: " + media.type + "\r\n";
            if (range != null) {
                Matcher m = RANGE.matcher(range);
                try {
                    if (!m.matches() || size == 0) throw new NumberFormatException();
                    if (m.group(1).isEmpty()) {
                        long suffix = Long.parseLong(m.group(2));
                        if (suffix == 0) throw new NumberFormatException();
                        start = Math.max(0L, size - suffix);
                    } else {
                        start = Long.parseLong(m.group(1));
                        if (!m.group(2).isEmpty()) end = Math.min(end, Long.parseLong(m.group(2)));
                        if (start > end) throw new NumberFormatException();
                    }
                } catch (NumberFormatException invalid) {
                    reply(output, "416 Range Not Satisfiable", "Content-Range: bytes */" + size + "\r\n", 0);
                    return;
                }
                fields += "Content-Range: bytes " + start + "-" + end + "/" + size + "\r\n";
            }
            reply(output, range == null ? "200 OK" : "206 Partial Content", fields, end - start + 1);
            if (!head && start <= end) sendBytes(output, start, end);
        }

        private boolean active() {
            return !isInterrupted() && !socket.isClosed() && media == current;
        }

        private void sendBytes(OutputStream output, long offset, long end) throws IOException {
            byte[] block = new byte[BLOCK];
            RandomAccessFile reader = null;
            try {
                while (active() && offset <= end) {
                    int count = (int) Math.min(end - offset + 1, BLOCK);
                    if (!media.pieces.await(offset, count) || !active()) return;
                    // A verified piece can briefly precede the disk write or file creation.
                    int retry = 0;
                    while (media.file.length() < offset + count) {
                        if (!active() || retry++ >= 100) return;
                        try { Thread.sleep(30); }
                        catch (InterruptedException e) { interrupt(); return; }
                    }
                    if (reader == null) {
                        if (!media.file.isFile() || !media.file.equals(media.file.getCanonicalFile())) return;
                        reader = new RandomAccessFile(media.file, "r");
                        reader.seek(offset);
                    }
                    reader.readFully(block, 0, count);
                    if (!active()) return;
                    output.write(block, 0, count);
                    offset += count;
                }
            } finally {
                if (reader != null) quietlyClose(reader);
            }
        }
    }

    private static String readHeader(InputStream in) throws IOException {
        long started = System.nanoTime();
        StringBuilder text = new StringBuilder(512);
        while (text.length() < HEADER_LIMIT && System.nanoTime() - started < 5_000_000_000L) {
            int b = in.read();
            if (b == -1 || (b < 32 && b != '\t' && b != '\r' && b != '\n') || b > 126) return null;
            text.append((char) b);
            int n = text.length();
            if (n >= 4 && b == '\n' && text.charAt(n - 2) == '\r'
                    && text.charAt(n - 3) == '\n' && text.charAt(n - 4) == '\r') {
                return text.substring(0, n - 4);
            }
        }
        return null;
    }

    private static void reply(OutputStream out, String status, String fields, long length) throws IOException {
        String header = "HTTP/1.1 " + status + "\r\nConnection: close\r\nAccept-Ranges: bytes\r\n"
                + "Cache-Control: no-store\r\n" + fields + "Content-Length: " + length + "\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }
}
