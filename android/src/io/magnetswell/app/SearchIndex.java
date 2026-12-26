package io.magnetswell.app;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;
import java.util.zip.GZIPInputStream;

/** Standalone Android search catalog. Requests are blocking and should run on workers. */
public final class SearchIndex {
    private SearchIndex() {}
    static final int LIMIT = 40;
    static final String ZH = "中文搜索", WORLD = "海外搜索", CN = "国内镜像", OPEN = "开源与知识";
    static final String HASH = "[0-9A-Fa-f]{40}";
    private static final Pattern ADULT = Pattern.compile(
        "(?i)\\b(?:xxx|porn\\w*|erotica|hentai|nsfw|sukebei|adult|jav|r18|18plus)\\b"
        + "|成人向|成人片|裏番|里番|18禁|18\\+|порно|эротик");
    private static final Pattern PRIVATE = Pattern.compile(
        "(?i)[\\x00-\\x1f\\x7f-\\x9f]|magnet\\s*:|://|^//|urn:bt[ihm]|[a-z]:\\\\|^\\\\\\\\"
        + "|^(?:[a-f0-9]{40}|[a-f0-9]{64}|[a-z2-7]{32})$");

    public static final class Source {
        public final String id, name, group, url;
        public final boolean recommended, webOnly;
        final String tags;
        private Source(String id, String name, String group, String host, boolean recommended, String tags) {
            this.id = id;
            this.name = name;
            this.group = group;
            this.url = "https://" + host;
            this.recommended = recommended;
            this.webOnly = id.equals("yuhua");
            this.tags = tags;
        }

        /** Never forward a pasted magnet, private torrent URL or hash to a search website. */
        public String browse(String query) {
            String word = safeTerm(query);
            if (word.isEmpty()) return url;
            String q = encode(word);
            switch (id) {
                case "yuhua": return url + "search/" + q + "-1.html";
                case "kitty": return url + "search/" + q + "/";
                case "ciligege": return url + "search/" + q + "/1";
                case "magivo": return url + "?q=" + q + "&protocol=magnet";
                case "wuji": case "btdig": return url + "search?q=" + q;
                case "sobt": return url + "q/" + encodedSlug(word);
                case "archive": return url + "search?query=" + q;
                case "knaben": return url + "search/" + q + "/0/1/seeders";
                case "nyaa": case "linuxtracker": return url + "?q=" + q;
                case "kiwix": return url + "#search=" + q;
                case "rutor": return url + "search/0/0/000/0/" + q;
                case "lime": return url + "search/all/" + q + "/seeds/1/";
                default: return url;
            }
        }
    }

    private static Source site(String id, String name, String group, String host, boolean recommended) {
        return new Source(id, name, group, host, recommended, null);
    }
    private static Source directory(String id, String name, String group, String host, boolean recommended, String tags) {
        return new Source(id, name, group, host, recommended, tags);
    }

