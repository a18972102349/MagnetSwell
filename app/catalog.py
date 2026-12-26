"""Public torrent catalogues and optional Torznab search. No BT connections here."""

import base64
import gzip
import hashlib
import io
import json
import re
import threading
import time
import unicodedata
import urllib.error
import urllib.parse as url
import urllib.request
import xml.etree.ElementTree as ET
from collections import OrderedDict
from functools import lru_cache


WEB = 'https://webtorrent.io/torrents/'
UBUNTU = 'https://releases.ubuntu.com/24.04/'
ACADEMIC = 'https://academictorrents.com/'
ARCHIVE = 'https://archive.org/'
NAMES = {'archive': 'Internet Archive', 'academic': 'Academic Torrents', 'custom': 'Torznab',
         'archive_video': 'Internet Archive 视频'}
TIMEOUT = 7
LIMIT = 40
CACHE_TTL = 180
CACHE_LIMIT = 96
_cache_lock = threading.Lock()
_cache = OrderedDict()
_pending = {}
_CN_FOLD = str.maketrans('動畫電尋龍鋼鐵淚軟據開鏡紀錄歷漢語機習數務學國', '动画电寻龙钢铁泪软据开镜纪录历汉语机习数务学国')
_slots = threading.BoundedSemaphore(12)
_database_lock = threading.Lock()
_database = ()
_expires = 0


def _text(value, length=220):
    if isinstance(value, list):
        value = value[0] if value else ''
    return ' '.join(str(value or '').split())[:length]


def _num(value, default=0):
    try:
        i = int(value)
        if 0 <= i < 2**63:
            return i
    except (ValueError, TypeError, OverflowError):
        pass
    return default


def _normal(value):
    return unicodedata.normalize('NFKC', value).casefold()


def _topics(magnet):
    """A v1 infohash has two common spellings. An xt can also describe another protocol."""
    if not magnet.lower().startswith('magnet:?') or len(magnet) > 16384:
        return []
    hashes = []
    for key, xt in url.parse_qsl(magnet[8:]):
        if key.lower() != 'xt':
            continue
        xt = xt.lower()
        if re.fullmatch(r'urn:btih:[a-z2-7]{32}', xt):
            xt = 'urn:btih:' + base64.b32decode(xt[9:].upper()).hex()
        if re.fullmatch(r'urn:(btih:[0-9a-f]{40}|btmh:1220[0-9a-f]{64})', xt):
            hashes.append(xt)
    return sorted(set(hashes))


def _merge(rows):
    """Match by valid v1/v2 topic, or exact URI. Never merge by display name alone."""
    keys = {}
    merged = []
    for row in rows:
        aliases = _topics(row.get('magnet', '')) or [row['uri']]
        saved = next((keys[a] for a in aliases if a in keys), None)
        if saved is None:
            saved = dict(row, dedupeKey=aliases[0])
            merged.append(saved)
        else:
            if row.get('seeds') is not None and (saved.get('seeds') is None or row['seeds'] > saved['seeds']):
                saved['seeds'] = row['seeds']
            for field in ('size', 'description', 'stream', 'page'):
                if not saved.get(field) and row.get(field):
                    saved[field] = row[field]
        for key in aliases:
            keys[key] = saved
    return merged


def _item(title, source, size, kind, uri, page='', stream='', description='', magnet='', seeds=None):
    return dict(title=_text(title), source=source, size=_num(size), seeds=_num(seeds, None),
                kind=kind, uri=uri, stream=stream, page=page, description=_text(description, 140),
                magnet=magnet or (uri if uri.startswith('magnet:?') else ''))


def _magnet(digest, name, metainfo='', tracker='', webseed=''):
    if not re.fullmatch(r'[a-fA-F0-9]{40}', digest):
        return ''
    params = {'dn': name, 'tr': tracker, 'ws': webseed, 'xs': metainfo}
    return 'magnet:?xt=urn:btih:' + digest.lower() + '&' + url.urlencode(
        {k: v for k, v in params.items() if v})


def _dataset(title, digest, size, description=''):
    # The source .torrent retains any mirrors and per-file paths set by the publisher.
    uri = ACADEMIC + 'download/' + digest + '.torrent'
    return _item(title, NAMES['academic'], size, 'other', uri, ACADEMIC + 'details/' + digest,
                 description=description, magnet=_magnet(digest, title, uri, ACADEMIC + 'announce.php'))


