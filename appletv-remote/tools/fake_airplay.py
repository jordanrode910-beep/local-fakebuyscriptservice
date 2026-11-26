"""Simulated Apple TV AirPlay 2 receiver for testing the app's casting code.

Supports transient pairing (no PIN), HAP PIN pairing (PIN 1111) + pair-verify,
encrypted RTSP control channel, event channel, timing and POST /play.
When a URL is played it is fetched with ffprobe to prove the stream is valid.

Usage: python fake_airplay.py [port] [--require-pin]
"""
import asyncio
import plistlib
import socket
import struct
import subprocess
import sys

from pyatv.auth.hap_session import HAPSession
from pyatv.auth.hap_srp import hkdf_expand
from pyatv.protocols.airplay.server_auth import BaseAirPlayServerAuth
from pyatv.support import http

REQUIRE_PIN = "--require-pin" in sys.argv


def log(*a):
    print(*a, flush=True)


class Receiver(asyncio.Protocol, BaseAirPlayServerAuth):
    def __init__(self):
        BaseAirPlayServerAuth.__init__(self, "Fake ATV", pin=1111)
        self.buf = b""
        self.hap = HAPSession()
        self.pending_keys = None
        self.event_transport = None

    # pyatv calls this inside the handler; apply it after the response is sent
    def enable_encryption(self, output_key, input_key):
        self.pending_keys = (output_key, input_key)

    def connection_made(self, t):
        self.t = t
        log("client connected")

    def data_received(self, data):
        self.buf += self.hap.decrypt(data)
        while True:
            req, rest = http.parse_request(self.buf)
            if req is None:
                return
            self.buf = rest
            self.handle(req)

    def reply(self, req, code=200, body=b"", headers=None, ctype=None):
        h = {"CSeq": req.headers.get("CSeq", "0"), "Server": "AirTunes/740.10"}
        if ctype:
            h["Content-Type"] = ctype
        h.update(headers or {})
        resp = http.HttpResponse(req.protocol, req.version, code, "OK" if code < 300 else "ERR", h, body)
        self.t.write(self.hap.encrypt(http.format_response(resp)))

    def handle(self, req):
        log(">>", req.method, req.path, req.protocol, "HKP=" + str(req.headers.get("X-Apple-HKP")))
        if req.path in ("/pair-pin-start", "/pair-setup", "/pair-verify"):
            if REQUIRE_PIN and req.path == "/pair-setup" and req.headers.get("X-Apple-HKP") == "4":
                return self.reply(req, 470)
            resp = self.handle_request(req)
            self.t.write(self.hap.encrypt(http.format_response(resp)))
            if self.pending_keys:
                self.hap.enable(*self.pending_keys)
                self.pending_keys = None
                log("ENCRYPTION ON")
            return
        if req.method == "SETUP":
            body = plistlib.loads(req.body)
            log("SETUP from", body.get("name"), "timingPort", body.get("timingPort"))
            asyncio.ensure_future(self.check_timing(body["timingPort"]))
            asyncio.ensure_future(self.start_events())
            return self.reply(req, body=plistlib.dumps({"eventPort": 7101, "timingPort": 0}, fmt=plistlib.FMT_BINARY),
                              ctype="application/x-apple-binary-plist")
        if req.method == "RECORD" or req.path == "/feedback":
            return self.reply(req)
        if req.path == "/play":
            body = plistlib.loads(req.body)
            url = body["Content-Location"]
            log("PLAY", url, "start", body.get("Start-Position-Seconds"))
            asyncio.ensure_future(self.probe(url))
            return self.reply(req)
        if req.path == "/playback-info":
            return self.reply(req, body=plistlib.dumps({"duration": 12.0, "position": 3.5, "rate": 1.0}, fmt=plistlib.FMT_BINARY),
                              ctype="text/x-apple-plist+xml")
        if req.path.startswith("/rate") or req.path.startswith("/scrub"):
            log("CONTROL", req.path)
            return self.reply(req)
        self.reply(req, 404)

    async def check_timing(self, port):
        await asyncio.sleep(0.2)
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.settimeout(2)
        pkt = struct.pack(">BBHI", 0x80, 0xD2, 7, 0) + b"\0" * 16 + struct.pack(">Q", 0x1122334455667788)
        s.sendto(pkt, (self.t.get_extra_info("peername")[0], port))
        try:
            d, _ = s.recvfrom(64)
            ok = len(d) == 32 and d[1] == 0xD3 and d[8:16] == struct.pack(">Q", 0x1122334455667788)
            log("TIMING", "OK" if ok else "BAD", d.hex())
        except Exception as e:
            log("TIMING FAIL", e)

    async def start_events(self):
        shared = self.shared_key
        out_key = hkdf_expand("Events-Salt", "Events-Write-Encryption-Key", shared)
        in_key = hkdf_expand("Events-Salt", "Events-Read-Encryption-Key", shared)

        async def on_conn(reader, writer):
            sess = HAPSession()
            sess.enable(out_key, in_key)
            writer.write(sess.encrypt(b"POST /command RTSP/1.0\r\nCSeq: 42\r\nContent-Length: 0\r\n\r\n"))
            await writer.drain()
            data = sess.decrypt(await reader.read(4096))
            log("EVENT", "OK" if b"200 OK" in data and b"CSeq: 42" in data else "BAD", data[:40])

        await asyncio.start_server(on_conn, "127.0.0.1", 7101)

    async def probe(self, url):
        await asyncio.sleep(0.5)
        r = await asyncio.to_thread(subprocess.run, [
            "ffprobe", "-v", "error", "-show_entries", "stream=codec_name,width,height:format=duration",
            "-of", "compact", url], capture_output=True, text=True, timeout=60)
        log("PROBE rc=%d" % r.returncode, r.stdout.strip().replace("\n", " | "), r.stderr.strip()[:300])


class Wrapper(Receiver):
    pass


# pyatv's transient M3 stores shared_key; HAP verify stores shared_key in _m1_verify.
async def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 and sys.argv[1].isdigit() else 7000
    srv = await asyncio.get_running_loop().create_server(Wrapper, "127.0.0.1", port)
    log("airplay listening", port, "require_pin" if REQUIRE_PIN else "")
    await srv.serve_forever()

asyncio.run(main())
