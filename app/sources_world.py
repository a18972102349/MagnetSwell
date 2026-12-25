"""International public indexes. Only request metadata. Never use remote tracker
lists, scripts, preview URLs or arbitrary download URLs from search responses.
"""
import json
import re
import threading
import time
from collections import OrderedDict
from html.parser import HTMLParser
from urllib import parse as url

from sources_library import Page, _bytes

SOURCES = {
    'knaben': 'Knaben', 'nyaa': 'Nyaa.si', 'btdig': 'BTDig',
    'torrentscsv': 'Torrents.csv', 'apibay': 'The Pirate Bay', 'lime': 'LimeTorrents',
    'torrentdownloads': 'Torrent Downloads', 'rutor': 'RuTor',
    'animetosho': 'Anime Tosho', 'yts': 'YTS',
}
DETAILS = {
    'knaben': ('https://knaben.org/', '多站聚合，按做种数排序并保留冷门资源', True),
    'nyaa': ('https://nyaa.si/', '普通区动画、图书与软件', True),
    'btdig': ('https://btdig.com/', 'DHT 索引，可匹配种子内部的文件名', False),
    'torrentscsv': ('https://torrents-csv.com/', '开放索引，收录多语言资源', False),
    'apibay': ('https://thepiratebay.org/', '综合索引，使用 APIBay 接口', False),
    'lime': ('https://www.limetorrents.fun/', '综合索引，按做种数排序', False),
    'torrentdownloads': ('https://www.torrentdownloads.pro/', '综合检索，使用公开 RSS', False),
    'rutor': ('https://rutor.info/', '俄语综合索引，支持翻页', False),
    'animetosho': ('https://animetosho.net/', '动画发布索引，可查文件名', False),
    'yts': ('https://yts.pw/', '电影索引，按清晰度和编码区分版本', False),
}

_ADULT = re.compile(
    r'\b(?:xxx|porn\w*|erotica|hentai|nsfw|sukebei|adult|jav|r18|18plus)\b'
    r'|成人向|成人片|裏番|里番|18禁|18\+|порно|эротик', re.I)
_TYPES = (
    ('video', r'video|movies?|tv|anime|animation|documentary|mkv|webm|mp4|avi|\d{3,4}p|x26[45]|hevc|blu-?ray'),
    ('book', r'books?|e-?books?|literature|pdf|epub|mobi|djvu|cbz|cbr'),
    ('audio', r'audio|music|flac|mp3|wav|m4a|opus|ogg'),
    ('software', r'software|games?|applications?|apps|pc|iso|amd64|linux|ubuntu|apk|exe|msi|dmg'),
)


def _entry(out, source, title, digest, size, seeds=None, kind=None, detail='', desc='', torrent=''):
    from catalog import _item, _magnet, _text, _web
    if not isinstance(title, str) or not isinstance(digest, str):
        return
    title = _text(title)
    desc = _text(desc, 100)
    digest = digest.strip()
    if not title or digest == '0' * 40 or _ADULT.search((desc + ' ' + title).replace('_', ' ')):
        return
    uri = _magnet(digest, title, torrent, 'udp://tracker.opentrackr.org:1337/announce')
    if not uri:
        return
    if kind is None:
        words = (desc + ' ' + title).replace('_', ' ').casefold()
        kind = next((k for k, pat in _TYPES if re.search(r'\b(?:' + pat + r')\b', words)), 'other')
    # Each adapter builds details from a site-specific ID or a validated relative path.
    home = DETAILS[source][0]
    page = _web(detail) if detail.startswith(home) else ''
    out.append(_item(title, SOURCES[source], _bytes(size or 0), kind, torrent or uri,
                     page, description=desc, seeds=seeds, magnet=uri))


def _json(address):
    from catalog import _fetch
    return json.loads(_fetch(address, 1 << 20))


