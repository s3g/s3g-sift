"""Run the isolated test APK and exercise the paired browser API over the THOR's WLAN."""
import argparse
import http.client
import io
import os
import secrets
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

pkg = "com.s3g.sift.navigationtest"
adb = ["adb"] + (["-s", os.environ["ANDROID_SERIAL"]] if "ANDROID_SERIAL" in os.environ else [])
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--on-thor", action="store_true", help="Run the TCP client on the THOR for isolated WLANs.")
    args = parser.parse_args()
    test = subprocess.Popen(adb + ["shell", "am", "instrument", "-w", "-e", "wifi", "true",
                                   pkg + "/com.s3g.sift.NavigationCheck"], stdout=subprocess.PIPE, text=True)
    try:
        for _ in range(100):
            probe = subprocess.run(adb + ["exec-out", "run-as", pkg, "cat", "files/wifi-session"],
                                   capture_output=True)
            parts = probe.stdout.decode().splitlines()
            if len(parts) == 2 and parts[0].startswith("http://"):
                break
            if test.poll() is not None:
                raise RuntimeError(test.stdout.read())
            time.sleep(.3)
        else:
            raise RuntimeError("THOR did not start the isolated Wi-Fi session")
        url, code = parts
        origin = url.rstrip("/")
        def request(path, method="GET", extra=None, payload=None):
            headers = {"Origin": origin, **(extra or {})}
            if args.on_thor:
                endpoint = urllib.parse.urlsplit(origin)
                headers.update({"Host":endpoint.netloc, "Connection":"close"})
                if payload is not None or method == "POST": headers["Content-Length"] = str(len(payload or b""))
                head = [method + " " + path + " HTTP/1.1"] + [k + ": " + v for k,v in headers.items()]
                raw = ("\r\n".join(head) + "\r\n\r\n").encode("ascii") + (payload or b"")
                reply = subprocess.run(adb + ["shell","-T","toybox","nc","-q","3","-w","3",endpoint.hostname,
                                               str(endpoint.port)],input=raw,capture_output=True,timeout=12)
                class SocketBytes:
                    def makefile(self, _mode):
                        return io.BytesIO(reply.stdout)
                response = http.client.HTTPResponse(SocketBytes())
                response.begin()
                if response.status >= 400:
                    raise urllib.error.HTTPError(origin + path,response.status,response.reason,response.headers,None)
                return response.read()
            req = urllib.request.Request(origin + path, method=method, headers=headers, data=payload)
            with opener.open(req, timeout=8) as response:
                return response.read()
        assert b"s3g SIFT" in request("/")
        try:
            request("/files")
        except urllib.error.HTTPError as err:
            assert err.code == 401
        else:
            raise AssertionError("Unpaired library listing")
        token = request("/pair","POST",{"X-SIFT-Code":code}).decode()
        auth = {"X-SIFT-Token":token}
        def put(name, payload, upload_id=None):
            return request("/upload","POST",{**auth, "X-SIFT-Name":urllib.parse.quote(name),
                           "X-SIFT-Upload":upload_id or uuid.uuid4().hex},payload).decode()
        data = secrets.token_bytes(131072)
        name = "Field take é.wav"
        upload_id = uuid.uuid4().hex
        first = put(name,data,upload_id)
        assert first == put(name,data,upload_id)
        second = put(name,data[::-1])
        assert first != second
        rows = request("/files",extra=auth).decode().splitlines()[1:]
        ids = {urllib.parse.unquote(row.split("\t")[0]): row.split("\t")[0] for row in rows}
        for path, expected in [(first,data),(second,data[::-1])]:
            ticket = request("/download","POST",{**auth,"X-SIFT-File":ids[path]}).decode()
            assert request(ticket) == expected
        put("transfer-complete.txt",b"ok")
        output = test.communicate(timeout=18)[0]
        assert "PASS paired Wi-Fi" in output, output
        print("PASS " + ("on-device WLAN listener" if args.on_thor else "Mac ↔ THOR over Wi-Fi")
              + ", paired upload/download, retry, duplicate naming, byte identity and stop")
    finally:
        if test.poll() is None:
            test.terminate()
            test.wait(timeout=8)

if __name__ == "__main__":
    main()
