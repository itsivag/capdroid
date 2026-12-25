"""
The phone's own authority, and the relay that uses it.

Some company networks re-sign websites. The Mac trusts their authority and the phone does not, as an emulator does not. The browser
therefore connects through this relay. It looks at every site first:
- the phone itself can check the site: the bytes go through untouched, and the relay cannot read them;
- only the Mac trusts it (macOS decides, for this name): the network has re-signed it. The relay signs it again with the phone's own
  authority, which is made on this Mac, for this phone, and which only the phone's browser knows;
- nobody trusts it: the bytes go through untouched too, and the browser shows its warning.
Nothing is written down but the authority. It listens on this Mac only.

Every connection goes out through the program capdroid-dial, never from here: a company's network filter may leave out what Python
connects to, and the relay must not lead the browser around it. Without that program there is no relay.
"""
import asyncio
import hashlib
import os
import re
import ssl
import subprocess
import tempfile
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

REMEMBER = 600  # seconds that a site goes straight through before it is looked at again
PATIENCE = 20
CHUNK = 65536


def openssl(*args, data=b""):
    done = subprocess.run(["/usr/bin/openssl", *map(str, args)], input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if done.returncode:
        raise OSError("openssl: " + done.stderr.decode(errors="replace").strip()[-200:])
    return done.stdout


def private(path, data):
    """Only this Mac user may read it, from the first moment."""
    path.unlink(missing_ok=True)
    with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb") as f:
        f.write(data)


class Authority:
    """In a folder of its own: key.pem, and the certificate under the name that Android looks for."""

    def __init__(self, folder):
        self.folder = Path(folder)
        self.key, self.certificates = self.folder / "key.pem", self.folder / "certs"
        if not self.key.is_file() or not list(self.certificates.glob("*.0")) or self.ends_soon():
            self.make()
        self.certificate = next(self.certificates.glob("*.0"))
        self.work = tempfile.TemporaryDirectory(prefix="apkbox-relay-")
        self.leaf = Path(self.work.name) / "leaf.pem"
        private(self.leaf, openssl("ecparam", "-name", "prime256v1", "-genkey", "-noout"))
        self.made, self.lock = {}, threading.Lock()

    def ends_soon(self):
        try:
            openssl("x509", "-in", next(self.certificates.glob("*.0")), "-noout", "-checkend", 90 * 86400)
            return False
        except OSError:
            return True

    def make(self):
        self.certificates.mkdir(parents=True, exist_ok=True)
        os.chmod(self.folder, 0o700)
        for old in self.certificates.glob("*.*"):
            old.unlink()
        private(self.key, openssl("ecparam", "-name", "prime256v1", "-genkey", "-noout"))
        with tempfile.TemporaryDirectory() as work:
            config = Path(work) / "config"
            config.write_text("[req]\ndistinguished_name=n\nx509_extensions=e\nprompt=no\n[n]\nO=CapDroid\nCN=This CapDroid phone only\n"
                              "[e]\nbasicConstraints=critical,CA:TRUE,pathlen:0\nkeyUsage=critical,keyCertSign\nsubjectKeyIdentifier=hash\n")
            pem = openssl("req", "-x509", "-new", "-sha256", "-key", self.key, "-days", 3650, "-config", config,
                          "-set_serial", "0x" + os.urandom(15).hex())
        name = openssl("x509", "-noout", "-subject_hash_old", data=pem).decode().strip()
        (self.certificates / f"{name}.0").write_bytes(pem)

    def context(self, host, protocol):
        """What the relay shows the browser for this site."""
        with self.lock:
            files = self.made.get(host)
            if not files or files[1] < time.time():
                files = self.made[host] = (self.sign(host), time.time() + 86400)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.minimum_version = ssl.TLSVersion.TLSv1_2
        context.load_cert_chain(files[0], self.leaf)
        if protocol:
            context.set_alpn_protocols([protocol])
        return context

    def sign(self, host):
        base = Path(self.work.name) / hashlib.sha256(host.encode()).hexdigest()[:24]
        kind = "IP" if re.fullmatch(r"[0-9.]+|.*:.*", host) else "DNS"
        base.with_suffix(".ext").write_text(f"subjectAltName={kind}:{host}\nbasicConstraints=critical,CA:FALSE\n"
                                            "keyUsage=critical,digitalSignature\nextendedKeyUsage=serverAuth\nauthorityKeyIdentifier=keyid\n")
        request = openssl("req", "-new", "-key", self.leaf, "-subj", "/O=CapDroid")
        pem = openssl("x509", "-req", "-sha256", "-CA", self.certificate, "-CAkey", self.key, "-days", 30, "-extfile", base.with_suffix(".ext"),
                      "-set_serial", "0x" + os.urandom(15).hex(), data=request)
        base.with_suffix(".pem").write_bytes(pem)
        return base.with_suffix(".pem")


def mac_trusts(host, chain):
    """What macOS says about these certificates for this name."""
    with tempfile.TemporaryDirectory() as work:
        args = []
        for n, der in enumerate(chain):
            (Path(work) / f"{n}.pem").write_text(ssl.DER_cert_to_PEM_cert(der))
            args += ["-c", f"{work}/{n}.pem"]
        return subprocess.run(["/usr/bin/security", "verify-cert", *args, "-p", "ssl", "-n", host, "-q"], stdin=subprocess.DEVNULL,
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=15).returncode == 0


def handshakes(raw):
    """The messages (kind, body) of a TLS handshake that are not encrypted yet."""
    joined, at = b"", 0
    while at + 5 <= len(raw) and raw[at] == 22:
        size = int.from_bytes(raw[at + 3:at + 5], "big")
        joined += raw[at + 5:at + 5 + size]
        at += 5 + size
    at = 0
    while at + 4 <= len(joined):
        size = int.from_bytes(joined[at + 1:at + 4], "big")
        if at + 4 + size > len(joined):
            return
        yield joined[at], joined[at + 4:at + 4 + size]
        at += 4 + size


def certificates(raw):
    for kind, body in handshakes(raw):
        if kind == 11:
            found, at = [], 3
            while at + 3 <= len(body):
                size = int.from_bytes(body[at:at + 3], "big")
                found.append(body[at + 3:at + 3 + size])
                at += 3 + size
            return found
    return []


def protocols(hello):
    """What the browser wants to speak on this connection: h2 or not. A web socket asks for http/1.1 only."""
    for kind, body in handshakes(hello):
        if kind != 1:
            continue
        at = 34
        at += 1 + body[at]
        at += 2 + int.from_bytes(body[at:at + 2], "big")
        at += 1 + body[at] + 2
        while at + 4 <= len(body):
            name, size = int.from_bytes(body[at:at + 2], "big"), int.from_bytes(body[at + 2:at + 4], "big")
            if name == 16:
                names, i = [], at + 6
                while i < at + 4 + size:
                    names.append(body[i + 1:i + 1 + body[i]].decode("latin-1"))
                    i += 1 + body[i]
                return [n for n in names if n in ("h2", "http/1.1")]
            at += 4 + size
    return []


class Secure:
    """TLS over a connection, with the first bytes from the other side kept for a look."""

    def __init__(self, reader, writer, context, server=False, name=None, early=b""):
        self.reader, self.writer = reader, writer
        self.from_net, self.to_net, self.seen = ssl.MemoryBIO(), ssl.MemoryBIO(), b""
        self.tls = context.wrap_bio(self.from_net, self.to_net, server_side=server, server_hostname=name)
        self.from_net.write(early)

    async def flush(self):
        data = self.to_net.read()
        if data:
            self.writer.write(data)
            await self.writer.drain()

    async def do(self, what, *args):
        while True:
            try:
                result = what(*args)
                await self.flush()
                return result
            except ssl.SSLWantReadError:
                await self.flush()
                data = await self.reader.read(CHUNK)
                if not data:
                    self.from_net.write_eof()
                    raise ConnectionError("closed")
                if self.seen is not None:
                    self.seen += data
                self.from_net.write(data)

    async def handshake(self):
        await asyncio.wait_for(self.do(self.tls.do_handshake), PATIENCE)
        seen, self.seen = self.seen, None
        return seen

    async def read(self):
        try:
            return await self.do(self.tls.read, CHUNK)
        except (ConnectionError, ssl.SSLError):
            return b""

    async def write(self, data):
        await self.do(self.tls.write, data)

    async def end(self):
        try:
            self.tls.unwrap()
        except (ssl.SSLError, ValueError):
            pass
        await self.flush()
        if self.writer.can_write_eof():
            self.writer.write_eof()


class Plain:
    def __init__(self, reader, writer):
        self.reader, self.writer = reader, writer

    async def read(self):
        return await self.reader.read(CHUNK)

    async def write(self, data):
        self.writer.write(data)
        await self.writer.drain()

    async def end(self):
        if self.writer.can_write_eof():
            self.writer.write_eof()


class Relay:
    def __init__(self, folder, known, dial, log=lambda text: None, trusted=mac_trusts):
        """known: folders with the certificates that the phone's browser trusts anyway. dial: the program capdroid-dial."""
        self.authority, self.log, self.trusted = Authority(folder), log, trusted
        self.known, self.straight, self.verdicts = known, {}, {}
        self.workers = ThreadPoolExecutor(max_workers=8)
        self.door = f"{self.authority.work.name}/dial"
        self.dial = subprocess.Popen([str(dial), self.door], stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for _ in range(200):
            if os.path.exists(self.door):
                break
            time.sleep(0.01)
        else:
            raise OSError("capdroid-dial does not answer")
        self.loop = asyncio.new_event_loop()
        ready = threading.Event()
        threading.Thread(target=self.run, args=(ready,), daemon=True, name="relay").start()
        ready.wait()

    def run(self, ready):
        asyncio.set_event_loop(self.loop)
        server = self.loop.run_until_complete(asyncio.start_server(self.serve, "127.0.0.1", 0))
        self.port = server.sockets[0].getsockname()[1]
        ready.set()
        self.loop.run_forever()

    def close(self):
        self.loop.call_soon_threadsafe(self.loop.stop)
        self.workers.shutdown(wait=False)
        self.dial.stdin.close()
        self.authority.work.cleanup()

    def work(self, what, *args):
        return self.loop.run_in_executor(self.workers, what, *args)

    async def serve(self, reader, writer):
        opened = [writer]
        try:
            head = await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"), PATIENCE)
            asked = re.match(rb"CONNECT \[?([^\s\]]+?)\]?:(\d+) HTTP/1", head)
            page = re.match(rb"([A-Z]+) http://(?:\[([^\s\]/]+)\]|([^\s:/?]+))(?::(\d+))?([^\s]*) (HTTP/1\.\d\r\n)", head)
            if not asked and not page:
                writer.write(b"HTTP/1.1 400 Bad request\r\nContent-Length: 0\r\n\r\n")
                return
            host = (asked.group(1) if asked else page.group(2) or page.group(3)).decode("latin-1").lower()
            port = int(asked.group(2) if asked else page.group(4) or 80)
            if not re.fullmatch(r"[a-z0-9._:-]+", host):
                raise ConnectionError("bad name")
            if host == "relay.apkbox.invalid":   # Certs.java asks for this until it gets it: then the browser uses the relay
                page = b"<title>apkbox</title>"
                writer.write(b"HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nCache-Control: no-store\r\nConnection: close\r\nContent-Length: %d\r\n\r\n" % len(page) + page)
                await writer.drain()
            elif asked:
                await self.carry(host, port, reader, writer, opened)
            else:   # not encrypted: passed on as the browser would send it itself, one request to a connection
                rest = re.sub(rb"(?im)^(proxy-)?connection:.*\r\n", b"", head[page.end():])
                where = page.group(5) if page.group(5)[:1] == b"/" else b"/" + page.group(5)
                await self.plain(host, port, page.group(1) + b" " + where + b" " + page.group(6) + b"Connection: close\r\n" + rest, reader, writer, opened)
        except (OSError, asyncio.TimeoutError, asyncio.IncompleteReadError, asyncio.LimitOverrunError, EOFError):
            pass
        finally:
            for one in opened:
                one.close()

    async def connect(self, host, port, opened):
        reader, writer = await asyncio.open_unix_connection(self.door)
        opened.append(writer)
        writer.write(f"{host} {port}\n".encode())
        if await asyncio.wait_for(reader.read(1), PATIENCE) != b"+":
            raise ConnectionError("cannot connect")
        return reader, writer

    async def carry(self, host, port, reader, writer, opened):
        try:
            site = await self.connect(host, port, opened)
        except (OSError, asyncio.TimeoutError):
            writer.write(b"HTTP/1.1 502 Cannot connect\r\nContent-Length: 0\r\n\r\n")
            await writer.drain()
            return
        writer.write(b"HTTP/1.1 200 OK\r\n\r\n")
        await writer.drain()
        hello = await self.hello(reader)
        if hello[:1] == b"\x16" and self.straight.get((host, port), 0) < time.time():
            secure, protocol = await self.resigned(host, port, protocols(hello), opened)
            if secure:
                context = await self.work(self.authority.context, host, protocol)
                browser = Secure(reader, writer, context, server=True, early=hello)
                await browser.handshake()
                return await self.both(browser, secure)
        if hello:
            site[1].write(hello)
            await self.both(Plain(reader, writer), Plain(*site))

    async def plain(self, host, port, head, reader, writer, opened):
        try:
            site = await self.connect(host, port, opened)
        except (OSError, asyncio.TimeoutError):
            writer.write(b"HTTP/1.1 502 Cannot connect\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            await writer.drain()
            return
        site[1].write(head)
        await self.both(Plain(reader, writer), Plain(*site))

    async def hello(self, reader):
        data = await reader.read(CHUNK)
        while data[:1] == b"\x16" and len(data) < CHUNK and (len(data) < 5 or len(data) < 5 + int.from_bytes(data[3:5], "big")):
            more = await reader.read(CHUNK)
            if not more:
                break
            data += more
        return data

    async def resigned(self, host, port, wanted, opened):
        """A connection to a site that only the Mac trusts, or None if this is not one."""
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        context.check_hostname, context.verify_mode = False, ssl.CERT_NONE  # looked at below, before anything is sent
        context.minimum_version = context.maximum_version = ssl.TLSVersion.TLSv1_2  # it shows the certificates in the open
        if wanted:
            context.set_alpn_protocols(wanted)
        try:
            secure = Secure(*await self.connect(host, port, opened), context, name=host)
            chain = certificates(await secure.handshake())
        except (OSError, asyncio.TimeoutError) as e:
            self.log(f"{host}: could not be looked at: {e!r}")
            chain = []
        verdict = "straight"
        if chain and chain[0] == secure.tls.getpeercert(True):
            key = (host, hashlib.sha256(b"".join(chain)).digest())
            if self.verdicts.get(key, ("", 0))[1] < time.time():
                self.verdicts[key] = (await self.work(self.judge, host, chain), time.time() + REMEMBER)
            verdict = self.verdicts[key][0]
        if verdict == "straight":
            self.straight[host, port] = time.time() + REMEMBER
            return None, None
        return secure, secure.tls.selected_alpn_protocol()

    def judge(self, host, chain):
        if self.phone_trusts(chain):
            return "straight"
        if not self.trusted(host, chain):
            self.log(f"{host}: this Mac does not trust it either")
            return "straight"
        self.log(f"{host}: re-signed by the network; signed again for the phone")
        return "again"

    def phone_trusts(self, chain):
        with tempfile.TemporaryDirectory() as work:
            ours, theirs = Path(work) / "phone", Path(work) / "site"
            ours.write_bytes(b"\n".join(f.read_bytes() for folder in self.known() for f in sorted(Path(folder).glob("*.*"))))
            theirs.write_text("".join(map(ssl.DER_cert_to_PEM_cert, chain)))
            done = subprocess.run(["/usr/bin/openssl", "verify", "-CAfile", ours, "-untrusted", theirs, theirs],
                                  stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            return done.returncode == 0 and b"error" not in done.stdout

    async def both(self, a, b):
        async def one(source, target):
            while True:
                data = await source.read()
                if not data:
                    return await target.end()
                await target.write(data)
        ways = [asyncio.ensure_future(one(a, b)), asyncio.ensure_future(one(b, a))]
        try:
            await ways[1]   # once the site has said everything, it is over; the browser may stop sending long before
        finally:
            for way in ways:
                way.cancel()
