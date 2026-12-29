#!/usr/bin/env python3
"""FarmBot in-game end-to-end test orchestrator.

Starts a vanilla dedicated server and a HeadlessMc-launched Fabric client, waits
for the client to join, then runs the data-driven scenarios from scenarios.json
and writes summary.txt / results.json / steps.log into the output directory.

Sub-commands:
  run         run the whole E2E session (default)
  inspect     print fabric.mod.json facts of a jar as JSON
  pick-jar    choose the runtime mod jar from a gradle build tree

Standard library only (runs with `python3 -I`).
"""
from __future__ import annotations

import argparse
import datetime as _dt
import faulthandler
import glob
import json
import os
import re
import shutil
import signal
import socket
import struct
import subprocess
import sys
import threading
import time
import zipfile
from pathlib import Path

# --------------------------------------------------------------------------------------
# constants

# Lines that make the smoke test fail. Mixin problems first (the most valuable check).
MIXIN_PATTERNS = [
    r"FAILED during APPLY",
    r"was not applied",
    r"MixinApplyError",
    r"InvalidMixinException",
    r"InvalidInjectionException",
    r"InvalidAccessorException",
    r"Critical injection failure",
    r"MixinTransformerError",
    r"MixinTargetAlreadyLoadedException",
    r"Mixin (?:apply|prepare) (?:for|of) mod \S+ failed",
    r"Mixin apply failed",
    r"@Mixin target \S+ was not found",
    r"Error loading class: \S+ \(java\.lang\.ClassNotFoundException",
    # optional ("required": false) mixin configs and injectors fail with warnings only - match those too
    r"failed injection check",
    r"Injection validation failed",
    r"Mixin \S+ (?:could not be applied|failed to apply)",
    r"(?:WARN|ERROR)\]: .*farmbot\.mixins\.json",
]
CRASH_PATTERNS = [
    r"---- Minecraft Crash Report ----",
    r"Exception in thread \"(?:Render thread|main|Server thread)\"",
    r"Incompatible mods? found",
    r"net\.fabricmc\.loader\.impl\.FormattedException",
    r"Mod resolution failed",
    r"Could not execute entrypoint stage",
    r"java\.lang\.(?:NoSuchMethodError|NoSuchFieldError|NoClassDefFoundError|AbstractMethodError|"
    r"IncompatibleClassChangeError|VerifyError|ClassFormatError|LinkageError)",
    r"A fatal error has been detected by the Java Runtime Environment",
    r"Reported exception thrown!",
    r"Unreported exception thrown!",
]
# dependency ids that are provided by the platform and never staged by the harness
PLATFORM_DEPS = {"minecraft", "java", "fabricloader", "fabric", "fabric-api", "fabric-api-base", "mixinextras"}

PASS, FAIL, SKIPPED = "PASS", "FAIL", "SKIPPED"

# Client graphics set-ups, tried in this order by --render auto (see ci/E2E.md "Headless client notes").
#   xvfb-egl : Xvfb + Mesa, SDL forced to EGL on X11 (llvmpipe OpenGL / lavapipe Vulkan)
#   offscreen: SDL's offscreen video driver (EGL pbuffers, no window system); Xvfb only runs so that
#              HeadlessMc does not force its LWJGL no-render patch onto the offline account
#   xvfb     : Xvfb + Mesa through GLX (SDL default)
#   headless : HeadlessMc's LWJGL no-render patch (--headless)
RENDER_MODES = ["xvfb-egl", "offscreen", "xvfb", "headless"]
# client log lines that mean a launch attempt can never join, so the next render mode is tried at once
LAUNCH_FATAL = [
    r"No supported graphics backend was found",
    r"Failed to create window",
    r"---- Minecraft Crash Report ----",
    r"Incompatible mods? found",
    r"Mod resolution failed",
]


def now() -> float:
    return time.monotonic()


def ts() -> str:
    return _dt.datetime.now(_dt.timezone.utc).strftime("%H:%M:%S")


def log(msg: str) -> None:
    print(f"[e2e {ts()}] {msg}", flush=True)


# --------------------------------------------------------------------------------------
# jar inspection


def read_fabric_mod_json(jar: Path) -> dict | None:
    try:
        with zipfile.ZipFile(jar) as z:
            try:
                raw = z.read("fabric.mod.json")
            except KeyError:
                return None
    except (zipfile.BadZipFile, OSError):
        return None
    try:
        # fabric.mod.json may legally contain raw newlines inside strings
        return json.loads(raw.decode("utf-8-sig"), strict=False)
    except ValueError:
        return None


def jar_facts(jar: Path) -> dict:
    fmj = read_fabric_mod_json(jar)
    if fmj is None:
        return {"jar": str(jar), "valid": False}
    deps = fmj.get("depends") or {}
    mc = deps.get("minecraft")
    if isinstance(mc, list):
        mc = " || ".join(str(x) for x in mc)
    provides = fmj.get("provides") or []
    return {
        "jar": str(jar),
        "valid": True,
        "id": fmj.get("id"),
        "version": fmj.get("version"),
        "minecraft": mc,
        "depends": sorted(deps.keys()) if isinstance(deps, dict) else [],
        "provides": provides if isinstance(provides, list) else [],
        "environment": fmj.get("environment", "*"),
    }


def jar_string_constants(jar: Path) -> set[str]:
    """All CONSTANT_Utf8 strings of the class files in a jar (cheap feature detection)."""
    out: set[str] = set()
    try:
        with zipfile.ZipFile(jar) as z:
            for n in z.namelist():
                if not n.endswith(".class"):
                    continue
                data = z.read(n)
                if data[:4] != b"\xca\xfe\xba\xbe":
                    continue
                count = struct.unpack(">H", data[8:10])[0]
                i, idx = 10, 1
                while idx < count and i < len(data):
                    tag = data[i]
                    if tag == 1:
                        ln = struct.unpack(">H", data[i + 1:i + 3])[0]
                        out.add(data[i + 3:i + 3 + ln].decode("utf-8", "replace"))
                        i += 3 + ln
                    elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
                        i += 5
                    elif tag in (5, 6):
                        i += 9
                        idx += 1
                    elif tag in (7, 8, 16, 19, 20):
                        i += 3
                    elif tag == 15:
                        i += 4
                    else:
                        break
                    idx += 1
    except (zipfile.BadZipFile, OSError, struct.error):
        pass
    return out


def baritone_api_usable(jar: Path) -> bool:
    try:
        with zipfile.ZipFile(jar) as z:
            data = z.read("baritone/api/BaritoneAPI.class")
    except (KeyError, zipfile.BadZipFile, OSError):
        return False
    return b"getProvider" in data


def mc_compatible(spec: str | None, mc: str) -> bool:
    """Loose check whether a fabric.mod.json minecraft dependency mentions the target version."""
    if spec is None:
        return True
    spec = str(spec).strip()
    if spec in ("", "*"):
        return True
    major = ".".join(mc.split(".")[:2])
    return mc in spec or major in spec


def pick_jar(root: Path, prefer: str | None) -> Path | None:
    cands = []
    for p in root.rglob("build/libs/*.jar"):
        n = p.name.lower()
        if any(s in n for s in ("-sources", "-javadoc", "-dev", "-shadow", "-api.jar")):
            continue
        f = jar_facts(p)
        if not f["valid"]:
            continue
        cands.append((p, f))
    if not cands:
        return None

    def score(item):
        p, f = item
        s = 0
        if prefer and prefer in str(f.get("id", "")).lower():
            s -= 100
        return (s, len(p.name), str(p))

    cands.sort(key=score)
    return cands[0][0]


# --------------------------------------------------------------------------------------
# RCON


class RconError(Exception):
    pass


class Rcon:
    AUTH, EXEC, RESPONSE, AUTH_RESPONSE = 3, 2, 0, 2

    def __init__(self, host: str, port: int, password: str):
        self.host, self.port, self.password = host, port, password
        self.sock: socket.socket | None = None
        self.req = 0
        self.lock = threading.Lock()

    def _send(self, rid: int, ptype: int, body: str) -> None:
        payload = struct.pack("<ii", rid, ptype) + body.encode("utf-8") + b"\x00\x00"
        assert self.sock is not None
        self.sock.sendall(struct.pack("<i", len(payload)) + payload)

    def _recv_exact(self, n: int) -> bytes:
        assert self.sock is not None
        buf = b""
        while len(buf) < n:
            chunk = self.sock.recv(n - len(buf))
            if not chunk:
                raise RconError("connection closed")
            buf += chunk
        return buf

    def _recv(self) -> tuple[int, int, str]:
        (length,) = struct.unpack("<i", self._recv_exact(4))
        if length < 10 or length > 1 << 20:
            raise RconError(f"bad packet length {length}")
        data = self._recv_exact(length)
        rid, ptype = struct.unpack("<ii", data[:8])
        return rid, ptype, data[8:-2].decode("utf-8", "replace")

    def connect(self, timeout: float = 10.0) -> None:
        self.close()
        self.sock = socket.create_connection((self.host, self.port), timeout=timeout)
        self.sock.settimeout(timeout)
        self.req += 1
        self._send(self.req, self.AUTH, self.password)
        while True:
            rid, ptype, _ = self._recv()
            if ptype == self.AUTH_RESPONSE:
                if rid == -1:
                    raise RconError("authentication failed")
                return

    def close(self) -> None:
        if self.sock:
            try:
                self.sock.close()
            except OSError:
                pass
        self.sock = None

    def command(self, cmd: str, timeout: float = 20.0) -> str:
        with self.lock:
            for attempt in (1, 2):
                try:
                    if self.sock is None:
                        self.connect()
                    assert self.sock is not None
                    self.sock.settimeout(timeout)
                    self.req += 1
                    rid = self.req
                    self._send(rid, self.EXEC, cmd)
                    out = []
                    _, _, body = self._recv()
                    out.append(body)
                    # long outputs are split into 4096 byte packets
                    self.sock.settimeout(0.25)
                    try:
                        while True:
                            r2, _, b2 = self._recv()
                            if r2 == rid:
                                out.append(b2)
                    except (socket.timeout, TimeoutError):
                        pass
                    return "".join(out)
                except (OSError, RconError) as e:
                    self.close()
                    if attempt == 2:
                        raise RconError(f"rcon command failed: {cmd!r}: {e}") from e
                    time.sleep(1)
        return ""


