// The direct line to an app: touches go to it and its display comes back without waiting. The other end, and what is
// sent, is in bridge/src/dev/apkbox/bridge/Screen.java.
import AppKit

/// One touch, or a movement of the wheel, at a place in display pixels.
struct Touch {
    enum Kind: Int32 { case down, move, up, cancel, scroll, secondary, hover, leave }   // the last three are a mouse's
    var kind: Kind, x: CGFloat, y: CGFloat
    var dx: CGFloat = 0, dy: CGFloat = 0    // for scrolling, in steps of a wheel
    var time: TimeInterval                  // since the Mac started, as in NSEvent

    /// The same for apksim's control socket.
    var command: String {
        if kind == .scroll { return "input scroll \(Int(x)) \(Int(y)) " + String(format: "%.3f %.3f", dy, dx) }
        if kind == .secondary { return "input longpress \(Int(x)) \(Int(y))" }
        return "input \(kind) \(Int(x)) \(Int(y))"
    }
}

final class Direct {
    private let fd: Int32
    private var memory: UnsafeMutableRawPointer?, size = 0
    /// The volume changed: which stream, how loud, of how much, and whether to show it.
    var heard: (Int, Int, Int, Bool) -> Void = { _, _, _, _ in }

    /// Areas at the sides, in display pixels, where the app does not want the gesture for Back.
    var kept: ([CGRect]) -> Void = { _ in }

    /// Nil if the app has no such line, or not yet.
    init?(_ path: String) {
        guard let fd = connected(to: path) else { return nil }
        self.fd = fd
    }

    deinit {
        if let memory { munmap(memory, size) }
        close(fd)
    }

    /// Ends `picture()`, also on another thread.
    func stop() { shutdown(fd, SHUT_RDWR) }

    private func write(_ kind: Int32, _ numbers: [Float] = [0, 0, 0, 0], age: TimeInterval = 0) {
        var bytes = withUnsafeBytes(of: kind.littleEndian, Array.init)
        for number in numbers { withUnsafeBytes(of: number.bitPattern.littleEndian) { bytes += $0 } }
        withUnsafeBytes(of: Int32(age * 1_000_000).littleEndian) { bytes += $0 }
        // If the app takes nothing any more, it stands still. The window should not.
        Darwin.send(fd, bytes, bytes.count, MSG_DONTWAIT)
    }

    func send(_ t: Touch) {
        // A click that also brings the window to the front can come late. The app should not take it for a long one.
        let age = min(0.1, max(0, ProcessInfo.processInfo.systemUptime - t.time))
        write(t.kind.rawValue, [Float(t.x), Float(t.y), Float(t.dy), Float(t.dx)], age: age)
    }

    /// The user wants bars back that the app has hidden: 1 for the status bar, 2 for the navigation bar.
    func show(bars: Int) { write(101, [Float(bars), 0, 0, 0]) }

    func set(_ stream: Int, to volume: Int) { write(102, [Float(stream), Float(volume), 0, 0]) }

    /// Waits for the app to draw something. Nil when the line has ended.
    func picture() -> CGImage? {
        var note = [Int32](repeating: 0, count: 4)
        repeat {
            guard recv(fd, &note, 16, MSG_WAITALL) == 16 else { return nil }
            if note[0] == 0 { heard(Int(note[1] >> 16), Int(note[1] & 0xffff), Int(abs(note[2])), note[2] > 0) }
            if note[0] == -1 {
                var areas: [CGRect] = [], area = note
                for _ in 0..<max(0, note[1]) {
                    guard recv(fd, &area, 16, MSG_WAITALL) == 16 else { return nil }
                    areas.append(CGRect(x: Int(area[0]), y: Int(area[1]), width: Int(area[2] - area[0]), height: Int(area[3] - area[1])))
                }
                kept(areas)
            }
        } while note[0] <= 0
        let width = Int(note[0]), height = Int(note[1]), start = Int(note[2]), flags = note[3], bytes = width * height * 4
        if flags & 1 != 0 {
            if let memory { munmap(memory, size) }
            memory = nil
            size = bytes * 2
            guard let file = file() else { return nil }
            let at = mmap(nil, size, PROT_READ, MAP_SHARED, file, 0)
            close(file)
            guard let at, at != MAP_FAILED else { return nil }
            memory = at
        }
        guard let memory, width > 0, height > 0, start >= 0, start + bytes <= size else { return nil }
        let data = Data(bytes: memory + start, count: bytes)
        write(100) // copied, so the next one may come
        let order: CGBitmapInfo = flags & 2 != 0 ? .byteOrder32Big : .byteOrder32Little
        let alpha: CGImageAlphaInfo = flags & 2 != 0 ? .noneSkipLast : .noneSkipFirst
        let image = CGDataProvider(data: data as CFData).flatMap {
            CGImage(width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: width * 4,
                    space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: [order, CGBitmapInfo(rawValue: alpha.rawValue)],
                    provider: $0, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
        }
        image?.look = BarLook(flags)
        return image
    }

    /// An open file that comes along with one byte.
    private func file() -> Int32? {
        var byte: UInt8 = 0
        var control = [Int32](repeating: 0, count: 4) // cmsghdr is three numbers, then follows the file
        return withUnsafeMutablePointer(to: &byte) { byte in
            control.withUnsafeMutableBytes { control in
                var part = iovec(iov_base: byte, iov_len: 1)
                return withUnsafeMutablePointer(to: &part) { part in
                    var message = msghdr(msg_name: nil, msg_namelen: 0, msg_iov: part, msg_iovlen: 1,
                                         msg_control: control.baseAddress, msg_controllen: 16, msg_flags: 0)
                    let it = control.bindMemory(to: Int32.self)
                    guard recvmsg(fd, &message, 0) == 1, message.msg_controllen >= 16, it[1] == SOL_SOCKET, it[2] == SCM_RIGHTS else { return nil }
                    return it[3]
                }
            }
        }
    }
}

/// Connects to a Unix socket.
func connected(to path: String) -> Int32? {
    var address = sockaddr_un()
    address.sun_family = sa_family_t(AF_UNIX)
    guard path.utf8.count < MemoryLayout.size(ofValue: address.sun_path) else { return nil }
    withUnsafeMutableBytes(of: &address.sun_path) { $0.copyBytes(from: path.utf8) }
    let fd = socket(AF_UNIX, SOCK_STREAM, 0)
    var on: Int32 = 1
    setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &on, socklen_t(MemoryLayout<Int32>.size))
    let ok = withUnsafePointer(to: &address) {
        $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { connect(fd, $0, socklen_t(MemoryLayout<sockaddr_un>.size)) }
    }
    if ok == 0 { return fd }
    close(fd)
    return nil
}
