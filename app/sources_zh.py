"""Chinese language search catalogues. Only public listings, never media requests."""
from collections import OrderedDict
from datetime import datetime
from email.utils import parsedate_to_datetime
from html import unescape
import json
import re
from threading import Lock
import time
from urllib import parse as url

from sources_library import Page, _bytes


SOURCES = {
    'magivo': '磁力库', 'kitty': 'Torrent Kitty 中文', 'garden': 'Anime Garden',
    'moe': '萌番组', 'mikan': '蜜柑计划', 'dmhy': '动漫花园', 'acgnx': '末日动漫',
    'acgrip': 'ACG.RIP', 'anibt': 'AniBT',
    'kisssub': '爱恋动漫', 'comicat': '漫猫动漫', 'miobt': 'MioBT',
}
DETAILS = {
    'magivo': ('https://magivo.cc/', '中文综合索引，可查文件名与磁链', True),
    'kitty': ('https://cn.torrentkitty.tv/', '综合种子目录，支持关键词翻页', True),
    'garden': ('https://www.animes.garden/', '动画聚合检索，包含多个字幕组来源', True),
    'moe': ('https://bangumi.moe/', '动画与漫画，含站点报告的做种数', False),
    'mikan': ('https://mikanani.me/', '中文动画订阅，可直接获取种子', False),
    'dmhy': ('https://share.dmhy.org/', '简繁中文动画、漫画与音乐', False),
    'acgnx': ('https://share.acgnx.se/', '动画、字幕与合集的中文索引', False),
    'acgrip': ('https://acg.rip/', '动画种子订阅，支持分页检索', False),
    'anibt': ('https://anibt.net/', '多语种字幕与动画种子目录', False),
    'kisssub': ('https://kisssub.org/', '爱恋动漫订阅，与 MioBT 多有重叠', False),
    'comicat': ('https://www.comicat.org/', '漫猫动漫订阅，与 MioBT 多有重叠', False),
    'miobt': ('https://www.miobt.com/', '动画发布订阅，与爱恋、漫猫多有重叠', False),
}
_RSS = {'dmhy': 'topics/rss/rss.xml?keyword={q}', 'acgnx': 'rss.xml?keyword={q}',
        'mikan': 'RSS/Search?searchstr={q}', 'acgrip': '.xml?page={page}&term={q}',
        'anibt': 'rss/magnets.xml?q={q}'}
_feeds = OrderedDict()
_lock = Lock()
_HASH = r'[0-9a-fA-F]{40}'
_EXPLICIT = re.compile(
    r'\b(?:xxx|porn\w*|hentai|nsfw|adult|jav|r18|18plus)\b|成人向|成人片|裏番|里番|18禁|18\+', re.I)


def _clean_title(value):
    from catalog import _text
    if not isinstance(value, str) or _EXPLICIT.search(value.replace('_', ' ')):
        return ''
    return _text(value)


def _public_magnet(digest, name, metainfo=''):
    from catalog import _magnet
    if digest == '0' * 40:
        return ''
    return _magnet(digest, name, metainfo, 'udp://tracker.opentrackr.org:1337/announce')


def _kind(title, category='', default='other'):
    for pattern, kind in (
            (r'动画|動畫|日劇|日剧|合集|全集|电影|電影|anime|[. ](?:mkv|mp4|avi|webm|mov|ts)\b|(?:720|1080|2160)p', 'video'),
            (r'音樂|音乐|[. ](?:flac|aac|mp3|ogg|wav)\b', 'audio'),
            (r'漫畫|漫画|小说|小說|[. ](?:pdf|epub|mobi|cbz)\b', 'book'),
            (r'软件|镜像|軟體|[. ](?:iso|exe|dmg|apk|msi)\b', 'software')):
        if re.search(pattern, category + ' ' + title, re.I):
            return kind
    return default


def _date(value):
    if not value:
        return ''
    try:
        if re.match(r'\d{4}-\d{2}-\d{2}', value):
            return datetime.fromisoformat(value[:10]).date().isoformat()
        return parsedate_to_datetime(value).date().isoformat()
    except (TypeError, ValueError, OverflowError):
        return ''