# --------------------------------------------------------------------------------------
# process + log capture


class LogCapture:
    """Collects the lines of a process' stdout into memory and a file."""

    def __init__(self, path: Path, echo_prefix: str | None = None):
        self.path = path
        self.lines: list[str] = []
        self.lock = threading.Lock()
        self.echo_prefix = echo_prefix
        self.fh = open(path, "a", encoding="utf-8", errors="replace")
        self.thread: threading.Thread | None = None

    def attach(self, stream) -> None:
        def pump():
            for raw in iter(stream.readline, b""):
                line = raw.decode("utf-8", "replace").rstrip("\r\n")
                with self.lock:
                    self.lines.append(line)
                    self.fh.write(line + "\n")
                    self.fh.flush()
                if self.echo_prefix:
                    print(f"{self.echo_prefix}{line}", flush=True)
            stream.close()

        self.thread = threading.Thread(target=pump, daemon=True)
        self.thread.start()

    def size(self) -> int:
        with self.lock:
            return len(self.lines)

    def snapshot(self, start: int = 0) -> list[str]:
        with self.lock:
            return self.lines[start:]

    def find(self, pattern: str | re.Pattern, start: int = 0) -> tuple[int, re.Match] | None:
        rx = re.compile(pattern) if isinstance(pattern, str) else pattern
        with self.lock:
            for i in range(start, len(self.lines)):
                m = rx.search(self.lines[i])
                if m:
                    return i, m
        return None

    def find_all(self, pattern: str, start: int = 0) -> list[str]:
        rx = re.compile(pattern)
        with self.lock:
            return [line for line in self.lines[start:] if rx.search(line)]

    def text(self, start: int = 0) -> str:
        with self.lock:
            return "\n".join(self.lines[start:])

    def close(self) -> None:
        if self.thread:
            self.thread.join(timeout=5)
        try:
            self.fh.close()
        except OSError:
            pass


class Proc:
    def __init__(self, name: str, cmd: list[str], cwd: Path, logfile: Path, env: dict | None = None,
                 echo: bool = False):
        self.name = name
        self.cmd = cmd
        log(f"starting {name}: {' '.join(cmd)}")
        self.capture = LogCapture(logfile, echo_prefix=f"[{name}] " if echo else None)
        self.p = subprocess.Popen(
            cmd, cwd=str(cwd), stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            env=env, start_new_session=True,
        )
        self.capture.attach(self.p.stdout)

    def alive(self) -> bool:
        return self.p.poll() is None

    def write(self, line: str) -> bool:
        if not self.alive() or self.p.stdin is None:
            return False
        try:
            self.p.stdin.write((line + "\n").encode("utf-8"))
            self.p.stdin.flush()
            return True
        except OSError:
            return False

    def kill(self, grace: float = 10.0) -> None:
        if self.p.poll() is None:
            for sig, wait in ((signal.SIGTERM, grace), (signal.SIGKILL, 10)):
                try:
                    os.killpg(self.p.pid, sig)
                except (ProcessLookupError, PermissionError):
                    break
                try:
                    self.p.wait(timeout=wait)
                    break
                except subprocess.TimeoutExpired:
                    continue
        else:
            # the process is gone but children of its session (the game started by HeadlessMc) may live on
            try:
                os.killpg(self.p.pid, signal.SIGKILL)
            except (ProcessLookupError, PermissionError):
                pass
        self.capture.close()


# --------------------------------------------------------------------------------------
# substitution


VAR_RX = re.compile(r"\$\{([A-Z_]+)([+-]\d+(?:\.\d+)?)?\}")


def subst(text: str, env: dict) -> str:
    def rep(m):
        key, off = m.group(1), m.group(2)
        if key not in env:
            raise KeyError(f"unknown variable ${{{key}}} in {text!r}")
        val = env[key]
        if off:
            if "." in off:
                return f"{float(val) + float(off):g}"
            return str(int(val) + int(off))
        return str(val)

    return VAR_RX.sub(rep, text)


# --------------------------------------------------------------------------------------
# the session


class StepFailure(Exception):
    pass


