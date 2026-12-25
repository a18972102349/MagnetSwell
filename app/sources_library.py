"""Two public searchable collections and adapters for user-selected feeds."""
import html
import json
import re
from urllib import parse as url
from xml.etree import ElementTree as ET

SOURCES={'kiwix':'Kiwix', 'linuxtracker':'LinuxTracker'}
DETAILS={
    'kiwix':('https://library.kiwix.org/', '离线百科、图书与开放课程', True),
    'linuxtracker':('https://linuxtracker.org/torrents/', 'Linux 发行版与开源软件', True),
}


class Page(list):
    def __init__(self, items=(), more=False):
        super().__init__(items)
        self.more=more


def _xml(data):
    body=data.decode('utf-8-sig')
    if any(x in body for x in ('<!DOCTYPE','<!ENTITY','\0')):
        raise ValueError('invalid XML')
    return ET.fromstring(body)


def _kiwix(query,page):
    from catalog import _fetch, _item, _num, _web, LIMIT
    start=(page-1)*LIMIT
    args={'count':LIMIT,'start':start}
    if '中文' in query or '汉语' in query:
        args['lang']='zho'
        query=query.replace('中文','').replace('汉语','').strip()
    query=query.replace('维基百科','wikipedia').replace('维基词典','wiktionary').replace('古登堡','gutenberg')
    if query:
        args['q']=query
    feed=_xml(_fetch('https://opds.library.kiwix.org/catalog/v2/entries?'+url.urlencode(args)))
    if not feed.tag.endswith('}feed'):
        raise ValueError('invalid OPDS')
    entries=feed.findall('{*}entry')
    out=Page(more=start+len(entries)<_num(feed.findtext('{*}totalResults')))
    for entry in entries[:LIMIT]:
        title=entry.findtext('{*}title','').strip()
        addr=''
        for link in entry.findall('{*}link'):
            if link.get('type')=='application/x-zim':
                addr=_web(link.get('href'))
                length=link.get('length')
                break
        if not title or not re.fullmatch(r'https://(?:(?:lb|lbo)\.)?download\.kiwix\.org/zim/[\w%./+-]+\.zim',addr) or '..' in addr:
            continue
        name=url.unquote(addr.split('/')[-1][:-4])
        desc=entry.findtext('{*}summary','')
        out.append(_item(title+' · '+name, SOURCES['kiwix'],length,'book',addr+'.torrent',
                         DETAILS['kiwix'][0]+'#search='+url.quote(name),description='ZIM · '+desc))
    return out


def _bytes(s):
    if not isinstance(s,str) or s.isdigit():
        return s
    match=re.fullmatch(r'(\d{1,12}(?:\.\d{1,6})?)\s*([kmgt])i?b',s.strip(),re.I)
    return int(float(match[1])*1024**(' kmgt'.index(match[2].lower()))) if match else 0


def _linux(query,page):
    from catalog import _fetch, _item, _magnet
    root=DETAILS['linuxtracker'][0]
    data=_fetch(root+'?'+url.urlencode(dict(q=query,page=page))).decode('utf-8')
    if 'torrent-search' not in data:
        raise ValueError('unrecognized response')
    items=Page(more=bool(re.search(r'[?&]page='+str(page+1)+r'["&]',html.unescape(data))))
    for row in data.split('<tr>')[1:]:
        match=re.search(r'href="/torrents/([a-fA-F0-9]{40})/">([^<]+)</a>',row)
        if not match:
            continue
        digest,title=match[1],html.unescape(match[2]).strip()
        size=re.search(r'class="numeric muted-cell">([^<]*)<',row)
        seeds=re.search(r'class="numeric seeds[^"]*">\s*<strong>(\d+)',row)
        link=root+digest+'/'
        items.append(_item(title,SOURCES['linuxtracker'],_bytes(size[1]) if size else 0,'software',
                           link+'download/',link,magnet=_magnet(digest,title),seeds=seeds[1] if seeds else None))
        if len(items)==40:
            break
    return items


def search(source,query,page=1):
    return {'kiwix':_kiwix,'linuxtracker':_linux}[source](query,page)


def _rss_rows(data):
    root=_xml(data)
    if root.tag=='rss' and root.find('channel') is not None and root.find('.//error') is None:
        entries=root.findall('channel/item')
    elif root.tag.endswith('}feed'):
        entries=root.findall('{*}entry')
    else:
        raise ValueError('invalid feed')
    for node in entries:
        row={'title':node.findtext('{*}title'),'size':node.findtext('{*}size'),
             'infohash':node.findtext('{*}infoHash') or node.findtext('{*}infohash'),
             'seeds':node.findtext('{*}seeders'),'category':node.findtext('{*}category')}
        for a in node.findall('{*}attr'):
            k=a.get('name','').lower()
            if k in ('infohash','seeders','size','magneturl'):
                row[k]=a.get('value')
        for link in node.findall('{*}link')+node.findall('{*}enclosure'):
            href=(link.get('url') or link.get('href') or link.text or '').strip()
            if href.lower().startswith('magnet:?'):
                row['magnet']=href
            elif link.get('type')=='application/x-bittorrent' or href.split('?')[0].lower().endswith('.torrent'):
                row['torrent']=href
                row['size']=row.get('size') or link.get('length')
        if not row.get('magnet'):
            row['magnet']=node.findtext('{*}magnetURI') or node.findtext('{*}magnet')
        yield row


def _json_rows(data):
    records=json.loads(data)
    for _ in range(2):
        if not isinstance(records,dict):
            break
        records=next((records[k] for k in ('results','torrents','items','data','list') if k in records),None)
    if not isinstance(records,list):
        raise ValueError('invalid JSON')
    for record in records:
        if isinstance(record,dict):
            yield {k.lower():v for k,v in record.items() if isinstance(v,(str,int,float))}


def user_search(query,config,page=1):
    from catalog import _fetch, _item, _magnet, _is_magnet, _normal, _text, _web, LIMIT
    endpoint=config['url']
    remote_page='{page}' in endpoint
    address=endpoint.replace('{q}',url.quote(query,safe='')).replace('{page}',str(page))
    data=_fetch(address,5<<20)
    items=Page()
    skip=0 if remote_page else (page-1)*LIMIT
    terms=[] if '{q}' in endpoint else _normal(query).split()
    for row in (_rss_rows if config['type']=='rss' else _json_rows)(data):
        title=_text(row.get('title') or row.get('name'))
        if not title or any(t not in _normal(title) for t in terms):
            continue
        link=str(row.get('magnet') or row.get('magneturl') or row.get('magnet_uri') or row.get('magnetlink') or row.get('url') or '')
        magnet=('magnet:'+link[7:]) if _is_magnet(link) else _magnet(str(row.get('infohash') or row.get('info_hash') or row.get('hash') or ''),title)
        torrent=_web(str(row.get('torrent') or row.get('torrent_url') or (link if link.split('?')[0].endswith('.torrent') else '')))
        uri=magnet or torrent
        if not uri:
            continue
        if skip:
            skip-=1
            continue
        if len(items)>=LIMIT:
            items.more=True
            break
        kind=str(row.get('category') or row.get('kind') or '').lower()
        if kind not in ('book','software','audio','video'):
            kind='other'
        items.append(_item(title,config['name'],_bytes(row.get('size') or row.get('size_bytes')),kind,
                           uri,magnet=magnet,seeds=row.get('seeders',row.get('seeds'))))
    if remote_page and items:
        items.more=True
    return items
