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
    ships = int(sys.argv[4]) if len(sys.argv) > 4 else 0
    if ships:
        # ship check: generate the city's chunks and look for the item frame (only the ship has one)
        near = sorted(found, key=lambda p: p[0] * p[0] + p[1] * p[1])
        with open(out.replace('.txt', '-ships.txt'), 'w') as f:
            for (x, z) in near[:ships]:
                send(2, f'execute in minecraft:the_end run forceload add {x - 112} {z - 112} {x + 112} {z + 112}')
                n = -1
                for _ in range(60):
                    time.sleep(2)
                    r = send(2, f'execute in minecraft:the_end if entity @e[type=minecraft:item_frame,x={x - 128},y=0,z={z - 128},dx=256,dy=256,dz=256]')
                    m = re.search(r'count: (\d+)', r)
                    n = int(m.group(1)) if m else 0
                    r2 = send(2, f'execute in minecraft:the_end if block {x} 0 {z} minecraft:air')
                    if n > 0 or 'passed' in r2 or 'failed' in r2:
                        if n > 0:
                            break
                        # chunks loaded: wait a little longer for entities, then decide
                        time.sleep(6)
                        r = send(2, f'execute in minecraft:the_end if entity @e[type=minecraft:item_frame,x={x - 128},y=0,z={z - 128},dx=256,dy=256,dz=256]')
                        m = re.search(r'count: (\d+)', r)
                        n = int(m.group(1)) if m else 0
                        break
                f.write(f'{x} {z} {1 if n > 0 else 0}\n')
                f.flush()
                print('ship', x, z, n, flush=True)
                send(2, f'execute in minecraft:the_end run forceload remove {x - 112} {z - 112} {x + 112} {z + 112}')


main()
