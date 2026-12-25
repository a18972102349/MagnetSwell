"""Service inventory and persistence. Configurations are loaded by ID on the server."""
import re
import secrets
from urllib.parse import urlsplit
import sources_library, sources_zh, sources_world, sources_open
import sources_yuhua, sources_more

CORE={
    'archive':('Internet Archive','https://archive.org/','综合归档及影音专题'),
    'academic':('Academic Torrents','https://academictorrents.com/','研究数据与公开课'),
}
MODULES=(sources_more,sources_zh,sources_world,sources_library,sources_open)
ADAPTERS={k:m for m in MODULES for k in m.SOURCES}
GENERAL={'magivo','kitty','knaben','btdig','torrentscsv','apibay','lime','torrentdownloads','rutor',*sources_more.SOURCES}
FORMATS={'torznab':'Torznab','rss':'RSS / Atom','json':'JSON'}
GROUPS={'zh':'中文搜索','world':'海外搜索','domestic':'国内镜像','open':'开源与知识','mine':'我的接口'}


def _group(k,m):
    if m is sources_zh or m is sources_more:
        return 'zh'
    if m is sources_world:
        return 'world'
    if m is sources_open and k in m.DOMESTIC:
        return 'domestic'
    return 'open'


def listing(cfg):
    rows=[sources_yuhua.ENTRY.copy()]
    switches=cfg.get('switches',{})
    def add(k,name,group,home,info,default=True,**extra):
        rows.append(dict(id=k,name=name,group=group,home=home,info=info,default=default,general=k in GENERAL,
                         enabled=switches.get(k,default),**extra))
    for k,(name,home,info) in CORE.items():
        add(k,name,'world',home,info)
    for k,m in ADAPTERS.items():
        add(k,m.SOURCES[k],_group(k,m),*m.DETAILS[k])
    if cfg.get('url'):
        add('custom','Torznab','mine','','设置中的首选接口')
    for entry in cfg.get('endpoints',[]):
        kind=entry['type']
        add(entry['id'],entry['name'],'mine','',FORMATS[kind]+' · '+entry['host'],True,format=kind)
    return rows


def validate(data,old,protect):
    """Accept only this user's own previously saved IDs. Never copy old secrets to a new URL."""
    rows=data.get('entries')
    if not isinstance(rows,list) or len(rows)>24:
        raise ValueError('最多可以添加 24 个扩展接口')
    known={entry['id']:entry for entry in old.get('endpoints',[])}
    ready=[]
    keys=set()
    names={row['name'].casefold() for row in listing(dict(old,endpoints=[]))}
    saved=dict(old)
    switches=data.get('switches',{})
    if not isinstance(switches,dict):
        raise ValueError('无效的站点选择')
    state={}
    for item in rows:
        label=str(item.get('name','')).strip()
        kind=item.get('type')
        uid=item.get('id')
        if kind not in FORMATS or not label or len(label)>32 or re.search(r'[\x00-\x1f]',label):
            raise ValueError('请填写有效的接口名称和类型')
        if label.casefold() in names:
            raise ValueError('接口名称不能重复')
        names.add(label.casefold())
        if uid in known:
            previous=known.pop(uid)
            info=dict(previous,name=label)
            if info['type']!=kind:
                raise ValueError('变更类型请重新添加接口')
        else:
            if not re.fullmatch(r'new_\d{1,8}',str(uid)) or uid in keys:
                raise ValueError('无效的接口编号，请重新打开来源管理')
            keys.add(uid)
            address=str(item.get('url','')).strip()
            from catalog import _web
            if not _web(address) or not address.isascii():
                raise ValueError('请填写有效的 HTTP 或 HTTPS 地址，中文链接请先进行 URL 编码')
            address_parts=urlsplit(address)
            if (address_parts.fragment or '{' in address_parts.netloc or '}' in address_parts.netloc
                or re.search(r'[{}]',address.replace('{q}','').replace('{page}',''))):
                raise ValueError('网址中的变量仅支持路径或查询中的 {q}、{page}')
            secret=str(item.get('key','')).strip() if kind=='torznab' else ''
            if kind=='torznab' and (address_parts.query or '{' in address or len(secret)>4096):
                raise ValueError('Torznab 地址不能带查询参数，API Key 请单独填写')
            info=dict(id='user_'+secrets.token_hex(8),type=kind,name=label,host=address_parts.hostname,
                      address=protect(address),secret=protect(secret))
        ready.append(info)
        state[info['id']]=bool(switches.get(uid,True))
    saved['endpoints']=ready
    for row in listing(saved):
        k=row['id']
        if k not in state and not row.get('external'):
            state[k]=bool(switches.get(k,row['enabled']))
    saved['switches']=state
    return saved


def resolve(cfg,k,protect):
    for entry in cfg.get('endpoints',[]):
        if k==entry['id']:
            return dict(url=protect(entry['address'],True),key=protect(entry['secret'],True),
                        name=entry['name'],type=entry['type'])
    raise ValueError('接口已被移除，请刷新页面')
