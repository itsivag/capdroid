"""The checks of run.sh: check.py ENGINE FOLDER. Serves the files that the app downloads, and kills it in the middle of one."""
import http.server, subprocess, sys, threading, time
from pathlib import Path

ENGINE, B = sys.argv[1], Path(sys.argv[2])
NAME = "downloads"
release = threading.Event()   # set once the app is gone: from then on "slow" answers in full
failed = 0


class Web(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path == "/missing":
            return self.send_error(404)
        if self.path in ("/moved", "/loop"):
            self.send_response(302)
            self.send_header("Location", "/echo" if self.path == "/moved" else "/loop")
            return self.end_headers()
        body = f"X-Test={self.headers['X-Test']}".encode() if self.path == "/echo" else b"first half, second half"
        self.send_response(200)
        self.send_header("Content-Type", "text/plain")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if self.path == "/endless" or self.path == "/slow" and not release.is_set():
            self.wfile.write(body[:5])
            release.wait(30)
        else:
            self.wfile.write(body)

    def log_message(self, *args):
        pass


def check(what, fine):
    global failed
    failed += not fine
    print("ok    " if fine else "FAILED", what, flush=True)


def start(log, *extras):
    return subprocess.Popen([ENGINE, "run", "org.capdroid.test.downloads", "--instance", NAME, "--headless", "--timeout", "40",
                             "--es", "web", f"http://127.0.0.1:{web.server_port}", *extras], stdin=subprocess.DEVNULL, stdout=log.open("wb"), stderr=subprocess.STDOUT)


def run(log, *extras):
    """Runs the app until it has said "done", prints what it found, and kills it"""
    app = start(log, *extras)
    end = time.time() + 30
    said = []
    while time.time() < end:
        said = [line.split("DLTEST", 1)[1].split(": ", 1)[1] for line in log.read_text(errors="replace").splitlines() if "DLTEST" in line]
        if "done" in said or app.poll() is not None:
            break
        time.sleep(0.1)
    app.kill()
    app.wait()
    for line in said:
        if line != "done":
            check(line.split(" ", 1)[1], line.startswith("ok "))
    check("got to the end", "done" in said)


web = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Web)
web.daemon_threads = True
threading.Thread(target=web.serve_forever, daemon=True).start()
subprocess.run([ENGINE, "install", "--instance", NAME, B / "downloads.apk"], check=True, capture_output=True, timeout=40)
run(B / "log")
release.set()
run(B / "log2", "--ez", "again", "true")
sys.exit(bool(failed))