    private static final List<Source> SOURCES = Collections.unmodifiableList(Arrays.asList(
        site("yuhua", "雨花阁", ZH, "www.yuhuage.win/", false),
        site("magivo", "磁力库", ZH, "magivo.cc/", true),
        site("cilimo", "磁力魔", ZH, "cilimo.com/", true),
        site("kitty", "Torrent Kitty 中文", ZH, "cn.torrentkitty.tv/", true),
        site("ciligege", "CiLiGeGe", ZH, "www.ciligege.com/", true),
        site("wuji", "无极磁链", ZH, "xcili.net/", false),
        site("sobt", "SOBT", ZH, "sobt11.vip/", false),
        site("garden", "Anime Garden", ZH, "www.animes.garden/", true),
        site("moe", "萌番组", ZH, "bangumi.moe/", false),
        site("mikan", "蜜柑计划", ZH, "mikanani.me/", false),
        site("dmhy", "动漫花园", ZH, "share.dmhy.org/", false),
        site("acgnx", "末日动漫", ZH, "share.acgnx.se/", false),
        site("acgrip", "ACG.RIP", ZH, "acg.rip/", false),
        site("anibt", "AniBT", ZH, "anibt.net/", false),
        site("kisssub", "爱恋动漫", ZH, "kisssub.org/", false),
        site("comicat", "漫猫动漫", ZH, "www.comicat.org/", false),
        site("miobt", "MioBT", ZH, "www.miobt.com/", false),
        site("archive", "Internet Archive", WORLD, "archive.org/", true),
        site("knaben", "Knaben", WORLD, "knaben.org/", true),
        site("nyaa", "Nyaa.si", WORLD, "nyaa.si/", true),
        site("btdig", "BTDig", WORLD, "btdig.com/", false),
        site("torrentscsv", "Torrents.csv", WORLD, "torrents-csv.com/", false),
        site("apibay", "The Pirate Bay", WORLD, "thepiratebay.org/", false),
        site("lime", "LimeTorrents", WORLD, "www.limetorrents.fun/", false),
        site("torrentdownloads", "Torrent Downloads", WORLD, "www.torrentdownloads.pro/", false),
        site("rutor", "RuTor", WORLD, "rutor.info/", false),
        site("animetosho", "Anime Tosho", WORLD, "animetosho.net/", false),
        site("yts", "YTS", WORLD, "yts.pw/", false),
        directory("tuna", "清华大学 TUNA", CN, "mirrors.tuna.tsinghua.edu.cn/ubuntu-cdimage/ubuntukylin/releases/26.04/release/", true, "ubuntukylin ubuntu kylin 优麒麟 麒麟"),
        directory("ustc", "中国科学技术大学", CN, "mirrors.ustc.edu.cn/archlinux/iso/latest/", true, "archlinux arch"),
        directory("hust", "华中科技大学", CN, "mirrors.hust.edu.cn/ubuntu-releases/26.10/", true, "ubuntu 乌班图 乌邦图"),
        directory("nju", "南京大学", CN, "mirror.nju.edu.cn/ubuntu-cdimage/xubuntu/releases/26.04/release/", false, "xubuntu xfce"),
        directory("sysu", "中山大学", CN, "mirror.sysu.edu.cn/ubuntu-cdimage/lubuntu/releases/26.04/release/", false, "lubuntu lxqt"),
        directory("bfsu", "北京外国语大学", CN, "mirrors.bfsu.edu.cn/ubuntu-cdimage/kubuntu/releases/26.04/release/", false, "kubuntu kde"),
        directory("lzu", "兰州大学", CN, "mirror.lzu.edu.cn/ubuntu-releases/22.04/", false, "ubuntu 乌班图 乌邦图"),
        directory("aliyun", "阿里云开源镜像", CN, "mirrors.aliyun.com/debian-cd/current/amd64/bt-cd/", false, "debian netinst"),
        site("kiwix", "Kiwix", OPEN, "library.kiwix.org/", true),
        site("linuxtracker", "LinuxTracker", OPEN, "linuxtracker.org/torrents/", true),
        directory("ubuntu", "Ubuntu 官网", OPEN, "ubuntu.com/download/alternative-downloads", true, "ubuntu 乌班图 乌邦图"),
        directory("debian", "Debian", OPEN, "cdimage.debian.org/debian-cd/current-live/amd64/bt-hybrid/", false, "debian"),
        directory("fedora", "Fedora", OPEN, "torrent.fedoraproject.org/torrents/", false, "fedora"),
        directory("raspi", "Raspberry Pi", OPEN, "downloads.raspberrypi.com/", false, "raspberry raspberrypi raspios 树莓派"),
        directory("wikidump", "Meta-Wiki", OPEN, "meta.wikimedia.org/wiki/Data_dump_torrents", false, "维基 wiki 百科 数据集 数据转储"),
        directory("foss", "FOSS Torrents", OPEN, "fosstorrents.com/feed/", true, "开源软件"),
        // Opt-in on mobile: this daily database can amount to several MB of transfer.
        directory("academic", "Academic Torrents", OPEN, "academictorrents.com/", false, "研究 数据集 数据库 公开课")
    ));
    public static List<Source> sources() { return SOURCES; }

    public static final class Hit {
        public String title, link, source, size, stream = "";
        public int seeds = -1;
        public Hit() {}
        Hit(String name, String address, String from, String length, int count) {
            title = name;
            link = address;
            source = from;
            size = length;
            seeds = count;
        }
        Hit copy() {
            Hit row = new Hit(title, link, source, size, seeds);
            row.stream = stream;
            return row;
        }
    }

