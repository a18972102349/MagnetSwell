"""Search fixed, public torrent directories locally. No query text goes to these sites."""

import html
import json
import re
import threading
import time
from urllib import parse as url


# Each university contributes a different set of images. Avoid hammering
# seven mirrors of the same release for a single query.
_SITES = {
    'tuna': ('清华大学 TUNA', 'https://mirrors.tuna.tsinghua.edu.cn/ubuntu-cdimage/ubuntukylin/releases/26.04/release/',
             '优麒麟 Ubuntu Kylin 桌面版', True, 'ubuntukylin ubuntu kylin 优麒麟 麒麟'),
    'ustc': ('中国科学技术大学', 'https://mirrors.ustc.edu.cn/archlinux/iso/latest/',
             'Arch Linux 最新安装镜像', True, 'archlinux arch'),
    'hust': ('华中科技大学', 'https://mirrors.hust.edu.cn/ubuntu-releases/26.10/',
             'Ubuntu 26.10 桌面与服务器', True, 'ubuntu 乌班图 乌邦图'),
    'nju': ('南京大学', 'https://mirror.nju.edu.cn/ubuntu-cdimage/xubuntu/releases/26.04/release/',
            'Xubuntu 桌面版与精简版', False, 'xubuntu xfce'),
    'sysu': ('中山大学', 'https://mirror.sysu.edu.cn/ubuntu-cdimage/lubuntu/releases/26.04/release/',
             'Lubuntu 轻量桌面系统', False, 'lubuntu lxqt'),
    'bfsu': ('北京外国语大学', 'https://mirrors.bfsu.edu.cn/ubuntu-cdimage/kubuntu/releases/26.04/release/',
             'Kubuntu 桌面系统镜像', False, 'kubuntu kde'),
    'lzu': ('兰州大学', 'https://mirror.lzu.edu.cn/ubuntu-releases/22.04/',
            'Ubuntu 22.04 长期支持版', False, 'ubuntu 乌班图 乌邦图'),
    'aliyun': ('阿里云开源镜像', 'https://mirrors.aliyun.com/debian-cd/current/amd64/bt-cd/',
               'Debian 网络安装与教育版', False, 'debian netinst'),
    'foss': ('FOSS Torrents', 'https://fosstorrents.com/feed/',
             '开源应用、游戏与操作系统', True, ''),
    'fedora': ('Fedora', 'https://torrent.fedoraproject.org/torrents/',
               'Fedora 官方多版本种子', False, 'fedora'),
    'debian': ('Debian', 'https://cdimage.debian.org/debian-cd/current-live/amd64/bt-hybrid/',
               'Debian Live 多款桌面镜像', False, 'debian'),
    'ubuntu': ('Ubuntu 官网', 'https://ubuntu.com/download/alternative-downloads',
               'Ubuntu 官方长期支持版', True, 'ubuntu 乌班图 乌邦图'),
    'raspi': ('Raspberry Pi', 'https://downloads.raspberrypi.com/',
              '树莓派系统的完整版和精简版', False, 'raspberry raspberrypi raspios 树莓派'),
    'wikidump': ('Meta-Wiki', 'https://meta.wikimedia.org/wiki/Data_dump_torrents',
                 '维基百科等项目的社区数据磁链', False, '维基 wiki 百科 数据集 数据转储'),
}
SOURCES = {key: site[0] for key, site in _SITES.items()}
DETAILS = {key: site[1:4] for key, site in _SITES.items()}
DOMESTIC = {'tuna', 'ustc', 'hust', 'nju', 'sysu', 'bfsu', 'lzu', 'aliyun'}

_cache = {}
_locks = {key: threading.Lock() for key in SOURCES}
_FOSS = 'https://fosstorrents.com/feed/torrents.xml'
_IMAGER = 'https://downloads.raspberrypi.com/os_list_imagingutility_v4.json'
_SOFTWARE = '开源软件 开源系统 操作系统 系统镜像 安装镜像 发行版 linux'
_IMAGE_TERMS = {'amd64', 'x86_64', 'x64', 'arm64', 'aarch64', 'armhf', 'iso', '64位', '32位',
                'desktop', 'server', '桌面', '桌面版', '服务器', '服务器版', '精简版', '完整版',
                'gnome', 'kde', 'cinnamon', 'mate', 'xfce', 'live'}
_ALIASES = {
    'desktop': '桌面版', 'server': '服务器版', 'workstation': '工作站 桌面版',
    'live': '体验版', 'minimal': '精简版', 'lite': '精简版', 'full': '完整版',
    'edu': '教育版', 'netinst': '网络安装版', 'arm64': 'aarch64', 'aarch64': 'arm64',
    'amd64': 'x86_64 x64 64位', 'x86_64': 'amd64 x64 64位', 'armhf': '32位',
    'raspios': '树莓派 raspberrypi', 'deepin': '深度系统', 'ubuntukylin': '优麒麟',
    'enwiki': '英文 英语', 'frwiki': '法文 法语', 'dewiki': '德文 德语',
    'wiki-': '维基百科 wikipedia', 'wiktionary': '维基词典', 'wikisource': '维基文库',
    'android': '安卓', 'source code': '源代码 源码', 'beta': '测试版',
}


def _hrefs(data):
    for match in re.finditer(r'''(?i)\bhref\s*=\s*["']([^"']{1,4096})["']''', data.decode('utf-8')):
        yield html.unescape(match[1])