class Session:
    def __init__(self, args):
        self.args = args
        self.out = Path(args.out).resolve()
        self.work = Path(args.work).resolve()
        self.server_dir = self.work / "server"
        self.game_dir = Path(args.game_dir).resolve()
        self.server: Proc | None = None
        self.client: Proc | None = None
        self.xvfb: Proc | None = None
        self.rcon: Rcon | None = None
        self.results: list[dict] = []
        self.pre: list[dict] = []
        self.mods: list[dict] = []
        self.capabilities: set[str] = set()
        self.unavailable: dict[str, str] = {}
        self.bot = args.username
        self.joined_name: str | None = None
        self.join_line = -1
        self.render_used: str | None = None
        self.attempts: list[str] = []
        self.steps_log = open(self.out / "steps.log", "a", encoding="utf-8")
        self.cfg = json.loads(Path(args.scenarios).read_text(encoding="utf-8"))
        self.defaults = self.cfg.get("defaults", {})
        self.crash_dirs_before: set[str] = set()
        self.farmbot_strings: set[str] = set()
        self.farmbot_classes: list[str] = []
        self.marks: dict[str, tuple[int, int]] = {}
        self.scenario_server_start = 0
        self.owner: Proc | None = None
        self.owner_runs = 0
        self.watchdog_fired: str | None = None
        self.tick_timer = False
        self.snapshots: dict[str, tuple] = {}
        self.step_notes: list[str] = []

    # ---------------------------------------------------------------- helpers
    def slog(self, msg: str) -> None:
        self.steps_log.write(f"[{ts()}] {msg}\n")
        self.steps_log.flush()
        log(msg)

    def client_log(self) -> LogCapture:
        assert self.client is not None
        return self.client.capture

    def server_log(self) -> LogCapture:
        assert self.server is not None
        return self.server.capture

    def rcon_cmd(self, cmd: str) -> str:
        assert self.rcon is not None
        out = self.rcon.command(cmd)
        self.slog(f"  rcon> {cmd}\n           < {out.strip()[:2000]}")
        return out

    # ---------------------------------------------------------------- mods
    def stage_mods(self) -> None:
        cand_dir = Path(self.args.candidates)
        mods_dir = self.game_dir / "mods"
        if mods_dir.exists():
            shutil.rmtree(mods_dir)
        mods_dir.mkdir(parents=True)
        staged: dict[str, dict] = {}
        excluded = {r.strip() for r in self.args.exclude.split(",") if r.strip()}
        for role in ("fabric-api", "baritone", "farmbot"):
            status_file = cand_dir / f"{role}.status"
            jar = cand_dir / f"{role}.jar"
            status, kind, desc = "UNAVAILABLE", "auto", "no status file (not resolved)"
            if role in excluded:
                status_file = cand_dir / "-excluded-"
                desc = "excluded for this run (--exclude)"
            if status_file.exists():
                parts = status_file.read_text(encoding="utf-8").strip().split("|", 2)
                parts += [""] * (3 - len(parts))
                status, kind, desc = parts[0].strip(), parts[1].strip(), parts[2].strip()
            entry = {"role": role, "status": status, "source": kind, "desc": desc}
            if status == "OK":
                facts = jar_facts(jar) if jar.exists() else {"valid": False}
                entry.update(facts)
                if not facts.get("valid"):
                    status = "FATAL"
                    entry["desc"] = f"{desc} -- but {jar.name} is missing or has no readable fabric.mod.json"
                elif not mc_compatible(facts.get("minecraft"), self.args.mc):
                    msg = (f"{desc} -- jar declares minecraft '{facts.get('minecraft')}', "
                           f"not compatible with {self.args.mc}")
                    status = "UNAVAILABLE" if kind == "auto" else "FATAL"
                    entry["desc"] = msg
                elif facts.get("environment") == "server":
                    status = "FATAL"
                    entry["desc"] = f"{desc} -- jar is server-only"
                elif role == "baritone" and not baritone_api_usable(jar):
                    # the 'standalone' Baritone build obfuscates its API (BaritoneAPI.getProvider() -> a()),
                    # so FarmBot fails with NoSuchMethodError; the 'api' build keeps the API names
                    msg = (f"{desc} -- obfuscated Baritone API (standalone build): BaritoneAPI.getProvider() "
                           "missing, FarmBot cannot use it; use the baritone-api-fabric jar")
                    status = "UNAVAILABLE" if kind == "auto" else "FATAL"
                    entry["desc"] = msg
            entry["status"] = status
            if status == "OK":
                staged[role] = entry
            self.mods.append(entry)

        # drop jars whose (non platform) dependencies are not staged, until nothing changes
        changed = True
        while changed:
            changed = False
            ids = set()
            for e in staged.values():
                ids.add(e["id"])
                ids.update(e.get("provides") or [])
            for role, e in list(staged.items()):
                missing = [d for d in e.get("depends", []) if d not in ids and d not in PLATFORM_DEPS
                           and not d.startswith("fabric-")]
                if missing:
                    e["status"] = "UNAVAILABLE"
                    e["desc"] += f" -- not staged: depends on {', '.join(missing)} which is not available"
                    del staged[role]
                    changed = True

        for role, e in staged.items():
            dest = mods_dir / f"{role}-{Path(e['jar']).name}"
            shutil.copy2(e["jar"], dest)
            e["staged_as"] = str(dest)
            self.capabilities.add(role)
            if role == "farmbot":
                self.farmbot_strings = jar_string_constants(Path(e["staged_as"]))
                with zipfile.ZipFile(e["staged_as"]) as z:
                    self.farmbot_classes = [n for n in z.namelist() if n.endswith(".class")]
        for e in self.mods:
            if e["role"] not in self.capabilities:
                self.unavailable[e["role"]] = e["desc"]
            if e["status"] == "FATAL":
                self.pre.append({"id": f"PRE-{e['role']}", "name": f"resolve {e['role']}", "status": FAIL,
                                 "reason": e["desc"], "duration": 0})
        if "fabric-api" not in self.capabilities:
            self.pre.append({"id": "PRE-fabric-api", "name": "fabric api staged", "status": FAIL,
                             "reason": self.unavailable.get("fabric-api", "missing"), "duration": 0})
        with open(self.out / "mods.txt", "w", encoding="utf-8") as fh:
            for e in self.mods:
                fh.write(json.dumps(e, sort_keys=True) + "\n")
        for e in self.mods:
            log(f"mod {e['role']}: {e['status']} ({e.get('id')} {e.get('version')}) {e['desc']}")

    # ---------------------------------------------------------------- game dir
    def prepare_game_dir(self) -> None:
        gd = self.game_dir
        (gd / "config").mkdir(parents=True, exist_ok=True)
        for sub in ("crash-reports", "logs", "screenshots"):
            p = gd / sub
            if p.exists():
                shutil.rmtree(p)
        shutil.copy2(self.args.options, gd / "options.txt")
        cfg_src = Path(self.args.farmbot_config)
        cfg = json.loads(cfg_src.read_text(encoding="utf-8"))
        (gd / "config" / "farmbot.json").write_text(json.dumps(cfg, indent=2) + "\n", encoding="utf-8")

    # ---------------------------------------------------------------- server
    def start_server(self) -> bool:
        sd = self.server_dir
        sd.mkdir(parents=True, exist_ok=True)
        props = Path(self.args.server_properties).read_text(encoding="utf-8")
        props += (f"\nserver-port={self.args.port}\nenable-rcon=true\nrcon.port={self.args.rcon_port}\n"
                  f"rcon.password={self.args.rcon_password}\n")
        (sd / "server.properties").write_text(props, encoding="utf-8")
        (sd / "eula.txt").write_text("eula=true\n", encoding="utf-8")
        # tick-exact timers for drop_wave (ci/e2e/datapack/e2e): copied into the world before the first start
        dp = Path(self.args.datapack)
        if dp.is_dir():
            level = re.search(r"(?m)^level-name=(.*)$", props)
            dest = sd / (level.group(1).strip() if level else "world") / "datapacks" / dp.name
            if dest.exists():
                shutil.rmtree(dest)
            shutil.copytree(dp, dest)
        cmd = self.args.server_cmd or [self.args.java, f"-Xmx{self.args.server_mem}", f"-Xms{self.args.server_mem}",
                                       "-jar", str(Path(self.args.server_jar).resolve()), "nogui"]
        self.server = Proc("server", cmd, sd, self.out / "server-console.log", echo=self.args.echo)
        t0 = now()
        while now() - t0 < self.args.server_timeout:
            if self.server_log().find(r"Done \(\d+[.,]\d+s\)!"):
                log(f"server ready after {now() - t0:.1f}s")
                break
            if not self.server.alive():
                self.pre.append({"id": "PRE-server", "name": "server start", "status": FAIL, "duration": now() - t0,
                                 "reason": f"server exited with {self.server.p.returncode} before Done"})
                return False
            time.sleep(0.5)
        else:
            self.pre.append({"id": "PRE-server", "name": "server start", "status": FAIL, "duration": now() - t0,
                             "reason": f"server not Done within {self.args.server_timeout}s"})
            return False
        self.rcon = Rcon("127.0.0.1", self.args.rcon_port, self.args.rcon_password)
        t1 = now()
        while True:
            try:
                self.rcon.connect()
                break
            except (OSError, RconError) as e:
                if now() - t1 > 60:
                    self.pre.append({"id": "PRE-rcon", "name": "rcon connect", "status": FAIL, "duration": 60,
                                     "reason": f"rcon connect failed: {e}"})
                    return False
                time.sleep(1)
        self.tick_timer = False
        if Path(self.args.datapack).is_dir():
            name = f"file/{Path(self.args.datapack).name}"
            out = self.rcon_cmd("datapack list enabled")
            if name not in out:
                self.rcon_cmd(f'datapack enable "{name}"')
                out = self.rcon_cmd("datapack list enabled")
            self.tick_timer = name in out and "has" in self.rcon_cmd("scoreboard players get #t e2e_t")
            self.slog(f"tick timer datapack {'active' if self.tick_timer else 'NOT active (drop_wave falls back to polling)'}")
        self.slog("world init")
        for c in self.defaults.get("world_init", []):
            self.rcon_cmd(subst(c, self.base_env()))
        return True

    def base_env(self) -> dict:
        o = self.defaults.get("origin", [0, -60, 0])
        return {"BOT": self.bot, "X": o[0], "Y": o[1], "Z": o[2], "DIFFICULTY": "peaceful"}

    # ---------------------------------------------------------------- client
    def start_xvfb(self) -> bool:
        if self.xvfb and self.xvfb.alive():
            return True
        disp = self.args.display
        self.xvfb = Proc("xvfb", ["Xvfb", disp, "-screen", "0", "1280x720x24", "-nolisten", "tcp",
                                  "+extension", "GLX", "+render", "-noreset"], self.work, self.out / "xvfb.log")
        sock = Path(f"/tmp/.X11-unix/X{disp.lstrip(':')}")
        for _ in range(40):
            if sock.exists():
                return True
            if not self.xvfb.alive():
                break
            time.sleep(0.25)
        log("Xvfb did not come up")
        return False

    def client_cmd(self, mode: str, hmc_dir: str | None = None) -> tuple[list[str], dict]:
        env = dict(os.environ)
        if hmc_dir:
            env["HMC_FILES_LOCATION"] = hmc_dir
        for k in ("DISPLAY", "WAYLAND_DISPLAY", "SDL_VIDEO_DRIVER", "SDL_VIDEO_FORCE_EGL", "EGL_PLATFORM"):
            env.pop(k, None)
        env["E2E_RENDER_MODE"] = mode
        if self.args.client_cmd:
            return list(self.args.client_cmd), env
        jvm = self.args.client_jvm + " -Djava.awt.headless=true"
        cmd = [self.args.java, "-Dhmc.jline.enabled=false"]
        if env.get("HMC_FILES_LOCATION"):
            cmd.append(f"-Dhmc.files.location={env['HMC_FILES_LOCATION']}")
        if mode != "headless":
            # Mesa software rendering: llvmpipe (OpenGL), lavapipe (Vulkan)
            cmd.append("-Dhmc.xvfb.check=true")
            env["LIBGL_ALWAYS_SOFTWARE"] = "1"
            env["GALLIUM_DRIVER"] = "llvmpipe"
            env["MESA_LOADER_DRIVER_OVERRIDE"] = "llvmpipe"
            icds = sorted(glob.glob("/usr/share/vulkan/icd.d/lvp_icd*.json"))
            if icds:
                env["VK_ICD_FILENAMES"] = ":".join(icds)
                env["VK_DRIVER_FILES"] = ":".join(icds)
        if mode in ("xvfb", "xvfb-egl"):
            env["DISPLAY"] = self.args.display
            env["SDL_VIDEO_DRIVER"] = "x11"
        if mode == "xvfb-egl":
            env["SDL_VIDEO_FORCE_EGL"] = "1"
            env["SDL_VIDEO_X11_FORCE_EGL"] = "1"
        if mode == "offscreen":
            env["SDL_VIDEO_DRIVER"] = "offscreen"
            env["EGL_PLATFORM"] = "surfaceless"
        cmd += ["-jar", str(Path(self.args.hmc_jar).resolve()), "launch", "--offline"]
        if mode == "headless":
            cmd.append("--headless")
        else:
            cmd += ["--resolution", "1280x720"]
        cmd += ["--server", f"127.0.0.1:{self.args.port}", "--jvm", jvm]
        cmd += ["fabric", self.args.mc, self.args.loader]
        return cmd, env

    def launch_client(self) -> bool:
        modes = RENDER_MODES if self.args.render == "auto" else [m.strip() for m in self.args.render.split(",")]
        for i, mode in enumerate(modes, 1):
            if mode not in RENDER_MODES:
                self.attempts.append(f"{mode}: unknown render mode")
                continue
            if mode != "headless" and not self.start_xvfb():
                self.attempts.append(f"{mode}: Xvfb failed to start")
                continue
            self.prepare_game_dir()
            cmd, env = self.client_cmd(mode)
            logfile = self.out / f"client-attempt{i}-{mode}.log"
            srv_start = self.server_log().size()
            self.client = Proc("client", cmd, self.game_dir, logfile, env=env, echo=self.args.echo)
            ok, why = self.wait_join(srv_start)
            self.attempts.append(f"{mode}: {'joined' if ok else why}")
            self.slog(f"client attempt {i} ({mode}): {'joined' if ok else why}")
            if ok:
                self.render_used = mode
                log(f"client joined as {self.joined_name} using render mode {mode}")
                return True
            log(f"client attempt {i} ({mode}) failed: {why}")
            self.client.kill()
            self.collect_client_files(suffix=f"-attempt{i}-{mode}")
        self.pre.append({"id": "PRE-join", "name": "client joins server", "status": FAIL, "duration": 0,
                         "reason": "; ".join(self.attempts)})
        return False

    def wait_join(self, srv_start: int) -> tuple[bool, str]:
        t0 = now()
        join_rx = re.compile(r"\]: (?:System chat: )?(\S+) joined the game")
        fatal = re.compile("|".join(LAUNCH_FATAL))
        while now() - t0 < self.args.join_timeout:
            hit = self.server_log().find(join_rx, srv_start)
            if hit:
                self.joined_name = hit[1].group(1)
                self.join_line = hit[0]
                if self.joined_name != self.bot:
                    log(f"WARNING: client joined as {self.joined_name!r}, expected {self.bot!r}")
                    self.bot = self.joined_name
                return True, "joined"
            refused = self.server_log().find(r"\]: (\S+)(?: \(.*?\))? lost connection: (.*)$", srv_start)
            if refused:
                return False, f"server refused the client: {refused[1].string.split(']: ', 1)[-1].strip()[:300]}"
            assert self.client is not None
            if not self.client.alive():
                return False, f"client process exited with code {self.client.p.returncode} before joining"
            crash = self.client_log().find(fatal)
            if crash:
                time.sleep(3)  # let the rest of the error reach the log
                return False, f"client cannot start: {crash[1].string.strip()[:300]}"
            if (self.game_dir / "crash-reports").exists() and any((self.game_dir / "crash-reports").iterdir()):
                time.sleep(3)
                return False, "client wrote a crash report before joining"
            time.sleep(0.5)
        return False, f"client did not join within {self.args.join_timeout}s"

    def bot_connected(self) -> tuple[bool, str]:
        if self.client is None or not self.client.alive():
            return False, "client process is not running"
        try:
            out = self.rcon_cmd("list")
        except RconError as e:
            return False, f"rcon failed: {e}"
        names = out.split(":", 1)[1] if ":" in out else ""
        if self.bot not in [n.strip() for n in names.split(",")]:
            return False, f"bot not in player list: {out.strip()!r}"
        return True, "connected"

    def has(self, req: str) -> bool:
        """A staged role ('farmbot'), or 'farmbot-has:<string>': the FarmBot jar contains that exact string
        constant (e.g. an event name), used to skip scenarios of features a build does not have yet."""
        if req.startswith("farmbot-has:"):
            return "farmbot" in self.capabilities and req.split(":", 1)[1] in self.farmbot_strings
        if req == "owner-client":
            return self.owner_available()[0]
        if req.startswith("farmbot-has-prefix:"):
            pre = req.split(":", 1)[1]
            return "farmbot" in self.capabilities and any(s.startswith(pre) for s in self.farmbot_strings)
        if req.startswith("farmbot-has-class:"):
            rx = re.compile(req.split(":", 1)[1])
            return "farmbot" in self.capabilities and any(rx.search(n) for n in self.farmbot_classes)
        return req in self.capabilities

    def why_missing(self, req: str) -> str:
        if req == "owner-client":
            return self.owner_available()[1]
        if req.startswith("farmbot-has"):
            if "farmbot" not in self.capabilities:
                return self.unavailable.get("farmbot", "farmbot not available")
            return f"this FarmBot build has no '{req.split(':', 1)[1]}' (feature not implemented in it)"
        return self.unavailable.get(req, "not available")

    def log_index(self, step: dict, start: int, which: str = "client") -> int:
        frm = step.get("from", "scenario")
        if frm == "begin":
            return 0
        if frm == "scenario":
            return start if which == "client" else self.scenario_server_start
        if frm in self.marks:
            return self.marks[frm][0 if which == "client" else 1]
        raise StepFailure(f"unknown log position from={frm!r} (define it with a mark step first)")

    # ---------------------------------------------------------------- screenshots
    def screenshot(self, name: str) -> None:
        if self.render_used in (None, "headless", "offscreen") or shutil.which("ffmpeg") is None:
            return
        shots = self.out / "screenshots"
        shots.mkdir(exist_ok=True)
        dest = shots / f"{name}.png"
        try:
            subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "x11grab", "-video_size", "1280x720",
                            "-i", self.args.display, "-frames:v", "1", str(dest)], timeout=30,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        except (subprocess.TimeoutExpired, OSError):
            pass

    # ---------------------------------------------------------------- checks
    def check_builtin(self, what: str, start: int) -> None:
        clog = self.client_log()
        if what == "connected":
            ok, why = self.bot_connected()
            if not ok:
                raise StepFailure(why)
            left = self.server_log().find(rf"\b{re.escape(self.bot)}(?: \(.*?\))? (?:lost connection|left the game)",
                                          max(self.join_line, 0))
            if left:
                raise StepFailure(f"server log: {left[1].string.strip()}")
        elif what == "username":
            if self.joined_name != self.args.username:
                raise StepFailure(f"client joined as {self.joined_name!r}, expected {self.args.username!r} "
                                  "(offline account setup failed?)")
        elif what == "mixin_clean":
            hits = clog.find_all("|".join(MIXIN_PATTERNS))
            if hits:
                raise StepFailure(f"{len(hits)} mixin problem line(s), first: {hits[0].strip()[:300]}")
        elif what == "no_crash":
            hits = clog.find_all("|".join(CRASH_PATTERNS))
            if hits:
                raise StepFailure(f"{len(hits)} crash/linkage line(s), first: {hits[0].strip()[:300]}")
            cr = self.game_dir / "crash-reports"
            if cr.exists() and any(cr.iterdir()):
                raise StepFailure(f"crash report(s) written: {[p.name for p in cr.iterdir()]}")
        elif what == "loader_version":
            rx = rf"Loading Minecraft {re.escape(self.args.mc)} with Fabric Loader {re.escape(self.args.loader)}\b"
            if not clog.find(rx):
                other = clog.find(r"Loading Minecraft \S+ with Fabric Loader \S+")
                raise StepFailure("loader banner not found" + (f", saw: {other[1].group(0)}" if other else ""))
        elif what == "mods_loaded":
            text = clog.text()
            missing = []
            for e in self.mods:
                if e["role"] in self.capabilities:
                    if not re.search(rf"(?m)^\s*- {re.escape(e['id'])} ", text):
                        missing.append(e["id"])
            if missing:
                raise StepFailure(f"mods not in Fabric's mod list: {missing}")
        else:
            raise StepFailure(f"unknown check {what!r}")

    # ---------------------------------------------------------------- scenario steps
    def run_step(self, step: dict, env: dict, start: int, deadline: float) -> None:
        clog = self.client_log()
        need = [r for r in step.get("requires", []) if not self.has(r)]
        if need:
            self.slog(f"  (step skipped, requires {need}): {json.dumps(step)[:120]}")
            return
        if "check" in step:
            self.slog(f"  check {step['check']}")
            self.check_builtin(step["check"], start)
        elif "wait" in step:
            secs = float(step["wait"])
            self.slog(f"  wait {secs}s")
            end = now() + secs
            while now() < end:
                if self.client is None or not self.client.alive():
                    raise StepFailure("client process died")
                time.sleep(0.5)
        elif "console" in step:
            cmd = subst(step["console"], env)
            self.slog(f"  console> {cmd}")
            assert self.server is not None
            if not self.server.write(cmd):
                raise StepFailure("could not write to server console")
        elif "chat" in step:
            tmpl = step.get("template", self.defaults.get("chat_template", "say !fb {cmd}"))
            cmd = tmpl.replace("{cmd}", subst(step["chat"], env)).replace("{bot}", self.bot)
            self.slog(f"  chat (console)> {cmd}")
            assert self.server is not None
            if not self.server.write(cmd):
                raise StepFailure("could not write to server console")
        elif "rcon" in step:
            cmd = subst(step["rcon"], env)
            step = {k: (subst(v, env) if k in ("expect", "expect_not", "count") else v) for k, v in step.items()}
            until = float(step.get("until", 0))
            t_end = min(now() + until, deadline)
            last_err = ""
            while True:
                try:
                    out = self.rcon_cmd(cmd)
                    last_err = self.evaluate(step, out)
                    if not last_err and step.get("capture_regex"):
                        # remember named groups of the output as scenario variables (upper-case names)
                        m = re.search(step["capture_regex"], out)
                        if m:
                            for k, v in m.groupdict().items():
                                if v is not None:
                                    env[k.upper()] = v
                            self.slog(f"    captured {m.groupdict()}")
                        else:
                            last_err = f"output {out.strip()[:200]!r} does not match /{step['capture_regex']}/"
                except RconError as e:
                    last_err = str(e)
                if not last_err or step.get("optional"):
                    return
                if now() >= t_end:
                    raise StepFailure(f"`{cmd}`: {last_err}")
                time.sleep(float(step.get("interval", 2)))
        elif "await_log" in step:
            rx = re.compile(subst(step["await_log"], env))
            fails = [re.compile(subst(f, env)) for f in step.get("fail_on", self.defaults.get("fail_on", []))]
            timeout = float(step.get("timeout", 60))
            t_end = min(now() + timeout, deadline)
            begin = self.log_index(step, start)
            self.slog(f"  await client log /{rx.pattern}/ (timeout {timeout:.0f}s)")
            while True:
                hit = clog.find(rx, begin)
                if hit:
                    self.slog(f"    matched: {hit[1].string.strip()[:300]}")
                    if "capture" in step:
                        # numeric bound on a named group of the matched line, e.g. y=<Y> of ORE_LAYER
                        g = step["capture"]
                        try:
                            val = int(hit[1].group(g))
                        except (IndexError, ValueError, TypeError):
                            raise StepFailure(f"matched line has no integer group '{g}': {hit[1].string.strip()[:200]}")
                        self.slog(f"    captured {g}={val}")
                        if "min" in step and val < int(step["min"]):
                            raise StepFailure(f"{g}={val} < min {step['min']} in: {hit[1].string.strip()[:200]}")
                        if "max" in step and val > int(step["max"]):
                            raise StepFailure(f"{g}={val} > max {step['max']} in: {hit[1].string.strip()[:200]}")
                    return
                for f in fails:
                    bad = clog.find(f, start)
                    if bad:
                        raise StepFailure(f"failure line in client log: {bad[1].string.strip()[:300]}")
                if self.client is None or not self.client.alive():
                    raise StepFailure("client process died")
                if now() >= t_end:
                    raise StepFailure(f"timed out after {timeout:.0f}s waiting for /{rx.pattern}/ in client log")
                time.sleep(0.5)
        elif "forbid_log" in step:
            rx = subst(step["forbid_log"], env)
            self.slog(f"  forbid client log /{rx}/")
            hit = clog.find(rx, self.log_index(step, start))
            if hit:
                raise StepFailure(f"forbidden line in client log: {hit[1].string.strip()[:300]}")
        elif "forbid_server_log" in step:
            rx = subst(step["forbid_server_log"], env)
            self.slog(f"  forbid server log /{rx}/")
            hit = self.server_log().find(rx, self.log_index(step, start, "server"))
            if hit:
                raise StepFailure(f"forbidden line in server log: {hit[1].string.strip()[:300]}")
        elif "drop_wave" in step:
            self.drop_wave(step, env, deadline)
        elif "repeat" in step:
            # run sub-steps every `every` s until a client log line appears (or the time is up)
            rx = re.compile(subst(step["until_log"], env)) if step.get("until_log") else None
            t_end = min(now() + float(step.get("timeout", 60)), deadline)
            begin = clog.size()
            n = 0
            while now() < t_end:
                if rx and clog.find(rx, begin):
                    self.slog(f"  repeat: /{rx.pattern}/ seen after {n} round(s)")
                    return
                for sub in step["repeat"]:
                    try:
                        self.run_step(sub, env, start, deadline)
                    except StepFailure as e:
                        self.slog(f"  repeat sub-step failed (ignored): {e}")
                n += 1
                time.sleep(float(step.get("every", 2)))
            if rx and not step.get("optional"):
                raise StepFailure(f"repeat: /{rx.pattern}/ not seen within {step.get('timeout', 60)}s")
            if rx:
                raise StepFailure(f"repeat: /{rx.pattern}/ not seen within {step.get('timeout', 60)}s")
        elif "snapshot" in step:
            # copy a box block-for-block (states + block entity data) to a force-loaded reference area
            box = [int(subst(str(v), env)) for v in step["snapshot"]]
            off = [int(v) for v in step.get("offset", [96, 0, 0])]
            x1, y1, z1 = min(box[0], box[3]), min(box[1], box[4]), min(box[2], box[5])
            x2, y2, z2 = max(box[0], box[3]), max(box[1], box[4]), max(box[2], box[5])
            ref = (x1 + off[0], y1 + off[1], z1 + off[2])
            self.snapshots[step["name"]] = ((x1, y1, z1, x2, y2, z2), ref)
            self.rcon_cmd(f"forceload add {ref[0]} {ref[2]} {ref[0] + x2 - x1} {ref[2] + z2 - z1}")
            time.sleep(1)
            out = self.rcon_cmd(f"clone {x1} {y1} {z1} {x2} {y2} {z2} {ref[0]} {ref[1]} {ref[2]}")
            if "cloned" not in out.lower():
                raise StepFailure(f"snapshot {step['name']}: clone failed: {out.strip()[:200]}")
        elif "same_as_snapshot" in step:
            name = step["same_as_snapshot"]
            if name not in self.snapshots:
                raise StepFailure(f"no snapshot named {name!r}")
            (x1, y1, z1, x2, y2, z2), ref = self.snapshots[name]
            out = self.rcon_cmd(f"execute if blocks {x1} {y1} {z1} {x2} {y2} {z2} {ref[0]} {ref[1]} {ref[2]} all")
            if "Test passed" in out:
                return
            # a real break/placement stays; a transient difference (a block update in flight) does not
            for _ in range(3):
                time.sleep(1.5)
                again = self.rcon_cmd(f"execute if blocks {x1} {y1} {z1} {x2} {y2} {z2} {ref[0]} {ref[1]} {ref[2]} all")
                if "Test passed" in again:
                    log(f"  snapshot {name}: transient difference, identical on re-check")
                    return
            # locate the differences: whole layers first, then rows, then cells (few rcon calls)
            diffs, t_end = [], now() + float(step.get("diff_seconds", 60))
            assert self.rcon is not None

            def same(ax, ay, az, bx, by, bz):
                rx, ry, rz = ref[0] + ax - x1, ref[1] + ay - y1, ref[2] + az - z1
                return "Test passed" in self.rcon.command(f"execute if blocks {ax} {ay} {az} {bx} {by} {bz} {rx} {ry} {rz} all")
            for y in range(y1, y2 + 1):
                if now() > t_end or len(diffs) >= 20 or same(x1, y, z1, x2, y, z2):
                    continue
                for x in range(x1, x2 + 1):
                    if now() > t_end or len(diffs) >= 20 or same(x, y, z1, x, y, z2):
                        continue
                    for z in range(z1, z2 + 1):
                        if not same(x, y, z, x, y, z):
                            diffs.append(f"{x} {y} {z}")
            for d in diffs[:5]:
                bx, by, bz = (int(v) for v in d.split())
                log(f"  diff {d}: now {self.rcon.command(f'data get block {bx} {by} {bz}')[:160]!r} "
                    f"was {self.rcon.command(f'data get block {ref[0] + bx - x1} {ref[1] + by - y1} {ref[2] + bz - z1}')[:160]!r}")
            raise StepFailure(f"structure {name!r} changed (blocks broken/placed/altered): {out.strip()[:120]}; "
                              f"differing cells: {', '.join(diffs) or 'not located in time'}")
        elif "any_of" in step:
            # passes if at least one of the alternative steps passes (each tried once, in order)
            errors = []
            for alt in step["any_of"]:
                try:
                    self.run_step(alt, env, start, deadline)
                    return
                except StepFailure as e:
                    errors.append(str(e))
            raise StepFailure("none of the alternatives passed: " + " / ".join(errors))
        elif "owner" in step:
            want = step["owner"]
            self.slog(f"  owner client -> {want}")
            if want == "online":
                self.owner_online()
            elif want == "offline":
                self.owner_offline()
            else:
                raise StepFailure(f"owner must be online or offline, not {want!r}")
        elif "mark" in step:
            self.marks[step["mark"]] = (clog.size(), self.server_log().size())
            self.slog(f"  mark {step['mark']}")
        elif "no_log" in step:
            # wait `for` seconds; fail as soon as the line shows up
            rx = re.compile(subst(step["no_log"], env))
            secs = float(step.get("for", 20))
            begin = clog.size() if step.get("from") is None else self.log_index(step, start)
            self.slog(f"  expect no client log /{rx.pattern}/ for {secs:.0f}s")
            end = min(now() + secs, deadline)
            while now() < end:
                hit = clog.find(rx, begin)
                if hit:
                    raise StepFailure(f"unexpected client log line: {hit[1].string.strip()[:300]}")
                if self.client is None or not self.client.alive():
                    raise StepFailure("client process died")
                time.sleep(0.5)
        elif "count_log" in step:
            rx = subst(step["count_log"], env)
            n = len(clog.find_all(rx, self.log_index(step, start)))
            self.slog(f"  count client log /{rx}/ = {n}")
            if "min" in step and n < int(step["min"]):
                raise StepFailure(f"/{rx}/ seen {n} times, expected at least {step['min']}")
            if "max" in step and n > int(step["max"]):
                raise StepFailure(f"/{rx}/ seen {n} times, expected at most {step['max']}")
        elif "count_blocks" in step:
            # count cells of a box that match a block predicate (one `execute if block` per cell)
            box = [int(subst(str(v), env)) for v in step["count_blocks"]]
            pred = subst(step["block"], env)
            until = float(step.get("until", 0))
            t_end = min(now() + until, deadline)
            while True:
                n = total = 0
                for x in range(min(box[0], box[3]), max(box[0], box[3]) + 1):
                    for y in range(min(box[1], box[4]), max(box[1], box[4]) + 1):
                        for z in range(min(box[2], box[5]), max(box[2], box[5]) + 1):
                            total += 1
                            assert self.rcon is not None
                            if "Test passed" in self.rcon.command(f"execute if block {x} {y} {z} {pred}"):
                                n += 1
                self.slog(f"  count_blocks {box} {pred}: {n}/{total}")
                err = ""
                if "min" in step and n < int(step["min"]):
                    err = f"{n}/{total} cells are {pred}, expected at least {step['min']}"
                if "max" in step and n > int(step["max"]):
                    err = f"{n}/{total} cells are {pred}, expected at most {step['max']}"
                if not err:
                    break
                if now() >= t_end:
                    raise StepFailure(err)
                time.sleep(float(step.get("interval", 3)))
        elif "screenshot" in step:
            self.screenshot(subst(step["screenshot"], env))
        else:
            raise StepFailure(f"unknown step {step!r}")

    @staticmethod
    def evaluate(step: dict, out: str) -> str:
        """Returns an error message, or '' if the rcon output satisfies the step."""
        if "expect" in step and not re.search(step["expect"], out):
            return f"output {out.strip()[:300]!r} does not match /{step['expect']}/"
        if "expect_not" in step and re.search(step["expect_not"], out):
            return f"output {out.strip()[:300]!r} matches forbidden /{step['expect_not']}/"
        if "count" in step:
            m = re.search(step["count"], out)
            n = int(m.group("n")) if m else int(step.get("count_default", 0))
            if "min" in step and n < int(step["min"]):
                return f"count {n} < min {step['min']} (output {out.strip()[:200]!r})"
            if "max" in step and n > int(step["max"]):
                return f"count {n} > max {step['max']} (output {out.strip()[:200]!r})"
        return ""

    def run_scenario(self, sc: dict) -> dict:
        sid, name = sc["id"], sc.get("name", sc["id"])
        res = {"id": sid, "name": name, "status": SKIPPED, "reason": "", "duration": 0.0}
        missing = [r for r in sc.get("requires", []) if not self.has(r)]
        if missing:
            res["reason"] = "requires " + ", ".join(f"{r} ({self.why_missing(r)})" for r in missing)
            self.slog(f"=== {sid} {name}: SKIPPED: {res['reason']}")
            return res
        ok, why = self.bot_connected()
        if not ok:
            res.update(status=FAIL, reason=f"bot not connected at scenario start: {why}")
            self.slog(f"=== {sid} {name}: FAIL: {res['reason']}")
            return res
        o = sc.get("origin", self.defaults.get("origin", [0, -60, 0]))
        env = {"BOT": self.bot, "X": o[0], "Y": o[1], "Z": o[2],
               "DIFFICULTY": sc.get("difficulty", self.defaults.get("difficulty", "peaceful"))}
        timeout = float(sc.get("timeout", self.defaults.get("timeout", 180)))
        self.slog(f"=== {sid} {name} (timeout {timeout:.0f}s, difficulty {env['DIFFICULTY']})")
        t0 = now()
        deadline = t0 + timeout
        # watchdog: every step is bounded by the deadline, but a JVM that stops reading its pipes could
        # still block the harness. Well past the deadline: dump the Python stacks and kill the game
        # processes, which unblocks any pending pipe or socket call, so the summary is still written.
        wd = threading.Timer(timeout + 120, self.watchdog, args=(sid,))
        wd.daemon = True
        wd.start()
        start = self.client_log().size()
        self.scenario_server_start = self.server_log().size()
        self.marks = {}
        steps = []
        if sc.get("setup", True):
            steps += self.defaults.get("setup", [])
        steps += sc.get("steps", [])
        soft = bool(sc.get("continue_on_failure", False))
        failures: list[str] = []
        notes: list[str] = []
        self.step_notes = notes
        try:
            for step in steps:
                if now() > deadline:
                    raise StepFailure(f"scenario timeout ({timeout:.0f}s) exceeded")
                try:
                    self.run_step(step, env, start, deadline)
                    if step.get("expect_fail"):
                        raise StepFailure(f"step was expected to fail but passed: {json.dumps(step)[:160]}")
                except StepFailure as e:
                    if step.get("expect_fail") and not str(e).startswith("step was expected to fail"):
                        self.slog(f"  failed as expected: {e}")
                        continue
                    if step.get("optional"):
                        # nice-to-have outcome (e.g. a raid actually won): reported, never failing
                        self.slog(f"  optional step not met: {e}")
                        notes.append(f"optional not met: {e}")
                        continue
                    if not soft:
                        raise
                    self.slog(f"  step failed (continuing): {e}")
                    failures.append(str(e))
            if failures:
                raise StepFailure(" | ".join(failures))
            res.update(status=PASS, reason=" | ".join(notes))
        except StepFailure as e:
            res.update(status=FAIL, reason=str(e) + ("" if not notes else " | " + " | ".join(notes)))
        except Exception as e:  # harness bug: still report, never crash the session
            res.update(status=FAIL, reason=f"harness error: {type(e).__name__}: {e}")
        finally:
            wd.cancel()
            if self.watchdog_fired == sid:
                res.update(status=FAIL, reason=f"harness watchdog: scenario hung > timeout + 120 s; " + res["reason"])
            res["duration"] = round(now() - t0, 1)
            self.screenshot(f"{sid}-end")
            post = (self.defaults.get("teardown", []) if sc.get("teardown", True) else []) + sc.get("cleanup", [])
            if post:
                for step in post:
                    try:
                        self.run_step(step, env, start, now() + 30)
                    except Exception as e:  # noqa: BLE001 - teardown is best effort
                        self.slog(f"  teardown step failed: {e}")
            # keep the client log lines of this scenario next to the summary
            with open(self.out / "scenario-logs" / f"{sid}.client.log", "w", encoding="utf-8") as fh:
                fh.write(self.client_log().text(start) + "\n")
        self.slog(f"=== {sid} {name}: {res['status']}{': ' + res['reason'] if res['reason'] else ''} "
                  f"({res['duration']}s)")
        return res

    # ---------------------------------------------------------------- collection
    def collect_client_files(self, suffix: str = "") -> None:
        dest = self.out / f"client{suffix}"
        dest.mkdir(parents=True, exist_ok=True)
        gd = self.game_dir
        for rel in ("logs", "crash-reports", "screenshots"):
            src = gd / rel
            if src.exists():
                shutil.copytree(src, dest / rel, dirs_exist_ok=True)
        for f in ("options.txt",):
            if (gd / f).exists():
                shutil.copy2(gd / f, dest / f)
        for f in gd.glob("hs_err_pid*.log"):
            shutil.copy2(f, dest / f.name)
        cfg = gd / "config"
        if cfg.exists():
            shutil.copytree(cfg, dest / "config", dirs_exist_ok=True,
                            ignore=shutil.ignore_patterns("*.jar", "*.zip"))

    def collect_server_files(self) -> None:
        dest = self.out / "server"
        dest.mkdir(parents=True, exist_ok=True)
        sd = self.server_dir
        for rel in ("logs", "crash-reports"):
            if (sd / rel).exists():
                shutil.copytree(sd / rel, dest / rel, dirs_exist_ok=True)
        for f in ("server.properties",):
            if (sd / f).exists():
                txt = (sd / f).read_text(encoding="utf-8", errors="replace")
                txt = re.sub(r"(?m)^rcon\.password=.*$", "rcon.password=<redacted>", txt)
                (dest / f).write_text(txt, encoding="utf-8")
        for f in sd.glob("hs_err_pid*.log"):
            shutil.copy2(f, dest / f.name)

    # ---------------------------------------------------------------- main
    def selected(self) -> list[dict]:
        wanted = [s.strip() for s in self.args.only.split(",") if s.strip()] if self.args.only not in ("", "all") \
            else None
        scs = self.cfg["scenarios"]
        if wanted is None:
            return scs
        unknown = [w for w in wanted if w not in {s["id"] for s in scs}]
        if unknown:
            self.pre.append({"id": "PRE-select", "name": "scenario selection", "status": FAIL, "duration": 0,
                             "reason": f"unknown scenario ids: {unknown}"})
        # S0 always runs first: every other scenario depends on a healthy client
        return [s for s in scs if s["id"] in wanted or s["id"] == "S0"]

    def run(self) -> int:
        (self.out / "scenario-logs").mkdir(parents=True, exist_ok=True)
        self.work.mkdir(parents=True, exist_ok=True)
        scenarios = self.selected()
        self.stage_mods()
        try:
            if any(p["status"] == FAIL for p in self.pre if p["id"] == "PRE-fabric-api"):
                raise RuntimeError("fabric api missing")
            if not self.start_server():
                raise RuntimeError("server start failed")
            if not self.launch_client():
                raise RuntimeError("client did not join")
            blocked = None
            for sc in scenarios:
                if blocked:
                    self.results.append({"id": sc["id"], "name": sc.get("name", sc["id"]), "status": SKIPPED,
                                         "reason": blocked, "duration": 0})
                    continue
                r = self.run_scenario(sc)
                # "retries": n marks a scenario as allowed-flaky (e.g. mob AI): re-run it from its setup
                tries, earlier = int(sc.get("retries", 0)), []
                while r["status"] == FAIL and tries > 0 and self.bot_connected()[0]:
                    earlier.append(r["reason"])
                    tries -= 1
                    self.slog(f"=== {sc['id']} failed, allowed-flaky retry ({tries} left)")
                    r = self.run_scenario(sc)
                if sc.get("informational"):
                    # reported, never gating (e.g. a layout a real farm never uses)
                    r["reason"] = f"informational {r['status']}" + (f": {r['reason']}" if r["reason"] else "")
                    r["status"] = "INFO"
                if earlier:
                    r["flaky_attempts"] = len(earlier) + 1
                    prefix = f"FLAKY: attempt {len(earlier) + 1}; earlier: " + " || ".join(earlier)
                    r["reason"] = prefix + (f" || last: {r['reason']}" if r["reason"] else "")
                self.results.append(r)
                if sc["id"] == "S0" and r["status"] == FAIL and not self.bot_connected()[0]:
                    blocked = "client is not connected after S0 failed"
            # whole-log hygiene scan after all scenarios ran (late mixin / crash lines)
            final = {"id": "LOG", "name": "full client log scan (mixin/crash)", "status": PASS, "reason": "",
                     "duration": 0}
            problems = []
            for what in ("mixin_clean", "no_crash"):
                try:
                    self.check_builtin(what, 0)
                except StepFailure as e:
                    problems.append(str(e))
            # whole-run checks of scenarios.json (e.g. privacy: no public chat by the bot), on every shard
            self.scenario_server_start = 0
            for step in self.defaults.get("final_checks", []):
                try:
                    self.run_step(step, self.base_env(), 0, now() + 60)
                except StepFailure as e:
                    problems.append(str(e))
                except Exception as e:  # noqa: BLE001
                    problems.append(f"harness error: {type(e).__name__}: {e}")
            if problems:
                final.update(status=FAIL, reason=" | ".join(problems))
            self.results.append(final)
        except RuntimeError as e:
            log(f"aborted: {e}")
            for sc in scenarios:
                if not any(r["id"] == sc["id"] for r in self.results):
                    self.results.append({"id": sc["id"], "name": sc.get("name", sc["id"]), "status": FAIL,
                                         "reason": f"not run: {e}", "duration": 0})
        finally:
            self.shutdown()
        return self.write_summary()

    def watchdog(self, sid: str) -> None:
        self.watchdog_fired = sid
        log(f"WATCHDOG: scenario {sid} is stuck - dumping stacks and killing the game processes")
        with open(self.out / "watchdog-stacks.txt", "a", encoding="utf-8") as fh:
            fh.write(f"=== watchdog {sid} at {ts()}\n")
            fh.flush()
            faulthandler.dump_traceback(file=fh, all_threads=True)
        for p in (self.owner, self.client, self.server):
            if p is not None:
                try:
                    os.killpg(p.p.pid, signal.SIGKILL)
                except (ProcessLookupError, PermissionError):
                    pass

    def drop_wave(self, step: dict, env: dict, deadline: float) -> None:
        """Summon mobs one by one (spread over `spread` s) at `at`, then measure when each one dies.

        Gating: all dead within `max_after_last` s after the last arrival, and (if given) each dead within
        `max_each` s of its own arrival. Reported (INFO): the death order of `early_types` and the most
        deaths seen in one ~50 ms sample (a hint for sweeping hits)."""
        assert self.rcon is not None
        x, y, z = (int(subst(str(v), env)) for v in step["at"])
        mobs: list[str] = []
        for spec in step["drop_wave"]:
            mobs += [spec["type"]] * int(spec.get("n", 1))
        # interleave so that the special mobs are not simply first
        if step.get("order", "interleave") == "interleave":
            buckets: dict[str, list[str]] = {}
            for m in mobs:
                buckets.setdefault(m, []).append(m)
            keys = sorted(buckets, key=lambda k: -len(buckets[k]))
            mixed: list[str] = []
            while any(buckets.values()):
                for k in keys:
                    if buckets[k]:
                        mixed.append(buckets[k].pop())
            mobs = mixed
        spread = float(step.get("spread", 2.0))
        gap = spread / max(1, len(mobs) - 1) if len(mobs) > 1 else 0.0
        tagp = f"e2e_{step.get('name', 'wave')}"
        hp = step.get("health", "1f")
        extra = subst(step.get("nbt", ""), env) if all(
            k in env for k in re.findall(r"\$\{([A-Z_]+)", step.get("nbt", ""))) else step.get("nbt_fallback", "")
        extra = ("," + extra) if extra else ""
        timer = self.tick_timer
        if timer:
            self.rcon.command("function e2e:reset")
        track = ',"e2e_track"' if timer else ""
        spawned: dict[int, float] = {}
        died: dict[int, float] = {}
        order: list[int] = []
        max_batch = 0
        t0 = now()
        i_next = 0
        last_spawn = None
        limit = float(step.get("timeout", 30))
        if timer and step.get("same_tick"):
            # all mobs in ONE server tick: one macro function call summons them together
            kinds = sorted(set(mobs))
            if len(kinds) != 1 or len(mobs) > 5:
                raise StepFailure("same_tick supports 1-5 mobs of one type")
            self.rcon.command(f"scoreboard players set #n_left e2e_t {len(mobs)}")
            ex = extra.replace('"', '\\"')
            out = self.rcon.command(f'execute positioned {x} {y} {z} run function e2e:drop_same_tick '
                                    f'{{type:"{kinds[0]}",tag:"{tagp}",extra:"{ex}"}}')
            for k in range(len(mobs)):
                spawned[k] = now()
            i_next = len(mobs)
            last_spawn = now()
            self.rcon.command("scoreboard players set #armed e2e_t 1")
            self.slog(f"  same-tick summon: {out.strip()[:200]}")
        while now() < min(deadline, t0 + limit):
            # spawn what is due
            while i_next < len(mobs) and now() - t0 >= i_next * gap:
                out = self.rcon.command(f'summon {mobs[i_next]} {x} {y} {z} {{Health:{hp},PersistenceRequired:1b,'
                                        f'Tags:["{tagp}","{tagp}_{i_next}"{track}]{extra}}}')
                spawned[i_next] = now()
                last_spawn = spawned[i_next]
                if "Summoned" not in out:
                    raise StepFailure(f"summon {mobs[i_next]} failed: {out.strip()[:200]}")
                i_next += 1
                if timer and i_next == len(mobs):
                    self.rcon.command("scoreboard players set #armed e2e_t 1")
            batch = 0
            if timer and i_next < len(mobs):
                time.sleep(0.01)  # no queries while spawning: each RCON command costs a server tick
                continue
            if timer:
                # one query per pass; the exact times come from the server's tick timers afterwards
                o = self.rcon.command(f"execute if entity @e[tag={tagp}]")
                if i_next >= len(mobs) and "Test passed" not in o:
                    for i in spawned:
                        died.setdefault(i, now())
                    break
                time.sleep(0.05)
                continue
            for i in list(spawned):
                if i in died:
                    continue
                if "Test passed" not in self.rcon.command(f"execute if entity @e[tag={tagp}_{i}]"):
                    died[i] = now()
                    order.append(i)
                    batch += 1
            max_batch = max(max_batch, batch)
            if i_next >= len(mobs) and len(died) == len(mobs):
                break
            time.sleep(0.05)
        alive = [mobs[i] for i in range(len(mobs)) if i not in died]
        if timer:
            def score(n: str) -> int:
                m = re.search(r"has (-?\d+) \[", self.rcon.command(f"scoreboard players get {n} e2e_t"))
                return int(m.group(1)) if m else -1
            zero, first, last, evo0, witch0, maxd = (score(n) for n in
                                                     ("#zero", "#firstborn", "#lastborn", "#evo0", "#witch0", "#maxd"))
            info = [f"{tagp} (server ticks): {len(mobs) - len(alive)}/{len(mobs)} dead",
                    f"arrivals spread {(last - first) / 20:.2f}s"]
            if zero >= 0 and last >= 0:
                info.append(f"all dead {(zero - last) / 20:.2f}s after the last arrival, {(zero - first) / 20:.2f}s after the first")
            if evo0 >= 0:
                info.append(f"all evokers dead {(evo0 - first) / 20:.2f}s after the first arrival")
            if witch0 >= 0:
                info.append(f"all witches dead {(witch0 - first) / 20:.2f}s after the first arrival")
            info.append(f"max {maxd} deaths in one tick")
            self.step_notes.append("INFO " + "; ".join(info))
            self.slog("  " + self.step_notes[-1])
            if alive or zero < 0:
                raise StepFailure(f"{tagp}: still alive after {limit:.0f}s: {alive}")
            if "max_after_last" in step and (zero - last) / 20 > float(step["max_after_last"]):
                raise StepFailure(f"{tagp}: last death {(zero - last) / 20:.2f}s (server ticks) after the last arrival "
                                  f"> {step['max_after_last']}s")
            return
        life = {i: died[i] - spawned[i] for i in died}
        lines = [f"{mobs[i].split(':')[-1]}#{i} lived {life[i]:.2f}s" for i in order]
        self.slog(f"  drop_wave {tagp}: {len(mobs)} mobs over {spread:.1f}s, death order: " + ", ".join(lines))
        info = [f"{tagp}: {len(died)}/{len(mobs)} dead"]
        if died and last_spawn is not None:
            info.append(f"all dead {max(died.values()) - last_spawn:.2f}s after the last arrival"
                        if not alive else "not all dead")
        if life:
            info.append(f"longest life {max(life.values()):.2f}s")
        early = step.get("early_types", [])
        if early and order:
            ranks = {t.split(':')[-1]: [k + 1 for k, i in enumerate(order) if mobs[i] == t] for t in early}
            info.append("death ranks " + ", ".join(f"{t} {r}" for t, r in ranks.items()) + f" of {len(order)}")
        info.append(f"max {max_batch} deaths in one ~50 ms sample")
        self.step_notes.append("INFO " + "; ".join(info))
        self.slog("  " + self.step_notes[-1])
        if alive:
            raise StepFailure(f"{tagp}: still alive after {limit:.0f}s: {alive}")
        if "max_after_last" in step and last_spawn is not None:
            after = max(died.values()) - last_spawn
            if after > float(step["max_after_last"]):
                raise StepFailure(f"{tagp}: last death {after:.2f}s after the last arrival > {step['max_after_last']}s")
        if "max_each" in step:
            slow = [f"{mobs[i].split(':')[-1]}#{i} {life[i]:.2f}s" for i in life if life[i] > float(step["max_each"])]
            if slow:
                raise StepFailure(f"{tagp}: lived longer than {step['max_each']}s after arriving: {', '.join(slow)}")

    # ---------------------------------------------------------------- owner client
    def owner_available(self) -> tuple[bool, str]:
        d = self.args.owner_hmc_dir
        if not d:
            return False, "no owner client configured (--owner-hmc-dir)"
        marker = Path(d) / "owner-ready.txt"
        if not marker.exists():
            return False, f"owner client setup did not finish ({marker} missing, see setup.log)"
        return True, "ok"

    def owner_online(self) -> None:
        if self.owner and self.owner.alive():
            return
        ok, why = self.owner_available()
        if not ok:
            raise StepFailure(why)
        name = self.args.owner_name
        hmc = [self.args.java, "-Dhmc.jline.enabled=false", f"-Dhmc.files.location={self.args.owner_hmc_dir}",
               "-jar", str(Path(self.args.hmc_jar).resolve())]
        # the offline account store may be shared between HeadlessMc locations: select the owner right now
        sel = subprocess.run(hmc + ["account", "select", name], capture_output=True, text=True, timeout=120,
                             env=dict(os.environ, HMC_FILES_LOCATION=self.args.owner_hmc_dir))
        self.slog(f"  owner: account select {name}: rc={sel.returncode} {sel.stdout.strip()[-200:]}")
        mode = self.render_used or "xvfb-egl"
        cmd, env = self.client_cmd(mode, self.args.owner_hmc_dir)
        cmd = [c.replace(self.args.client_jvm, "-Xmx1500M -Xms512M") for c in cmd]
        srv_start = self.server_log().size()
        self.owner_runs += 1
        self.owner = Proc("owner", cmd, Path(self.args.owner_game_dir), self.out / f"owner-client-{self.owner_runs}.log",
                          env=env, echo=self.args.echo)
        t0 = now()
        rx = re.compile(rf"\]: (?:System chat: )?{re.escape(name)} joined the game")
        while now() - t0 < self.args.join_timeout:
            if self.server_log().find(rx, srv_start):
                self.slog(f"  owner {name} joined after {now() - t0:.0f}s")
                time.sleep(3)
                return
            other = self.server_log().find(r"\]: (?:System chat: )?(\S+) joined the game", srv_start)
            if other and other[1].group(1) != name:
                raise StepFailure(f"owner client joined as {other[1].group(1)!r}, not {name!r}")
            if not self.owner.alive():
                raise StepFailure(f"owner client exited with {self.owner.p.returncode} before joining")
            time.sleep(0.5)
        raise StepFailure(f"owner client {name} did not join within {self.args.join_timeout:.0f}s")

    def owner_offline(self) -> None:
        if not self.owner:
            return
        srv_start = self.server_log().size()
        self.owner.write("quit")
        self.owner.kill(grace=10)
        name = re.escape(self.args.owner_name)
        t0 = now()
        while now() - t0 < 30:
            if self.server_log().find(rf"\b{name}(?: \(.*?\))? (?:lost connection|left the game)", srv_start):
                break
            time.sleep(0.5)
        self.slog(f"  owner {self.args.owner_name} offline")
        self.owner = None
        time.sleep(2)

    def shutdown(self) -> None:
        if self.owner:
            self.owner.kill(grace=5)
        if self.client:
            self.client.write("quit")
            self.client.kill(grace=15)
        if self.server:
            if self.server.alive():
                self.server.write("stop")
                try:
                    self.server.p.wait(timeout=60)
                except subprocess.TimeoutExpired:
                    pass
            self.server.kill()
        if self.rcon:
            self.rcon.close()
        if self.xvfb:
            self.xvfb.kill(grace=2)
        self.collect_client_files()
        self.collect_server_files()
        og = Path(self.args.owner_game_dir) if self.args.owner_game_dir else None
        if og and og.exists():
            for rel in ("logs", "crash-reports"):
                if (og / rel).exists():
                    shutil.copytree(og / rel, self.out / "owner-client" / rel, dirs_exist_ok=True)

    def write_summary(self) -> int:
        allres = self.pre + self.results
        failed = [r for r in allres if r["status"] == FAIL]
        overall = FAIL if failed or not self.results else PASS
        lines = [
            f"{self.args.label} summary  ({_dt.datetime.now(_dt.timezone.utc).isoformat(timespec='seconds')})",
            f"commit: {os.environ.get('GITHUB_SHA', 'local')}  ref: {os.environ.get('GITHUB_REF_NAME', '-')}",
            f"minecraft {self.args.mc}  fabric-loader {self.args.loader}  username {self.args.username}"
            f" (joined as {self.joined_name})",
            f"render mode used: {self.render_used}  attempts: {'; '.join(self.attempts) or '-'}",
            "mods:",
        ]
        for e in self.mods:
            lines.append(f"  {e['role']:<11} {e['status']:<11} {e.get('id') or '-'} {e.get('version') or ''}"
                         f"  [{e['source']}] {e['desc']}")
        lines.append("")
        for r in allres:
            dots = "." * max(2, 34 - len(f"{r['id']} {r['name']}"))
            reason = f" -- {r['reason']}" if r.get("reason") else ""
            lines.append(f"{r['id']} {r['name']} {dots} {r['status']} ({r.get('duration', 0)}s){reason}")
        lines.append("")
        lines.append(f"RESULT: {overall}")
        text = "\n".join(lines) + "\n"
        (self.out / "summary.txt").write_text(text, encoding="utf-8")
        (self.out / "results.json").write_text(json.dumps({
            "label": self.args.label, "summary_head": lines[:4 + len(self.mods) + 1],
            "result": overall, "render_mode": self.render_used, "attempts": self.attempts,
            "joined_as": self.joined_name, "mods": self.mods, "results": allres}, indent=2) + "\n",
            encoding="utf-8")
        print(text, flush=True)
        gh_summary = os.environ.get("GITHUB_STEP_SUMMARY")
        if gh_summary:
            with open(gh_summary, "a", encoding="utf-8") as fh:
                fh.write(f"## {self.args.label}\n\n```\n" + text + "```\n")
        return 0 if overall == PASS else 1