def _digest(s):
    """Accept just one unambiguous BTIH. Do not import arbitrary peers or web seeds."""
    from catalog import _topics
    ids = [k[9:] for k in _topics(s) if k.startswith('urn:btih:')]
    return ids[0] if len(ids) == 1 and ids[0] != '0' * 40 else ''


def _general(source, query, page):
    from catalog import _fetch, _item
    base = DETAILS[source][0]
    kitty = source == 'kitty'
    if kitty:
        if query in ('.', '..'):
            return Page()
        address = base + 'search/' + url.quote(query, safe='') + '/' + (str(page) if page > 1 else '')
    else:
        address = base + '?' + url.urlencode({'q': query, 'protocol': 'magnet', 'page': page})
    data = _fetch(address, 2 << 20).decode('utf-8')
    if kitty:
        marker = '<table id="archiveResult">'
        more = f'<a href="{page+1}">' in data
        delimiter = '<tr>'
    else:
        marker = '<form class="search"'
        more = 'rel="next"' in data
        delimiter = '<article class="resource-row">'
    if marker not in data:
        raise ValueError('unrecognized search page')
    rows = Page(more=more)
    for part in data.split(marker, 1)[1].split(delimiter)[1:41]:
        if kitty:
            # Torrent Kitty's displayed size is the .torrent itself, not its contents.
            title = re.search(r'<td class="name">([^<]+)</td>', part)
            link = re.search(r'href="/information/(' + _HASH + r')"', part)
            target = re.search(r'href="(magnet:\?[^"]+)"', part)
            stamp = re.search(r'<td class="date">([^<]+)</td>', part)
            size = 0
            description = _date(stamp[1]) if stamp else ''
        else:
            link = re.search(r'href="/resource/(' + _HASH + r')"', part)
            title = re.search(r'class="resource-title" [^>]*>([^<]+)</a>', part)
            target = re.search(r'data-copy="(magnet:\?[^"]+)"', part)
            size_tag = re.search(r'class="row-meta"><span>([^<]*)</span>', part)
            category = re.search(r'class="row-topline"><span>([^<]*)</span>', part)
            size = _bytes(size_tag[1]) if size_tag else 0
            description = unescape(category[1]) if category else ''
        if not (title and link and target) or _digest(unescape(target[1])) != link[1].lower():
            continue
        name = _clean_title(unescape(title[1]))
        if name:
            detail = base + ('information/' if kitty else 'resource/') + link[1]
            rows.append(_item(name, SOURCES[source], size, _kind(name, description),
                              _public_magnet(link[1], name), detail, description=description))
    return rows


def _api(source, query, page):
    from catalog import _fetch, _item, _num, _text, _web, LIMIT
    moe = source == 'moe'
    if moe:
        address = DETAILS[source][0] + 'api/v2/torrent/search?'
        params = {'limit': LIMIT, 'p': page, 'query': query}
    else:
        address = 'https://api.animes.garden/resources?'
        # "keywords" in a GET request is ignored by the API. "search" is repeatable.
        params = {'page': page, 'pageSize': LIMIT, 'search': query.split()}
    obj = json.loads(_fetch(address + url.urlencode(params, doseq=True)))
    if (moe and not obj.get('success')) or (not moe and obj.get('status') != 'OK'):
        raise ValueError('unexpected API reply')
    records = obj['torrents' if moe else 'resources']
    more = _num(obj.get('page_count')) > page if moe else not obj['pagination']['complete']
    rows = Page(more=bool(more and records))
    for entry in records[:LIMIT]:
        title = _clean_title(entry.get('title'))
        digest = _digest(str(entry.get('magnet', '')))
        if not title or not digest:
            continue
        if moe:
            if not re.fullmatch('[0-9a-f]{24}', str(entry.get('_id', ''))):
                continue
            category = ((entry.get('category_tag') or {}).get('locale') or {}).get('zh_cn')
            category = _text(category)
            detail = DETAILS[source][0] + 'torrent/' + entry['_id']
            stamp = _date(entry.get('publish_time'))
        else:
            category = _text(entry.get('type'))
            detail = _web(str(entry.get('href', '')))
            if not any(detail.startswith(DETAILS[k][0]) for k in ('dmhy', 'moe', 'mikan', 'anibt')):
                detail = ''
            stamp = _date(entry.get('createdAt'))
        rows.append(_item(title, SOURCES[source], _bytes(entry.get('size')), _kind(title, category),
                          _public_magnet(digest, title), detail, description=' · '.join(filter(None, [category, stamp])),
                          seeds=entry.get('seeders')))
    return rows