def _directory(source, data):
    from catalog import _item, _builtin
    name, address, desc, _, _ = _SITES[source]
    base = url.urlsplit(address).path
    known = {r['uri']: r for r in _builtin('ubuntu')} if source == 'ubuntu' else {}
    for link in _hrefs(data):
        if source == 'ubuntu':
            if not re.fullmatch(r'https://(?:releases\.ubuntu\.com/\d+\.\d+|'
                                r'cdimage\.ubuntu\.com/ubuntu/releases/[a-z]+/release)/'
                                r'ubuntu-[a-z0-9.-]+\.iso\.torrent', link):
                continue
            uri = link
        else:
            file = link.removeprefix(base).removeprefix('./')
            if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._+-]{1,210}\.torrent', file):
                continue
            uri = address + file
        title = uri.rsplit('/', 1)[-1][:-8]
        # Match the bundled Ubuntu releases by hash across providers, never
        # by filename alone. Index page sizes usually describe the .torrent.
        bundled = known.get(uri, {})
        yield _item(title, name, bundled.get('size'), 'software', uri, address,
                    description=desc, magnet=bundled.get('magnet', ''))


def _foss(data):
    from catalog import _rss, _item
    name, page, *_ = _SITES['foss']
    for node in _rss(data):
        title = node.findtext('title', '').strip()
        uri = node.findtext('link', '').strip()
        if title and re.fullmatch(r'https://fosstorrents\.com/direct-files/'
                                  r'[A-Za-z0-9](?:[A-Za-z0-9._+-]|%20){1,250}\.torrent', uri):
            yield _item(title, name, 0, 'software', uri, page,
                        description=url.unquote(uri.rsplit('/', 1)[-1][:-8]))


def _raspberry(data):
    from catalog import _item
    name = SOURCES['raspi']
    todo = list(reversed(json.loads(data)['os_list']))
    while todo:
        row = todo.pop()
        todo.extend(reversed(row.get('subitems', [])))
        uri = row.get('url', '')
        if re.fullmatch(r'https://downloads\.raspberrypi\.com/(raspios_[a-z0-9_]+)/images/'
                        r'\1-\d{4}-\d{2}-\d{2}/\d{4}-\d{2}-\d{2}-raspios-[a-z0-9-]+\.img\.xz', uri):
            yield _item(row['name'], name, row.get('image_download_size'), 'software',
                        uri + '.torrent', uri.rsplit('/', 1)[0] + '/', description=uri.rsplit('/', 1)[1])


def _wiki(data):
    from catalog import _item, _magnet, _topics
    name, page, *_ = _SITES['wikidump']
    for link in _hrefs(data):
        topics = _topics(link)
        if len(topics) != 1 or not topics[0].startswith('urn:btih:'):
            continue
        params = url.parse_qs(link[8:])
        title = params.get('dn', [''])[0]
        if not re.fullmatch(r'[a-z]{0,25}wiki[a-z]*-[a-zA-Z0-9_.-]{3,180}', title):
            continue
        # This directory is community-editable. Do not import arbitrary
        # tracker / web seed / metadata URLs from the wiki.
        tracker = 'https://academictorrents.com/announce.php'
        uri = _magnet(topics[0][9:], title, tracker=tracker if tracker in params.get('tr', []) else '')
        yield _item(title, name, params.get('xl', [0])[0], 'other', uri, page,
                    description='维基媒体社区数据转储 · XML 或索引')


def _records(source):
    from catalog import _fetch, _normal
    name, page, _, _, tags = _SITES[source]
    if source == 'foss':
        rows = _foss(_fetch(_FOSS))
        tags = '开源软件'
    elif source == 'raspi':
        rows = _raspberry(_fetch(_IMAGER))
    elif source == 'wikidump':
        rows = _wiki(_fetch(page))
        tags = '维基 数据集 wikimedia 数据转储'
    else:
        rows = _directory(source, _fetch(page))
    if source not in ('foss', 'wikidump'):
        tags += ' ' + _SOFTWARE
    if source == 'fedora':
        tags += ' iso'
    entries = {}
    for row in rows:
        title = _normal(row['title'])
        # General directory descriptions can refer to several editions.
        # Only use a description for matching if specific to this file.
        fields = title
        if source in ('raspi', 'foss'):
            fields += ' ' + _normal(row['description'])
        aliases = ' '.join(v for k, v in _ALIASES.items() if k in fields)
        terms = ' '.join((fields, _normal(name), tags, aliases))
        entries[row['uri']] = (title, terms, row)
        if len(entries) >= 5000:
            break
    if not entries:
        raise ValueError('unrecognized torrent directory')
    return tuple(entries.values())


def _matches_catalog(source, query):
    if source == 'foss':
        return True
    name, _, desc, _, tags = _SITES[source]
    if source != 'wikidump':
        tags += ' ' + _SOFTWARE
        if _IMAGE_TERMS.intersection(query.split()):
            return True
    tokens = (tags + ' ' + name + ' ' + desc).casefold().split()
    return any(word in query for word in tokens) or any(
        word in tags or word in desc.casefold() or word in name.casefold()
        for word in query.split() if len(word) >= 2)


def search(source, query, page=1):
    from catalog import _normal, LIMIT
    from sources_library import Page
    query = _normal(query).strip()
    if not query or not _matches_catalog(source, query):
        return Page()
    with _locks[source]:
        expires, records = _cache.get(source, (0, ()))
        if time.monotonic() >= expires:
            records = _records(source)
            # FOSS Torrents requests a 30-minute refresh interval in its RSS.
            _cache[source] = time.monotonic() + 1800, records
    words = query.split()
    matches = [(sum(word in title for word in words), row)
               for title, terms, row in records if all(word in terms for word in words)]
    matches.sort(key=lambda entry: (-entry[0], '-beta-' in entry[1]['title'].casefold()))
    start = (max(1, page)-1)*LIMIT
    return Page((row.copy() for _, row in matches[start:start+LIMIT]), more=start+LIMIT < len(matches))
