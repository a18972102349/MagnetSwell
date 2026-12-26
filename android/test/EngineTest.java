package io.magnetswell.app;

import java.io.*;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Locale;
import java.util.Random;
import java.util.function.BooleanSupplier;

import org.libtorrent4j.SessionManager;
import org.libtorrent4j.SettingsPack;
import org.libtorrent4j.TcpEndpoint;
import org.libtorrent4j.swig.settings_pack;

/**
 * Desktop JVM integration test using the published libtorrent4j desktop native library.
 * The trackerless torrent and both local files are generated from deterministic random
 * bytes. Test sessions use localhost only. There is no external torrent or tracker.
 */
public final class EngineTest {
    private static final int PIECE = 16384;
    private static final int FIRST = 5 * PIECE;
    private static final byte[] PAYLOAD = new byte[FIRST + 3 * PIECE + 567];
    private static byte[] torrent;
    private static String id, magnet;
    private static int checks;
    private static File root;

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    interface Action { void run() throws Exception; }

    static void rejects(Action action, String message) throws Exception {
        try { action.run(); }
        catch (IllegalArgumentException | IOException | IllegalStateException expected) { checks++; return; }
        throw new AssertionError(message);
    }

    static void makeTorrent() throws Exception {
        new Random(146).nextBytes(PAYLOAD);
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        ByteArrayOutputStream hashes = new ByteArrayOutputStream();
        for (int i = 0; i < PAYLOAD.length; i += PIECE) {
            sha1.update(PAYLOAD, i, Math.min(PIECE, PAYLOAD.length - i));
            hashes.write(sha1.digest());
        }
        ByteArrayOutputStream info = new ByteArrayOutputStream();
        String prefix = "d5:filesld6:lengthi" + FIRST + "e4:pathl5:a.mp4eed6:lengthi"
                + (PAYLOAD.length - FIRST) + "e4:pathl5:b.mp4eee4:name5:local12:piece lengthi"
                + PIECE + "e6:pieces" + hashes.size() + ":";
        info.write(prefix.getBytes(StandardCharsets.US_ASCII));
        info.write(hashes.toByteArray());
        info.write('e');
        StringBuilder digest = new StringBuilder();
        for (byte b : sha1.digest(info.toByteArray())) digest.append(String.format(Locale.US, "%02x", b & 255));
        id = digest.toString();
        magnet = "magnet:?xt=urn:btih:" + id + "&dn=local";
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        encoded.write("d4:info".getBytes(StandardCharsets.US_ASCII));
        encoded.write(info.toByteArray());
        encoded.write('e');
        torrent = encoded.toByteArray();
    }

    static File meta(String label) { return new File(root, label + "-meta"); }
    static File base(String label) { return new File(root, label + "-files"); }

    static TransferEngine init(String label) throws IOException {
        TransferEngine engine = new TransferEngine(meta(label), base(label), true);
        engine.load();
        return engine;
    }

    static void fill(String label, boolean both) throws Exception {
        File sub = new File(new File(base(label), id), "local");
        Files.createDirectories(sub.toPath());
        Files.write(new File(sub, "a.mp4").toPath(), Arrays.copyOf(PAYLOAD, FIRST));
        if (both) Files.write(new File(sub, "b.mp4").toPath(), Arrays.copyOfRange(PAYLOAD, FIRST, PAYLOAD.length));
    }

    static String describe(TransferEngine.Job j) {
        return j.status() + " bytes=" + j.done + "/" + j.total + " peers=" + j.peers
                + (j.handle == null ? "" : " state=" + j.handle.status(true).state()
                        + " wanted=" + j.handle.status(true).totalWanted()
                        + " verified=" + j.handle.status(true).totalWantedDone()
                        + " files=" + Arrays.toString(j.handle.filePriorities())
                        + " pieces=" + Arrays.toString(j.handle.piecePriorities()));
    }

