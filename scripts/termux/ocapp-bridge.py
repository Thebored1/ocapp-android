#!/usr/bin/env python3
"""
ocapp bridge: lets the ocapp app run commands and work with files in Termux on this phone.

Listens on 127.0.0.1 only (default port 47821) and needs the pairing token on every connection.
Python standard library only. Protocol: JSON frames over WebSocket.

    ocapp-bridge            start (prints the token the first time)
    ocapp-bridge --token    print the pairing token
    ocapp-bridge --new-token  make a new token (the app must be paired again)
"""
import asyncio, base64, fnmatch, hashlib, json, os, re, secrets, shlex, signal, struct, sys, time

VERSION = 1
HOME = os.path.expanduser("~")
STATE = os.path.join(HOME, ".ocapp-bridge")
TOKEN_FILE = os.path.join(STATE, "token")
OUT_DIR = os.path.join(HOME, ".cache", "ocapp-output")   # readable with read_file (not under the token folder)
WORKDIR = os.environ.get("OCAPP_WORKDIR", os.path.join(HOME, "ocapp-work"))
PORT = int(os.environ.get("OCAPP_BRIDGE_PORT", "47821"))
MAX_FRAME = 1 << 20          # 1 MiB inbound
MAX_CONCURRENT = 3
GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

# ---------------------------------------------------------------- safety

SECRET_PARTS = (".ssh", ".gnupg", ".ocapp-bridge")
SECRET_NAME = re.compile(r"^\.env(\.\w+)?$")
APP_DATA = re.compile(r"^/data/(data|user/\d+)/dev\.ocapp")
SECRET_ENV = re.compile(r"(?im)^([A-Z0-9_]*(KEY|TOKEN|SECRET|PASSWORD|PASSWD)[A-Z0-9_]*\s*[=:]\s*)(\S.*)$")


class Refused(Exception):
    def __init__(self, code, message):
        super().__init__(message)
        self.code = code


def resolve(path, base=None):
    """Absolute, symlink-free path; relative paths start in the working directory."""
    p = os.path.expanduser(path or ".")
    if not os.path.isabs(p):
        p = os.path.join(base or WORKDIR, p)
    return os.path.realpath(p)


def check_path(real):
    parts = real.split(os.sep)
    if any(x in SECRET_PARTS for x in parts) or any(SECRET_NAME.match(x) for x in parts) or APP_DATA.match(real):
        raise Refused("denied", "Blocked: that path holds keys or private data")
    return real


def scrub(text):
    return SECRET_ENV.sub(lambda m: m.group(1) + "[hidden]", text)


def token():
    os.makedirs(STATE, mode=0o700, exist_ok=True)
    if not os.path.exists(TOKEN_FILE):
        with open(os.open(TOKEN_FILE, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w") as f:
            f.write(secrets.token_urlsafe(32))
    with open(TOKEN_FILE) as f:
        return f.read().strip()

# ---------------------------------------------------------------- minimal WebSocket server (RFC 6455)


class Socket:
    def __init__(self, reader, writer, client=False):
        self.r, self.w = reader, writer
        self.lock = asyncio.Lock()
        self.client = client   # a client masks what it sends (RFC 6455)
        self.last_rx = time.monotonic()   # any frame, pongs included: a silent socket is a dead one
        self.last_relay = time.monotonic()   # the relay's own heartbeat answer (see relay_loop)

    async def handshake(self):
        head = await asyncio.wait_for(self.r.readuntil(b"\r\n\r\n"), 10)
        lines = head.decode("latin-1").split("\r\n")
        headers = {k.strip().lower(): v.strip() for k, _, v in (l.partition(":") for l in lines[1:] if ":" in l)}
        key = headers.get("sec-websocket-key")
        if not key or "websocket" not in headers.get("upgrade", "").lower():
            self.w.write(b"HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n")
            await self.w.drain()
            return False
        accept = base64.b64encode(hashlib.sha1((key + GUID).encode()).digest()).decode()
        self.w.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                      f"Sec-WebSocket-Accept: {accept}\r\n\r\n").encode())
        await self.w.drain()
        return True

    async def recv(self):
        """Next text message, or None when the peer closed."""
        buf, opcode = b"", None
        while True:
            b1, b2 = await self.r.readexactly(2)
            self.last_rx = time.monotonic()
            fin, op = b1 & 0x80, b1 & 0x0F
            n = b2 & 0x7F
            if n == 126:
                n = struct.unpack(">H", await self.r.readexactly(2))[0]
            elif n == 127:
                n = struct.unpack(">Q", await self.r.readexactly(8))[0]
            if n + len(buf) > MAX_FRAME:
                raise Refused("too_large", "Frame too large")
            mask = await self.r.readexactly(4) if b2 & 0x80 else b"\0\0\0\0"
            data = bytearray(await self.r.readexactly(n))
            for i in range(n):
                data[i] ^= mask[i % 4]
            if op == 0x8:
                return None
            if op == 0x9:
                await self._send(0xA, bytes(data))
                continue
            if op == 0xA:
                continue
            if op in (0x1, 0x2):
                opcode, buf = op, bytes(data)
            elif op == 0x0:
                buf += bytes(data)
            if fin:
                return buf.decode("utf-8", "replace")

    async def _send(self, op, payload):
        n = len(payload)
        bit = 0x80 if self.client else 0
        head = bytes([0x80 | op]) + (bytes([bit | n]) if n < 126 else
                                     bytes([bit | 126]) + struct.pack(">H", n) if n < 65536 else
                                     bytes([bit | 127]) + struct.pack(">Q", n))
        if self.client:
            mask = secrets.token_bytes(4)
            payload = mask + bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
        async with self.lock:
            self.w.write(head + payload)
            await self.w.drain()

    async def send(self, obj):
        await self._send(0x1, json.dumps(obj, ensure_ascii=False).encode())

    def close(self):
        try:
            self.w.close()
        except Exception:
            pass

