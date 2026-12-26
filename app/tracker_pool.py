"""Small public discovery pool shared with Android's TrackerPool.java.

Candidates checked against https://github.com/ngosang/trackerslist on 2026-12-26.
Every URL here answered a direct protocol check on the test desktop: UDP BEP 15
connect or HTTP(S) /announce?compact=1 returning bencoded tracker data or a
missing-parameter error. No torrent hashes were sent. Reachability varies and
a handshake does not imply that any particular swarm has peers.
Only for known public torrents or user-confirmed public magnets.
"""

URLS = [
    "https://tr.nyacat.pw:443/announce",
    "https://tracker.pmman.tech:443/announce",
    "https://tracker.7471.top:443/announce",
    "https://t.213891.xyz:443/announce",
    "udp://tracker.opentrackr.org:1337/announce",
    "udp://open.stealth.si:80/announce",
    "udp://open.demonii.com:1337/announce",
    "udp://tracker.torrent.eu.org:451/announce",
    "udp://exodus.desync.com:6969/announce",
    "http://tracker2.dler.org:80/announce",
    "http://tracker.renfei.net:8080/announce",
]
