"""雨花阁. Web search is a separate, user-initiated action.

Do not put this site into an automatic search group. Its public website can
require an interactive check. Never submit credentials or solve that check.
"""
from urllib.parse import quote
import re
import unicodedata

HOME = 'https://www.yuhuage.win/'
ENTRY = {'id': 'yuhua', 'name': '雨花阁', 'home': HOME, 'group': 'zh',
         'info': '站内网页搜索，可能需验证', 'external': True,
         'enabled': False, 'default': False, 'general': True}


def search_url(query=''):
    """Build a same-host URL for an explicit search, with no automatic request."""
    if not isinstance(query, str):
        raise ValueError('请使用普通搜索词')
    word = unicodedata.normalize('NFKC', query).strip()
    if not word:
        return HOME
    # The main search box accepts links and hashes too. Never carry those
    # (especially private tracker passkeys) across to the site's search page.
    if len(word) > 256:
        raise ValueError('雨花阁搜索词最多 256 个字符')
    if (re.search(r'[\x00-\x1f\x7f-\x9f\ud800-\udfff]|magnet\s*:|://|^//|urn:bt[ihm]|[a-z]:\\|^\\\\', word, re.I)
            or re.fullmatch(r'[0-9a-f]{40}|[0-9a-f]{64}|[a-z2-7]{32}', word, re.I)):
        raise ValueError('雨花阁只支持关键词搜索，链接或哈希请用「新建任务」')
    return f'{HOME}search/{quote(word, safe="")}-1.html'