# ---------------------------------------------------------------- persistent shells


class Session:
    """A long-lived bash: cwd and variables carry over between commands."""

    def __init__(self, name):
        self.name, self.proc, self.lock = name, None, asyncio.Lock()

    async def ensure(self):
        if self.proc and self.proc.returncode is None:
            return
        self.proc = await asyncio.create_subprocess_exec(
            "bash", "--noprofile", "--norc", cwd=WORKDIR, env=child_env(),
            stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT,
            start_new_session=True)

    async def run(self, script, timeout, emit, limit):
        async with self.lock:
            await self.ensure()
            marker = "__OCAPP_DONE_" + secrets.token_hex(8)
            self.proc.stdin.write(f"{script}\nprintf '\\n{marker} %s\\n' $?\n".encode())
            await self.proc.stdin.drain()
            out, code, cut = [], None, False
            size = 0

            async def read():
                nonlocal code, size, cut
                while True:
                    line = await self.proc.stdout.readline()
                    if not line:
                        return
                    text = line.decode("utf-8", "replace")
                    if text.startswith(marker):
                        code = int(text.split()[1])
                        return
                    size += len(text)
                    out.append(text)
                    await emit("stdout", text)
            try:
                await asyncio.wait_for(read(), timeout)
                timed_out = False
            except asyncio.TimeoutError:
                timed_out = True
                self.kill()
            text = "".join(out)
            if text.endswith("\n"):
                text = text[:-1]   # the newline printed before the marker
            return code, text, timed_out

    def kill(self):
        if self.proc and self.proc.returncode is None:
            try:
                os.killpg(self.proc.pid, signal.SIGKILL)
            except Exception:
                pass
        self.proc = None


SESSIONS = {}


def child_env():
    env = dict(os.environ)
    env.setdefault("HOME", HOME)
    env["OCAPP"] = "1"
    env["TERM"] = "dumb"
    return env

# ---------------------------------------------------------------- operations


def save_full(text):
    os.makedirs(OUT_DIR, exist_ok=True)
    # Keep the newest 200 outputs.
    files = sorted((os.path.join(OUT_DIR, f) for f in os.listdir(OUT_DIR)), key=os.path.getmtime)
    for f in files[:-199]:
        try:
            os.remove(f)
        except OSError:
            pass
    path = os.path.join(OUT_DIR, time.strftime("%Y%m%d-%H%M%S-") + secrets.token_hex(3) + ".txt")
    with open(path, "w") as f:
        f.write(text)
    return path


