package io.magnetswell.app;

import android.util.JsonReader;
import java.io.*;
import java.util.*;
import static io.magnetswell.app.SearchIndex.*;

/** The application needs a small number of metadata fields, never executable site content. */
final class SearchJson {
    private int remaining = 70000;
    private Object read(JsonReader reader, int depth) throws IOException {
        if (--remaining < 0 || depth > 24) throw new IOException("来源数据过于复杂");
        switch (reader.peek()) {
            case BEGIN_OBJECT:
                Map<String, Object> obj = new HashMap<>();
                reader.beginObject();
                while (reader.hasNext()) obj.put(reader.nextName(), read(reader, depth+1));
                reader.endObject();
                return obj;
            case BEGIN_ARRAY:
                List<Object> arr = new ArrayList<>();
                reader.beginArray();
                while (reader.hasNext()) arr.add(read(reader, depth+1));
                reader.endArray();
                return arr;
            case NULL: reader.nextNull(); return null;
            case BOOLEAN: return String.valueOf(reader.nextBoolean());
            case NUMBER: case STRING: return reader.nextString();
            default: throw new IOException("无法识别的数据结构");
        }
    }
    private static Object get(Object o, String key) {
        return o instanceof Map ? ((Map<?,?>)o).get(key) : null;
    }
    private static String v(Object row, String... keys) {
        for (String key : keys) {
            Object obj = get(row, key);
            // Internet Archive may represent a title as a list of translations.
            if ("title".equals(key) && obj instanceof List && !((List<?>)obj).isEmpty())
                obj = ((List<?>)obj).get(0);
            if (obj instanceof String && !((String)obj).isEmpty()) return (String)obj;
        }
        return "";
    }
    private static boolean blockKnaben(Object row) {
        Object ids = get(row, "categoryId");
        List<?> list = ids instanceof List ? (List<?>) ids : Collections.singletonList(ids);
        for (Object id : list) if (number(String.valueOf(id)) / 1000000 == 5) return true;
        return excluded(v(row,"tracker")) || excluded(v(row,"category"));
    }
    static List<Hit> parse(Source s, String data) throws Exception {
        List<Hit> out = new ArrayList<>();
        Object root;
        try (JsonReader reader = new JsonReader(new StringReader(data))) {
            root = new SearchJson().read(reader, 0);
        }
        Object rows;
        switch (s.id) {
            case "archive": rows = get(get(root, "response"), "docs"); break;
            case "cilimo":
                rows = get(root,"results");
                if (rows == null && "0".equals(v(root,"total"))) return out;
                break;
            case "garden": rows = "OK".equals(v(root, "status")) ? get(root, "resources") : null; break;
            case "moe": rows = "true".equals(v(root, "success")) ? get(root, "torrents") : null; break;
            case "knaben": rows = get(root, "hits"); break;
            case "torrentscsv": rows = get(root, "torrents"); break;
            case "yts":
                rows = get(get(root, "data"), "movies");
                if (rows == null && "0".equals(v(get(root,"data"), "movie_count"))) return out;
                break;
            case "raspi": rows = get(root,"os_list"); break;
            default: rows = root;
        }
        if (!(rows instanceof List)) throw new IOException("来源未返回预期数据");
        Deque<Object> queue = new LinkedList<>((List<?>) rows);
        while (!queue.isEmpty() && out.size() < LIMIT) {
            Object row = queue.removeFirst();
            String name = v(row, "torrent_name","title_long","title","name");
            String bytes = v(row, "size_bytes","total_size","size","length","bytes");
            String seeds = v(row, "liveSeeders","seeders");
            switch (s.id) {
                case "archive":
                    String id = v(row, "identifier");
                    if (id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,99}"))
                        torrent(out,s,name.isEmpty()?id:name,s.url+"download/"+id+"/"+id+"_archive.torrent",v(row,"item_size"));
                    break;
                case "raspi":
                    Object children = get(row,"subitems");
                    if (children instanceof List) queue.addAll((List<?>) children);
                    String url = v(row, "url");
                    if (url.matches("https://downloads\\.raspberrypi\\.com/(raspios_[a-z0-9_]+)/images/\\1-\\d{4}-\\d\\d-\\d\\d/\\d{4}-\\d\\d-\\d\\d-raspios-[a-z0-9-]+\\.img\\.xz"))
                        torrent(out, s, name, url+".torrent", v(row,"image_download_size"));
                    break;
                case "yts":
                    Object versions = get(row, "torrents");
                    if (!(versions instanceof List) || name.isEmpty() || excluded(String.valueOf(get(row,"genres")))) continue;
                    int count = 0;
                    for (Object child : (List<?>)versions) {
                        if (++count > 5 || out.size() >= LIMIT) break;
                        String label = text(v(child,"quality") + " " + v(child,"type") + " " + v(child,"video_codec"));
                        add(out, s, label.isEmpty() ? name : name + " · " + label, v(child,"hash"),v(child,"size_bytes"),v(child,"seeds"));
                    }
                    break;
                case "garden": case "moe":
                    add(out, s, name, v(row,"magnet"), bytes, seeds);
                    break;
                default:
                    if ("knaben".equals(s.id) && blockKnaben(row)) continue;
                    if ("apibay".equals(s.id) && (!v(row,"id").matches("[1-9][0-9]*") || number(v(row,"category"))/100 == 5)) continue;
                    if ("animetosho".equals(s.id) && "sukebei".equals(v(row,"nyaa_subdom"))) continue;
                    add(out,s,name,v(row,"hash","info_hash","infohash"),bytes,seeds);
            }
        }
        return out;
    }
}