# --------------------------------------------------------------------------------------
# sharding


def plan_shards(cfg: dict, only: str, baseline: bool) -> list[dict]:
    """Matrix entries for the parallel E2E jobs. Every scenario names its shard in scenarios.json
    ('shard'); S0 and the LOG scan run in every shard anyway, so they are not listed."""
    wanted = None if only in ("", "all") else {s.strip() for s in only.split(",") if s.strip()}
    order: list[str] = []
    groups: dict[str, list[str]] = {}
    owner: dict[str, bool] = {}
    for sc in cfg["scenarios"]:
        sid = sc["id"]
        if sid == "S0" or (wanted is not None and sid not in wanted):
            continue
        shard = sc.get("shard", "misc")
        if shard not in groups:
            order.append(shard)
            groups[shard] = []
        groups[shard].append(sid)
        owner[shard] = owner.get(shard, False) or "owner-client" in sc.get("requires", [])
    matrix = [{"name": n, "only": ",".join(groups[n]), "owner": owner[n], "exclude": ""} for n in order]
    if not matrix:
        matrix = [{"name": "smoke", "only": "S0", "owner": False, "exclude": ""}]
    if baseline:
        matrix.append({"name": "baseline", "only": "S0", "owner": False, "exclude": "farmbot"})
    return matrix


