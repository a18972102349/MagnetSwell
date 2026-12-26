package io.magnetswell.app;

import java.util.*;
import java.util.concurrent.*;
import java.net.*;
import java.io.*;
import static io.magnetswell.app.SearchIndex.*;

/** Opt-in network smoke check. Supply explicit source IDs as arguments. No torrent is downloaded. */
public final class SearchSmoke {
    private static void sample(String address, boolean preview) {
        try {
            URL url = new URL(address);
            HttpURLConnection con = (HttpURLConnection)url.openConnection();
            con.setConnectTimeout(6000);
            con.setReadTimeout(7000);
            con.setInstanceFollowRedirects(false);
            con.setRequestProperty("User-Agent", "MagnetSwell/2.0 (Android)");
            if (preview) con.setRequestProperty("Range", "bytes=0-0");
            try {
                int code = con.getResponseCode();
                String report = address + " " + code + " " + con.getContentType() + " " +
                    con.getContentLengthLong() + " " + con.getHeaderField("Content-Range");
                if (code >= 300 && code < 400) report += " -> " + con.getHeaderField("Location");
                if (code == 200 && !preview) {
                    try (InputStream in = con.getInputStream()) {
                        report += in.read() == 'd' ? " bencode" : " not a dictionary";
                    }
                }
                System.out.println(report);
            } finally { con.disconnect(); }
        } catch (Exception e) { System.out.println(address + " " + e); }
    }

    public static void main(String[] ids) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        for (String id : ids) {
            if ("--samples".equals(id)) {
                for (Hit h : local("")) {
                    pool.execute(() -> sample(h.link, false));
                    if (!h.stream.isEmpty()) pool.execute(() -> sample(h.stream, true));
                }
                continue;
            }
            for (Source s : sources()) {
                if (!s.id.equals(id) || s.webOnly) continue;
                pool.execute(() -> {
                    String term = "ubuntu";
                    if ("ustc".equals(id)) term = "archlinux";
                    if ("kiwix".equals(id)) term = "中文维基百科";
                    if ("foss".equals(id)) term = "linux";
                    long start = System.nanoTime();
                    try {
                        List<Hit> data = search(s, term);
                        System.out.println(s.id + " " + data.size() + " results in " + (System.nanoTime()-start)/1000000 + " ms");
                    } catch (Exception e) {
                        System.out.println(s.id + " " + e.toString());
                    }
                });
            }
        }
        pool.shutdown();
        pool.awaitTermination(2,TimeUnit.MINUTES);
    }
}
