package io.magnetswell.app;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Standalone loopback integration tests, no Android runtime or external network needed. */
public final class StreamServerTest {
    static final byte[] data = new byte[196737];
    static int checks;
    static void check(boolean condition, String error) {
        if (!condition) throw new AssertionError(error);
        checks++;
    }

    static final class Response {
        String header;
        byte[] body;
        Response(byte[] raw) {
            int pos = new String(raw, StandardCharsets.ISO_8859_1).indexOf("\r\n\r\n");
            if (pos < 0) throw new AssertionError("No response headers");
            header = new String(raw, 0, pos + 2, StandardCharsets.US_ASCII);
            body = Arrays.copyOfRange(raw, pos + 4, raw.length);
        }
        Response expect(int status, int size) {
            check(header.startsWith("HTTP/1.1 " + status + " "), header);
            check(header.contains("\r\nContent-Length: " + size + "\r\n"), header);
            return this;
        }
        void match(int start, int until) {
            check(Arrays.equals(body, Arrays.copyOfRange(data, start, until)), "Wrong bytes in response");
        }
    }

    static Response request(String address, String method, String fields) throws IOException {
        URI uri = URI.create(address);
        try (Socket socket = new Socket(uri.getHost(), uri.getPort())) {
            socket.setSoTimeout(6000);
            String request = method + " " + uri.getRawPath() + " HTTP/1.1\r\nHost: " + uri.getAuthority()
                    + "\r\n" + (fields.isEmpty() ? "" : fields + "\r\n") + "\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            InputStream input = socket.getInputStream();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            try {
                int n;
                while ((n = input.read(buf)) != -1) bytes.write(buf, 0, n);
            } catch (java.net.SocketException reset) {
                if (bytes.size() == 0) throw reset;
            }
            return new Response(bytes.toByteArray());
        }
    }
    static FutureTask<Response> async(String address, String fields) {
        FutureTask<Response> task = new FutureTask<>(() -> request(address, "GET", fields));
        Thread worker = new Thread(task);
        worker.setDaemon(true);
        worker.start();
        return task;
    }

    public static void main(String[] args) throws Exception {
        new Random(2026).nextBytes(data);
        File temp = File.createTempFile("swell-test-", ".mp4");
        StreamServer server = new StreamServer();
        try {
            Files.write(temp.toPath(), data);
            AtomicInteger calls = new AtomicInteger();
            String url = server.open(temp, data.length, "video/mp4", (off, len) -> {
                if (len <= 0 || len > 131072 || off < 0 || off + len > data.length)
                    throw new IOException("Unexpected block");
                calls.incrementAndGet();
                return true;
            });
            check(url.startsWith("http://127.0.0.1:"), "Not loopback");
            check(URI.create(url).getPath().matches("/[a-zA-Z0-9]{32}"), "Token");
            Response head = request(url, "HEAD", "").expect(200, data.length);
            check(head.body.length == 0 && head.header.contains("Content-Type: video/mp4"), "HEAD");
            check(request(url, "HEAD", "Range: bytes=0-1").expect(206, 2).body.length == 0, "HEAD range");
            check(calls.get() == 0, "HEAD requests should not wait for pieces");
            request(url, "GET", "").expect(200, data.length).match(0, data.length);
            check(calls.get() >= 2, "Large request should span multiple blocks");
            Response range = request(url, "GET", "rAnGe: bYtEs=5-1027").expect(206, 1023);
            check(range.header.contains("Content-Range: bytes 5-1027/" + data.length), "Content-Range");
            range.match(5, 1028);
            request(url, "GET", "Range: bytes=-100").expect(206, 100).match(data.length - 100, data.length);
            request(url, "GET", "Range: bytes=-999999").expect(206, data.length).match(0, data.length);
            request(url, "GET", "Range: bytes=42-").expect(206, data.length - 42).match(42, data.length);
            request(url, "GET", "Range: bytes=196736-999999").expect(206, 1).match(196736, data.length);
            for (String bad : new String[]{"1-2,3-4", "-0", "123-122", "0--", "-", "196737-",
                    "1234567899999999999999999-", "abc-d"}) {
                Response error = request(url, "GET", "Range: bytes=" + bad).expect(416, 0);
                check(error.header.contains("Content-Range: bytes */" + data.length), "416");
            }
            request(url, "GET", "Range: bytes=0-1\r\nRange: bytes=2-3").expect(400, 0);
            request(url, "GET", "Host: test.invalid").expect(400, 0);
            request(url + "/../another.mp4", "GET", "").expect(404, 0);
            request(url + "%00", "GET", "").expect(404, 0);
            request(url, "POST", "").expect(405, 0);
            String empty = server.open(temp, 0, "video/mp4", (off, len) -> false);
            request(url, "GET", "").expect(404, 0);
            request(empty, "GET", "").expect(200, 0);
            request(empty, "GET", "Range: bytes=0-").expect(416, 0);
            String blocked = server.open(temp, data.length, "video/mp4", (off, len) -> false);
            check(request(blocked, "GET", "").body.length == 0, "Unverified bytes escaped");

            Files.delete(temp.toPath());
            String late = server.open(temp, data.length, "video/mp4", (off, len) -> {
                Files.write(temp.toPath(), data);
                return true;
            });
            request(late, "GET", "Range: bytes=300-301").expect(206, 2).match(300, 302);

            CountDownLatch seeking = new CountDownLatch(1), cancelled = new CountDownLatch(1);
            String seeks = server.open(temp, data.length, "video/mp4", (off, len) -> {
                if (off != 0) return true;
                seeking.countDown();
                try { Thread.sleep(10000); }
                catch (InterruptedException e) { cancelled.countDown(); }
                return false;
            });
            FutureTask<Response> pending = async(seeks, "Range: bytes=0-10");
            check(seeking.await(3, TimeUnit.SECONDS), "First seek did not start");
            request(seeks, "GET", "Range: bytes=42-99").expect(206, 58).match(42, 100);
            server.open(temp, data.length, "video/mp4", (off, len) -> true);
            check(cancelled.await(3, TimeUnit.SECONDS), "Did not interrupt previous reader");
            check(pending.get(3, TimeUnit.SECONDS).body.length == 0, "Stale bytes");
            request(seeks, "GET", "").expect(404, 0);
            server.close();
            boolean rejected = false;
            try { server.open(temp, data.length, "video/mp4", (off, len) -> true); }
            catch (IOException ok) { rejected = true; }
            check(rejected, "Server reopened after shutdown");
            System.out.println("StreamServer: " + checks + " checks passed");
        } finally {
            server.close();
            Files.deleteIfExists(temp.toPath());
        }
    }
}
