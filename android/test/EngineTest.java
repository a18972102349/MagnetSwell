package io.magnetswell.app;

import java.io.*;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Locale;
import java.util.Random;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import com.sun.net.httpserver.HttpServer;

import org.libtorrent4j.AddTorrentParams;
import org.libtorrent4j.SessionManager;
import org.libtorrent4j.SettingsPack;
import org.libtorrent4j.TcpEndpoint;
import org.libtorrent4j.TorrentFlags;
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

    static String field(String s) { return s.length() + ":" + s; }

    static byte[] sources(String tracker, String webSeed, boolean privateTorrent) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        String trackers = tracker.isEmpty() ? "" : "8:announce" + field(tracker)
                + "13:announce-listll" + field(tracker) + "el" + field(tracker+"2") + "ee";
        output.write(("d" + trackers + "4:info").getBytes(StandardCharsets.US_ASCII));
        output.write(torrent, 7, torrent.length - 9);
        if (privateTorrent) output.write("7:privatei1e".getBytes(StandardCharsets.US_ASCII));
        String tail = webSeed.isEmpty() ? "" : "8:url-listl" + field(webSeed) + "e";
        output.write(("e" + tail + "e").getBytes(StandardCharsets.US_ASCII));
        return output.toByteArray();
    }

    static void recoveryCheck() throws Exception {
        String tracker="http://127.0.0.1:37995/announce", ws="http://127.0.0.1:37996/";
        byte[] fixture=sources(tracker,ws,false), pt=sources(tracker,ws,true);
        AddTorrentParams raw=TransferEngine.decodeTorrent(fixture);
        check(raw.getTrackers().size()==2&&raw.getUrlSeeds().contains(ws),"Preserve announcement tiers and URL seeds");
        check(TransferEngine.hash(raw.getTorrentInfo().infoHashes()).equals(id),"Wrong fixture identity");
        TransferEngine validation=init("validation");
        try{
            String v2=String.join("",java.util.Collections.nCopies(32,"8f"));
            TransferEngine.Job mixed=validation.add(magnet+"&xt=urn:btmh:1220"+v2,null,"",false,true);
            check(mixed.v1Hash.equals(id)&&mixed.v2Hash.equals(v2),"Full hybrid identity not retained");
            rejects(()->validation.supplyMetadata(mixed,torrent),"Missing advertised v2 identity accepted");
            check(mixed.items.length==0&&mixed.active(),"Invalid response changed hybrid state");
            validation.pause(mixed);
            validation.supplyMetadata(mixed,torrent);
            check(mixed.paused&&mixed.items.length==0,"Paused job resumed from cache");
            validation.online=false;
            check(MagnetInput.publisherSeed(id).isEmpty(),"Unexpected web seed for unknown hash");
            String[] examples={"dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c","08ada5a7a6183aae1e09d831df6748d566095a10",
                    "c9e15763f722f23e98a29decdfae341b98d53056","209c8226b299b308beaf2b9cd3fb49212dbd13ec",
                    "43519d14444904f6015e1a0d92018068fb0a49fa","a3b4136a174e30b121a6bb6ab75b577ea7eda5f3"};
            for(int i=0;i<examples.length;i++){
                String uri="magnet:?xt=urn:btih:"+examples[i];
                TransferEngine.Job example=validation.add(uri,null,"",false,true);
                AddTorrentParams parameters=AddTorrentParams.parseMagnetUri(uri);
                validation.prepareSources(example,parameters);
                String seed=MagnetInput.publisherSeed(examples[i]);
                check(seed.startsWith(i<4?"https://webtorrent.io/":"https://releases.ubuntu.com/"),"Publisher lookup");
                check(parameters.getUrlSeeds().contains(seed)&&example.handle==null,"Publisher seed prepared offline");
            }
        }finally{validation.shutdown();}
        TransferEngine engine=init("discovery");
        try {
            TransferEngine.Job j=engine.add(magnet,null,"unknown",true);
            check(!j.publicMagnet && j.v1Hash.equals(id) && !engine.eligible(j),"Bare magnets must not inherit public trackers");
            engine.supplyMetadata(j,fixture);
            check(j.items.length==0,"Unexpected replacement without permission");
            engine.boostPublic(j);
            check(j.publicMagnet&&engine.eligible(j),"Public opt-in");
            AddTorrentParams prepared=AddTorrentParams.parseMagnetUri(magnet);
            engine.prepareSources(j,prepared);engine.prepareSources(j,prepared);
            check(prepared.getTrackers().size()==TrackerPool.URLS.length,"Pre-metadata tracker count or deduplication");
            check(new HashSet<>(prepared.getTrackerTiers()).size()==TrackerPool.URLS.length,"Tracker tiers");
            check(prepared.getTrackers().stream().anyMatch(s->s.startsWith("https://")),"Missing HTTPS fallback");
            check(j.handle.trackers().isEmpty(),"Test session must stay isolated");
            engine.boost=false;
            check(!engine.eligible(j),"Global tracker switch");
            engine.boost=true;
            waitFor("Asynchronous bare magnet status",engine,j,5,()->j.phase.equals("正在获取文件列表"));
            j.lastMove-=31000;j.retryAt-=31000;
            engine.tick();
            check(j.retries==1&&!j.diagnosis.isEmpty(),"Stall recovery while waiting on metadata");
            engine.tick();
            check(j.retries==1 && j.retryAt-j.lastAnnounce>=59000,"Bounded backoff");
            engine.changedNetwork();
            check(j.retries==0&&j.active(),"Network handover recovery");
            byte[] wrong=torrent.clone();
            wrong[wrong.length-8]^=42;
            rejects(()->engine.supplyMetadata(j,wrong),"Mismatched torrent accepted");
            rejects(()->engine.supplyMetadata(j,pt),"Private torrent from a cache accepted");
            check(j.items.length==0,"Untrusted metadata changed the existing job");
            File blocker=new File(meta("discovery"),id+".torrent.tmp");
            Files.createDirectory(blocker.toPath());
            rejects(()->engine.supplyMetadata(j,fixture),"Write failure hidden");
            check(j.items.length==0 && j.active() && j.handle!=null,"Write failure stranded a magnet");
            Files.delete(blocker.toPath());
            String more=magnet+"&tr="+URLEncoder.encode(tracker+"3","UTF-8")+"&x.pe=127.0.0.1:37993";
            check(engine.add(more,null,"",false)==j&&j.trackerCount==1,"Duplicate tracker merge");
            check(j.extraPeers.size()==1,"Duplicate peer hint merge");
            engine.supplyMetadata(j,fixture);
            check(j.items.length==2&&j.choose&&j.paused&&j.handle==null,"Metadata-only choice must survive");
            check(j.webSeedCount==1&&j.trackerCount==3,"Verified metadata lost original or additional sources");
            engine.supplyMetadata(j,torrent);
            check(j.webSeedCount==1&&j.trackerCount==3&&j.choose,"Second cache response overwrote metadata");
            engine.changedNetwork();
            check(j.paused&&j.handle==null,"User pause overridden");
        }finally{engine.shutdown();}
        TransferEngine restarted=init("discovery");
        try {
            TransferEngine.Job j=restarted.queue.get(0);
            check(j.paused&&j.choose&&j.publicMagnet&&j.extraPeers.size()==1,"Restart lost user choices");
            check(j.webSeedCount==1&&j.trackerCount==3,"Restart lost sources");
            String withSeed=magnet+"&ws="+URLEncoder.encode(ws+"alternative/","UTF-8");
            check(restarted.add(withSeed,null,"",false)==j&&j.webSeedCount==2&&j.paused,"Web seed merge changed paused state");
            check(restarted.queue.size()==1,"Duplicate created two jobs");
            TransferEngine.Job priv=restarted.add("",pt,"",true,true);
            check(priv.privateTorrent&&!priv.publicMagnet&&!restarted.eligible(priv),"Private seeds must not be supplemented");
            rejects(()->restarted.boostPublic(priv),"Private opt-in allowed");
            check(priv.trackerCount==2&&priv.webSeedCount==1,"Private seed lost its own publisher sources");
        }finally{restarted.shutdown();}
        System.out.println("Source retention, public opt-in, backoff, private torrents and duplicate recovery OK");
    }

    static void webCheck() throws Exception {
        // A torrent with no peers must be able to finish using its publisher HTTP seed alone.
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        AtomicInteger reads=new AtomicInteger();
        server.createContext("/local/",exchange->{
            try{
                String name=exchange.getRequestURI().getPath();
                if(!name.equals("/local/a.mp4")&&!name.equals("/local/b.mp4")){exchange.sendResponseHeaders(404,-1);return;}
                int offset=name.endsWith("a.mp4")?0:FIRST;
                int length=offset==0?FIRST:PAYLOAD.length-FIRST;
                int start=0,end=length-1;
                String range=exchange.getRequestHeaders().getFirst("Range");
                if(range!=null){
                    String[] bounds=range.substring(6).split("-");
                    start=Integer.parseInt(bounds[0]);
                    if(bounds.length>1)end=Math.min(end,Integer.parseInt(bounds[1]));
                    exchange.getResponseHeaders().set("Content-Range","bytes "+start+"-"+end+"/"+length);
                }
                exchange.getResponseHeaders().set("Accept-Ranges","bytes");
                exchange.sendResponseHeaders(range==null?200:206,end-start+1);
                exchange.getResponseBody().write(PAYLOAD,offset+start,end-start+1);
                reads.incrementAndGet();
            }finally{exchange.close();}
        });
        server.start();
        TransferEngine e=init("web");
        try{
            String seed="http://127.0.0.1:"+server.getAddress().getPort()+"/";
            TransferEngine.Job j=e.add(magnet,null,"",false);
            check(e.add("",sources("",seed,false),"",true)==j,"Adding matching .torrent should recover stalled magnet");
            check(j.active()&&j.handle!=null&&!j.choose&&j.webSeedCount==1&&j.trackerCount==0,"Active job lost web seed");
            waitFor("Wait for final disk writes",e,j,25,()->j.phase.equals("正在保存文件"));
            check(!j.complete&&j.percent()<100,"File exposed before final I/O acknowledgement");
            waitFor("Trackerless HTTP-only payload",e,j,10,()->j.complete);
            check(reads.get()>=2,"Local HTTP seed not used");
            check(Arrays.equals(Files.readAllBytes(j.items[1].locate(j.folder).toPath()),
                    Arrays.copyOfRange(PAYLOAD,FIRST,PAYLOAD.length)),"HTTP web seed data");
            rejects(()->e.add(magnet,null,"",false,true),"Completed duplicate should stay finished");
        }finally{server.stop(0);e.shutdown();}
    }

    static void delayedCheck() throws Exception {
        TransferEngine e=init("delayed");
        try{
            TransferEngine.Job j=e.add(magnet,null,"",false);
            waitFor("Initial status notification",e,j,5,()->j.phase.equals("正在获取文件列表"));
            // Disconnect just this job from the callback table to model a slow native
            // disk backend. Do not wait eight real seconds or block an alert thread.
            Field table=TransferEngine.class.getDeclaredField("subscriptions");
            table.setAccessible(true);
            ((java.util.Map<?,?>)table.get(e)).remove(j.handle);
            Field state=TransferEngine.Job.class.getDeclaredField("snapshot");
            Field watchFrom=TransferEngine.Job.class.getDeclaredField("watchFrom");
            state.setAccessible(true);watchFrom.setAccessible(true);
            state.set(j,null);watchFrom.setLong(j,watchFrom.getLong(j)-48_000);
            j.done=1234;j.rate=98765;j.peers=4;j.seeds=3;j.lastMove-=48000;j.retryAt-=48000;
            e.tick();
            check(j.active()&&j.phase.equals("等待引擎响应"),"Missing native events undetected");
            check(j.done==1234&&j.rate==0&&j.peers==0&&j.seeds==0,"Stale telemetry");
            check(j.retries==0&&!j.diagnosis.isEmpty(),"Stale job unnecessarily reannounced");
            e.pause(j);e.resume(j);
            waitFor("Resubscribed after delay",e,j,5,()->j.phase.equals("正在获取文件列表"));
            check(j.active()&&j.diagnosis.isEmpty(),"Delay status survived a fresh sample");
            e.remove(j,false);
            check(((java.util.Map<?,?>)table.get(e)).isEmpty(),"Leaked removed handle subscription");
        }finally{e.shutdown();}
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
            job.lastMove-=31000;job.retryAt-=31000;
            engine.tick();
            check(job.retries==1&&job.done==FIRST,"Payload stall recovery lost verified pieces");
            engine.online=false;
            engine.select(job,(BitSet)job.selected.clone());
            check(job.waitingNetwork&&!job.active(),"Offline file selection bypassed network gate");
            waitFor("Selection blocks native transfer offline",null,job,5,
                    ()->job.handle.getFlags().and_(TorrentFlags.PAUSED).non_zero());
            engine.online=true;
            waitFor("File selection after reconnect",engine,job,10,()->job.active()&&job.done==FIRST);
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
            if (args.length == 0 || args[0].equals("sources")) recoveryCheck();
            if (args.length == 0 || args[0].equals("delay")) delayedCheck();
            if (args.length == 0 || args[0].equals("web")) webCheck();
            if (args.length == 0 || args[0].equals("local")) localCheck();
            if (args.length == 0 || args[0].equals("partial")) pausedCheck();
            if (args.length == 0 || args[0].equals("peer")) peerCheck(true, true);
            if (args.length == 0 || args[0].equals("live")) peerCheck(true, false);
            if (args.length == 0 || args[0].equals("auto")) peerCheck(false, false);
            System.out.println("TransferEngine: " + checks + " checks passed");
        } finally { clean(root); }
    }
}
