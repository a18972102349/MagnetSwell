package io.magnetswell.app;

/**
 * Public discovery pool shared with the Windows tracker_pool.py module.
 * Candidates checked against https://github.com/ngosang/trackerslist on 2026-12-26.
 * Direct desktop probes received UDP BEP 15 connection replies or bencoded
 * responses to HTTP(S) /announce?compact=1 without sending a torrent hash.
 * Probes do not establish mobile reachability or the availability of peers.
 * Only for known public torrents or user-confirmed public magnets.
 */
final class TrackerPool {
    private TrackerPool() {}

    static final String[] URLS = {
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
    };
}
