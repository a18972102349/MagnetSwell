package io.magnetswell.app;

import java.io.IOException;
import java.net.URL;
import java.util.*;
import java.util.regex.*;
import static io.magnetswell.app.SearchIndex.*;

/** Local matching for fixed public feeds. No query term is transmitted to these servers. */
final class SearchDirectories {
    private static final Pattern HREF = Pattern.compile("(?i)\\bhref\\s*=\\s*['\"]([^'\"]{1,4096})['\"]");
    private static final String SOFTWARE = " linux 开源软件 开源系统 操作系统 系统镜像 安装镜像 发行版 ";
    private static final String VARIANTS = " amd64 x86_64 x64 arm64 aarch64 armhf iso 64位 32位 desktop server 桌面 桌面版 服务器 服务器版 精简版 完整版 gnome kde cinnamon mate xfce live ";
    private static final String[][] ALIASES = {
        {"desktop","桌面版"}, {"server","服务器版"}, {"workstation","工作站 桌面版"},
        {"live","体验版"}, {"minimal","精简版"}, {"lite","精简版"}, {"full","完整版"},
        {"edu","教育版"}, {"netinst","网络安装版"}, {"arm64","aarch64"}, {"aarch64","arm64"},
        {"amd64","x86_64 x64 64位"}, {"x86_64","amd64 x64 64位"}, {"armhf","32位"},
        {"raspios","树莓派 raspberrypi"}, {"deepin","深度系统"}, {"ubuntukylin","优麒麟"},
        {"enwiki","英文 英语"}, {"frwiki","法文 法语"}, {"dewiki","德文 德语"},
        {"wiki-","维基百科 wikipedia"}, {"wiktionary","维基词典"}, {"wikisource","维基文库"},
        {"android","安卓"}, {"source code","源代码 源码"}, {"beta","测试版"}
    };
    private static final Map<Source, Cache> CACHE = new HashMap<>();
    private static final class Cache {
        long expires;
        List<Hit> data;
        synchronized List<Hit> get(Source s) throws Exception {
            if (data != null && System.nanoTime() < expires) return data;
            boolean academic = "academic".equals(s.id);
            long end = deadline(academic ? 30 : 13);
            String raw = fetch(address(s,""), academic ? 24<<20 : 3<<20, end);
            List<Hit> fresh = SearchIndex.parse(s, raw, end);
            if (fresh.isEmpty()) throw new IOException("目录无可用种子");
            expires = deadline(academic ? 86400 : 1800);
            data = fresh;
            return fresh;
        }
    }

    static List<Hit> search(Source s, String word) throws Exception {
        String q = word.toLowerCase(Locale.ROOT);
        boolean broad = "foss".equals(s.id) || "academic".equals(s.id);
        String tags = s.tags + " " + s.name.toLowerCase(Locale.ROOT);
        if (!broad && !"wikidump".equals(s.id)) tags += SOFTWARE;
        if (!broad) {
            boolean relevant = false;
            for (String tok : q.split("\\s+")) {
                if (tok.length() > 1 && (tags.contains(tok) || VARIANTS.contains(" "+tok+" "))) relevant = true;
                for (String part : tags.split("\\s+")) if (!part.isEmpty() && tok.contains(part)) relevant = true;
            }
            if (!relevant) return Collections.emptyList();
        }
        Cache cache;
        synchronized (CACHE) {
            cache = CACHE.get(s);
            if (cache == null) CACHE.put(s, cache = new Cache());
        }
        List<Hit> out = new ArrayList<>();
        for (Hit h : cache.get(s)) {
            String label = h.title.toLowerCase(Locale.ROOT);
            if ("raspi".equals(s.id) || "foss".equals(s.id))
                label += " " + decode(h.link.substring(h.link.lastIndexOf('/') + 1)).toLowerCase(Locale.ROOT);
            StringBuilder keys = new StringBuilder(label);
            for (String[] alias : ALIASES) if (label.contains(alias[0])) keys.append(' ').append(alias[1]);
            if (matches(q, keys + " " + tags)) out.add(h.copy());
            if (out.size() >= LIMIT) break;
        }
        return out;
    }

    static List<Hit> parse(Source s, String page) throws Exception {
        Matcher m = HREF.matcher(page);
        String path = new URL(s.url).getPath();
        List<Hit> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        while (m.find() && out.size() < 4000) {
            String link = m.group(1).replace("&amp;","&");
            if ("wikidump".equals(s.id)) {
                if (!link.startsWith("magnet:?")) continue;
                String name = field(link,"dn");
                if (name.matches("[a-z]{0,25}wiki[a-z]*-[a-zA-Z0-9_.-]{3,180}") && seen.add(link))
                    add(out,s,name,link,field(link,"xl"),"");
                continue;
            }
            String url;
            if ("ubuntu".equals(s.id)) {
                if (!link.matches("https://(?:releases\\.ubuntu\\.com/\\d+\\.\\d+|cdimage\\.ubuntu\\.com/ubuntu/releases/[a-z]+/release)/ubuntu-[a-z0-9.-]+\\.iso\\.torrent")) continue;
                url = link;
            } else {
                String file = link.startsWith(path) ? link.substring(path.length()) : link;
                if (file.startsWith("./")) file = file.substring(2);
                if (!file.matches("[A-Za-z0-9][A-Za-z0-9._+-]{1,210}\\.torrent")) continue;
                url = s.url + file;
            }
            if (seen.add(url)) torrent(out,s,url.substring(url.lastIndexOf('/')+1,url.length()-8),url,"");
        }
        return out;
    }
}
