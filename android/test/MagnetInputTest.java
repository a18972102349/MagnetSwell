package io.magnetswell.app;

import java.util.Base64;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.libtorrent4j.AddTorrentParams;

public class MagnetInputTest {
    static int checks;
    static void ok(boolean yes){
        if(!yes)throw new AssertionError("Failed check "+(checks+1));
        checks++;
    }
    public static void main(String[] args)throws Exception{
        String hash="dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c";
        String magnet="magnet:?xt=urn:btih:"+hash;
        for(String input:new String[]{magnet,hash,magnet.toUpperCase(java.util.Locale.ROOT),
            magnet.substring(11),magnet.replace(":?","://?"),"链接： “"+magnet+"”",
            magnet.replace("urn:btih:","URN%3ABTIH%3A"),"“\u200b"+magnet+"”",
            URLEncoder.encode(magnet,"UTF-8"),"thunder://"+Base64.getEncoder().encodeToString(
            ("AA"+magnet+"ZZ").getBytes(StandardCharsets.UTF_8)),magnet+"。"}){
            String uri=MagnetInput.normalize(input);
            ok(AddTorrentParams.parseMagnetUri(uri).getInfoHashes().getV1().toHex().equalsIgnoreCase(hash));
        }
        String enriched=MagnetInput.normalize(magnet+"&amp;TR=https%3A%2F%2Fexample.org%2Fa&amp;x.pe=127.0.0.1%3A6881");
        AddTorrentParams p=AddTorrentParams.parseMagnetUri(enriched);
        ok(p.getTrackers().contains("https://example.org/a"));
        ok(p.peers().get(0).port()==6881);
        ok(MagnetInput.normalize(hash+hash.substring(0,24)).startsWith("magnet:?xt=urn:btmh:1220"));
        ok(MagnetInput.normalize("thunder://bad").isEmpty());
        ok(MagnetInput.normalize("https://example.org/test.torrent").equals("https://example.org/test.torrent"));
        ok(MagnetInput.normalize("abcdefghijklmnopqrstuvwxyz234567").equals("magnet:?xt=urn:btih:ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"));
        for(String digest:new String[]{hash,"a3b4136a174e30b121a6bb6ab75b577ea7eda5f3","323a0048d87ca79b68f12a6350a57776b6a3b7fb"}){
            String url=MagnetInput.publisherTorrent(digest);
            ok(MagnetInput.publisherHash(url).equals(digest));
            ok(MagnetInput.publisherHash(url+"?other=1").isEmpty());
            ok(MagnetInput.publisherHash(url.replace("https://","https://example.invalid/")).isEmpty());
        }
        System.out.println("MagnetInput OK: "+checks);
    }
}
