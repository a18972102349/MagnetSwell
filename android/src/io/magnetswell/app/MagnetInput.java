package io.magnetswell.app;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.regex.*;

final class MagnetInput {
    private static final String WEB="https://webtorrent.io/torrents/";
    private static final String UBUNTU="https://releases.ubuntu.com/24.04/";
    private static final Pattern LINK=Pattern.compile("(?i)magnet(?::|%3a)(?:/{0,2}\\?|%3f)");
    static String publisherSeed(String hash){
        switch(hash){
            case "dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c":
            case "08ada5a7a6183aae1e09d831df6748d566095a10":
            case "c9e15763f722f23e98a29decdfae341b98d53056":
            case "209c8226b299b308beaf2b9cd3fb49212dbd13ec":return WEB;
            case "43519d14444904f6015e1a0d92018068fb0a49fa":return UBUNTU+"ubuntu-24.04.5.1-desktop-amd64.iso";
            case "a3b4136a174e30b121a6bb6ab75b577ea7eda5f3":return UBUNTU+"ubuntu-24.04.5-live-server-amd64.iso";
            default:return "";
        }
    }
    static String publisherTorrent(String hash){
        switch(hash){
            case "dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c":return WEB+"big-buck-bunny.torrent";
            case "08ada5a7a6183aae1e09d831df6748d566095a10":return WEB+"sintel.torrent";
            case "c9e15763f722f23e98a29decdfae341b98d53056":return WEB+"cosmos-laundromat.torrent";
            case "209c8226b299b308beaf2b9cd3fb49212dbd13ec":return WEB+"tears-of-steel.torrent";
            case "323a0048d87ca79b68f12a6350a57776b6a3b7fb":return "https://academictorrents.com/download/"+hash+".torrent";
            default:String seed=publisherSeed(hash);return seed.isEmpty()?"":seed+".torrent";
        }
    }
    static String publisherHash(String address){
        if(!address.startsWith("https://"))return "";
        for(String hash:new String[]{"dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c",
            "08ada5a7a6183aae1e09d831df6748d566095a10","c9e15763f722f23e98a29decdfae341b98d53056",
            "209c8226b299b308beaf2b9cd3fb49212dbd13ec","43519d14444904f6015e1a0d92018068fb0a49fa",
            "a3b4136a174e30b121a6bb6ab75b577ea7eda5f3","323a0048d87ca79b68f12a6350a57776b6a3b7fb"}){
            if(address.equals(publisherTorrent(hash)))return hash;
        }
        return "";
    }
    private static String decode(String s){
        try{return URLDecoder.decode(s.replace("+","%2B"),"UTF-8");}catch(Exception e){return s;}
    }
    static String normalize(String input){
        if(input.length()>64000)return "";
        String s=input.replaceAll("[\\u200B-\\u200D\\uFEFF]","").trim().replaceAll("^[\"'“<]|[\"'”>]$","").trim();
        if(s.regionMatches(true,0,"thunder://",0,10)){
            try{
                String text=new String(Base64.getDecoder().decode(s.substring(10)),StandardCharsets.UTF_8);
                if(!text.startsWith("AA")||!text.endsWith("ZZ")||text.length()<5)return "";
                s=text.substring(2,text.length()-2).trim();
                if(!LINK.matcher(s).lookingAt())return "";
            }catch(IllegalArgumentException e){return "";}
        }
        if(s.matches("(?i)[0-9a-f]{40}|[a-zA-Z2-7]{32}"))s="urn:btih:"+s;
        if(s.matches("(?i)[0-9a-f]{64}"))s="urn:btmh:1220"+s;
        if(s.regionMatches(true,0,"urn:bt",0,6))s="magnet:?xt="+s;
        if(s.regionMatches(true,0,"https://",0,8))return "https://"+s.substring(8);
        Matcher m=LINK.matcher(s);
        if(!m.find())return s;
        s=s.substring(m.start()).split("[\\r\\n<>\"“”]",2)[0].trim();
        if(s.charAt(6)=='%')s=decode(s);
        s=s.replaceFirst("(?i)^magnet:/{0,2}\\?","").replaceAll("(?i)&(?:amp|#38);","&")
            .replaceAll("[。；，、]+$","");
        StringBuilder result=new StringBuilder("magnet:?");
        for(String item:s.split("&")){
            int eq=item.indexOf('=');
            if(eq<=0)continue;
            String key=item.substring(0,eq).trim().toLowerCase(Locale.ROOT),v=item.substring(eq+1);
            if(key.equals("xt")){
                v=decode(v).replaceFirst("(?i)^urn:btih:","urn:btih:").replaceFirst("(?i)^urn:btmh:","urn:btmh:");
                v=v.split("\\s",2)[0];
                if(v.startsWith("urn:btih:")&&v.length()==41)v="urn:btih:"+v.substring(9).toUpperCase(Locale.ROOT);
            }else if(key.equals("x.pe"))v=v.replaceAll("(?i)%3a",":").replaceAll("(?i)%5b","[").replaceAll("(?i)%5d","]");
            if(result.length()>8)result.append('&');
            result.append(key).append('=').append(v);
        }
        return result.toString();
    }
}
