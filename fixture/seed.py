"""Generate or seed an original, silent, loopback-only test clip."""
from pathlib import Path
import argparse
import math
import subprocess
import time
import libtorrent as lt

ROOT = Path(__file__).resolve().parent
MEDIA = ROOT / "seed" / "LoopbackTest"
VIDEO = MEDIA / "orbit.mp4"
NOTE = MEDIA / "info.txt"
TORRENT = ROOT / "orbit.torrent"
MAGNET = ROOT / "magnet.txt"
PORT = 48631


def render_clip():
    ffmpeg = next((ROOT / "deps/imageio_ffmpeg/binaries").glob("ffmpeg*.exe"))
    width, height, fps, secs = 640, 360, 24, 20
    args = [str(ffmpeg), "-loglevel", "error", "-f", "rawvideo",
            "-pixel_format", "rgb24", "-video_size", f"{width}x{height}",
            "-framerate", str(fps), "-i", "pipe:0", "-an", "-c:v", "libx264",
            "-g", str(fps), "-pix_fmt", "yuv420p", "-preset", "veryfast",
            "-crf", "17", "-movflags", "+faststart", "-y", str(VIDEO)]
    background = b"".join(bytes((9 + y // 20, 15 + y // 15, 40 + y // 12))
                         * width for y in range(height))
    with subprocess.Popen(args, stdin=subprocess.PIPE) as proc:
        for f in range(fps * secs):
            frame = bytearray(background)

            def dot(x, y, r, color):
                for i in range(-r, r+1):
                    cap = int(math.sqrt(r*r - i*i))
                    start = ((y + i) * width + x - cap) * 3
                    frame[start:start + 3 * (cap * 2 + 1)] = bytes(color) * (cap * 2 + 1)

            t = f / fps
            for i in range(8):
                for j in range(38):
                    a = (2*math.pi*j/38 + t*(i+3)*.09) * (-1 if i % 2 else 1)
                    r = 22 + 18*i + 5*math.sin(4*a + t)
                    dot(320 + round(r*math.cos(a)*1.66), 168 + round(r*math.sin(a)),
                        2+j%4, (45 + 27*i, 233 - 6*i, 225 - 4*j))
            for y in range(338, 343):
                p = 3 * (y * width + 32)
                n = int(576 * f/(fps * secs - 1))
                frame[p:p+576*3] = b"\x47\xe6\xd9"*n + b"\x35\x43\x68"*(576-n)
            proc.stdin.write(frame)
        proc.stdin.close()
        if proc.wait():
            raise RuntimeError("ffmpeg failed")
    subprocess.run([str(ffmpeg), "-v", "error", "-xerror", "-i", str(VIDEO),
                    "-f", "null", "-"], check=True)


def generate(port=PORT):
    MEDIA.mkdir(parents=True, exist_ok=True)
    if not VIDEO.is_file():
        render_clip()
    NOTE.write_bytes(b"Loopback transfer test. Silent H.264 video at file index 1.\r\n")
    fs = [lt.create_file_entry(str(path.relative_to(MEDIA.parent)), path.stat().st_size)
          for path in [NOTE, VIDEO]]
    builder = lt.create_torrent(fs, 16384, lt.create_torrent.v1_only)
    lt.set_piece_hashes(builder, str(MEDIA.parent))
    builder.set_creator("Local transfer test")
    TORRENT.write_bytes(lt.bencode(builder.generate()))
    ti = lt.torrent_info(str(TORRENT))
    magnet = lt.make_magnet_uri(ti) + f"&x.pe=127.0.0.1:{port}"
    MAGNET.write_text(magnet, encoding="ascii")
    assert list(lt.parse_magnet_uri(magnet).peers) == [("127.0.0.1", port)]
    print(magnet, flush=True)
    for i in range(ti.num_files()):
        print(i, ti.layout().file_path(i), ti.layout().file_size(i), flush=True)
    return ti


def loopback(port=0):
    sess = lt.session({
        "listen_interfaces": f"127.0.0.1:{port}",
        "outgoing_interfaces": "127.0.0.1", "max_retry_port_bind": 0,
        "listen_system_port_fallback": False, "enable_dht": False,
        "dht_bootstrap_nodes": "", "enable_lsd": False, "broadcast_lsd": False,
        "enable_upnp": False, "enable_natpmp": False,
        "enable_incoming_utp": False, "enable_outgoing_utp": False,
        "seeding_outgoing_connections": False, "allow_multiple_connections_per_ip": True,
    })
    ip = lt.ip_filter()
    ip.add_rule("0.0.0.0", "255.255.255.255", 1)
    ip.add_rule("::", "ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff", 1)
    ip.add_rule("127.0.0.1", "127.0.0.1", 0)
    sess.set_ip_filter(ip)
    return sess


def add(sess, params, path):
    params.save_path = str(path)
    flags = lt.torrent_flags
    params.flags |= flags.disable_dht | flags.disable_lsd | flags.disable_pex | flags.apply_ip_filter
    params.flags &= ~(flags.auto_managed | flags.paused)
    return sess.add_torrent(params)


def start(port=PORT, speed=0):
    ti = generate(port)
    sess = loopback(port)
    p = lt.add_torrent_params()
    p.ti = ti
    p.upload_limit = speed * 1024 if speed else -1
    handle = add(sess, p, MEDIA.parent)
    for _ in range(100):
        status = handle.status()
        if status.is_seeding and sess.listen_port() == port:
            print(f"Ready on 127.0.0.1:{port}", flush=True)
            return sess, handle
        time.sleep(.05)
    raise RuntimeError(f"Failed to seed on port {port}: {handle.status().errc.message()}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=PORT)
    parser.add_argument("--seconds", type=int, default=300)
    parser.add_argument("--kib", type=int, default=0, help="Upload limit in KiB/s")
    parser.add_argument("--generate-only", action="store_true")
    args = parser.parse_args()
    if args.generate_only:
        generate(args.port)
    else:
        session, torrent = start(args.port, args.kib)
        try:
            time.sleep(args.seconds)
        except KeyboardInterrupt:
            pass