def cut(text, limit):
    return (text, False) if len(text) <= limit else (text[:limit // 2] + "\n…\n" + text[-limit // 2:], True)


async def op_exec(args, emit):
    argv = args.get("argv") or []
    if not argv or not all(isinstance(a, str) for a in argv):
        raise Refused("bad_args", "argv must be a non-empty list of strings")
    timeout = max(1, min(600, int(args.get("timeout_ms", 60000)) / 1000))
    limit = int(args.get("max_chars", 30000))
    cwd = check_path(resolve(args["cwd"])) if args.get("cwd") else WORKDIR
    if not os.path.isdir(cwd):
        raise Refused("not_found", f"No such folder: {cwd}")
    started = time.time()
    name = args.get("session")
    if name:
        session = SESSIONS.setdefault(name, Session(name))
        script = argv[2] if len(argv) == 3 and os.path.basename(argv[0]) in ("bash", "sh") and argv[1] == "-c" else shlex.join(argv)
        if args.get("cwd"):
            script = f"cd {shlex.quote(cwd)} && {script}"
        code, out, timed_out = await session.run(script, timeout, emit, limit)
        out = scrub(out)
        shown, truncated = cut(out, limit)
        return {"code": code if code is not None else -1, "stdout": shown, "stderr": "", "session": name,
                "timed_out": timed_out, "truncated": truncated, "out_file": save_full(out) if truncated else None,
                "ms": int((time.time() - started) * 1000)}
    try:
        proc = await asyncio.create_subprocess_exec(
            *argv, cwd=cwd, env=child_env(), start_new_session=True,
            stdin=asyncio.subprocess.PIPE if args.get("stdin") is not None else asyncio.subprocess.DEVNULL,
            stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE)
    except FileNotFoundError:
        raise Refused("not_found", f"Command not found: {argv[0]} (install it with pkg install)")
    except PermissionError:
        raise Refused("denied", f"Permission denied: {argv[0]}")
    chunks = {"stdout": [], "stderr": []}

    async def pump(stream, kind):
        while True:
            data = await stream.read(4096)
            if not data:
                return
            text = data.decode("utf-8", "replace")
            chunks[kind].append(text)
            await emit(kind, text)

    async def feed():
        if args.get("stdin") is not None:
            proc.stdin.write(args["stdin"].encode())
            await proc.stdin.drain()
            proc.stdin.close()
    timed_out = False
    try:
        await asyncio.wait_for(asyncio.gather(feed(), pump(proc.stdout, "stdout"), pump(proc.stderr, "stderr"), proc.wait()), timeout)
    except asyncio.TimeoutError:
        timed_out = True
    finally:
        if proc.returncode is None:
            try:
                os.killpg(proc.pid, signal.SIGKILL)
            except Exception:
                pass
            await proc.wait()
    out, err = scrub("".join(chunks["stdout"])), scrub("".join(chunks["stderr"]))
    s_out, c1 = cut(out, limit)
    s_err, c2 = cut(err, max(2000, limit // 4))
    truncated = c1 or c2
    return {"code": proc.returncode, "stdout": s_out, "stderr": s_err, "timed_out": timed_out, "truncated": truncated,
            "out_file": save_full("stdout:\n" + out + "\n\nstderr:\n" + err) if truncated else None,
            "ms": int((time.time() - started) * 1000)}


def op_read(args):
    path = check_path(resolve(args.get("path")))
    if os.path.isdir(path):
        raise Refused("is_dir", f"{path} is a folder; use glob to list it")
    if not os.path.exists(path):
        raise Refused("not_found", f"No such file: {path}")
    with open(path, "rb") as f:
        raw = f.read(20 << 20)
    if b"\0" in raw[:8000]:
        raise Refused("binary", f"{path} is a binary file ({os.path.getsize(path)} bytes)")
    text = raw.decode("utf-8", "replace")
    start = max(0, int(args.get("offset", 0)))
    limit = int(args.get("max_chars", 30000))
    end = min(len(text), start + limit)
    return {"path": path, "text": text[start:end], "offset": start, "end": end, "total": len(text)}


def op_write(args):
    path = check_path(resolve(args.get("path")))
    mode = args.get("mode", "overwrite")
    if mode == "create" and os.path.exists(path):
        raise Refused("exists", f"{path} already exists")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "a" if mode == "append" else "w") as f:
        f.write(args.get("content", ""))
    return {"path": path, "bytes": os.path.getsize(path)}


def op_edit(args):
    path = check_path(resolve(args.get("path")))
    if not os.path.isfile(path):
        raise Refused("not_found", f"No such file: {path}")
    with open(path) as f:
        text = f.read()
    old, new, want = args.get("old", ""), args.get("new", ""), int(args.get("occurrences", 1))
    found = text.count(old) if old else 0
    if found == 0:
        raise Refused("no_match", "old_string wasn't found; read the file and copy the text exactly")
    if found != want:
        raise Refused("ambiguous", f"old_string matches {found} times, expected {want}; add surrounding lines or set occurrences")
    with open(path, "w") as f:
        f.write(text.replace(old, new))
    return {"path": path, "replaced": found}


SKIP_DIRS = {".git", "node_modules", "__pycache__", ".gradle", "build", ".cache"}


def walk(root):
    for dirpath, dirs, files in os.walk(root):
        dirs[:] = [d for d in dirs if d not in SKIP_DIRS and d not in SECRET_PARTS]
        for f in files:
            yield os.path.join(dirpath, f)


def op_glob(args):
    import pathlib
    root = check_path(resolve(args.get("path")))
    pattern = args.get("pattern", "*")
    hits = []
    for p in pathlib.Path(root).glob(pattern):
        parts = set(p.relative_to(root).parts)
        if p.is_file() and not parts & SKIP_DIRS and not parts & set(SECRET_PARTS):
            hits.append(str(p))
        if len(hits) > 20000:
            break
    hits.sort(key=lambda p: os.path.getmtime(p) if os.path.exists(p) else 0, reverse=True)
    n = int(args.get("max", 200))
    return {"paths": [os.path.relpath(p, WORKDIR) if p.startswith(WORKDIR + "/") else p for p in hits[:n]], "more": max(0, len(hits) - n)}


def op_grep(args):
    root = check_path(resolve(args.get("path")))
    flags = re.IGNORECASE if args.get("ignore_case") else 0
    pat = args.get("pattern", "")
    rx = re.compile(pat if args.get("regex") else re.escape(pat), flags)
    only = args.get("glob")
    n, skip = int(args.get("max", 200)), int(args.get("offset", 0))
    matches, total = [], 0
    files = [root] if os.path.isfile(root) else walk(root)
    for p in files:
        if only and not fnmatch.fnmatch(os.path.basename(p), only):
            continue
        try:
            with open(p, "rb") as f:
                raw = f.read(5 << 20)
        except OSError:
            continue
        if b"\0" in raw[:8000]:
            continue
        shown = os.path.relpath(p, WORKDIR) if p.startswith(WORKDIR + "/") else p
        for i, line in enumerate(raw.decode("utf-8", "replace").splitlines(), 1):
            if rx.search(line):
                total += 1
                if skip < total <= skip + n:
                    matches.append(f"{shown}:{i}: {line[:300]}")
    return {"matches": matches, "more": max(0, total - skip - len(matches))}


def op_stat(args):
    path = check_path(resolve(args.get("path")))
    if not os.path.exists(path):
        raise Refused("not_found", f"No such file: {path}")
    st = os.stat(path)
    import mimetypes
    return {"path": path, "real": os.path.realpath(path), "size": st.st_size, "dir": os.path.isdir(path),
            "mtime": int(st.st_mtime * 1000), "mime": mimetypes.guess_type(path)[0] or "application/octet-stream"}


def op_read_bytes(args):
    """A slice of any file as base64, so the app can open or download what the model made."""
    path = check_path(resolve(args.get("path")))
    if not os.path.isfile(path):
        raise Refused("not_found", f"No such file: {path}")
    size = os.path.getsize(path)
    start = max(0, int(args.get("offset", 0)))
    n = max(1, min(int(args.get("length", 512 << 10)), 1 << 20))
    with open(path, "rb") as f:
        f.seek(start)
        chunk = f.read(n)
    import base64
    return {"path": os.path.realpath(path), "size": size, "offset": start, "data": base64.b64encode(chunk).decode()}


def op_info(_):
    return {"workdir": WORKDIR, "home": HOME, "version": VERSION, "sessions": sorted(SESSIONS)}

# ---------------------------------------------------------------- live feed (what the model does, printed in the Termux tab)

DIM, CYAN, GREEN, RED, YELLOW, RESET = "\033[2m", "\033[36m", "\033[32m", "\033[31m", "\033[33m", "\033[0m"


def feed(text):
    sys.stdout.write(text)
    sys.stdout.flush()


def feed_start(op, args):
    t = time.strftime("%H:%M:%S")
    if op == "exec":
        argv = args.get("argv") or []
        cmd = argv[2] if len(argv) == 3 and os.path.basename(argv[0]) in ("bash", "sh") and argv[1] == "-c" else shlex.join(argv)
        where = f" {DIM}(in {args['cwd']}){RESET}" if args.get("cwd") else ""
        sess = f" {DIM}[{args['session']}]{RESET}" if args.get("session") else ""
        feed(f"\n{DIM}{t}{RESET} {CYAN}$ {cmd}{RESET}{where}{sess}\n")
    else:
        detail = {"read": lambda a: a.get("path"), "write": lambda a: f"{a.get('path')} ({len(a.get('content', ''))} chars, {a.get('mode', 'overwrite')})",
                  "edit": lambda a: a.get("path"), "glob": lambda a: a.get("pattern"), "grep": lambda a: repr(a.get("pattern")),
                  "stat": lambda a: a.get("path"), "read_bytes": lambda a: a.get("path")}.get(op, lambda a: "")(args)
        feed(f"{DIM}{t}{RESET} {YELLOW}{op}{RESET} {detail}\n")


def feed_end(op, data=None, error=None):
    if error:
        feed(f"{RED}  ✗ {error}{RESET}\n")
    elif op == "exec" and data is not None:
        code = data.get("code")
        mark = f"{YELLOW}timed out{RESET}" if data.get("timed_out") else (f"{GREEN}exit 0{RESET}" if code == 0 else f"{RED}exit {code}{RESET}")
        feed(f"{DIM}  → {RESET}{mark}{DIM} · {data.get('ms', 0)} ms{RESET}\n")

# ---------------------------------------------------------------- connection


async def serve(reader, writer):
    peer = writer.get_extra_info("peername")
    if not peer or peer[0] not in ("127.0.0.1", "::1"):
        writer.close()
        return
    ws = Socket(reader, writer)
    try:
        if not await ws.handshake():
            return
        first = json.loads(await asyncio.wait_for(ws.recv(), 10) or "{}")
        if first.get("op") != "auth" or not secrets.compare_digest(str((first.get("args") or {}).get("token", "")), token()):
            await ws.send({"v": VERSION, "id": 0, "ok": False, "error": {"code": "bad_token", "message": "Wrong pairing token"}})
            return
        await ws.send({"v": VERSION, "id": 0, "ok": True, "data": op_info(None)})
        print(f"[{time.strftime('%H:%M:%S')}] ocapp connected", flush=True)
        await session(ws, local=True)
    except (asyncio.IncompleteReadError, ConnectionError, asyncio.TimeoutError):
        pass
    except Refused:
        pass
    finally:
        ws.close()


async def session(ws, local):
    """Serves requests on an authenticated connection: the app (local) or the website (through the relay)."""
    if True:
        running = {}
        slots = asyncio.Semaphore(MAX_CONCURRENT)

        async def handle(fid, op, args):
            shown = [0]

            async def emit(kind, text):
                # The tab shows up to 4,000 characters per command (keys hidden); the model still gets all of it.
                if shown[0] < 4000:
                    part = scrub(text[:4000 - shown[0]])
                    shown[0] += len(text)
                    feed(part if kind == "stdout" else f"{RED}{part}{RESET}")
                    if shown[0] >= 4000:
                        feed(f"\n{DIM}  … more output (the assistant sees all of it){RESET}\n")
                await ws.send({"v": VERSION, "id": fid, "event": kind, "data": text})
            if op != "info":
                feed_start(op, args)
            try:
                if op == "exec":
                    async with slots:
                        data = await op_exec(args, emit)
                elif op in SYNC_OPS:
                    data = await asyncio.get_running_loop().run_in_executor(None, SYNC_OPS[op], args)
                else:
                    raise Refused("unknown_op", f"Unknown operation {op}")
                feed_end(op, data)
                await ws.send({"v": VERSION, "id": fid, "ok": True, "data": data})
            except Refused as e:
                feed_end(op, error=str(e))
                await ws.send({"v": VERSION, "id": fid, "ok": False, "error": {"code": e.code, "message": str(e)}})
            except asyncio.CancelledError:
                await ws.send({"v": VERSION, "id": fid, "ok": False, "error": {"code": "cancelled", "message": "Stopped"}})
            except Exception as e:
                await ws.send({"v": VERSION, "id": fid, "ok": False, "error": {"code": "error", "message": f"{type(e).__name__}: {e}"}})
            finally:
                running.pop(fid, None)

        while True:
            text = await ws.recv()
            if text is None:
                break
            try:
                f = json.loads(text)
            except ValueError:
                continue
            if "relay" in f:
                # The relay's answer to our heartbeat; "gone" means it no longer holds this connection.
                if f["relay"] == "pong":
                    ws.last_relay = time.monotonic()
                else:
                    break
                continue
            fid, op, args = f.get("id"), f.get("op"), f.get("args") or {}
            if op == "ping":
                await ws.send({"v": VERSION, "id": fid, "ok": True, "data": {}})
            elif op == "cancel":
                t = running.get(args.get("target"))
                if t:
                    t.cancel()
            elif op == "set_relay":
                # Only the phone app (local, token-authenticated) may point the bridge at the relay.
                if local:
                    set_relay(args.get("url"), args.get("key"))
                    if fid:
                        await ws.send({"v": VERSION, "id": fid, "ok": True, "data": {"relay": bool(args.get("key"))}})
                elif fid:
                    await ws.send({"v": VERSION, "id": fid, "ok": False, "error": {"code": "denied", "message": "Not allowed over the relay"}})
            elif op == "kill":
                s = SESSIONS.pop(args.get("session"), None)
                if s:
                    s.kill()
                if fid:
                    await ws.send({"v": VERSION, "id": fid, "ok": True, "data": {}})
            elif fid:
                running[fid] = asyncio.create_task(handle(fid, op, args))
        for t in running.values():
            t.cancel()


# ---------------------------------------------------------------- relay (website → phone)

RELAY_FILE = os.path.join(STATE, "relay.json")
RELAY_WAKE = None   # set in main(): an asyncio.Event to reconnect after the settings change


def relay_config():
    try:
        with open(RELAY_FILE) as f:
            c = json.load(f)
        return (c["url"], c["key"]) if c.get("url") and c.get("key") else None
    except (OSError, ValueError, KeyError):
        return None


def set_relay(url, key):
    os.makedirs(STATE, mode=0o700, exist_ok=True)
    if url and key:
        with open(os.open(RELAY_FILE, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w") as f:
            json.dump({"url": url, "key": key}, f)
    elif os.path.exists(RELAY_FILE):
        os.remove(RELAY_FILE)
    if RELAY_WAKE:
        RELAY_WAKE.set()


async def relay_connect(url, key):
    """Opens the outgoing WebSocket to the Worker's relay; the key goes in Sec-WebSocket-Protocol."""
    import ssl, urllib.parse
    u = urllib.parse.urlparse(url)
    port = u.port or (443 if u.scheme == "wss" else 80)
    reader, writer = await asyncio.wait_for(asyncio.open_connection(
        u.hostname, port, ssl=ssl.create_default_context() if u.scheme == "wss" else None, server_hostname=u.hostname if u.scheme == "wss" else None), 15)
    nonce = base64.b64encode(secrets.token_bytes(16)).decode()
    path = (u.path or "/") + (("?" + u.query) if u.query else "")
    writer.write((f"GET {path} HTTP/1.1\r\nHost: {u.hostname}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                  f"Sec-WebSocket-Key: {nonce}\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Protocol: ocapp, {key}\r\n"
                  f"User-Agent: ocapp-bridge\r\n\r\n").encode())
    await writer.drain()
    head = await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"), 15)
    status = head.split(b"\r\n", 1)[0].decode("latin-1")
    if " 101 " not in status + " ":
        writer.close()
        raise ConnectionError(f"relay refused: {status}")
    return Socket(reader, writer, client=True)


async def relay_loop():
    """Keeps the website's way in open while a relay key is set; reconnects with backoff."""
    backoff = 1
    while True:
        cfg = relay_config()
        if not cfg:
            RELAY_WAKE.clear()
            await RELAY_WAKE.wait()
            continue
        try:
            ws = await relay_connect(*cfg)
            print(f"[{time.strftime('%H:%M:%S')}] website relay connected", flush=True)
            backoff = 1
            RELAY_WAKE.clear()
            task = asyncio.create_task(session(ws, local=False))
            wake = asyncio.create_task(RELAY_WAKE.wait())

            async def keepalive():
                # Every 20 s a heartbeat the relay itself answers. Cloudflare's edge answers plain
                # WebSocket pings even after the relay has lost this connection (seen 2026-12-19: the
                # bridge sat "connected" for an hour while the website was told the phone was offline),
                # so only the relay's answer counts: none for 50 s means reconnect.
                while True:
                    await asyncio.sleep(20)
                    if time.monotonic() - ws.last_relay > 50:
                        print(f"[{time.strftime('%H:%M:%S')}] website relay not answering for 50 s, reconnecting", flush=True)
                        return
                    await asyncio.wait_for(ws.send({"relay": "ping"}), 10)
            beat = asyncio.create_task(keepalive())
            done, _ = await asyncio.wait({task, wake, beat}, return_when=asyncio.FIRST_COMPLETED)
            for t in (task, wake, beat):
                if not t.done():
                    t.cancel()
            ws.close()
            print(f"[{time.strftime('%H:%M:%S')}] website relay closed", flush=True)
            if wake in done:
                continue   # new settings from the app: reconnect straight away
        except Exception as e:   # anything: the relay must never stop retrying
            print(f"[{time.strftime('%H:%M:%S')}] website relay: {e}", flush=True)
        await asyncio.sleep(backoff)
        backoff = min(backoff * 2, 15)


SYNC_OPS = {"read": op_read, "write": op_write, "edit": op_edit, "glob": op_glob, "grep": op_grep, "stat": op_stat, "read_bytes": op_read_bytes, "info": op_info}


def storage_links():
    """~/storage/shared, downloads, … like termux-setup-storage, once Termux has storage access."""
    shared = "/storage/emulated/0"
    if not os.access(shared, os.R_OK):
        return
    base = os.path.join(HOME, "storage")
    os.makedirs(base, exist_ok=True)
    for name, target in (("shared", ""), ("downloads", "Download"), ("dcim", "DCIM"), ("pictures", "Pictures"),
                         ("music", "Music"), ("movies", "Movies"), ("documents", "Documents")):
        link = os.path.join(base, name)
        if not os.path.lexists(link):
            try:
                os.symlink(os.path.join(shared, target) if target else shared, link)
            except OSError:
                pass


async def main():
    os.makedirs(WORKDIR, exist_ok=True)
    # Keep the feed log small: start it fresh when it passes 1 MB.
    log = os.path.join(HOME, ".ocapp-bridge.log")
    try:
        if os.path.getsize(log) > (1 << 20):
            open(log, "w").close()
    except OSError:
        pass
    storage_links()
    tok = token()
    try:
        server = await asyncio.start_server(serve, "127.0.0.1", PORT)
    except OSError as e:
        if e.errno != 98:
            raise
        print(f"Port {PORT} is in use: the bridge is probably already running (or set OCAPP_BRIDGE_PORT to another port).")
        if PAIR:
            await open_pairing(tok)
        return
    print(f"ocapp bridge on 127.0.0.1:{PORT} · working directory {WORKDIR}")
    if "--feed" not in sys.argv:
        print("Pairing token (paste it into ocapp → Settings → Termux bridge):")
        print(f"  {tok}")
    else:
        print("Started by ocapp. Everything the assistant runs or reads shows here as it happens.")
    print("Keep Termux open in the background. Ctrl+C stops the bridge.", flush=True)
    if PAIR:
        await open_pairing(tok)
    global RELAY_WAKE
    RELAY_WAKE = asyncio.Event()
    asyncio.create_task(relay_loop())
    async with server:
        await server.serve_forever()


async def open_pairing(tok):
    if True:
        # Hand the token straight to the app (it asks before saving it).
        link = f"dev.ocapp://bridge?token={tok}"
        for cmd in (["am", "start", "-a", "android.intent.action.VIEW", "-d", link], ["termux-open-url", link]):
            try:
                proc = await asyncio.create_subprocess_exec(*cmd, stdout=asyncio.subprocess.DEVNULL, stderr=asyncio.subprocess.DEVNULL)
                if await proc.wait() == 0:
                    print("Opened ocapp to pair: tap Pair there.", flush=True)
                    break
            except FileNotFoundError:
                continue


PAIR = "--pair" in sys.argv

if __name__ == "__main__":
    if "--token" in sys.argv:
        print(token())
    elif "--new-token" in sys.argv:
        if os.path.exists(TOKEN_FILE):
            os.remove(TOKEN_FILE)
        print(token())
    else:
        try:
            asyncio.run(main())
        except KeyboardInterrupt:
            pass
