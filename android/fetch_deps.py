"""Fetch pinned libtorrent4j packages for a source checkout. Python 3.9+."""
import hashlib
from pathlib import Path
import urllib.request

ROOT = Path(__file__).resolve().parent
VERSION = "2.1.0-39"
MAVEN = "https://repo.maven.apache.org/maven2/org/libtorrent4j"


def main():
    hashes = {}
    for line in (ROOT / "DEPENDENCIES.sha256").read_text("ascii").splitlines():
        digest, name = line.split()
        hashes[name] = digest
    (ROOT / "lib").mkdir(exist_ok=True)
    for suffix in ("", "-android-arm", "-android-arm64", "-android-x86_64"):
        artifact = "libtorrent4j" + suffix
        jar = f"{artifact}-{VERSION}.jar"
        local = "lib/" + (jar if suffix else "libtorrent4j.jar")
        expected = hashes[local]
        target = ROOT / local
        if target.is_file() and hashlib.sha256(target.read_bytes()).hexdigest() == expected:
            print("Verified", local)
            continue
        print("Fetching", jar, flush=True)
        with urllib.request.urlopen(f"{MAVEN}/{artifact}/{VERSION}/{jar}", timeout=120) as response:
            data = response.read(16 * 1024 * 1024)
        if hashlib.sha256(data).hexdigest() != expected:
            raise SystemExit(f"SHA-256 mismatch for {jar}")
        temp = target.with_suffix(".jar.part")
        temp.write_bytes(data)
        temp.replace(target)
        print("Verified", local)


if __name__ == "__main__":
    main()