def _featured():
    # Content lengths, torrent hashes and media paths come from the original .torrent files.
    for zh, name, ext, size, digest, tags in [
        ('大雄兔', 'Big Buck Bunny', 'mp4', 276445467, 'dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c', '大兔子 大笨兔 喜剧'),
        ('寻龙记', 'Sintel', 'mp4', 129302391, '08ada5a7a6183aae1e09d831df6748d566095a10', '辛特尔 奇幻'),
        ('宇宙洗衣店', 'Cosmos Laundromat', 'mp4', 220864086, 'c9e15763f722f23e98a29decdfae341b98d53056', '宇宙洗衣房 科幻'),
        ('钢铁泪痕', 'Tears of Steel', 'webm', 571426507, '209c8226b299b308beaf2b9cd3fb49212dbd13ec', '钢铁之泪 科幻'),
    ]:
        uri = WEB + name.lower().replace(' ', '-') + '.torrent'
        stream = WEB + url.quote(f'{name}/{name}.{ext}')
        item = _item(f'{zh} · {name}', 'WebTorrent', size, 'video', uri,
                     'https://webtorrent.io/free-torrents', stream,
                     f'Blender 开放电影 · {ext.upper()}',
                     _magnet(digest, name, uri, 'udp://tracker.opentrackr.org:1337/announce', WEB))
        yield item, '动画 短片 电影 视频 开源 ' + tags
    for version, edition, zh, size, digest in [
        ('24.04.5.1', 'desktop', '桌面版', 6250332160, '43519d14444904f6015e1a0d92018068fb0a49fa'),
        ('24.04.5', 'live-server', '服务器版', 4080486400, 'a3b4136a174e30b121a6bb6ab75b577ea7eda5f3'),
    ]:
        filename = f'ubuntu-{version}-{edition}-amd64.iso'
        uri = UBUNTU + filename + '.torrent'
        item = _item(f'Ubuntu {version} LTS {zh} · AMD64', 'Ubuntu', size, 'software', uri,
                     UBUNTU, description='Linux 官方系统镜像 · ISO',
                     magnet=_magnet(digest, filename, uri, 'https://torrent.ubuntu.com/announce',
                                    UBUNTU + filename))
        yield item, '开源 软件 操作系统 ' + filename
    yield _dataset('MNIST 手写数字数据集', '323a0048d87ca79b68f12a6350a57776b6a3b7fb',
                   16168813, '机器学习 · mnist.pkl.gz'), 'mnist database dataset 研究 开放数据'


def _builtin(query):
    terms = _normal(query).translate(_CN_FOLD).split()
    return [record for record, tags in _featured()
            if all(term in _normal(' '.join([record['title'], record['description'], record['source'],
                                             record['magnet'], tags])) for term in terms)]


class _SameSiteRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if url.urlsplit(newurl)[:2] != url.urlsplit(req.full_url)[:2]:
            raise ValueError('unexpected redirect')
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def _fetch(address, limit=3 << 20):
    req = urllib.request.Request(address, headers={
        'User-Agent': 'MagnetSwell/2.1.1', 'Accept-Encoding': 'gzip'})
    with urllib.request.build_opener(_SameSiteRedirect()).open(req, timeout=TIMEOUT) as response:
        body = response.read(limit + 1)
        if len(body) <= limit and response.headers.get('Content-Encoding', '').lower() == 'gzip':
            with gzip.GzipFile(fileobj=io.BytesIO(body)) as f:
                body = f.read(limit + 1)
    if len(body) > limit:
        raise ValueError('response too large')
    return body


def _rss(data):
    xml = data.decode('utf-8-sig')
    if '<!DOCTYPE' in xml or '<!ENTITY' in xml or '\0' in xml:
        raise ValueError('unsafe XML')
    feed = ET.fromstring(xml)
    channel = feed.find('channel')
    if channel is None or feed.find('.//error') is not None:
        raise ValueError('check RSS endpoint or API key')
    return channel.findall('item')


