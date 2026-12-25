// The Mac's camera, for apps on the phone. An app that opens a camera connects to `camera.sock` next to its other lines
// (Camera.java is the other end), says which one it is, and gets shared memory where the pictures appear. Only the app
// on the phone's screen gets pictures. While it does, a process of its own runs the camera: `capdroid-screen --camera`.
// It ends as soon as the app closes the camera, leaves the screen, crashes, or the screen or the window goes away.
import AppKit
import AVFoundation

/// Shared memory: a few numbers, then three pictures of up to 1920 by 1080, four bytes a pixel, blue first.
struct CameraMemory {
    enum State: Int32 { case waiting, on, none, paused }   // none: no camera, or macOS does not allow it
    static let head = 4096, width = 1920, height = 1080, slots = 3, size = head + slots * width * height * 4
    let at: UnsafeMutableRawPointer
    private var numbers: UnsafeMutablePointer<Int32> { at.assumingMemoryBound(to: Int32.self) }

    init?(file: Int32) {
        guard let at = mmap(nil, Self.size, PROT_READ | PROT_WRITE, MAP_SHARED, file, 0), at != MAP_FAILED else { return nil }
        self.at = at
    }

    var state: State {
        get { State(rawValue: numbers[0]) ?? .none }
        nonmutating set { OSMemoryBarrier(); numbers[0] = newValue.rawValue }
    }

    /// `fill` puts a picture into the oldest of the three places, which nobody reads then.
    func add(_ width: Int, _ height: Int, _ fill: (UnsafeMutableRawPointer) -> Void) {
        guard width > 0, height > 0, width * height <= Self.width * Self.height else { return }
        let slot = (Int(numbers[4]) + 1) % Self.slots
        fill(at + Self.head + slot * Self.width * Self.height * 4)
        numbers[2] = Int32(width)
        numbers[3] = Int32(height)
        numbers[4] = Int32(slot)
        OSMemoryBarrier()
        numbers[1] &+= 1
        state = .on
    }
}

/// In the window: who has a camera open, and who of them gets pictures.
final class Cameras {
    private final class Client {
        let instance: String, line: Int32, file: Int32, memory: CameraMemory
        var camera: pid_t = 0, life: Int32 = -1     // the process, and the pipe that it ends with
        var shown: String?                          // where its pictures come from now
        init(_ instance: String, _ line: Int32, _ file: Int32, _ memory: CameraMemory) { self.instance = instance; self.line = line; self.file = file; self.memory = memory }
    }

    /// "mac", "off", or the path of a picture. capdroid says so.
    var source = "off" { didSet { if source != oldValue { look() } } }
    private let inFront: () -> String?
    private var clients: [Client] = []
    private var timer: Timer?

    init(_ folder: URL, inFront: @escaping () -> String?) {
        self.inFront = inFront
        signal(SIGPIPE, SIG_IGN)
        guard let door = Self.listen(folder.appendingPathComponent("camera.sock").path) else { return }
        Thread { [weak self] in
            while true {
                let line = accept(door, nil, nil)
                if line < 0 { if errno == EINTR || errno == ECONNABORTED { continue }; return }
                Thread { self?.serve(line) }.start()
            }
        }.start()
    }

