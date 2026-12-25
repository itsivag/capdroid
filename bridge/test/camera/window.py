"""Stands in for the phone's window (screen/camera.swift): gives whoever connects a picture with four colours and a dark edge.

    window.py FOLDER    listens at FOLDER/camera.sock and writes to FOLDER/log who opened and closed a camera.
                        No pictures while FOLDER/paused exists, no camera while FOLDER/none exists.
"""
import mmap, os, socket, struct, sys, tempfile, threading, time

W, H, HEAD, SIZE = 1280, 720, 4096, 4096 + 3 * 1920 * 1080 * 4
folder = sys.argv[1]
pixel = lambda r, g, b: bytes((b, g, r, 255))
half, edge = W // 2, H // 20
dark = pixel(32, 32, 32)
row = lambda left, right: dark * edge + left * (half - edge) + right * (half - edge) + dark * edge
picture = (dark * W * edge + row(pixel(224, 32, 32), pixel(32, 192, 32)) * (H // 2 - edge)
           + row(pixel(32, 32, 224), pixel(224, 224, 32)) * (H // 2 - edge) + dark * W * edge)


def log(text):
    with open(f"{folder}/log", "a") as f:
        f.write(text + "\n")


def serve(line):
    name = line.recv(128, socket.MSG_WAITALL).split(b"\0")[0].decode()
    with tempfile.TemporaryFile() as file:
        file.truncate(SIZE)
        memory = mmap.mmap(file.fileno(), SIZE)
        line.sendmsg([b"\1"], [(socket.SOL_SOCKET, socket.SCM_RIGHTS, struct.pack("i", file.fileno()))])
        log(f"open {name}")
        line.settimeout(1 / 30)
        count = slot = 0
        while True:
            try:
                if not line.recv(1):
                    break
            except socket.timeout:
                pass
            except OSError:
                break
            if os.path.exists(f"{folder}/none"):
                memory[0:4] = struct.pack("<i", 2)
            elif os.path.exists(f"{folder}/paused"):
                memory[0:4] = struct.pack("<i", 3)
            else:
                slot, count = (slot + 1) % 3, count + 1
                at = HEAD + slot * 1920 * 1080 * 4
                memory[at:at + len(picture)] = picture
                memory[0:20] = struct.pack("<5i", 1, count, W, H, slot)
        log(f"close {name}")


door = socket.socket(socket.AF_UNIX)
os.chdir(folder)
door.bind("camera.sock")
door.listen()
log("ready")
while True:
    threading.Thread(target=serve, args=(door.accept()[0],), daemon=True).start()