def aggregate(results_dir: Path, plan: list[dict], out: Path) -> int:
    """Merge the results.json of every shard (results_dir/<artifact>/results.json) into one summary."""
    found: dict[str, dict] = {}
    for f in sorted(results_dir.glob("*/results.json")):
        try:
            data = json.loads(f.read_text(encoding="utf-8"))
        except ValueError:
            continue
        shard = f.parent.name.removeprefix("e2e-shard-")
        found[shard] = data
    lines = [f"FarmBot E2E summary (sharded)  ({_dt.datetime.now(_dt.timezone.utc).isoformat(timespec='seconds')})",
             f"commit: {os.environ.get('GITHUB_SHA', 'local')}  ref: {os.environ.get('GITHUB_REF_NAME', '-')}", ""]
    rows: list[dict] = []
    failed = False
    for entry in plan:
        name = entry["name"]
        data = found.get(name)
        head = f"[shard {name}] scenarios: S0 {entry['only'] if entry['only'] != 'S0' else ''}".rstrip()
        if entry.get("owner"):
            head += " (+ owner client)"
        if entry.get("exclude"):
            head += f" (without {entry['exclude']})"
        lines.append(head)
        if data is None:
            failed = True
            lines.append("  NO RESULTS - the shard job did not finish (see its job log / artifact)")
            rows.append({"id": f"SHARD-{name}", "name": "shard finished", "status": FAIL, "shard": name,
                         "reason": "no results.json", "duration": 0})
            lines.append("")
            continue
        for h in data.get("summary_head", [])[2:]:
            lines.append("  " + h)
        for r in data.get("results", []):
            r = dict(r, shard=name)
            rows.append(r)
            if r["status"] == FAIL:
                failed = True
            dots = "." * max(2, 34 - len(f"{r['id']} {r['name']}"))
            reason = f" -- {r['reason']}" if r.get("reason") else ""
            lines.append(f"  {r['id']} {r['name']} {dots} {r['status']} ({r.get('duration', 0)}s){reason}")
        lines.append(f"  shard result: {data.get('result')}")
        lines.append("")
    lines.append("Scenario table (S0 and LOG once per shard):")
    for r in rows:
        if r["id"] in ("S0", "LOG") or r["id"].startswith(("PRE-", "SHARD-")):
            label = f"{r['id']}@{r['shard']}"
        else:
            label = r["id"]
        lines.append(f"  {label:<18} {r['status']:<8} {r.get('name', '')}")
    overall = FAIL if failed or not rows else PASS
    lines += ["", f"RESULT: {overall}"]
    text = "\n".join(lines) + "\n"
    out.mkdir(parents=True, exist_ok=True)
    (out / "summary.txt").write_text(text, encoding="utf-8")
    (out / "results.json").write_text(json.dumps({"result": overall, "plan": plan, "results": rows}, indent=2) + "\n",
                                      encoding="utf-8")
    print(text, flush=True)
    gh = os.environ.get("GITHUB_STEP_SUMMARY")
    if gh:
        with open(gh, "a", encoding="utf-8") as fh:
            fh.write("## FarmBot E2E (sharded)\n\n```\n" + text + "```\n")
    return 0 if overall == PASS else 1