    private static func listen(_ path: String) -> Int32? {
        var address = sockaddr_un()
        address.sun_family = sa_family_t(AF_UNIX)
        guard path.utf8.count < MemoryLayout.size(ofValue: address.sun_path) else { return nil }
        withUnsafeMutableBytes(of: &address.sun_path) { $0.copyBytes(from: path.utf8) }
        unlink(path)
        let door = socket(AF_UNIX, SOCK_STREAM, 0)
        _ = fcntl(door, F_SETFD, FD_CLOEXEC)
        let ok = withUnsafePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { bind(door, $0, socklen_t(MemoryLayout<sockaddr_un>.size)) }
        }
        guard ok == 0, chmod(path, 0o600) == 0, Darwin.listen(door, 8) == 0 else { close(door); return nil }
        return door
    }

    private func serve(_ line: Int32) {
        defer { close(line) }
        _ = fcntl(line, F_SETFD, FD_CLOEXEC)
        var name = [UInt8](repeating: 0, count: 128)
        guard recv(line, &name, 128, MSG_WAITALL) == 128 else { return }
        var path = Array((NSTemporaryDirectory() + "apkbox-camera.XXXXXX").utf8CString)
        let file = mkstemp(&path)
        guard file >= 0 else { return }
        defer { close(file) }
        unlink(path)    // nobody else finds it, and it goes with whoever has it open
        _ = fcntl(file, F_SETFD, FD_CLOEXEC)
        guard ftruncate(file, off_t(CameraMemory.size)) == 0, let memory = CameraMemory(file: file) else { return }
        defer { munmap(memory.at, CameraMemory.size) }
        guard Self.give(file, on: line) else { return }
        let client = Client(String(decoding: name.prefix { $0 != 0 }, as: UTF8.self), line, file, memory)
        DispatchQueue.main.async { self.clients.append(client); self.look() }
        var byte: UInt8 = 0
        while recv(line, &byte, 1, 0) > 0 {}    // until the app closes the camera, or is gone
        DispatchQueue.main.sync {
            self.stop(client)
            self.clients.removeAll { $0 === client }
            self.look()
        }
    }

    private static func give(_ file: Int32, on line: Int32) -> Bool {
        var byte: UInt8 = 1, control: [Int32] = [16, SOL_SOCKET, SCM_RIGHTS, file]
        return withUnsafeMutablePointer(to: &byte) { byte in
            control.withUnsafeMutableBytes { control in
                var part = iovec(iov_base: byte, iov_len: 1)
                return withUnsafeMutablePointer(to: &part) { part in
                    var message = msghdr(msg_name: nil, msg_namelen: 0, msg_iov: part, msg_iovlen: 1, msg_control: control.baseAddress, msg_controllen: 16, msg_flags: 0)
                    return sendmsg(line, &message, 0) == 1
                }
            }
        }
    }

    /// Gives the app on the screen its pictures and takes them from the others. Looks again while a camera is open.
    private func look() {
        let front = inFront()
        for each in clients {
            let wanted = each.instance == front && source != "off" ? source : nil
            if each.shown == wanted { continue }
            stop(each)
            each.shown = wanted
            guard let wanted else { continue }
            each.memory.state = .waiting
            if wanted == "mac" { start(each) } else { show(wanted, to: each) }
        }
        if clients.isEmpty { timer?.invalidate(); timer = nil }
        else if timer == nil {
            let timer = Timer(timeInterval: 0.2, repeats: true) { [weak self] _ in self?.look() }
            RunLoop.main.add(timer, forMode: .common)   // also while the window is moved or a menu is open
            self.timer = timer
        }
    }

    private func stop(_ client: Client) {
        if client.camera > 0 {
            kill(client.camera, SIGKILL)
            var status: Int32 = 0
            waitpid(client.camera, &status, 0)
            close(client.life)
            client.camera = 0
        }
        client.shown = nil
        client.memory.state = .paused
    }

    /// Runs this program again with --camera. macOS asks for permission in the name of CapDroid then, not of the Terminal.
    private func start(_ client: Client) {
        var ends: [Int32] = [0, 0]
        guard let program = Bundle.main.executablePath, pipe(&ends) == 0 else { client.memory.state = .none; return }
        ends.forEach { _ = fcntl($0, F_SETFD, FD_CLOEXEC) }
        var actions: posix_spawn_file_actions_t?, how: posix_spawnattr_t?
        posix_spawn_file_actions_init(&actions)
        posix_spawnattr_init(&how)
        defer { posix_spawn_file_actions_destroy(&actions); posix_spawnattr_destroy(&how) }
        posix_spawn_file_actions_adddup2(&actions, ends[0], 0)
        posix_spawn_file_actions_addopen(&actions, 1, "/dev/null", O_WRONLY, 0)
        posix_spawn_file_actions_addinherit_np(&actions, 2)
        posix_spawn_file_actions_adddup2(&actions, client.file, 3)
        posix_spawnattr_setflags(&how, Int16(POSIX_SPAWN_CLOEXEC_DEFAULT))
        if let own = dlsym(UnsafeMutableRawPointer(bitPattern: -2), "responsibility_spawnattrs_setdisclaim") {
            typealias Own = @convention(c) (UnsafeMutablePointer<posix_spawnattr_t?>, Int32) -> Int32
            _ = unsafeBitCast(own, to: Own.self)(&how, 1)
        }
        var words: [UnsafeMutablePointer<CChar>?] = [strdup(program), strdup("--camera"), nil]
        defer { words.forEach { free($0) } }
        let failed = posix_spawn(&client.camera, program, &actions, &how, &words, environ)
        close(ends[0])
        client.life = ends[1]
        if failed != 0 { close(ends[1]); client.camera = 0; client.memory.state = .none }
    }

    /// A picture instead of the camera, for tests.
    private func show(_ path: String, to client: Client) {
        guard let source = CGImageSourceCreateWithURL(URL(fileURLWithPath: path) as CFURL, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: 1920] as CFDictionary)
        else { client.memory.state = .none; return }
        let scale = min(1, (Double(CameraMemory.width * CameraMemory.height) / Double(image.width * image.height)).squareRoot())
        let width = Int(Double(image.width) * scale), height = Int(Double(image.height) * scale)
        client.memory.add(width, height) { to in
            let context = CGContext(data: to, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4, space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                    bitmapInfo: CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.noneSkipFirst.rawValue)
            context?.setBlendMode(.copy)
            context?.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        }
    }
}

