"""Chinese general-purpose indexes. Return clean BTIH links, never third-party parameters."""
from collections import OrderedDict
from html import unescape
from urllib import parse as url
import base64
import json
import re
import threading
import time

from sources_library import Page, _bytes
from sources_zh import _clean_title, _date, _digest, _kind, _public_magnet

SOURCES = {'cilimo':'磁力魔', 'ciligege':'CiLiGeGe', 'wuji':'无极磁链','sobt':'SOBT'}
DETAILS = {
    'cilimo': ('https://cilimo.com/', '综合 DHT 索引，含文件数和收录时间', True),
    'ciligege': ('https://www.ciligege.com/', '综合种子搜索，按站内顺序翻页', True),
    'wuji': ('https://xcili.net/', '种子分享目录，逐批核对站内磁链', False),
    'sobt': ('https://sobt11.vip/', '综合文件目录，仅收录公开磁链', False),
}


def _add(rows, source, name, digest, size, page, date='', files=0):
    from catalog import _item, _num
    title = _clean_title(name)
    if not title or not isinstance(digest, str) or not re.fullmatch('[a-fA-F0-9]{40}', digest):
        return
    uri = _public_magnet(digest, title)
    if not uri:
        return
    parts = [f'{_num(files)} 个文件' if _num(files) else '', _date(str(date))]
    rows.append(_item(title, SOURCES[source], size, _kind(title), uri,
                      DETAILS[source][0]+page, description=' · '.join(filter(None, parts))))


def _cilimo(query, page):
    from catalog import LIMIT, _fetch, _num
    endpoint = DETAILS['cilimo'][0]+'api/search?'
    params = url.urlencode({'q':query, 'page':page-1, 'size':LIMIT})
    data = json.loads(_fetch(endpoint+params, 2 << 20))
    total = _num(data['total'])
    records = data['results']
    if records is None and not total:
        return Page()
    if not isinstance(records, list):
        raise ValueError('invalid result data')
    rows = Page(more=page*LIMIT < total)
    for record in records[:LIMIT]:
        if not isinstance(record, dict):
            continue
        digest = record.get('info_hash')
        if isinstance(digest, str):
            # DHT request counters aren't seeder counts.
            _add(rows, 'cilimo', record.get('name'), digest, record.get('length'),
                 'torrent.html?hash='+digest, record.get('created_at'), record.get('file_count'))
    return rows


def search(source, query, page=1):
    if source not in SOURCES or query.strip() in ('', '.', '..') or not 1 <= page <= 200:
        return Page()
    if source == 'cilimo':
        return _cilimo(query, page)
    if source == 'ciligege':
        return _ciligege(query, page)
    return _details(source, query, page)


def _ciligege(query, page):
    from catalog import _fetch, LIMIT
    root = DETAILS['ciligege'][0]
    text = _fetch(root+'search/'+url.quote(query, safe='')+'/'+str(page), 2 << 20).decode('utf8')
    if 'class="search-total"' not in text:
        raise ValueError('unrecognized search results')
    rows = Page(more='rel="next"' in text)
    # The public page carries a /magnet/<hash> link and a second copy of the
    # identifier in the embedded search data. Require agreement between them.
    hashes = set(h.lower() for h in re.findall(r'magnet:\?xt=urn:btih:([a-fA-F0-9]{40})\b', text))
    for part in text.split('<div class="bt-card">')[1:LIMIT+1]:
        result = re.search(r'<a href="/magnet/([a-fA-F0-9]{40})" class="bt-title">([^<]+)</a>', part)
        if not result or result[1].lower() not in hashes:
            continue
        size = re.search(r'<span>大小:([^<]+)</span>', part)
        date = re.search(r'<span>收录:([0-9-]+)</span>', part)
        files = re.search(r'<span>文件:(\d+)</span>', part)
        _add(rows, 'ciligege', unescape(result[2]), result[1], _bytes(size[1]) if size else 0,
             'magnet/'+result[1], date[1] if date else '', files[1] if files else 0)
    return rows