def _read_feed(source, address):
    from catalog import _fetch, _rss, _item, _text, _num, _web
    root = DETAILS[source][0]
    # A single DMHY feed can contain 500 descriptions. Do not keep those bodies.
    for node in _rss(_fetch(address, 8 << 20))[:500]:
        title = _clean_title(node.findtext('title'))
        enclosure = node.find('enclosure')
        if not title or enclosure is None:
            continue
        target = enclosure.get('url', '')
        detail = _web(node.findtext('link', '').strip())
        detail = re.sub('^http://', 'https://', detail)
        if not detail.startswith(root):
            detail = ''
        size = _num(node.findtext('.//{*}contentLength') or enclosure.get('length'))
        if size == 1:  # Some feeds use this as a placeholder.
            size = 0
        category = _text(node.findtext('category'))
        stamp = _date(node.findtext('.//{*}pubDate'))
        kind = _kind(title, category, 'video' if source in ('anibt', 'mikan') else 'other')
        magnet = ''
        if source in ('dmhy', 'acgnx'):
            uri = _public_magnet(_digest(target), title)
        elif source == 'mikan':
            match = re.fullmatch(re.escape(root) + r'Download/\d{8}/(' + _HASH + r')\.torrent', target)
            if not match:
                continue
            uri = target
            magnet = _public_magnet(match[1], title, uri)
        elif source in ('anibt', 'acgrip'):
            suffix = r'api/torrent/rel_[a-zA-Z0-9_-]{1,90}' if source == 'anibt' else r't/\d{1,16}'
            if not re.fullmatch(re.escape(root) + suffix + r'\.torrent', target):
                continue
            uri = target
        else:
            # The MioBT network's enclosures are HTTP links to another host.
            # Extract and cross-check the hash, without ever following those URLs.
            match = re.fullmatch(re.escape(root) + r'show-(' + _HASH + r')\.html', detail)
            if not match or url.parse_qs(target.partition('?')[2]).get('hash') != [match[1]]:
                continue
            uri = _public_magnet(match[1], title)
        if uri:
            yield _item(title, SOURCES[source], size, kind, uri, detail, magnet=magnet,
                        description=' · '.join(filter(None, [category, stamp])))


def _feed(source, query, page):
    from catalog import LIMIT, CACHE_TTL
    if source == 'anibt' and len(query.encode()) > 160:
        return Page()
    suffix = _RSS.get(source, 'rss-{q}.xml').format(q=url.quote(query, safe=''), page=page)
    address = DETAILS[source][0] + suffix
    if source == 'acgrip':
        rows = list(_read_feed(source, address))
        return Page(rows[:LIMIT], more=len(rows) >= 30)
    # Fixed-window RSS feeds should not be re-downloaded for every local page.
    # First-page requests have already passed the application's own refresh cache.
    with _lock:
        now = time.monotonic()
        for key in [k for k, v in _feeds.items() if v[0] <= now]:
            del _feeds[key]
        rows = _feeds.get(address, (None, None))[1] if page > 1 else None
    if rows is None:
        rows = list(_read_feed(source, address))
        with _lock:
            _feeds[address] = (time.monotonic() + CACHE_TTL, rows)
            _feeds.move_to_end(address)
            while len(_feeds) > 12:
                _feeds.popitem(last=False)
    start = (page-1) * LIMIT
    return Page((row.copy() for row in rows[start:start+LIMIT]), more=len(rows) > start+LIMIT)


def search(source, query, page=1):
    if source not in SOURCES or not query.strip() or page < 1:
        return Page()
    if source in ('kitty', 'magivo'):
        return _general(source, query, page)
    if source in ('moe', 'garden'):
        return _api(source, query, page)
    return _feed(source, query, page)