def _academic(query, page=1):
    global _database, _expires
    # Academic Torrents explicitly requests that searches use a cached public index.
    with _database_lock:
        if time.monotonic() >= _expires:
            records = []
            for node in _rss(_fetch(ACADEMIC + 'database.xml', 24 << 20)):
                digest = node.findtext('infohash', '').strip().lower()
                title = _text(node.findtext('title'))
                if not title or not re.fullmatch('[a-f0-9]{40}', digest):
                    continue
                desc = _text(node.findtext('description'), 1500)
                records.append((_normal(title), _normal(desc), _dataset(
                    title, digest, node.findtext('size'), desc)))
            if not records:
                raise ValueError('empty database')
            _database, _expires = tuple(records), time.monotonic() + 86400
    terms = _normal(query).split()
    matches = []
    for title, desc, row in _database:
        if all(word in title or word in desc or word in row['uri'] for word in terms):
            matches.append((sum(word in title for word in terms), row))
    matches.sort(key=lambda pair: -pair[0])
    return [row.copy() for _, row in matches[(page-1)*LIMIT:page*LIMIT]]


_ID = r'[A-Za-z0-9][A-Za-z0-9._-]{0,99}'


_ALIASES = {
    '纪录片': ('紀錄片', 'documentary'), '动画': ('動畫', 'animation'),
    '动画片': ('動畫片', 'cartoon'), '科普': ('science education', 'popular science'),
    '自然': ('nature',), '太空': ('space',), '航天': ('spaceflight', 'NASA'),
    '电影': ('電影', 'film'), '历史': ('歷史', 'history'), '短片': ('short film',),
    '地球': ('Earth',), '天文': ('astronomy',), '宇宙': ('cosmos', 'universe'),
    '海洋': ('ocean', 'marine'), '动物': ('動物', 'animals', 'wildlife'),
    '科学': ('科學', 'science'), '中国': ('中國', 'China'),
    '钢铁泪痕': ('Tears of Steel',), '宇宙洗衣店': ('Cosmos Laundromat',),
    '大雄兔': ('Big Buck Bunny',), '寻龙记': ('Sintel',)
}


def _video_terms(tokens):
    # Only split recognized compounds. Keep unfamiliar film titles intact.
    for token in tokens:
        folded = token.translate(_CN_FOLD)
        for suffix in ('纪录片', '动画片', '动画', '短片', '电影'):
            if folded.endswith(suffix) and folded[:-len(suffix)] in (*_ALIASES, '中文', '汉语'):
                yield token[:-len(suffix)]
                yield token[-len(suffix):]
                break
        else:
            yield token


def _archive(query, page=1, video=False):
    tokens = [word.replace('\\', '\\\\').replace('"', '\\"') for word in query.split()]
    terms = ' AND '.join('"' + word + '"' for word in tokens)
    condition = f'title:({terms})'
    if video:
        groups = []
        for word in _video_terms(tokens):
            folded = word.translate(_CN_FOLD)
            if folded in ('中文', '汉语'):
                groups.append('language:("chi" OR "zho" OR "zh" OR "Chinese" OR "Mandarin")')
                continue
            choices = dict.fromkeys((word, folded, *_ALIASES.get(folded, ())))
            options = ' OR '.join(f'"{term}"' for term in choices)
            groups.append(f'(title:({options}) OR subject:({options}))')
        condition = 'mediatype:movies AND ' + ' AND '.join(groups)
    params = {'q': f'{condition} AND format:"Archive BitTorrent" AND NOT access-restricted-item:true',
              'fl[]': ['identifier', 'title', 'item_size', 'mediatype', 'year', 'creator'],
              'sort[]': 'downloads desc', 'rows': LIMIT, 'page':page, 'output': 'json'}
    response = json.loads(_fetch(ARCHIVE + 'advancedsearch.php?' + url.urlencode(params, doseq=True)))
    results = []
    for doc in response['response']['docs'][:LIMIT]:
        ident = _text(doc.get('identifier'))
        if not re.fullmatch(_ID, ident) or (video and doc.get('mediatype') != 'movies'):
            continue
        kind = {'movies': 'video', 'audio': 'audio', 'etree': 'audio',
                'software': 'software', 'texts': 'book'}.get(doc.get('mediatype'), 'other')
        desc = ' · '.join(part for part in map(_text, [doc.get('year'), doc.get('creator')]) if part)
        results.append(_item(doc.get('title') or ident, NAMES['archive'], doc.get('item_size'), kind,
                             f'{ARCHIVE}download/{ident}/{ident}_archive.torrent',
                             f'{ARCHIVE}details/{ident}', description=desc))
    return results


