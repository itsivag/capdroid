"""As much of the Java debug wire protocol as check.py needs, to stand in for a debugger."""
import socket
import struct
import time


class Gone(Exception):
    pass


class Debugger:
    def __init__(self, port, timeout=20):
        deadline = time.monotonic() + timeout
        while True:     # adb accepts the connection before it knows whether the device opens the service
            try:
                self.socket = socket.create_connection(("127.0.0.1", port), timeout=timeout)
                self.socket.sendall(b"JDWP-Handshake")
                if self.read(14) == b"JDWP-Handshake":
                    break
            except (OSError, Gone):
                pass
            if time.monotonic() > deadline:
                raise Gone("no handshake")
            time.sleep(0.2)
        self.last, self.events, self.replies = 0, [], {}
        self.sizes = struct.unpack(">5i", self.ask(1, 7))       # field, method, object, reference type, frame

    def close(self):
        self.socket.close()

    def read(self, size):
        data = b""
        while len(data) < size:
            part = self.socket.recv(size - len(data))
            if not part:
                raise Gone("the connection ended")
            data += part
        return data

    def packet(self):
        length, id, flags = struct.unpack(">IIB", self.read(9))
        rest = self.read(length - 9)
        if flags & 0x80:
            self.replies[id] = struct.unpack(">H", rest[:2])[0], rest[2:]
        else:
            self.events.append(rest[2:])

    def ask(self, set, command, data=b""):
        self.last += 1
        self.socket.sendall(struct.pack(">IIBBB", 11 + len(data), self.last, 0, set, command) + data)
        while self.last not in self.replies:
            self.packet()
        error, answer = self.replies.pop(self.last)
        if error:
            raise Gone(f"command {set}.{command}: error {error}")
        return answer

    def number(self, data, at, size):
        return int.from_bytes(data[at:at + size], "big"), at + size

    def text(self, data, at):
        size = struct.unpack_from(">I", data, at)[0]
        return data[at + 4:at + 4 + size].decode(), at + 4 + size

    @staticmethod
    def string(value):
        return struct.pack(">I", len(value.encode())) + value.encode()

    def version(self):
        return self.text(self.ask(1, 1), 0)[0]

    def type(self, signature):
        """The class's number, or None if it is not loaded."""
        data = self.ask(1, 2, self.string(signature))
        return self.number(data, 5, self.sizes[3])[0] if struct.unpack_from(">I", data)[0] else None

    def methods(self, type):
        data = self.ask(2, 5, type.to_bytes(self.sizes[3], "big"))
        at, found = 4, {}
        for _ in range(struct.unpack_from(">I", data)[0]):
            method, at = self.number(data, at, self.sizes[1])
            name, at = self.text(data, at)
            _, at = self.text(data, at)     # signature
            at += 4
            found[name] = method
        return found

    def request(self, kind, modifier):
        """An event that suspends all threads."""
        return struct.unpack(">I", self.ask(15, 1, struct.pack(">BBI", kind, 2, 1) + modifier))[0]

    def clear(self, kind, request):
        self.ask(15, 2, struct.pack(">BI", kind, request))

    def break_at(self, signature, method):
        """At the first line of this method."""
        type = self.type(signature)
        location = bytes([1]) + type.to_bytes(self.sizes[3], "big") + self.methods(type)[method].to_bytes(self.sizes[1], "big") + bytes(8)
        return self.request(2, bytes([7]) + location)

    def when_loaded(self, name):
        return self.request(8, bytes([5]) + self.string(name))

    def step_out(self, thread):
        return self.request(1, bytes([10]) + thread.to_bytes(self.sizes[2], "big") + struct.pack(">ii", 1, 2))

    def event(self, timeout=20):
        """Returns its kind and thread."""
        self.socket.settimeout(timeout)
        while not self.events:
            self.packet()
        data = self.events.pop(0)
        return data[5], self.number(data, 10, self.sizes[2])[0]

    def frame(self, thread):
        """Where the thread is: the frame's number, the method's name and the values of its variables."""
        data = self.ask(11, 6, thread.to_bytes(self.sizes[2], "big") + struct.pack(">ii", 0, 1))
        frame, at = self.number(data, 4, self.sizes[4])
        type, at = self.number(data, at + 1, self.sizes[3])
        method, at = self.number(data, at, self.sizes[1])
        index = self.number(data, at, 8)[0]
        name = next(n for n, m in self.methods(type).items() if m == method)
        table = self.ask(6, 2, type.to_bytes(self.sizes[3], "big") + method.to_bytes(self.sizes[1], "big"))
        at, wanted = 8, []
        for _ in range(struct.unpack_from(">I", table, 4)[0]):
            start, at = self.number(table, at, 8)
            variable, at = self.text(table, at)
            signature, at = self.text(table, at)
            length, slot = struct.unpack_from(">II", table, at)
            at += 8
            if variable != "this" and start <= index < start + length:
                wanted.append((variable, slot, signature[0]))
        ask = thread.to_bytes(self.sizes[2], "big") + frame.to_bytes(self.sizes[4], "big") + struct.pack(">I", len(wanted))
        data = self.ask(16, 1, ask + b"".join(struct.pack(">IB", slot, ord(tag)) for _, slot, tag in wanted))
        at, values = 4, {}
        for variable, _, _ in wanted:
            tag = chr(data[at])
            if tag == "I":
                values[variable] = struct.unpack_from(">i", data, at + 1)[0]
                at += 5
            else:   # an object; only strings are read
                object, at = self.number(data, at + 1, self.sizes[2])
                values[variable] = self.text(self.ask(10, 1, object.to_bytes(self.sizes[2], "big")), 0)[0] if tag == "s" else tag
        return name, values

    def resume(self):
        self.ask(1, 9)
