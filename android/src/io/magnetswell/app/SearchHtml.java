package io.magnetswell.app;

import java.io.IOException;
import java.util.*;
import java.util.regex.*;
import static io.magnetswell.app.SearchIndex.*;

/** Read just the metadata rows. Never execute scripts or follow arbitrary page links. */
final class SearchHtml {
    private static final Pattern ENTITY = Pattern.compile("&#(x[0-9A-Fa-f]{1,6}|[0-9]{1,7});");
    private static String clean(String raw) {
        Matcher m = ENTITY.matcher(raw.replaceAll("<[^>]{1,600}>", ""));
        StringBuffer b = new StringBuffer();
        while (m.find()) {
            String n = m.group(1);
            int cp = n.startsWith("x") ? Integer.parseInt(n.substring(1),16) : Integer.parseInt(n);
            m.appendReplacement(b, Character.isValidCodePoint(cp) ? Matcher.quoteReplacement(new String(Character.toChars(cp))) : "");
        }
        return text(m.appendTail(b).toString().replace("&nbsp;"," ").replace("\u00a0"," ").replace("&quot;","\"")
                .replace("&apos;","'").replace("&lt;","<").replace("&gt;",">").replace("&amp;","&"));
    }
    private static String find(String input, String regex) {
        Matcher m = Pattern.compile(regex,Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(input);
        return m.find() ? m.group(1) : "";
    }
    private static String magnet(String input) {
        return hash(find(input,"href=\"(magnet:\\?[^\"<>]{1,12000})\"").replace("&amp;","&"));
    }

    static List<Hit> parse(Source s, String html, long limit) throws Exception {
        String split, required;
        Set<String> checks = new HashSet<>();
        switch (s.id) {
            case "magivo": split = "class=\"resource-row\""; required = "<form class=\"search\""; break;
            case "kitty": split = "<tr>"; required = "id=\"archiveResult\""; break;
            case "ciligege":
                split = "class=\"bt-card\""; required = "class=\"search-total\"";
                Matcher digests = Pattern.compile("(?i)magnet:\\?xt=urn:btih:(" + HASH + ")\\b").matcher(html);
                while (digests.find()) checks.add(digests.group(1).toLowerCase(Locale.ROOT));
                break;
            case "wuji": split = "<tr>"; required = " 个结果"; break;
            case "sobt": split = "class=\"search-item\""; required = "class=\"search-statu\""; break;
            case "btdig": split = "class=\"one_result\""; required = "id=\"q\""; break;
            case "linuxtracker": split = "<tr>"; required = "torrent-search"; break;
            case "rutor": split = "<tr"; required = "id=\"index\""; break;
            case "lime": split = "<tr"; required = "class=\"tt-name\""; break;
            default: throw new IOException("不支持的来源");
        }
        if (!html.contains(required) && !("btdig".equals(s.id) && html.contains(split))
                && !("lime".equals(s.id) && html.contains("class=\"querytext\""))
                && !("rutor".equals(s.id) && html.contains("class=\"gai\"")))
            throw new IOException("来源页面格式已变更或需验证");

        List<Hit> out = new ArrayList<>();
        int requests = 0, errors = 0, offset = html.indexOf(split);
        for (int i = 0; offset >= 0 && i < 160 && out.size() < LIMIT; i++) {
            if (out.isEmpty()) remaining(limit);
            else if (Thread.currentThread().isInterrupted() || System.nanoTime() > limit) break;
            offset += split.length();
            int next = html.indexOf(split, offset);
            int end = Math.min(offset + 32768, next < 0 ? html.length() : next);
            String part = html.substring(offset, end);
            offset = next;
            String name, digest, bytes = "", seeds = "";
            switch (s.id) {
                case "magivo":
                    digest = hash(find(part, "href=\"/resource/(" + HASH + ")\""));
                    if (!digest.equals(hash(find(part, "data-copy=\"(magnet:\\?[^\"]+)\"").replace("&amp;","&")))) continue;
                    name = find(part,"class=\"resource-title\"[^>]*>([^<]+)</a>");
                    bytes = find(part,"class=\"row-meta\"><span>([^<]+)</span>");
                    break;
                case "kitty":
                    digest = hash(find(part,"href=\"/information/(" + HASH + ")\""));
                    if (!digest.equals(magnet(part))) continue;
                    name = find(part, "class=\"name\">([^<]+)</td>");
                    break;
                case "ciligege":
                    digest = hash(find(part,"href=\"/magnet/(" + HASH + ")\""));
                    if (!checks.contains(digest)) continue;
                    name = find(part,"class=\"bt-title\">([^<]+)</a>");
                    bytes = find(part,"大小:([^<]+)</span>");
                    break;
                case "btdig":
                    name = find(part,"class=\"torrent_name\"[^>]*>(.{1,2000}?)</a>");
                    digest = magnet(part);
                    bytes = find(part,"class=\"torrent_size\"[^>]*>([^<]+)</span>");
                    break;
                case "lime":
                    digest = find(part,"https?://itorrents\\.net/torrent/(" + HASH + ")\\.torrent");
                    name = find(part,"href=\"/[^/?#\"]+-torrent-\\d+\\.html\">(.{1,2000}?)</a>");
                    bytes = find(part,"class=\"tdnormal\">([0-9.]+\\s*[kmgt]i?b)<");
                    seeds = find(part,"class=\"tdseed\">([^<]+)<");
                    break;
                case "rutor":
                    name = find(part,"href=\"/torrent/\\d+/[^/?#\"]+\">(.{1,2000}?)</a>");
                    digest = magnet(part);
                    seeds = find(part,"class=\"green\">(.{1,1000}?)</span>");
                    bytes = find(part,"<td align=\"right\">([^<]+)<");
                    break;
                case "linuxtracker":
                    digest = find(part,"href=\"/torrents/(" + HASH + ")/\"");
                    name = find(part,"href=\"/torrents/" + HASH + "/\">([^<]+)</a>");
                    seeds = find(part,"class=\"numeric seeds[^\"]*\">\\s*<strong>(\\d+)");
                    bytes = find(part,"class=\"numeric muted-cell\">([^<]+)<");
                    break;
                default:
                    // These two expose a digest only on a same-site detail page.
                    boolean sobt = "sobt".equals(s.id);
                    String form = sobt ? "doc/[a-zA-Z0-9]{1,24}\\.html" : "![a-zA-Z0-9]{1,24}";
                    Matcher link = Pattern.compile("<a href=\"/(" + form + ")\">(.{1,1400}?)</a>").matcher(part);
                    if (!link.find()) continue;
                    name = link.group(2);
                    if (title(clean(name)).isEmpty()) continue;
                    if (requests >= 3) return out;
                    requests++;
                    try {
                        String detail = fetch(s.url + link.group(1), 512<<10, limit);
                        digest = detailHash(sobt,detail);
                    } catch (IOException e) {
                        if (++errors >= 3) throw e;
                        continue;
                    }
                    bytes = find(part,sobt ? "文件大小：\\s*<b[^>]*>([^<]+)</b>" : "class=\"result-meta\"><div>([^<]+)</div>");
                    break;
            }
            add(out,s,clean(name),digest,clean(bytes),clean(seeds));
        }
        return out;
    }
    static String detailHash(boolean sobt, String detail) {
        String field = sobt ? "m_link" : "input-magnet";
        String value = find(detail,"<input\\s+id=\"" + field + "\"[^>]*\\bvalue=\"([^\"]+)\"");
        String digest = hash(value.replace("&amp;","&"));
        return digest.equals(magnet(detail)) ? digest : "";
    }
}
