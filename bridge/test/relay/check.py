import hashlib, os, socket, ssl, stat, subprocess, sys, threading, time
from pathlib import Path
B, BRIDGE, DIAL = Path(sys.argv[1]), sys.argv[2], sys.argv[3]
sys.path.insert(0, BRIDGE)
import relay
bad = 0
def check(what, ok, seen=""):
    global bad
    bad += not ok
    print("ok   " if ok else "FAIL ", what, "" if ok else seen)
def run(*a): subprocess.run(["/usr/bin/openssl", *map(str, a)], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
SIZE = 3_000_000
BODY = os.urandom(SIZE)
def site(name, days=20):
    """A site on this Mac for localhost, from an authority of its own. It sends back a hash of what it gets, and BODY."""
    d = B / name; d.mkdir(); (d / "known").mkdir()
    (d / "ext").write_text("subjectAltName=DNS:localhost")
    run("req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", d / "ca.key", "-out", d / "known/ca.0", "-days", 30, "-subj", f"/CN={name}")
    run("req", "-newkey", "rsa:2048", "-nodes", "-keyout", d / "key", "-out", d / "csr", "-subj", "/CN=localhost")
    run("x509", "-req", "-in", d / "csr", "-CA", d / "known/ca.0", "-CAkey", d / "ca.key", "-CAcreateserial", "-days", days, "-extfile", d / "ext", "-out", d / "pem")
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER); context.load_cert_chain(d / "pem", d / "key"); context.set_alpn_protocols(["h2", "http/1.1"])
    door = socket.create_server(("127.0.0.1", 0)); door.listen(64)
    def serve(s):
        try:
            with context.wrap_socket(s, server_side=True) as t:
                size, digest = int.from_bytes(t.recv(4), "big"), hashlib.sha256()
                while size:
                    data = t.recv(min(size, 65536)); size -= len(data); digest.update(data)
                t.sendall(digest.digest() + (t.selected_alpn_protocol() or "-").ljust(8).encode() + BODY)
        except OSError: pass
    def loop():
        while True: threading.Thread(target=serve, args=(door.accept()[0],), daemon=True).start()
    threading.Thread(target=loop, daemon=True).start()
    return door.getsockname()[1]
def visit(r, port, roots, name="localhost", offers=("h2", "http/1.1"), size=2_000_000):
    """As the browser does: (issuer, protocol, whether all bytes arrived both ways) or the error."""
    s = socket.create_connection(("127.0.0.1", r.port), 20)
    s.sendall(f"CONNECT {name}:{port} HTTP/1.1\r\nHost: x\r\n\r\n".encode())
    answer = s.recv(200)
    if b" 200 " not in answer: return answer.split(b"\r\n")[0].decode()
    c = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT); c.set_alpn_protocols(list(offers))
    for f in roots: c.load_verify_locations(f)
    try:
        with c.wrap_socket(s, server_hostname=name) as t:
            up = os.urandom(size); t.sendall(size.to_bytes(4, "big") + up); got = b""
            while len(got) < 40 + SIZE:
                more = t.recv(65536)
                if not more: break
                got += more
            return dict(p[0] for p in t.getpeercert()["issuer"])["commonName"], got[32:40].decode().strip(), got[:32] == hashlib.sha256(up).digest() and got[40:] == BODY
    except ssl.SSLError as e: return "refused"
public, company, stranger = site("public"), site("company"), site("stranger")
asked = []
def mac(host, chain):  # stands for macOS, which knows the company's authority
    asked.append(host)
    pem = B / f"asked{len(asked)}-{threading.get_ident()}"; pem.write_text("".join(map(ssl.DER_cert_to_PEM_cert, chain)))
    return host == "localhost" and b": OK" in subprocess.run(["/usr/bin/openssl", "verify", "-CAfile", B / "company/known/ca.0", pem], stdout=subprocess.PIPE, stderr=subprocess.STDOUT).stdout
log = []
r = relay.Relay(B / "own", lambda: [B / "public/known"], DIAL, log.append, mac)
own = r.authority.certificate
roots = [own, B / "public/known/ca.0"]
OWN = "This CapDroid phone only"
check("a re-signed site has the phone's own certificate, and all bytes arrive", visit(r, company, roots) == (OWN, "h2", True), visit(r, company, roots))
check("a web socket keeps its protocol", visit(r, company, roots, offers=["http/1.1"]) == (OWN, "http/1.1", True))
check("a site that the phone knows is left alone", visit(r, public, roots) == ("public", "h2", True), visit(r, public, roots))
check("one that nobody trusts is refused by the browser", visit(r, stranger, roots) == "refused", visit(r, stranger, roots))
check("one with another name too", visit(r, company, roots, name="127.0.0.1") == "refused", visit(r, company, roots, name="127.0.0.1"))
check("an app that does not know the own authority refuses it", visit(r, company, roots[1:]) == "refused")
check("a port where nothing listens", "502" in str(visit(r, 9, roots)), visit(r, 9, roots))
def page():
    s = socket.create_server(("127.0.0.1", 0)); got = []
    def one():
        p = s.accept()[0]; data = b""
        while not data.endswith(b"hi"): data += p.recv(65536)
        got.append(data); p.sendall(b"HTTP/1.1 200 OK\r\n\r\n" + BODY); p.close()
    threading.Thread(target=one, daemon=True).start()
    q = socket.create_connection(("127.0.0.1", r.port), 20)
    q.sendall(f"POST http://localhost:{s.getsockname()[1]}/a?b=1 HTTP/1.1\r\nHost: localhost\r\nProxy-Connection: keep-alive\r\nContent-Length: 2\r\n\r\nhi".encode()); back = b""
    while True:
        more = q.recv(65536)
        if not more: break
        back += more
    return got[0].startswith(b"POST /a?b=1 HTTP/1.1\r\nConnection: close\r\nHost: localhost\r\nContent-Length: 2\r\n\r\n"), back.endswith(BODY)
check("a page without encryption", page() == (True, True))
results, t = [], time.time()
threads = [threading.Thread(target=lambda p=p: results.append(visit(r, p, roots, size=200_000)[2])) for p in [company, public] * 12]
[x.start() for x in threads]; [x.join() for x in threads]
check(f"24 connections at once", results == [True] * 24, results)
key = r.authority.key
check("only this user can read the key", stat.S_IMODE(key.stat().st_mode) == 0o600 and stat.S_IMODE(key.parent.stat().st_mode) == 0o700)
check("it listens on this Mac only", subprocess.run(["/usr/sbin/lsof", "-nP", "-a", "-p", str(os.getpid()), f"-iTCP:{r.port}", "-sTCP:LISTEN"], stdout=subprocess.PIPE).stdout.count(b"127.0.0.1:") == 1)
before = own.read_bytes(); child = r.dial
r.close(); time.sleep(0.3)
check("capdroid-dial ends with it", child.poll() is not None)
again = relay.Relay(B / "own", lambda: [B / "public/known"], DIAL, log.append, mac)
check("the authority stays the same", again.authority.certificate.read_bytes() == before)
again.dial.kill(); again.dial.wait()
check("without capdroid-dial nothing goes out", "502" in str(visit(again, public, roots)), visit(again, public, roots)); again.close()
try: relay.Relay(B / "own2", lambda: [], B / "nothing", log.append, mac); check("no relay without it", False)
except OSError: check("no relay without it", True)
sys.exit(bad > 0)
