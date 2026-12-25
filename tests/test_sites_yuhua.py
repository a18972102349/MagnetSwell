"""Offline checks for 雨花阁's explicit web-search link."""
from pathlib import Path
import sys
import unittest
from urllib.parse import unquote, urlsplit

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'app'))
import sources_yuhua as site


class YuhuaWebsiteTests(unittest.TestCase):
    def test_explicit_web_entry(self):
        self.assertEqual(site.ENTRY['name'], '雨花阁')
        self.assertTrue(site.ENTRY['external'])
        self.assertFalse(site.ENTRY['default'])
        self.assertFalse(site.ENTRY['enabled'])
        self.assertEqual(site.search_url('   '), 'https://www.yuhuage.win/')
        self.assertEqual(site.search_url(' Ubuntu '), site.HOME + 'search/Ubuntu-1.html')

    def test_encoded_keywords(self):
        term = '开源 资料/a&b#c?d=1%2F'
        link = urlsplit(site.search_url(term))
        self.assertEqual((link.scheme, link.netloc), ('https', 'www.yuhuage.win'))
        self.assertEqual(link.query + link.fragment, '')
        self.assertTrue(link.path.isascii())
        self.assertEqual(link.path.count('/'), 2)
        self.assertEqual(unquote(link.path), f'/search/{term}-1.html')
        self.assertEqual(site.search_url('Ｕｂｕｎｔｕ'), site.search_url('Ubuntu'))

    def test_keyword_length(self):
        self.assertTrue(site.search_url('文' * 256).startswith(site.HOME))
        with self.assertRaises(ValueError):
            site.search_url('文' * 257)

    def test_ignore_sensitive_task_data(self):
        for value in ('a' * 40, 'A' * 32, 'f' * 64, 'magnet:?xt=...', 'https://test.invalid/key',
                      '//test.invalid/', 'line1\nline2', 'a\0b', '\ud800', 'C:\\file.torrent',
                      '\\\\server\\share', 'ＭＡＧＮＥＴ：?xt=', 'urn:btih:test', None, 2):
            with self.subTest(value=repr(value)), self.assertRaises(ValueError):
                site.search_url(value)


if __name__ == '__main__':
    unittest.main()