def _knaben(q, page):
    from catalog import _num, _text
    # API v2 leaves both XXX and unsafe off by default; retain rare 0-seed hits.
    params = url.urlencode(dict(q=q, o='seeders', s=40, f=40 * (page-1)))
    data = _json('https://api.knaben.org/v2/search?' + params + '&dead')
    hits = data['hits']
    total = data.get('total') or {}
    if isinstance(total, dict):
        total = total.get('value')
    out = Page(more=_num(total, page * 40 + int(len(hits) == 40)) > page * 40)
    detail = DETAILS['knaben'][0] + 'search/' + url.quote(q, safe='') + '/0/1/seeders'
    for row in hits[:40]:
        if not isinstance(row, dict):
            continue
        categories = row.get('categoryId', [])
        if not isinstance(categories, list):
            categories = [categories]
        # Knaben uses its own category scheme (5 = XXX, 6 = anime).
        if any(_num(c)//1_000_000 == 5 for c in categories):
            continue
        tracker = _text(row.get('tracker'), 25)
        if 'sukebei' in tracker.lower():
            continue
        desc = ' · '.join(filter(None, (tracker, _text(row.get('category')))))
        seeds = row.get('liveSeeders')
        _entry(out, 'knaben', row.get('title'), row.get('hash'), row.get('bytes'),
               seeds if seeds is not None else row.get('seeders'), detail=detail, desc=desc)
    return out


# Only a limited number of continuations are needed for feeds with fixed-size
# responses or cursor pagination. Always obtain fresh metadata on page one.
_continuations = OrderedDict()
_lock = threading.Lock()


def _remember(key, value):
    with _lock:
        _continuations[key] = (time.monotonic() + 600, value)
        _continuations.move_to_end(key)
        while len(_continuations) > 96:
            _continuations.popitem(last=False)


def _recall(key):
    with _lock:
        end, value = _continuations.get(key, (0, None))
        return value if end > time.monotonic() else None


def _csv(q, page):
    from catalog import _num
    params = dict(q=q, size=25)
    if page > 1:
        cursor = _recall(('csv', q.casefold(), page))
        if not cursor:
            raise ValueError('expired cursor')
        params['after'] = cursor
    data = _json('https://torrents-csv.com/service/search?' + url.urlencode(params))
    rows = data['torrents']
    cursor = _num(data.get('next'))
    out = Page(more=len(rows) == 25 and bool(cursor) and cursor != params.get('after'))
    if out.more:
        _remember(('csv', q.casefold(), page+1), cursor)
    for row in rows[:25]:
        if isinstance(row, dict):
            _entry(out, 'torrentscsv', row.get('name'), row.get('infohash'),
                   row.get('size_bytes'), row.get('seeders'))
    return out


def _apibay(q):
    from catalog import _num
    data = _json('https://apibay.org/q.php?' + url.urlencode(dict(q=q, cat=0)))
    if not isinstance(data, list):
        raise ValueError('invalid search result')
    out = Page()
    for row in data[:100]:
        if not isinstance(row, dict):
            continue
        ident = _num(row.get('id'))
        cat = _num(row.get('category'))
        if not ident or cat // 100 == 5:
            continue
        kind = 'book' if cat in (601, 602, 605) else {
            1: 'audio', 2: 'video', 3: 'software', 4: 'software'}.get(cat // 100)
        detail = DETAILS['apibay'][0] + 'description.php?id=' + str(ident)
        _entry(out, 'apibay', row.get('name'), row.get('info_hash'), row.get('size'),
               row.get('seeders'), kind=kind, detail=detail)
    return out


def _feed(source, q):
    from catalog import _fetch, _rss
    home = DETAILS[source][0]
    if source == 'nyaa':
        target = '?page=rss&f=0&c=0_0&q=' + url.quote_plus(q)
    else:
        target = 'rss.xml?type=search&search=' + url.quote_plus(q)
    out = Page()
    raw = _fetch(home + target, 1 << 20)
    if source == 'torrentdownloads' and b'</rss>' in raw:
        # This feed sometimes appends HTML analytics after the complete XML
        # document. Consume the XML only. No scripts or HTML are interpreted.
        raw = raw[:raw.rfind(b'</rss>') + len(b'</rss>')]
        try:
            raw.decode('utf-8')
        except UnicodeDecodeError:
            raw = raw.decode('iso-8859-1').encode('utf-8')
    for node in _rss(raw)[:100]:
        title = node.findtext('title')
        if source == 'nyaa':
            category = node.findtext('{*}categoryId', '').split('_')[0]
            kind = {'1': 'video', '2': 'audio', '3': 'book', '4': 'video',
                    '5': 'other', '6': 'software'}.get(category)
            ident = re.fullmatch(r'https://nyaa\.si/view/(\d{1,16})', node.findtext('guid', ''))
            detail = home + 'view/' + ident[1] if ident else ''
            torrent = home + 'download/' + ident[1] + '.torrent' if ident else ''
            _entry(out, source, title, node.findtext('{*}infoHash'), node.findtext('{*}size'),
                   node.findtext('{*}seeders'), kind, detail, node.findtext('{*}category'), torrent)
        else:
            path = node.findtext('link', '')
            detail = home + url.quote(path[1:], safe='/%') if re.fullmatch(r'/torrent/\d+/[^/?#]+', path) else ''
            _entry(out, source, title, node.findtext('info_hash'), node.findtext('size'),
                   node.findtext('seeders'), detail=detail, desc=node.findtext('category'))
    return out


def _tosho(q, page):
    from catalog import _num
    data = _json('https://feed.animetosho.net/json?' + url.urlencode(dict(q=q, limit=40, page=page)))
    if not isinstance(data, list):
        raise ValueError('invalid search result')
    out = Page(more=len(data) == 40)
    for row in data[:40]:
        if not isinstance(row, dict) or row.get('nyaa_subdom') == 'sukebei':
            continue
        ident = _num(row.get('id'))
        detail = DETAILS['animetosho'][0] + 'view/' + str(ident) if ident else ''
        _entry(out, 'animetosho', row.get('torrent_name') or row.get('title'),
               row.get('info_hash'), row.get('total_size'), row.get('seeders'), 'video', detail)
    return out


def _yts(q, page):
    from catalog import _num, _text
    params = url.urlencode(dict(query_term=q, sort_by='seeds', limit=8, page=page))
    data = _json('https://movies-api.accel.li/api/v2/list_movies.json?' + params)['data']
    movies = data.get('movies') or []
    out = Page(more=len(movies) == 8 and _num(data.get('movie_count')) > page*8)
    for movie in movies[:8]:
        if not isinstance(movie, dict) or _ADULT.search(str(movie.get('genres'))):
            continue
        name = _text(movie.get('title_long') or movie.get('title'))
        if not name:
            continue
        page_url = _text(movie.get('url'), 500)
        choices = [r for r in (movie.get('torrents') or []) if isinstance(r, dict)]
        choices.sort(key=lambda r: -_num(r.get('seeds')))
        for choice in choices[:5]:
            version = ' · '.join(filter(None, (_text(choice.get(k), 18)
                                               for k in ('quality', 'type', 'video_codec'))))
            _entry(out, 'yts', name + (' · ' + version if version else ''), choice.get('hash'),
                   choice.get('size_bytes'), choice.get('seeds'), 'video', page_url,
                   _text(movie.get('language')))
    return out


class _Rows(HTMLParser):
    """Read fixed metadata fields only, without rendering site HTML."""
    def __init__(self, source, page):
        super().__init__()
        self.source, self.page = source, page
        self.out = Page()
        self.row = {}
        self.capture = None
        self.valid = False

    def finish_row(self):
        r, self.row, self.capture = self.row, {}, None
        if not r.get('digest') or not r.get('title'):
            return
        _entry(self.out, self.source, r['title'], r['digest'], r.get('size', '').strip(),
               r.get('seeds', '').strip().replace(',', '') or None,
               detail=r.get('detail', ''), desc=r.get('desc'))

    def handle_starttag(self, tag, attrs):
        source = self.source
        a = {k: v or '' for k, v in attrs}
        cls = a.get('class', '')
        home = DETAILS[source][0]
        link = a.get('href', '') if tag == 'a' else ''
        if source == 'btdig':
            if a.get('id') == 'q' or cls == 'one_result':
                self.valid = True
            if cls == 'one_result':
                self.finish_row()
            elif cls == 'torrent_name':
                self.capture = (tag, 'title')
            elif cls == 'torrent_size':
                self.capture = (tag, 'size')
            elif link.startswith('/search?') and re.search(r'[?&]p=' + str(self.page) + r'(&|$)', link):
                self.out.more = True
            elif self.capture == ('div', 'title') and link.startswith(home):
                self.row['detail'] = link
        elif tag == 'tr':
            self.finish_row()
        elif source == 'lime':
            if cls in ('querytext', 'tt-name'):
                self.valid = True
            if link.startswith('/search/all/') and a.get('id') == 'next':
                self.out.more = True
            if re.fullmatch(r'/[^/?#]+-torrent-\d+\.html', link):
                self.row['detail'] = home + url.quote(link[1:], safe='/%')
                self.capture = (tag, 'title')
            if link:
                match = re.match(r'https?://itorrents\.net/torrent/([a-fA-F0-9]{40})\.torrent(?:\?|$)', link)
                if match:
                    self.row['digest'] = match[1]
            if cls == 'tdnormal':
                self.capture = (tag, 'desc' if 'desc' not in self.row else 'size')
            elif cls == 'tdseed':
                self.capture = (tag, 'seeds')
        else:
            if a.get('id') == 'index' or cls in ('gai', 'tum'):
                self.valid = True
            if link.startswith(f'/search/{self.page}/0/000/0/'):
                self.out.more = True
            elif re.fullmatch(r'/torrent/\d+/[^/?#]+', link):
                self.row['detail'] = home + url.quote(link[1:], safe='/%')
                self.capture = (tag, 'title')
            elif cls == 'green':
                self.capture = (tag, 'seeds')
            elif tag == 'td' and a.get('align') == 'right':
                self.capture = (tag, 'size')
        if link.startswith('magnet:?'):
            from catalog import _topics
            for topic in _topics(link):
                if topic.startswith('urn:btih:'):
                    self.row['digest'] = topic[9:]
                    break

    def handle_endtag(self, tag):
        if self.capture and tag == self.capture[0]:
            self.capture = None
        if tag == 'tr' and self.source != 'btdig':
            self.finish_row()

    def handle_data(self, data):
        if self.capture:
            key = self.capture[1]
            self.row[key] = (self.row.get(key, '') + data)[:500]


def _html(source, q, page):
    from catalog import _fetch
    term = url.quote(q, safe='')
    if source == 'rutor':
        if page > 20:
            return Page()
        path = f'search/{page-1}/0/000/0/{term}'
    elif source == 'lime':
        path = f'search/all/{term}/seeds/{page}/'
    else:
        path = 'search?' + url.urlencode(dict(q=q, p=page-1, order=0))
    parser = _Rows(source, page)
    parser.feed(_fetch(DETAILS[source][0] + path, 1 << 20).decode('utf-8', 'replace'))
    parser.close()
    parser.finish_row()
    if not parser.valid:
        raise ValueError('unrecognized results page')
    return parser.out


def search(source, query, page=1):
    if source not in SOURCES:
        raise ValueError('unknown source')
    page = max(1, min(int(page), 200))
    if not query.strip() or query.strip() in ('.', '..'):
        return Page()
    simple = {'knaben': _knaben, 'torrentscsv': _csv, 'animetosho': _tosho, 'yts': _yts}
    if source in simple:
        return simple[source](query, page)
    if source in ('btdig', 'lime'):
        batch = _html(source, query, page)
        return Page(batch[:40], more=batch.more)

    # A RuTor page holds 100 items. The three other feeds only return one batch.
    count = 25 if source == 'rutor' else 40
    index, part = divmod(page-1, 4 if source == 'rutor' else 3)
    if index and source != 'rutor':
        return Page()
    key = (source, query.casefold(), index)
    batch = _recall(key) if part else None
    if batch is None:
        if source == 'rutor':
            batch = _html(source, query, index+1)
        elif source == 'apibay':
            batch = _apibay(query)
        else:
            batch = _feed(source, query)
        _remember(key, batch)
    start = count * part
    return Page((row.copy() for row in batch[start:start+count]),
                more=len(batch) > start+count or batch.more)
