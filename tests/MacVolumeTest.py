"""Exercise a mounted SIFT volume using only a unique disposable project."""
import http.client
import io
from pathlib import Path
import re
import subprocess
import tempfile
import sys
from urllib.parse import quote
import uuid
import wave

mount = Path.home() / "Volumes" / "s3g SIFT"
mounts = subprocess.check_output(["/sbin/mount"], text=True)
match = re.search(r"^http://127\.0\.0\.1:(\d+)/ on " + re.escape(str(mount)) + r" \(webdav", mounts, re.M)
if not match:
    raise SystemExit("Mount s3g SIFT before running this test.")
port = int(match[1])


def request(method, path, data=None, headers=None):
    client = http.client.HTTPConnection("127.0.0.1", port, timeout=20)
    try:
        client.request(method, quote(path), body=data, headers=headers or {})
        result = client.getresponse()
        assert result.getheader("X-SIFT-Share") == "1", "Expected SIFT's USB share"
        return result.status, result.headers, result.read()
    finally:
        client.close()


assert request("OPTIONS", "/")[0] == 200
project = Path(tempfile.mkdtemp(prefix="USB check ", dir=mount / "Projects"))
prefix = "/" + project.relative_to(mount).as_posix()
try:
    # Create the tree from the Android side of the mount protocol. Finder must
    # discover it by enumerating each level, with no locally created vnode hints.
    cold = "Field + étude #1"
    assert request("MKCOL", prefix + "/" + cold)[0] == 201
    assert request("MKCOL", prefix + "/" + cold + "/Events")[0] == 201
    assert request("PUT", prefix + "/" + cold + "/Events/call-001.wav", b"nested check")[0] == 201
    outer = next(p for p in project.iterdir() if p.name == cold)
    events = next(p for p in outer.iterdir() if p.name == "Events")
    assert [(p.name, p.read_bytes()) for p in events.iterdir() if not p.name.startswith(".")] == [
        ("call-001.wav", b"nested check")]
    pcm = io.BytesIO()
    with wave.open(pcm, "wb") as wav:
        wav.setparams((2, 2, 48000, 0, "NONE", ""))
        wav.writeframes(bytes(range(256)) * 16384)
    data = pcm.getvalue()
    file = project / "field + é #1.wav"
    file.write_bytes(data)
    path = prefix + "/" + file.name
    assert request("GET", path)[2] == data
    assert request("GET", path, headers={"Range": "bytes=44-107"})[2] == data[44:108]

    # Exercise Finder's own multi-item copy path on request (macOS Automation permission).
    if "--finder-copy" in sys.argv:
        with tempfile.TemporaryDirectory() as source:
            names = ["Crowd A.wav", "Crowd B.wav", "Ping Pong.wav"]
            sources = [Path(source) / name for name in names]
            for original in sources:
                original.write_bytes(data)
            script = """on run argv
                set inputs to {}
                repeat with i from 2 to count argv
                    set end of inputs to (POSIX file (item i of argv) as alias)
                end repeat
                set destination to (POSIX file (item 1 of argv) as alias)
                tell application "Finder" to duplicate inputs to destination
            end run"""
            subprocess.run(["osascript", "-e", script, str(project), *map(str, sources)],
                           timeout=90, check=True, stdout=subprocess.DEVNULL)
            for name in names:
                assert request("GET", prefix + "/" + name)[2] == data
            print("PASS Finder multi-file WAV copy")

    sub = project / "nested"
    sub.mkdir()
    moved = sub / "renamed.wav"
    file.rename(moved)
    path = prefix + "/nested/renamed.wav"
    assert request("GET", path)[2] == data
    twin = prefix + "/second.wav"
    assert request("COPY", path, headers={"Destination": quote(twin)})[0] == 201
    assert request("GET", twin)[2] == data
    assert request("PUT", twin, b"first revision")[0] == 204

    # Finder can wait for a directory lookup on a second connection before sending
    # the rest of a chunked PUT. An outstanding upload must not block that lookup.
    partial = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    try:
        partial.putrequest("PUT", quote(twin))
        partial.putheader("Transfer-Encoding", "chunked")
        partial.endheaders()
        partial.send(b"2\r\nab\r\n")
        assert request("PROPFIND", prefix, headers={"Depth": "1"})[0] == 207
        assert request("GET", twin)[2] == b"first revision"
        partial.send(b"0\r\n\r\n")
        assert partial.getresponse().status == 204
    finally:
        partial.close()
    assert request("GET", twin)[2] == b"ab"
    assert request("PUT", twin, b"first revision")[0] == 204

    # Dropping the connection halfway through an ordinary file update must keep
    # the last complete version. Read it independently of the Mac's file cache.
    interrupted = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    interrupted.request("PUT", quote(twin), b"ab", headers={"Content-Length": "1000"})
    interrupted.close()
    assert request("GET", twin)[2] == b"first revision"

    lock = b'<D:lockinfo xmlns:D="DAV:"><D:lockscope><D:exclusive/></D:lockscope><D:locktype><D:write/></D:locktype></D:lockinfo>'
    status, headers, _ = request("LOCK", twin, lock, {"Depth": "0"})
    assert status == 200
    token = headers["Lock-Token"]
    try:
        assert request("PUT", twin, b"locked")[0] == 423
        assert request("PUT", twin, data, {"If": "(" + token + ")"})[0] == 204
    finally:
        assert request("UNLOCK", twin, headers={"Lock-Token": token})[0] == 204
    assert request("GET", twin)[2] == data
    print("PASS Finder read/write, nested move, copy, byte ranges, interrupted replacement and file locks")
finally:
    assert request("DELETE", prefix)[0] == 204
