"""Offline coverage for the open-source directories and knowledge indexes."""

import json
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'app'))
import catalog
import sources_open as sites


class OpenDirectories(unittest.TestCase):
    def setUp(self):
        sites._cache.clear()
        self.addCleanup(sites._cache.clear)
        self.fetch = self.enterContext(patch.object(catalog, '_fetch'))

    def test_registered_and_unrelated_queries(self):
        self.assertEqual(set(sites.SOURCES), set(sites.DETAILS))
        self.assertTrue(sites.DOMESTIC < sites.SOURCES.keys())
        for key in sites.SOURCES:
            self.assertTrue(sites.DETAILS[key][0].startswith('https://'))
            if key != 'foss':
                self.assertEqual(sites.search(key, '公开动画短片'), [])
        self.fetch.assert_not_called()

    def test_relative_mirror_links_and_cache(self):
        self.fetch.return_value = b'''
        <a href="/archlinux/iso/latest/archlinux-2026.12.01-x86_64.iso.torrent">latest</a>
        <a href="./archlinux-2026.12.01-x86_64.iso.torrent">latest</a>
        <a href="https://other.invalid/archlinux.iso.torrent">other</a>
        <a href="//other.invalid/arch.torrent">external</a>
        <a href="../archive.torrent">traversal</a>
        <a href="arch.iso">ISO</a>'''
        [item] = sites.search('ustc', 'arch')
        self.assertEqual(item['kind'], 'software')
        self.assertEqual(item['uri'], sites.DETAILS['ustc'][0] + 'archlinux-2026.12.01-x86_64.iso.torrent')
        item['uri'] = 'changed'
        [again] = sites.search('ustc', 'linux amd64')
        self.assertNotEqual(again['uri'], item['uri'])
        self.fetch.assert_called_once_with(sites.DETAILS['ustc'][0])

    def test_reject_missing_catalogue_and_retry(self):
        self.fetch.side_effect = [b'<html>log in</html>',
                                  b'<a href="ubuntukylin-26.04-desktop-amd64.iso.torrent">File</a>']
        with self.assertRaises(ValueError):
            sites.search('tuna', '优麒麟')
        self.assertEqual(len(sites.search('tuna', '优麒麟')), 1)
        self.assertEqual(self.fetch.call_count, 2)

    def test_edition_filters_and_release_priority(self):
        self.fetch.return_value = b'''
          <a href="ubuntu-26.10-beta-desktop-amd64.iso.torrent">test</a>
          <a href="ubuntu-26.10-live-server-amd64.iso.torrent">server</a>
          <a href="ubuntu-26.10-desktop-amd64.iso.torrent">desktop</a>'''
        desktop, beta = sites.search('hust', 'Ubuntu 桌面版')
        self.assertNotIn('beta', desktop['title'])
        self.assertIn('beta', beta['title'])
        [server] = sites.search('hust', '服务器')
        self.assertIn('server', server['title'])

    def test_ubuntu_identity_and_hosts(self):
        known = catalog._builtin('Ubuntu')[0]
        self.fetch.return_value = f'''
        <a href="{known['uri']}">desktop</a>
        <a href="https://cdimage.ubuntu.com/ubuntu/releases/resolute/release/ubuntu-26.04-desktop-arm64.iso.torrent">arm</a>
        <a href="https://releases.ubuntu.com.bad.invalid/26.04/ubuntu-desktop.iso.torrent">no</a>
        <a href="https://releases.ubuntu.com/26.04/%2e%2e/ubuntu-desktop.iso.torrent">no</a>
        '''.encode()
        a, b = sites.search('ubuntu', 'Ubuntu')
        self.assertEqual(a['magnet'], known['magnet'])
        self.assertFalse(b['magnet'])
        self.assertEqual(len(catalog._merge([known, a, b])), 2)
        self.assertEqual(sites.search('ubuntu', 'Ubuntu 桌面 arm64'), [b])

    def test_foss_rss_pagination_and_privacy(self):
        rows = ''.join(f'<item><title>Blender {i} Windows</title><link>'
                       f'https://fosstorrents.com/direct-files/f%20{i}.torrent</link></item>'
                       for i in range(45))
        self.fetch.return_value = ('<rss><channel>' + rows +
                                  '<item><title>Blender</title><link>https://bad.invalid/a.torrent</link></item>'
                                  '</channel></rss>').encode()
        first = sites.search('foss', 'Blender')
        second = sites.search('foss', 'Blender', 2)
        self.assertEqual((len(first), first.more, len(second), second.more), (40, True, 5, False))
        self.assertEqual(len({r['uri'] for r in first + second}), 45)
        self.fetch.assert_called_once_with(sites._FOSS)

    def test_wiki_ignores_untrusted_parameters(self):
        digest = '1' * 40
        self.fetch.return_value = f'''
        <a href="magnet:?xt=urn:btih:{digest}&amp;dn=enwiki-20261001-pages-articles.xml.bz2&amp;tr=http://internal&amp;ws=http://other">magnet</a>
        <a href="magnet:?xt=urn:btih:{digest}&amp;dn=unknown">other</a>
        <a href="magnet:?xt=urn:btih:bad&amp;dn=enwiki-20261201.xml.bz2">invalid</a>
        '''.encode()
        [item] = sites.search('wikidump', '英文 维基百科')
        self.assertEqual(catalog._topics(item['uri']), ['urn:btih:' + digest])
        self.assertNotIn('http', item['uri'])

    def test_pi_selects_only_official_raspios_entries(self):
        uri = 'https://downloads.raspberrypi.com/raspios_arm64/images/raspios_arm64-2026-12-24/2026-12-24-raspios-trixie-arm64.img.xz'
        good = dict(name='Raspberry Pi OS (64-bit)', image_download_size=2345, url=uri)
        self.fetch.return_value = json.dumps(dict(os_list=[dict(subitems=[
            good, dict(good, url='https://other.invalid/raspios.img.xz'), dict(good, url=uri+'?signed')
        ])])).encode()
        [item] = sites.search('raspi', '树莓派 arm64')
        self.assertEqual((item['uri'], item['size']), (uri+'.torrent', 2345))


if __name__ == '__main__':
    unittest.main()