    static void waitFor(String reason, TransferEngine engine, TransferEngine.Job job,
                        int timeout, BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + timeout * 1_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (engine != null) engine.tick();
            if (!job.error.isEmpty() || System.nanoTime() > deadline)
                throw new AssertionError(reason + ": " + describe(job));
            Thread.sleep(75);
        }
        check(job.error.isEmpty(), reason);
        System.out.println(reason + " OK: " + describe(job));
    }

    static BitSet only(int index) {
        BitSet bitSet = new BitSet();
        bitSet.set(index);
        return bitSet;
    }

    static void localCheck() throws Exception {
        TransferEngine engine = init("prefilled");
        try {
            rejects(() -> engine.add("magnet:?dn=missing", null, "", false), "Invalid magnet accepted");
            rejects(() -> engine.add("", new byte[]{1,2,3}, "", false), "Invalid torrent accepted");
            check(engine.queue.isEmpty(), "Invalid jobs left in queue");
            fill("prefilled", true);
            TransferEngine.Job job = engine.add("", torrent, "", true);
            check(job.id.equals(id) && job.items.length == 2 && job.total == PAYLOAD.length, "Metadata");
            check(job.choose && job.paused && job.handle == null, "Expected selection before downloading");
            check(job.items[0].offset == 0 && job.items[1].offset == FIRST, "File offset");
            rejects(() -> engine.add(magnet, null, "", false), "Magnet did not deduplicate against .torrent");
            rejects(() -> engine.add("", torrent, "", false), "Duplicate .torrent accepted");
            rejects(() -> engine.select(job, new BitSet()), "Empty selection accepted");
            engine.select(job, only(1));
            check(!job.choose && job.active() && !job.picked(0) && job.picked(1), "Selection");
            waitFor("Selected .torrent completed from verified files", engine, job, 12, () -> job.complete);
            check(job.percent() == 100 && job.done == PAYLOAD.length - FIRST, "Selected-byte total");
            waitFor("Resume data written", null, job, 8, () -> new File(meta("prefilled"), id + ".resume").length() > 0);
        } finally { engine.shutdown(); }
        TransferEngine restart = init("prefilled");
        try {
            check(restart.queue.size() == 1, "Saved queue");
            TransferEngine.Job restored = restart.queue.get(0);
            check(restored.complete && restored.percent() == 100 && restored.items.length == 2, "Completion after restart");
            check(restored.items[1].name().equals("b.mp4") && restored.picked(1) && !restored.picked(0), "Saved file choice");
            File file = restored.items[1].locate(restored.folder);
            restart.remove(restored, false);
            check(restart.queue.isEmpty() && file.isFile(), "Remove but keep files");
        } finally { restart.shutdown(); }
    }

    static void pausedCheck() throws Exception {
        TransferEngine engine = init("partial");
        try {
            fill("partial", false);
            engine.online = false;
            TransferEngine.Job job = engine.add("", torrent, "", false);
            check(job.waitingNetwork && job.handle == null, "Network gate");
            engine.online = true;
            waitFor("Resumed from offline state with one verified file", engine, job, 10, () -> job.done == FIRST);
            engine.pause(job);
            check(job.paused && !job.complete && !job.active(), "Paused partial job");
            waitFor("Partial resume data written", null, job, 8, () -> new File(meta("partial"), id + ".resume").length() > 0);
        } finally { engine.shutdown(); }
        TransferEngine restarted = init("partial");
        try {
            check(restarted.queue.size() == 1, "Partial queue restored");
            TransferEngine.Job job = restarted.queue.get(0);
            check(job.done == FIRST && !job.complete && job.paused && job.items.length == 2, "Saved partial state");
            restarted.resume(job);
            waitFor("Resumed job reuses verified pieces", restarted, job, 10, () -> job.handle.havePiece(3));
            String url = restarted.stream(job, job.items[0], "video/mp4");
            HttpURLConnection http = (HttpURLConnection)new URL(url).openConnection(Proxy.NO_PROXY);
            http.setConnectTimeout(3000);
            http.setReadTimeout(5000);
            http.setRequestProperty("Range", "bytes=1300-33629");
            try {
                check(http.getResponseCode() == 206, "Streaming status");
                byte[] read = new byte[33630 - 1300];
                try (DataInputStream input = new DataInputStream(http.getInputStream())) { input.readFully(read); }
                check(Arrays.equals(read, Arrays.copyOfRange(PAYLOAD, 1300, 33630)), "Streaming verified bytes");
            } finally { http.disconnect(); }
            restarted.select(job, only(0));
            waitFor("Reselected first file only", restarted, job, 10, () -> job.complete);
            check(job.done == FIRST && job.total == FIRST && !job.picked(1), "Reselection progress");
        } finally { restarted.shutdown(); }
    }

    static void peerCheck(boolean select, boolean restart) throws Exception {
        String name = restart ? "restart" : select ? "select" : "auto";
        TransferEngine seed = init("seed-" + name);
        TransferEngine replica = init("replica-" + name);
        TransferEngine recv = init(name);
        try {
            fill("seed-" + name, true);
            TransferEngine.Job origin = seed.add("", torrent, "", false);
            // Do not tick the seed: the client normally stops sharing at completion.
            waitFor("Local seeder ready", null, origin, 10, () -> origin.handle.status(true).isSeeding());
            Field session = TransferEngine.class.getDeclaredField("session");
            session.setAccessible(true);
            SessionManager manager = (SessionManager)session.get(seed);
            int port = manager.swig().listen_port();
            check(port > 0 && !manager.isDhtRunning() && origin.handle.trackers().isEmpty(), "Seed isolation");
            TcpEndpoint peer = new TcpEndpoint("127.0.0.1", port);
            // Pausing metadata acquisition can disconnect the first peer. Use a second
            // local seed for the payload to avoid libtorrent's per-peer reconnect delay.
            fill("replica-" + name, true);
            TransferEngine.Job copy = replica.add("", torrent, "", false);
            waitFor("Payload seed ready", null, copy, 10, () -> copy.handle.status(true).isSeeding());
            int second = ((SessionManager)session.get(replica)).swig().listen_port();
            check(second > 0 && second != port, "Local seed endpoints");
            TcpEndpoint payloadPeer = new TcpEndpoint("127.0.0.1", second);
            TransferEngine.Job job = recv.add(magnet, null, "", select);
            check(!job.paused && job.items.length == 0 && job.id.equals(id), "Magnet initial state");
            check(!((SessionManager)session.get(recv)).isDhtRunning() && job.handle.trackers().isEmpty(), "Receiver isolation");
            // Both independent peers have the same IP on this test host.
            SettingsPack options = new SettingsPack()
                    .setBoolean(settings_pack.bool_types.allow_multiple_connections_per_ip.swigValue(), true)
                    .setInteger(settings_pack.int_types.min_reconnect_time.swigValue(), 1);
            ((SessionManager)session.get(recv)).applySettings(options);
            job.handle.swig().connect_peer(peer.swig());
            waitFor("Magnet metadata from loopback peer", recv, job, 20, () -> job.items.length == 2);
            if (!select) {
                job.handle.swig().connect_peer(payloadPeer.swig());
                waitFor("Entire magnet without file dialog", recv, job, 20, () -> job.complete);
                check(job.total == PAYLOAD.length && job.done == job.total, "Full download count");
                check(Arrays.equals(Files.readAllBytes(job.items[0].locate(job.folder).toPath()),
                        Arrays.copyOf(PAYLOAD, FIRST)), "Full download first file");
                check(Arrays.equals(Files.readAllBytes(job.items[1].locate(job.folder).toPath()),
                        Arrays.copyOfRange(PAYLOAD, FIRST, PAYLOAD.length)), "Full download second file");
                return;
            }
            check(job.choose && job.done == 0 && !job.complete, "Magnet should await file selection");
            waitFor("Magnet metadata cached", null, job, 8, () -> new File(meta(name), id + ".resume").length() > 0);
            if (restart) {
                recv.shutdown();
                recv = init(name);
            }
            check(recv.queue.size() == 1 && recv.queue.get(0).items.length == 2, "Magnet metadata after restart");
            TransferEngine.Job again = recv.queue.get(0);
            check(again.choose && again.paused && !again.complete, "Magnet choice state after restart");
            recv.select(again, only(1));
            waitFor("File selection applied to native handle", recv, again, 6,
                    () -> again.handle.status(true).totalWanted() == PAYLOAD.length - FIRST);
            again.handle.swig().connect_peer(payloadPeer.swig());
            waitFor("Downloaded selected file from loopback peer", recv, again, 25, () -> again.complete);
            check(again.done == PAYLOAD.length - FIRST && !again.picked(0), "Magnet file selection");
            check(Arrays.equals(Files.readAllBytes(again.items[1].locate(again.folder).toPath()),
                    Arrays.copyOfRange(PAYLOAD, FIRST, PAYLOAD.length)), "Peer transfer data");
        } finally {
            recv.shutdown();
            replica.shutdown();
            seed.shutdown();
        }
    }

    static void clean(File file) throws Exception {
        if (!Files.isSymbolicLink(file.toPath()) && file.isDirectory()) {
            File[] files = file.listFiles();
            if (files != null) for (File child : files) clean(child);
        }
        Files.deleteIfExists(file.toPath());
    }

    public static void main(String[] args) throws Exception {
        makeTorrent();
        root = Files.createTempDirectory("swell-engine-").toFile();
        try {
            if (args.length == 0 || args[0].equals("local")) localCheck();
            if (args.length == 0 || args[0].equals("partial")) pausedCheck();
            if (args.length == 0 || args[0].equals("peer")) peerCheck(true, true);
            if (args.length == 0 || args[0].equals("live")) peerCheck(true, false);
            if (args.length == 0 || args[0].equals("auto")) peerCheck(false, false);
            System.out.println("TransferEngine: " + checks + " checks passed");
        } finally { clean(root); }
    }
}
