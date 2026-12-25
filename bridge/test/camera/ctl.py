"""ctl.py INSTANCE COMMAND: sends a command to an app's control socket, e.g. "rotate 90"."""
import os, socket, sys

with socket.socket(socket.AF_UNIX) as s:
    s.settimeout(5)
    s.connect(os.path.expanduser(f"~/.apksim/run/{sys.argv[1]}/control.sock"))
    s.sendall((sys.argv[2] + "\n").encode())
    s.recv(99)
