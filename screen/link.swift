// apksim's control socket, which each app has.
import Foundation

/// One short connection. apksim serves a single connection at a time, so none is held open.
final class Link {
    static let environment = ProcessInfo.processInfo.environment
    /// Which phone this is, if more than one can be open.
    static let phone = environment["APKBOX_PHONE"].flatMap { Int($0) } ?? 1
    private let fd: Int32

    init?(_ instance: String) {
        guard let fd = connected(to: (Self.environment["DROIDSIM_ROOT"] ?? NSHomeDirectory() + "/.apksim") + "/run/\(instance)/control.sock") else { return nil }
        self.fd = fd
        var limit = timeval(tv_sec: 5, tv_usec: 0)
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &limit, socklen_t(MemoryLayout<timeval>.size))
    }

    deinit { close(fd) }

    /// Send one command. The reply is "OK <length>\n<payload>" or "ERR <reason>\n".
    func ask(_ command: String) -> Data? {
        let line = Array((command + "\n").utf8)
        guard send(fd, line, line.count, 0) == line.count else { return nil }
        var header = [UInt8](), byte: UInt8 = 0
        while true {
            guard recv(fd, &byte, 1, 0) == 1, header.count < 4096 else { return nil }
            if byte == 10 { break }
            header.append(byte)
        }
        let words = String(decoding: header, as: UTF8.self).split(separator: " ")
        guard words.first == "OK", words.count > 1, let length = Int(words[1]) else { return nil }
        var data = Data(count: length), done = 0
        while done < length {
            let n = data.withUnsafeMutableBytes { recv(fd, $0.baseAddress! + done, length - done, 0) }
            guard n > 0 else { return nil }
            done += n
        }
        return data
    }
}
