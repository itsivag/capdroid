// capdroid-dial SOCKET: makes the connections of bridge/relay.py. That runs in Python, whose connections a company's network filter may
// leave out. The phone's browser is not left out, and must not be because of the relay, so its connections go out from here.
// On the socket: "HOST PORT\n" is answered with "+" or "-", and from then on the bytes go both ways. Ends with the program that started it.
import Foundation

signal(SIGPIPE, SIG_IGN)
guard CommandLine.arguments.count == 2 else { exit(2) }

@Sendable func reach(_ host: String, _ port: String) -> Int32 {
    var hints = addrinfo(), list: UnsafeMutablePointer<addrinfo>?
    hints.ai_socktype = SOCK_STREAM
    guard getaddrinfo(host, port, &hints, &list) == 0 else { return -1 }
    defer { freeaddrinfo(list) }
    var next = list
    while let it = next?.pointee {
        let s = socket(it.ai_family, it.ai_socktype, it.ai_protocol)
        if s >= 0 {
            var wait: Int32 = 8, on: Int32 = 1  // seconds, then the site's next address
            setsockopt(s, IPPROTO_TCP, TCP_CONNECTIONTIMEOUT, &wait, 4)
            setsockopt(s, IPPROTO_TCP, TCP_NODELAY, &on, 4)
            if connect(s, it.ai_addr, it.ai_addrlen) == 0 { return s }
            close(s)
        }
        next = it.ai_next
    }
    return -1
}

@Sendable func pass(_ from: Int32, _ to: Int32) {
    var bytes = [UInt8](repeating: 0, count: 65536)
    while true {
        let n = read(from, &bytes, bytes.count)
        if n <= 0 { break }
        var sent = 0
        while sent < n {
            let w = bytes.withUnsafeBytes { write(to, $0.baseAddress! + sent, n - sent) }
            if w <= 0 { shutdown(from, SHUT_RD); return }
            sent += w
        }
    }
    shutdown(to, SHUT_WR)
}

@Sendable func serve(_ asker: Int32) {
    var line = [UInt8](), byte: UInt8 = 0
    while line.count < 300, read(asker, &byte, 1) == 1, byte != 10 { line.append(byte) }
    let words = String(decoding: line, as: UTF8.self).split(separator: " ").map(String.init)
    let site = words.count == 2 ? reach(words[0], words[1]) : -1
    write(asker, site >= 0 ? "+" : "-", 1)
    guard site >= 0 else { close(asker); return }
    let both = DispatchSemaphore(value: 0)
    let back = Thread { pass(site, asker); both.signal() }
    back.stackSize = 256 << 10
    back.start()
    pass(asker, site)
    both.wait()
    close(site)
    close(asker)
}

let door = socket(AF_UNIX, SOCK_STREAM, 0)
var address = sockaddr_un()
address.sun_family = sa_family_t(AF_UNIX)
let path = Array(CommandLine.arguments[1].utf8)
guard path.count < 104 else { exit(2) }
withUnsafeMutableBytes(of: &address.sun_path) { $0.copyBytes(from: path) }
umask(0o077)
guard withUnsafePointer(to: &address, { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { bind(door, $0, socklen_t(MemoryLayout<sockaddr_un>.size)) } }) == 0,
      listen(door, 64) == 0 else { exit(1) }
Thread.detachNewThread { var byte: UInt8 = 0; while read(0, &byte, 1) > 0 {}; exit(0) }
while true {
    let asker = accept(door, nil, nil)
    guard asker >= 0 else { continue }
    let thread = Thread { serve(asker) }
    thread.stackSize = 256 << 10
    thread.start()
}