@lru_cache(maxsize=128)
def _archive_stream(ident):
    files = json.loads(_fetch(ARCHIVE + 'metadata/' + ident + '/files', 8 << 20))['result']
    candidates = []
    for f in files:
        name = f.get('name', '')
        if (not name or f.get('private') or '\\' in name or any(
                segment in ('', '.', '..') for segment in name.split('/'))):
            continue
        lower = name.lower()
        if lower.endswith(('.mp4', '.m4v', '.webm')):
            priority = 2
        elif lower.endswith(('.mp3', '.ogg', '.m4a', '.flac', '.wav')):
            priority = 1
        else:
            continue
        # Prefer an actual movie over an autogenerated thumbnail or preview.
        preview = bool(re.search(r'(^|[._ /-])(preview|trailer|sample|thumb)[._ /-]', lower))
        candidates.append((priority, not preview, _num(f.get('size')), name))
    return f'{ARCHIVE}download/{ident}/' + url.quote(max(candidates)[-1]) if candidates else ''


def resolve_stream(uri: str) -> str:
    """Only resolve known catalogue locations. Never fetch a URL supplied verbatim."""
    for item, _ in _featured():
        if uri in (item['uri'], item['magnet']):
            return item['stream']
    match = re.fullmatch(r'https://archive\.org/download/(' + _ID + r')/\1_archive\.torrent', uri)
    if not match:
        return ''
    try:
        return _archive_stream(match[1])
    except (OSError, ValueError, KeyError, TypeError):
        return ''


def _web(address):
    if not address or len(address) > 8192 or re.search(r'[\x00-\x20\\]', address):
        return ''
    try:
        p = url.urlsplit(address)
        if p.scheme in ('https', 'http') and p.hostname and p.username is None and p.port != 0:
            return address
    except ValueError:
        pass
    return ''


def _is_magnet(value):
    return not re.search(r'[\x00-\x1f]', value) and bool(_topics(value))


def _custom(query, config, page=1):
    endpoint = _web(config.get('url', '').strip())
    if not endpoint:
        raise ValueError('invalid endpoint')
    parts = url.urlsplit(endpoint)
    params = dict(url.parse_qsl(parts.query))
    params.update(t='search', q=query, limit=str(LIMIT), offset=str((page-1)*LIMIT), extended='1')
    if config.get('key'):
        params['apikey'] = config['key']
    address = parts._replace(query=url.urlencode(params), fragment='').geturl()
    items = []
    for node in _rss(_fetch(address, 5 << 20)):
        title = _text(node.findtext('title'))
        attrs = {a.get('name', '').lower(): a.get('value', '') for a in node.findall('{*}attr')}
        links = [attrs.get('magneturl', ''), node.findtext('link', '').strip()]
        links += [e.get('url', '') for e in node.findall('enclosure')]
        magnet = next(('magnet:' + s[7:] for s in links if _is_magnet(s)), '')
        metainfo = next((s for s in links[2:] + links[1:2] if _web(s)), '')
        digest = (attrs.get('infohash', '') or node.findtext('infohash', '')).strip()
        # Prefer supplied links over a bare hash. Private trackers often require their own URL.
        uri = magnet or metainfo or _magnet(digest, title)
        if not title or not uri:
            continue
        category = _num(attrs.get('category') or node.findtext('category')) // 1000
        kind = {2: 'video', 3: 'audio', 4: 'software', 5: 'video', 7: 'book'}.get(category, 'other')
        enclosure = node.find('enclosure')
        size = attrs.get('size') or node.findtext('size') or (enclosure.get('length') if enclosure is not None else 0)
        details = _web(node.findtext('comments') or node.findtext('guid') or '')
        if params.get('apikey') and params['apikey'] in url.unquote(details):
            details = ''
        items.append(_item(title, config.get('name') or NAMES['custom'], size, kind, uri, details,
                           seeds=attrs.get('seeders') or node.findtext('seeders'), magnet=magnet))
        if len(items) == LIMIT:
            break
    return items


def _adapter(source):
    if source in (*NAMES,'all','builtin'):
        return None
    from sources_registry import ADAPTERS
    return ADAPTERS.get(source)