# These two sites expose the hash only on a same-site detail page. Limit the
# requests per search and share the initial listing across subsequent batches.
_listings = OrderedDict()
_lock = threading.Lock()
_capacity = threading.BoundedSemaphore(8)


def _listing(source, query, number, fresh):
    from catalog import _fetch, CACHE_TTL
    key = (source, query.casefold(), number)
    with _lock:
        until, saved = _listings.get(key, (0, None))
        if not fresh and until > time.monotonic():
            return saved
    sobt = source == 'sobt'
    if sobt:
        slug = base64.b64encode(query.encode()).decode().rstrip('=')
        target = 'q/'+url.quote(slug, safe='') + ('' if number == 1 else f'?sort=rel&page={number}')
    else:
        target = 'search?'+url.urlencode({'q':query})
    text = _fetch(DETAILS[source][0]+target, 1 << 20).decode('utf8')
    marker = 'class="search-statu"' if sobt else ' 个结果'
    if marker not in text:
        raise ValueError('unexpected index page')
    more = sobt and f'?sort=rel&page={number+1}"' in unescape(text)
    items = []
    for part in text.split('<div class="search-item">' if sobt else '<tr>')[1:121]:
        if sobt:
            row = re.search(r'<a href="/(doc/[a-zA-Z0-9]{1,24}\.html)">(.{1,1400}?)</a>', part)
            size = re.search(r'文件大小：\s*<b[^>]*>([^<]+)</b>', part)
        else:
            row = re.search(r'<a href="/(![a-zA-Z0-9]{1,24})">(.{1,1400}?)</a>', part)
            size = re.search(r'class="result-meta"><div>([^<]+)</div>', part)
        if not row:
            continue
        title = _clean_title(unescape(re.sub(r'<[^>]+>', '', row[2])))
        if title:
            items.append((row[1], title, _bytes(size[1]) if size else 0))
    with _lock:
        _listings[key] = time.monotonic()+CACHE_TTL, (items, more)
        _listings.move_to_end(key)
        while len(_listings)>48:
            _listings.popitem(last=False)
    return items, more


def _read_one(source, path):
    from catalog import _fetch, _num
    if not _capacity.acquire(timeout=.1):
        raise OSError('busy')
    try:
        body = _fetch(DETAILS[source][0]+path, 512 << 10).decode('utf8')
    finally:
        _capacity.release()
    target = 'm_link' if source == 'sobt' else 'input-magnet'
    field = re.search(r'<input\s+id="'+target+r'"[^>]*\bvalue="([^"]+)"', body)
    if not field:
        raise ValueError('invalid detail page')
    magnet = unescape(field[1])
    digest = _digest(magnet)
    if not digest:  # Ignore withheld or malformed entries.
        return None
    match = re.search(r'<a href="(magnet:\?[^"]+)"', body)
    if not match or _digest(unescape(match[1])) != digest:
        return None
    pairs = dict(url.parse_qsl(magnet[8:]))
    return digest, _num(pairs.get('xl'))


def _details(source, query, page):
    from catalog import TIMEOUT
    deadline = time.monotonic() + max(.1, TIMEOUT-.25)
    if source == 'sobt':
        # Split the site's 10 results into batches of 3, 3 and 4.
        group, offset = divmod(page-1, 3)
        begin, end = ((0,3),(3,6),(6,10))[offset]
    else:
        group, begin, end = 0, (page-1)*4, page*4
    entries, more = _listing(source, query, group+1, page==1)
    batch = entries[begin:end]
    out = Page(more=more or end<len(entries))
    result = {}
    def collect(path):
        try:
            result[path] = _read_one(source, path)
        except (OSError, ValueError):
            pass
    workers = [threading.Thread(target=collect,args=(entry[0],),daemon=True) for entry in batch]
    for worker in workers:
        worker.start()
    for worker in workers:
        worker.join(max(0, deadline-time.monotonic()))
    if batch and not result:
        raise OSError('detail pages not available')
    for path, title, size in batch:
        found = result.get(path)
        if found:
            _add(out, source, title, found[0], found[1] or size, path)
    return out