# --------------------------------------------------------------------------------------
# cli


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd")

    r = sub.add_parser("run")
    here = Path(__file__).resolve().parent
    r.add_argument("--out", required=True)
    r.add_argument("--work", required=True)
    r.add_argument("--game-dir", required=True)
    r.add_argument("--candidates", required=True, help="dir with <role>.jar and <role>.status files")
    r.add_argument("--server-jar", default="")
    r.add_argument("--hmc-jar", default="")
    r.add_argument("--java", default="java")
    r.add_argument("--mc", default="26.4")
    r.add_argument("--loader", default="0.20.1")
    r.add_argument("--username", default="FarmBotTest")
    r.add_argument("--render", default="auto",
                   help="auto, or a comma separated list of: " + ", ".join(RENDER_MODES))
    r.add_argument("--only", default="all")
    r.add_argument("--exclude", default="", help="comma separated roles not to stage (e.g. farmbot)")
    r.add_argument("--scenarios", default=str(here / "scenarios.json"))
    r.add_argument("--options", default=str(here / "options.txt"))
    r.add_argument("--server-properties", default=str(here / "server.properties"))
    r.add_argument("--farmbot-config", default=str(here / "farmbot-config.json"))
    r.add_argument("--datapack", default=str(here / "datapack" / "e2e"))
    r.add_argument("--port", type=int, default=25565)
    r.add_argument("--rcon-port", type=int, default=25575)
    r.add_argument("--rcon-password", default="farmbot-e2e")
    r.add_argument("--server-mem", default="2G")
    # -Dfarmbot.e2e=true enables FarmBot's test-only commands (debug break/place/zone), used by S24
    r.add_argument("--client-jvm", default="-Xmx3G -Xms1G -Dfarmbot.e2e=true")
    r.add_argument("--server-timeout", type=float, default=300)
    r.add_argument("--join-timeout", type=float, default=420)
    r.add_argument("--display", default=":99")
    r.add_argument("--owner-hmc-dir", default="", help="HeadlessMc location of the second ('owner') client")
    r.add_argument("--owner-game-dir", default="")
    r.add_argument("--owner-name", default="Freonik")
    r.add_argument("--label", default="FarmBot E2E")
    r.add_argument("--echo", action="store_true", help="echo server/client output to stdout")
    r.add_argument("--server-cmd", type=json.loads, default=None, help="JSON argv override (tests)")
    r.add_argument("--client-cmd", type=json.loads, default=None, help="JSON argv override (tests)")

    i = sub.add_parser("inspect")
    i.add_argument("jar")

    pl = sub.add_parser("plan", help="print the shard matrix as JSON")
    pl.add_argument("--scenarios", default=str(here / "scenarios.json"))
    pl.add_argument("--only", default="all")
    pl.add_argument("--no-baseline", action="store_true")

    ag = sub.add_parser("aggregate", help="merge shard results")
    ag.add_argument("--results", required=True, help="dir with one sub-dir (artifact) per shard")
    ag.add_argument("--plan", required=True, help="matrix JSON written by 'plan'")
    ag.add_argument("--out", required=True)

    p = sub.add_parser("pick-jar")
    p.add_argument("root")
    p.add_argument("--prefer", default=None)

    args = ap.parse_args(argv)
    if args.cmd == "inspect":
        print(json.dumps(jar_facts(Path(args.jar)), indent=2))
        return 0
    if args.cmd == "plan":
        cfg = json.loads(Path(args.scenarios).read_text(encoding="utf-8"))
        print(json.dumps(plan_shards(cfg, args.only, not args.no_baseline)))
        return 0
    if args.cmd == "aggregate":
        return aggregate(Path(args.results), json.loads(Path(args.plan).read_text(encoding="utf-8")), Path(args.out))
    if args.cmd == "pick-jar":
        j = pick_jar(Path(args.root), args.prefer)
        if j is None:
            return 1
        print(j)
        return 0
    if args.cmd != "run":
        ap.print_help()
        return 2
    Path(args.out).mkdir(parents=True, exist_ok=True)
    return Session(args).run()


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