/// `capdroid-screen --camera`: the camera's pictures go to the memory at file 3, until the window closes the input or ends this.
final class CameraProcess: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    private let memory: CameraMemory
    private let session = AVCaptureSession()
    private init(_ memory: CameraMemory) { self.memory = memory }

    static func run() -> Never {
        guard let memory = CameraMemory(file: 3) else { exit(1) }
        Thread { while readLine() != nil {}; exit(0) }.start()
        #if FAKE_CAMERA     // for tests: everything but the camera itself
        Timer.scheduledTimer(withTimeInterval: 1.0 / 30, repeats: true) { _ in
            memory.add(1280, 720) { to in memset_pattern4(to, [UInt32(0xffe02020)], 1280 * 720 * 4) }
        }
        RunLoop.main.run()
        exit(0)
        #else
        let it = CameraProcess(memory)
        AVCaptureDevice.requestAccess(for: .video) { allowed in
            DispatchQueue.main.async { if !allowed || !it.start() { memory.state = .none } }
        }
        withExtendedLifetime(it) { dispatchMain() }
        #endif
    }

    private func start() -> Bool {
        guard let camera = AVCaptureDevice.default(for: .video), let input = try? AVCaptureDeviceInput(device: camera), session.canAddInput(input) else { return false }
        session.addInput(input)
        for size in [AVCaptureSession.Preset.hd1920x1080, .hd1280x720, .high] where session.canSetSessionPreset(size) { session.sessionPreset = size; break }
        let output = AVCaptureVideoDataOutput()
        output.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
        output.alwaysDiscardsLateVideoFrames = true
        output.setSampleBufferDelegate(self, queue: DispatchQueue(label: "pictures", qos: .userInteractive))
        guard session.canAddOutput(output) else { return false }
        session.addOutput(output)
        // Neither mirrored nor turned: the phone does that where it has to.
        if let line = output.connection(with: .video), line.isVideoMirroringSupported { line.automaticallyAdjustsVideoMirroring = false; line.isVideoMirrored = false }
        session.startRunning()
        return session.isRunning
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sample: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard let picture = CMSampleBufferGetImageBuffer(sample) else { return }
        CVPixelBufferLockBaseAddress(picture, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(picture, .readOnly) }
        guard let from = CVPixelBufferGetBaseAddress(picture) else { return }
        let width = CVPixelBufferGetWidth(picture), height = CVPixelBufferGetHeight(picture), row = CVPixelBufferGetBytesPerRow(picture)
        memory.add(width, height) { to in for y in 0..<height { memcpy(to + y * width * 4, from + y * row, width * 4) } }
    }
}