def search(query: str, source: str = 'all', custom: dict | None = None, page: int = 1) -> dict:
    """Return local suggestions immediately for blank searches, otherwise query in parallel."""
    page = max(1,min(int(page),200))
    query = _text(unicodedata.normalize('NFKC', _text(query, 256)), 256)
    if not query or source == 'builtin':
        return {'items': _merge(_builtin(query)) if page == 1 else [], 'warnings': [], 'more':False}
    module = _adapter(source)
    if not module and source not in (*NAMES, 'all'):
        return {'items': [], 'warnings': ['未知搜索来源']}
    providers = {'archive': _archive, 'academic': _academic}
    names = NAMES.copy()
    if module:
        providers[source] = lambda q, page=1: module.search(source,q,page)
        names[source] = module.SOURCES[source]
    if source == 'archive_video':
        providers['archive_video'] = lambda q, page=1: _archive(q, page, video=True)
    if custom and custom.get('url'):
        method = _custom
        if custom.get('type') in ('rss','json'):
            from sources_library import user_search
            method = user_search
        providers['custom'] = lambda q, page=1: method(q, custom, page)
        names['custom'] = custom.get('name') or names['custom']
    elif source == 'custom':
        return {'items': [], 'warnings': ['请先在设置中填写 Torznab 接口地址']}

    selected = [name for name in providers if source in ('all', name)]
    result = {}
    threads = []

    def worker(name):
        label = names[name]
        if not _slots.acquire(blocking=False):
            result[name] = [], f'{label} 搜索繁忙，请稍后重试'
            return
        try:
            result[name] = (providers[name](query) if page == 1 else providers[name](query,page)), ''
        except urllib.error.HTTPError as exc:
            result[name] = [], f'{label} 请求失败（HTTP {exc.code}）'
        except OSError:
            result[name] = [], f'{label} 暂时无法连接，请检查网络'
        except Exception:
            # Network errors and invalid XML can contain a private API key. Keep them local.
            problem = '请检查接口地址和密钥' if name == 'custom' else '返回的数据无法读取'
            result[name] = [], f'{label} {problem}'
        finally:
            _slots.release()

    deadline = time.monotonic() + TIMEOUT
    for name in selected:
        t = threading.Thread(target=worker, args=(name,), daemon=True)
        t.start()
        threads.append(t)
    for thread in threads:
        thread.join(max(0, deadline - time.monotonic()))

    rows = _builtin(query) if source == 'all' and page==1 else []
    more = False
    warnings = []
    for name in selected:
        items, warning = result.get(name, ([], f'{names[name]} 搜索超时'))
        if warning:
            warnings.append(warning)
        if getattr(items, 'more', len(items) >= LIMIT):
            more = True
        rows.extend(items)

    return {'items': _merge(rows), 'warnings': warnings,'more':more and page<200}


def _response(result, cached=False):
    # Callers can sort/filter their own rows without changing future responses.
    return dict(items=[row.copy() for row in result['items']], warnings=list(result['warnings']),
                more=bool(result.get('more')), cached=cached)


def quick_search(query, source, custom=None, page=1, fresh=False):
    """Serve one source at a time. Share simultaneous work, never a failed response."""
    page = max(1, min(int(page), 200))
    query = _text(unicodedata.normalize('NFKC', _text(query, 256)), 256)
    if source == 'builtin' or not query or (source not in (*NAMES, 'all') and not _adapter(source)):
        return _response(search(query, source, custom, page))
    custom = dict(custom or {}) if source in ('custom', 'all') else {}
    # Keep API credentials out of cache keys and stale requests tied to the old endpoint.
    scope = hashlib.sha256(json.dumps(custom, sort_keys=True).encode()).digest()
    key = (source, query if custom else query.casefold(), page, scope)
    with _cache_lock:
        now = time.monotonic()
        for old in [k for k, (expires, _) in _cache.items() if expires <= now]:
            del _cache[old]
        if fresh:
            _cache.pop(key, None)
        if key in _cache:
            _cache.move_to_end(key)
            return _response(_cache[key][1], True)
        flight = _pending.get(key)
        leader = flight is None
        if leader:
            flight = _pending[key] = {'ready': threading.Event()}
    if not leader:
        if flight['ready'].wait(TIMEOUT) and 'result' in flight:
            return _response(flight['result'])
        return _response(dict(items=[], warnings=[NAMES.get(source, '资源')+' 搜索超时']))
    try:
        result = search(query, source, custom, page)
        # Bound per-entry storage as well as LRU count. Large results still reach the user.
        cacheable = not result['warnings'] and len(json.dumps(result, ensure_ascii=False).encode()) <= 128*1024
        with _cache_lock:
            flight['result'] = result
            if cacheable:
                _cache[key] = (time.monotonic() + CACHE_TTL, result)
                while len(_cache) > CACHE_LIMIT:
                    _cache.popitem(last=False)
        return _response(result)
    finally:
        with _cache_lock:
            _pending.pop(key, None)
            flight['ready'].set()
