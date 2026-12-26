package io.magnetswell.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static io.magnetswell.app.SearchIndex.*;

/**
 * Offline regression suite. Run on an Android runtime, or swap android.util.JsonReader
 * with the API-compatible com.google.gson.stream.JsonReader in a throwaway JVM build.
 * Optional argument is a developer-only path containing cached HTTP response fixtures.
 */
public final class SearchIndexTest {
    static void expect(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    static Source source(String id) {
        for (Source s : sources()) if (s.id.equals(id)) return s;
        throw new AssertionError(id);
    }
    static String file(String dir, String name) throws IOException {
        return new String(Files.readAllBytes(Paths.get(dir,name)),StandardCharsets.UTF_8);
    }
    static void responses(String dir) throws Exception {
        String[] pages = {
            "magivo=zh_probe/magq.txt","kitty=zh_probe/tcn.txt","garden=zh_probe/字幕anign.txt",
            "moe=zh_probe/moeget.txt","mikan=zh_probe/字幕mikan.txt","dmhy=zh_probe/字幕dmhy.txt",
            "acgnx=zh_probe/字幕acgnx.txt","acgrip=zh_probe/字幕acg.txt","anibt=zh_probe/anibtq.txt",
            "kisssub=zh_probe/kiss2.txt","comicat=zh_probe/comi2.txt","miobt=zh_probe/mbt.txt",
            "cilimo=more_zh/mo1.txt","ciligege=more_zh/ge1.txt",
            "knaben=world_probe/knaben2.dat","torrentscsv=world_probe/torrentscsv.dat",
            "apibay=world_probe/apibay.dat","animetosho=world_probe/animetoshojson.dat","yts=world_probe/yts4.dat",
            "btdig=world_probe/btdig.dat","lime=world_probe/limehtml.dat","rutor=world_probe/rutor.dat",
            "nyaa=world_probe/nyaaubuntu.dat","torrentdownloads=world_probe/torrentdownloads.dat",
            "linuxtracker=linux.raw","kiwix=ki2.raw",
            "ubuntu=open_probe/ubuntu.com_download_alternative-downloads.page",
            "debian=open_probe/cdimage.debian.org_debian-cd_current-live_amd64_bt-hybrid_.page",
            "fedora=open_probe/torrent.fedoraproject.org_torrents_.page",
            "raspi=open_probe/downloads.raspberrypi.com_os_list_imagingutility_v4.json.page",
            "wikidump=open_probe/meta.wikimedia.org_wiki_Data_dump_torrents.page",
            "foss=open_probe/fosstorrents.com_feed_torrents.xml.page",
            "tuna=open_probe/mirrors.tuna.tsinghua.edu.cn_ubuntu-cdimage_ubuntukylin_releases_26.04_release_.page",
            "ustc=open_probe/mirrors.ustc.edu.cn_archlinux_iso_latest_.page",
            "hust=open_probe/mirrors.hust.edu.cn_ubuntu-releases_26.10_.page",
            "nju=open_probe/mirror.nju.edu.cn_ubuntu-cdimage_xubuntu_releases_26.04_release_.page",
            "sysu=open_probe/mirror.sysu.edu.cn_ubuntu-cdimage_lubuntu_releases_26.04_release_.page",
            "bfsu=open_probe/mirrors.bfsu.edu.cn_ubuntu-cdimage_kubuntu_releases_26.04_release_.page",
            "lzu=open_probe/mirror.lzu.edu.cn_ubuntu-releases_22.04_.page",
            "aliyun=open_probe/mirrors.aliyun.com_debian-cd_current_amd64_bt-cd_.page"
        };
        int passed = 0;
        for (String entry : pages) {
            String[] split = entry.split("=");
            Source s = source(split[0]);
            try {
                List<Hit> hits = parse(s,file(dir,split[1]),deadline(7));
                System.out.println(s.id + ": " + hits.size());
                if (hits.isEmpty()) continue;
                for (Hit h : hits) {
                    expect(!h.title.isEmpty() && s.name.equals(h.source), s.id+" invalid title");
                    expect(!hash(h.link).isEmpty() || (h.link.startsWith("https://") && h.link.endsWith(".torrent")), s.id+" invalid link");
                }
                passed++;
            } catch (Exception e) {
                System.out.println(s.id + " failed: " + e.getMessage());
            }
        }
        expect(!SearchHtml.detailHash(false,file(dir,"more_zh/xc1.txt")).isEmpty(),"wuji");
        expect(SearchHtml.detailHash(true,file(dir,"more_zh/sbtest.txt")).isEmpty(),"sobt blocked hash");
        expect(!SearchHtml.detailHash(true,file(dir,"more_zh/sb2.txt")).isEmpty() ||
               !SearchHtml.detailHash(true,file(dir,"more_zh/sb3.txt")).isEmpty(),"sobt");
        expect(passed == pages.length, passed+" / "+pages.length+" cached pages matched");
    }
    public static void main(String[] args) throws Exception {
        int active = 0, websites = 0;
        String digest = "1234567890abcdef1234567890abcdef12345678";
        Set<String> ids = new HashSet<>();
        for (Source s : sources()) {
            expect(ids.add(s.id), "duplicate id");
            expect(s.url.startsWith("https://"),s.id);
            expect(s.browse("magnet:?xt=urn:btih:"+digest).equals(s.url),s.id);
            expect(search(s,digest).isEmpty(),s.id);
            expect(search(s,"https://example.org/private.torrent").isEmpty(),s.id);
            expect(search(s,"  ").isEmpty(), s.id);
            if (s.recommended) active++;
            if (s.webOnly) websites++;
            else {
                String address = address(s, "ubuntu &x=example");
                expect(address.startsWith("https://") && !address.contains("&x=") && !address.contains(" "),s.id);
                if (s.tags != null) expect(!address.contains("ubuntu%20"),s.id);
            }
        }
        expect(sources().size()==45 && active==15 && websites==1, "inventory");
        expect(search(source("yuhua"),"ubuntu").isEmpty(),"no passive queries");
        expect(source("yuhua").browse("a/b").endsWith("/search/a%2Fb-1.html"),"web search");
        expect(local("").size()==7 && local("Ubuntu").size()==2 && local("电影").size()==4, "catalog");
        expect(local("大雄兔").get(0).stream.endsWith("Big%20Buck%20Bunny.mp4"),"preview");
        expect(!hash("magnet:?xt=urn:btih:2QPX3K5ICAFBD3NYDGGNACCHFZDKSHUX").isEmpty(),"base32");
        expect(hash("0000000000000000000000000000000000000000").isEmpty(),"zero digest");
        expect(hash("magnet:?xt=urn:btih:"+digest+"&xt=urn:btih:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa").isEmpty(),"ambiguous digest");
        String json = "{\"response\":{\"docs\":[{\"identifier\":\"public-dataset\",\"title\":[\"Open data\"]},{\"identifier\":\"../../bad\"}]}}";
        List<Hit> archive = parse(source("archive"),json,deadline(7));
        expect(archive.size()==1 && archive.get(0).title.equals("Open data") &&
            archive.get(0).link.equals("https://archive.org/download/public-dataset/public-dataset_archive.torrent"),"archive");
        String rss = "<rss><channel><item><title>Record</title><infohash>"+digest+"</infohash><size>2048</size></item></channel></rss>";
        List<Hit> datasets = parse(source("academic"),rss,deadline(7));
        expect(datasets.size()==1 && datasets.get(0).link.endsWith("/"+digest+".torrent"), "academic");
        try {
            parse(source("nyaa"),"<!DOCTYPE rss>"+rss,deadline(7));
            throw new AssertionError("unsafe XML accepted");
        } catch (IOException expected) { /* expected */ }
        String feed = "<rss><channel><item><title>Example</title><enclosure url=\"magnet:?xt=urn:btih:"+digest+"&amp;ws=https://bad.example/\"/></item></channel></rss>";
        List<Hit> clean = parse(source("dmhy"),feed,deadline(7));
        expect(clean.size()==1 && !clean.get(0).link.contains("bad.example"),"web seed stripping");
        if (args.length > 0) responses(args[0]);
        System.out.println("SearchIndexTest OK");
    }
}
