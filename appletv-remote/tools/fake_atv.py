"""Simulated Apple TV Companion endpoint for testing the app's protocol code.

Uses pyatv's server-side pairing implementation (PIN 1111).
Usage: python fake_atv.py [port]
"""
import asyncio, sys
from pyatv.protocols.companion.server_auth import CompanionServerAuth
from pyatv.protocols.companion.connection import FrameType
from pyatv.support import chacha20, opack

AUTH = {FrameType.PS_Start, FrameType.PS_Next, FrameType.PV_Start, FrameType.PV_Next}


class Server(asyncio.Protocol, CompanionServerAuth):
    def __init__(self):
        CompanionServerAuth.__init__(self, "Fake ATV")
        self.buf = b""
        self.chacha = None

    def connection_made(self, t):
        self.t = t
        print("client connected", flush=True)

    def send_to_client(self, ft, data):
        payload = opack.pack(data)
        n = len(payload) + (16 if self.chacha else 0)
        header = bytes([ft.value]) + n.to_bytes(3, "big")
        if self.chacha:
            payload = self.chacha.encrypt(payload, aad=header)
        self.t.write(header + payload)

    def enable_encryption(self, o, i):
        self.chacha = chacha20.Chacha20Cipher(o, i, nonce_length=12)

    @staticmethod
    def has_paired():
        print("PAIRED", flush=True)

    def data_received(self, d):
        self.buf += d
        while len(self.buf) >= 4:
            n = int.from_bytes(self.buf[1:4], "big")
            if len(self.buf) < 4 + n:
                return
            header, payload, self.buf = self.buf[:4], self.buf[4:4 + n], self.buf[4 + n:]
            ft = FrameType(header[0])
            if self.chacha and payload:
                payload = self.chacha.decrypt(payload, aad=header)
            msg, _ = opack.unpack(payload)
            if ft in AUTH:
                if ft == FrameType.PS_Start:
                    print("PIN on screen: 1111", flush=True)
                self.handle_auth_frame(ft, msg)
            else:
                print("E_OPACK", msg, flush=True)
                content = {"_sid": 1234} if msg.get("_i") == "_sessionStart" else {}
                self.send_to_client(FrameType.E_OPACK, {"_x": msg["_x"], "_t": 3, "_c": content})


async def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 49153
    srv = await asyncio.get_running_loop().create_server(Server, "127.0.0.1", port)
    print("listening", port, flush=True)
    await srv.serve_forever()

asyncio.run(main())
