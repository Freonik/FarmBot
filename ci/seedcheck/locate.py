#!/usr/bin/env python3
"""Ground truth for the End City finder: asks a vanilla server (test seed) for the nearest end city from
a grid of End positions via RCON and writes every distinct answer (block x z) to the output file."""
import re
import socket
import struct
import sys
import time


def rcon(host, port, pw):
    s = socket.create_connection((host, port), timeout=120)
    rid = [0]

    def recv(n):
        b = b''
        while len(b) < n:
            c = s.recv(n - len(b))
            if not c:
                raise EOFError
            b += c
        return b

    def send(kind, body):
        rid[0] += 1
        data = struct.pack('<ii', rid[0], kind) + body.encode() + b'\x00\x00'
        s.sendall(struct.pack('<i', len(data)) + data)
        n = struct.unpack('<i', recv(4))[0]
        return recv(n)[8:-2].decode(errors='replace')

    send(3, pw)
    return send


def main():
    out, rng, step = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
    send = rcon('127.0.0.1', 25575, 'seedcheck')
    rx = re.compile(r'at \[(-?\d+), [^,]+, (-?\d+)\]')
    found = set()
    t0 = time.time()
    with open(out, 'w') as f:
        for x in range(-rng, rng + 1, step):
            for z in range(-rng, rng + 1, step):
                r = send(2, f'execute in minecraft:the_end positioned {x} 64 {z} run locate structure minecraft:end_city')
                m = rx.search(r)
                if m:
                    p = (int(m.group(1)), int(m.group(2)))
                    if p not in found:
                        found.add(p)
                        f.write(f'{p[0]} {p[1]}\n')
                        f.flush()
                else:
                    print('no match', x, z, r[:200], flush=True)
    print(f'{len(found)} cities in {time.time() - t0:.0f}s', flush=True)


main()