    static String safeTerm(String input) {
        if (input == null || input.length() > 512) return "";
        String s = Normalizer.normalize(input, Normalizer.Form.NFKC).trim();
        return (s.length() > 256 || s.equals(".") || s.equals("..") || PRIVATE.matcher(s).find()) ? "" : s;
    }
    static String encode(String s) {
        try { return URLEncoder.encode(s, "UTF-8").replace("+", "%20"); }
        catch (UnsupportedEncodingException e) { throw new AssertionError(e); }
    }
    static String decode(String s) {
        try { return URLDecoder.decode(s, "UTF-8"); }
        catch (Exception e) { return ""; }
    }
    static String encodedSlug(String s) {
        return encode(Base64.getEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8)));
    }
    static String text(String s) {
        if (s == null) return "";
        if (s.length() > 400) s = s.substring(0, 400);
        return s.replaceAll("[\\x00-\\x1f\\x7f\\u202a-\\u202e\\u2066-\\u2069\\s]+", " ").trim();
    }
    static boolean excluded(String s) { return s != null && ADULT.matcher(s.replace('_', ' ')).find(); }
    static String title(String s) {
        String name = text(s);
        return excluded(name) ? "" : name;
    }
    static int number(String value) {
        if (value == null) return -1;
        try { return Math.max(-1, Integer.parseInt(value.replace(",", "").trim())); }
        catch (NumberFormatException e) { return -1; }
    }
    static String size(String value) {
        if (value == null) return "";
        String t = value.trim();
        if (t.matches("(?i)\\d{1,12}(?:\\.\\d{1,6})?\\s*[kmgt]i?b")) return t;
        try {
            long n = Long.parseLong(t);
            if (n <= 1) return "";
            if (n < 1024) return n + " B";
            String[] u = {"KiB","MiB","GiB","TiB","PiB"};
            int i = 0;
            double v = n / 1024.0;
            while (v >= 1024 && i < u.length - 1) { v /= 1024.0; i++; }
            return String.format(Locale.US, "%.1f %s", v, u[i]);
        } catch (NumberFormatException e) { return ""; }
    }

    static String field(String url, String key) {
        if (url == null || url.length() > 16384) return "";
        String value = "";
        for (String field : url.substring(url.indexOf('?') + 1).split("&")) {
            int at = field.indexOf('=');
            if (at < 0 || !key.equalsIgnoreCase(field.substring(0, at))) continue;
            String candidate = decode(field.substring(at + 1));
            if (!value.isEmpty() && !value.equals(candidate)) return "";
            value = candidate;
        }
        return value;
    }
    static String hash(String value) {
        if (value == null) return "";
        String s = value.toLowerCase(Locale.ROOT).trim();
        if (s.startsWith("magnet:?")) {
            String topic = field(s, "xt");
            if (!topic.startsWith("urn:btih:")) return "";
            s = topic.substring(9);
        }
        if (s.matches("[a-z2-7]{32}")) {
            StringBuilder out = new StringBuilder(40);
            int bits = 0, count = 0;
            for (int i = 0; i < 32; i++) {
                bits = bits << 5 | "abcdefghijklmnopqrstuvwxyz234567".indexOf(s.charAt(i));
                count += 5;
                while (count >= 4) {
                    count -= 4;
                    out.append(Character.forDigit((bits >>> count) & 15, 16));
                }
            }
            s = out.toString();
        }
        return s.matches(HASH) && !s.matches("0{40}") ? s : "";
    }

    // Results never inherit external peers, web seeds, scripts or tracker lists from a search site.
    static void add(List<Hit> out, Source source, String name, String digest, String bytes, String seeds) {
        String key = hash(digest), n = title(name);
        if (key.isEmpty() || n.isEmpty()) return;
        String link = "magnet:?xt=urn:btih:" + key + "&dn=" + encode(n)
            + "&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce";
        out.add(new Hit(n, link, source.name, size(bytes), number(seeds)));
    }
    static void torrent(List<Hit> out, Source source, String name, String url, String bytes) {
        String n = title(name);
        if (!n.isEmpty() && url.startsWith("https://") && url.endsWith(".torrent") && !url.contains(".."))
            out.add(new Hit(n, url, source.name, size(bytes), -1));
    }

    static boolean matches(String term, String data) {
        String s = Normalizer.normalize(data, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        for (String w : term.toLowerCase(Locale.ROOT).split("\\s+"))
            if (!s.contains(w)) return false;
        return true;
    }
    private static final String[][] SAMPLES = {
        {"大雄兔 · Big Buck Bunny", "WebTorrent", "big-buck-bunny", "276445467", "Big Buck Bunny.mp4", "大兔子 大笨兔 喜剧"},
        {"寻龙记 · Sintel", "WebTorrent", "sintel", "129302391", "Sintel.mp4", "辛特尔 奇幻"},
        {"宇宙洗衣店 · Cosmos Laundromat", "WebTorrent", "cosmos-laundromat", "220864086", "Cosmos Laundromat.mp4", "宇宙洗衣房 科幻"},
        {"钢铁泪痕 · Tears of Steel", "WebTorrent", "tears-of-steel", "571426507", "Tears of Steel.webm", "钢铁之泪 科幻"},
        {"Ubuntu 24.04.5.1 LTS 桌面版 · AMD64", "Ubuntu", "https://releases.ubuntu.com/24.04/ubuntu-24.04.5.1-desktop-amd64.iso.torrent", "6250332160", "", "镜像 开源 Linux 软件 操作系统 ISO"},
        {"Ubuntu 24.04.5 LTS 服务器版 · AMD64", "Ubuntu", "https://releases.ubuntu.com/24.04/ubuntu-24.04.5-live-server-amd64.iso.torrent", "4080486400", "", "镜像 开源 Linux 软件 操作系统 ISO"},
        {"MNIST 手写数字数据集", "Academic Torrents", "https://academictorrents.com/download/323a0048d87ca79b68f12a6350a57776b6a3b7fb.torrent", "16168813", "", "mnist database dataset 机器学习 研究 开放数据"}
    };
    public static List<Hit> local(String query) {
        String q = query == null ? "" : Normalizer.normalize(query.trim(), Normalizer.Form.NFKC);
        List<Hit> out = new ArrayList<>();
        for (String[] row : SAMPLES) {
            boolean film = !row[4].isEmpty();
            if (!matches(q, String.join(" ", row) + (film ? " Blender 开放电影 动画 短片 视频 开源" : ""))) continue;
            String base = "https://webtorrent.io/torrents/";
            String url = film ? base + row[2] + ".torrent" : row[2];
            Hit h = new Hit(row[0], url, row[1], size(row[3]), -1);
            if (film) h.stream = base + encode(row[0].split(" · ")[1]) + "/" + encode(row[4]);
            out.add(h);
        }
        return out;
    }

    public static List<Hit> search(Source source, String query) throws Exception {
        String word = safeTerm(query);
        if (word.isEmpty() || source == null || source.webOnly) return Collections.emptyList();
        if (source.tags != null) return SearchDirectories.search(source, word);
        String target = address(source, word);
        long deadline = deadline(13);
        String text = fetch(target, "dmhy".equals(source.id) ? 6 << 20 : 2 << 20, deadline);
        return parse(source, text, deadline);
    }

    static String address(Source source, String word) {
        String root = source.url, q = encode(word);
        switch (source.id) {
            case "cilimo": return root + "api/search?q=" + q + "&page=0&size=40";
            case "magivo": return source.browse(word) + "&page=1";
            case "kitty": case "ciligege": case "wuji": case "sobt": case "rutor": case "lime": return source.browse(word);
            case "garden": return "https://api.animes.garden/resources?page=1&pageSize=40&search=" + encode(word.replaceAll("\\s+", " ")).replace("%20", "&search=");
            case "moe": return root + "api/v2/torrent/search?limit=40&p=1&query=" + q;
            case "mikan": return root + "RSS/Search?searchstr=" + q;
            case "dmhy": return root + "topics/rss/rss.xml?keyword=" + q;
            case "acgnx": return root + "rss.xml?keyword=" + q;
            case "acgrip": return root + ".xml?page=1&term=" + q;
            case "anibt": return root + "rss/magnets.xml?q=" + q;
            case "kisssub": case "comicat": case "miobt": return root + "rss-" + q + ".xml";
            case "archive":
                String terms = word.replace("\\", "\\\\").replace("\"", "\\\"").replaceAll("\\s+", "\" AND \"");
                String expr = "title:(\"" + terms + "\") AND format:\"Archive BitTorrent\" AND NOT access-restricted-item:true";
                return root + "advancedsearch.php?q=" + encode(expr)
                    + "&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=item_size&sort%5B%5D=downloads%20desc&rows=40&page=1&output=json";
            case "knaben": return "https://api.knaben.org/v2/search?q=" + q + "&o=seeders&s=40&f=0&dead";
            case "nyaa": return root + "?page=rss&f=0&c=0_0&q=" + q;
            case "btdig": return root + "search?q=" + q + "&p=0&order=0";
            case "torrentscsv": return root + "service/search?q=" + q + "&size=25";
            case "apibay": return "https://apibay.org/q.php?q=" + q + "&cat=0";
            case "torrentdownloads": return root + "rss.xml?type=search&search=" + q;
            case "animetosho": return "https://feed.animetosho.net/json?q=" + q + "&limit=40&page=1";
            case "yts": return "https://movies-api.accel.li/api/v2/list_movies.json?query_term=" + q + "&sort_by=seeds&limit=8&page=1";
            case "kiwix":
                String kw = word.replace("中文", "").replace("汉语", "").trim();
                String lang = kw.equals(word) ? "" : "&lang=zho";
                kw = kw.replace("维基百科","wikipedia").replace("维基词典","wiktionary").replace("古登堡","gutenberg");
                return "https://opds.library.kiwix.org/catalog/v2/entries?count=40&start=0" + lang + (kw.isEmpty() ? "" : "&q=" + encode(kw));
            case "linuxtracker": return root + "?q=" + q + "&page=1";
            case "raspi": return root + "os_list_imagingutility_v4.json";
            case "foss": return root + "torrents.xml";
            case "academic": return root + "database.xml";
            default: return root;
        }
    }

    static List<Hit> parse(Source s, String data, long deadline) throws Exception {
        switch (s.id) {
            case "archive": case "knaben": case "cilimo": case "garden": case "moe":
            case "torrentscsv": case "apibay": case "animetosho": case "yts": case "raspi":
                return SearchJson.parse(s, data);
            case "mikan": case "dmhy": case "acgnx": case "acgrip": case "anibt":
            case "kisssub": case "comicat": case "miobt": case "nyaa": case "torrentdownloads":
            case "kiwix": case "academic": case "foss":
                return SearchFeeds.parse(s, data);
            default:
                if (s.tags != null) return SearchDirectories.parse(s, data);
                return SearchHtml.parse(s, data, deadline);
        }
    }

    static long deadline(int seconds) { return System.nanoTime() + seconds * 1000000000L; }
    static int remaining(long limit) throws IOException {
        long ms = (limit - System.nanoTime()) / 1000000L;
        if (Thread.currentThread().isInterrupted() || ms < 1) throw new InterruptedIOException("查询已取消或超时");
        return (int)Math.min(ms, 6500);
    }
    static String fetch(String address, int max, long limit) throws IOException {
        URL url = new URL(address);
        for (int attempt = 0; attempt < 3; attempt++) {
            if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null) throw new IOException("无效的来源地址");
            HttpURLConnection connection = (HttpURLConnection)url.openConnection();
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(remaining(limit));
                connection.setReadTimeout(remaining(limit));
                connection.setUseCaches(false);
                connection.setRequestProperty("User-Agent", "MagnetSwell/2.1.1 (Android)");
                connection.setRequestProperty("Accept-Encoding", "gzip");
                int code = connection.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String target = connection.getHeaderField("Location");
                    if (target == null) throw new IOException("重定向无地址");
                    URL next = new URL(url, target);
                    if (!next.getAuthority().equalsIgnoreCase(url.getAuthority())) throw new IOException("来源跳转到其他域名");
                    url = next;
                    continue;
                }
                if (code != 200) throw new IOException("HTTP " + code);
                if (connection.getContentLengthLong() > max) throw new IOException("来源响应过大");
                try (InputStream raw = connection.getInputStream();
                     InputStream in = "gzip".equalsIgnoreCase(connection.getContentEncoding()) ? new GZIPInputStream(raw) : raw;
                     ByteArrayOutputStream buffer = new ByteArrayOutputStream(8192)) {
                    byte[] chunk = new byte[16384];
                    int n;
                    while ((n = in.read(chunk)) != -1) {
                        remaining(limit);
                        if (n > max - buffer.size()) throw new IOException("来源响应过大");
                        buffer.write(chunk, 0, n);
                    }
                    String data = buffer.toString("UTF-8");
                    if (address.startsWith("https://www.torrentdownloads.pro/") && data.contains("\ufffd"))
                        data = buffer.toString("ISO-8859-1");
                    return data;
                }
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("来源多次重定向");
    }
}
