package io.magnetswell.app;

import java.io.*;
import java.util.*;
import java.util.regex.Pattern;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;
import static io.magnetswell.app.SearchIndex.*;

/** Bounded SAX parsing for public RSS and OPDS. No external entities or HTML rendering. */
final class SearchFeeds extends DefaultHandler {
    private final Source s;
    private final List<Hit> rows = new ArrayList<>();
    private final Map<String,String> fields = new HashMap<>();
    private final StringBuilder text = new StringBuilder();
    private boolean valid;
    private int depth, item;
    private SearchFeeds(Source src) { s = src; }

    static List<Hit> parse(Source src, String data) throws Exception {
        if ("torrentdownloads".equals(src.id) && data.contains("</rss>"))
            data = data.substring(0,data.lastIndexOf("</rss>")+6);
        if (data.contains("<!DOCTYPE") || data.contains("<!ENTITY") || data.indexOf('\0') >= 0)
            throw new IOException("无效订阅");
        if (data.startsWith("\ufeff")) data = data.substring(1);
        SearchFeeds parser = new SearchFeeds(src);
        SAXParserFactory factory = SAXParserFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.newSAXParser().parse(new InputSource(new StringReader(data)), parser);
        if (!parser.valid) throw new IOException("无法识别订阅");
        return parser.rows;
    }

    @Override public InputSource resolveEntity(String publicId, String systemId) throws SAXException {
        throw new SAXException("不允许外部实体");
    }

    @Override public void startElement(String uri, String name, String qName, Attributes a) throws SAXException {
        if (++depth > 60) throw new SAXException("订阅层次过深");
        if (depth == 1 && "feed".equals(name)) valid = true;
        if (depth == 2 && "channel".equals(name)) valid = true;
        if ("error".equals(name)) throw new SAXException("来源返回错误");
        if (item == 0 && ("item".equals(name) || "entry".equals(name))) {
            item = depth;
            fields.clear();
        }
        if (item == 0) return;
        text.setLength(0);
        if ("enclosure".equals(name)) {
            fields.put("target", a.getValue("url"));
            fields.put("length", a.getValue("length"));
        } else if ("link".equals(name) && "application/x-zim".equals(a.getValue("type"))) {
            fields.put("target", a.getValue("href"));
            fields.put("length", a.getValue("length"));
        }
    }
    @Override public void characters(char[] chars, int start, int length) {
        if (item != 0 && text.length() < 4000) text.append(chars, start, Math.min(length, 4000 - text.length()));
    }
    @Override public void endElement(String uri, String name, String qName) {
        if (item != 0 && depth == item) {
            if (rows.size() < (s.tags == null ? LIMIT : 12000)) finish();
            item = 0;
        } else if (item != 0 && (depth == item+1 || "contentLength".equals(name))) {
            String key = name.toLowerCase(Locale.ROOT);
            if (!fields.containsKey(key) && text.length() > 0) fields.put(key, text.toString().trim());
        }
        text.setLength(0);
        depth--;
    }
    private String first(String... keys) {
        for (String k : keys) {
            String val = fields.get(k);
            if (val != null && !val.isEmpty()) return val;
        }
        return "";
    }
    private void finish() {
        String name = first("title"), target = first("target");
        String bytes = first("contentlength","size","length"), link = first("link");
        String digest = hash(first("infohash", "info_hash"));
        if (name.isEmpty() || excluded(first("category"))) return;
        switch (s.id) {
            case "kiwix":
                if (target.matches("https://(?:(?:lb|lbo)\\.)?download\\.kiwix\\.org/zim/[\\w%./+-]+\\.zim")) {
                    String file = decode(target.substring(target.lastIndexOf('/')+1,target.length()-4));
                    torrent(rows,s,name+" · "+file,target+".torrent",bytes);
                }
                break;
            case "academic":
                if (!digest.isEmpty()) torrent(rows,s,name,s.url+"download/"+digest+".torrent",bytes);
                break;
            case "foss":
                if (link.matches("https://fosstorrents\\.com/direct-files/[A-Za-z0-9](?:[A-Za-z0-9._+-]|%20){1,250}\\.torrent"))
                    torrent(rows,s,name,link,bytes);
                break;
            case "mikan":
                if (target.matches(Pattern.quote(s.url)+"Download/\\d{8}/"+HASH+"\\.torrent"))
                    torrent(rows,s,name,target,bytes);
                break;
            case "anibt": case "acgrip":
                String suffix = "anibt".equals(s.id) ? "api/torrent/rel_[a-zA-Z0-9_-]{1,90}" : "t/\\d{1,16}";
                if (target.matches(Pattern.quote(s.url)+suffix+"\\.torrent"))
                    torrent(rows,s,name,target,bytes);
                break;
            case "kisssub": case "miobt": case "comicat":
                // Ignore HTTP enclosure addresses. Match the embedded identifier to the detail URL.
                digest = hash(field(target,"hash"));
                if (!digest.isEmpty() && link.replaceFirst("^http://", "https://").equalsIgnoreCase(s.url+"show-"+digest+".html"))
                    add(rows,s,name,digest,bytes,"");
                break;
            case "acgnx": case "dmhy":
                add(rows,s,name,target,bytes,"");
                break;
            default:
                add(rows,s,name,digest,bytes,first("seeders"));
        }
    }
}
