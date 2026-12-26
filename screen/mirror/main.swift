// The phone's screen as a video, for Android Studio's Running Devices window: bridge/mirror.py starts this and tells Studio.
//
// Reads lines: "app INSTANCE" is the one to show; "room WIDTH HEIGHT" how large Studio shows it; "start" and "stop" the video;
// "touch KIND X Y DX DY" with the numbers of Touch.Kind. Ends with its input.
// Writes, for each part of the video: six numbers of 32 bits (1 for a frame, or 0 for what a decoder has to know before the next one;
// the display's width and height as the phone is held normally; how it is turned, in quarters; the bits per second; the size) and the data.
import AppKit
import VideoToolbox

let bus = CommandLine.arguments[1], rate = CommandLine.arguments.count > 2 ? Int(CommandLine.arguments[2])! : 10_000_000

/// What the threads share.
final class State {
    let lock = NSCondition()
    var app = "", line: Direct?
    var room = (width: 0, height: 0), on = false, ask = false   // ask: for a frame that needs none before it
    var newest: CGImage?
}
let state = State()

/// How the app's display is, as apksim tells.
struct Display: Decodable { let width, height, rotation: Int }

/// Makes frames of one size.
final class Encoder {
    let width: Int, height: Int
    private var session: VTCompressionSession!
    private var pool: CVPixelBufferPool?

    init?(_ width: Int, _ height: Int) {
        (self.width, self.height) = (width, height)
        let buffers = [kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA, kCVPixelBufferWidthKey: width, kCVPixelBufferHeightKey: height,
                       kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary
        guard VTCompressionSessionCreate(allocator: nil, width: Int32(width), height: Int32(height), codecType: kCMVideoCodecType_H264,
                                         encoderSpecification: nil, imageBufferAttributes: buffers, compressedDataAllocator: nil,
                                         outputCallback: nil, refcon: nil, compressionSessionOut: &session) == noErr else { return nil }
        for (key, value) in [
            kVTCompressionPropertyKey_RealTime: true, kVTCompressionPropertyKey_AllowFrameReordering: false, // Studio wants a picture for each frame at once
            kVTCompressionPropertyKey_ProfileLevel: kVTProfileLevel_H264_High_AutoLevel,
            kVTCompressionPropertyKey_AverageBitRate: rate, kVTCompressionPropertyKey_ExpectedFrameRate: 60,
            kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration: 10,
            kVTCompressionPropertyKey_YCbCrMatrix: kCVImageBufferYCbCrMatrix_ITU_R_601_4,   // what Studio takes it for
        ] as [CFString: Any] { VTSessionSetProperty(session, key: key, value: value as CFTypeRef) }
        CVPixelBufferPoolCreate(nil, nil, buffers, &pool)
    }

    deinit { if let session { VTCompressionSessionInvalidate(session) } }

    /// What a decoder has to know first, if this frame stands for itself, and the frame.
    func encode(_ image: CGImage, whole: Bool) -> (config: Data?, frame: Data)? {
        var made: CVPixelBuffer?
        guard let pool, CVPixelBufferPoolCreatePixelBuffer(nil, pool, &made) == kCVReturnSuccess, let buffer = made else { return nil }
        CVBufferSetAttachment(buffer, kCVImageBufferYCbCrMatrixKey, kCVImageBufferYCbCrMatrix_ITU_R_601_4, .shouldPropagate)
        CVPixelBufferLockBaseAddress(buffer, [])
        if let context = CGContext(data: CVPixelBufferGetBaseAddress(buffer), width: width, height: height, bitsPerComponent: 8,
                                   bytesPerRow: CVPixelBufferGetBytesPerRow(buffer), space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                   bitmapInfo: CGImageAlphaInfo.noneSkipFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) {
            // The width fits, and the height may have to be a bit more. Studio cuts that off at both ends.
            let real = min(height, Int((Double(width) * Double(image.height) / Double(image.width)).rounded())), below = height - real - (height - real) / 2
            if real < height { context.setFillColor(.black); context.fill(CGRect(x: 0, y: 0, width: width, height: height)) }
            context.interpolationQuality = image.width == width ? .none : .medium
            context.setBlendMode(.copy)
            context.draw(image, in: CGRect(x: 0, y: below, width: width, height: real))
        }
        CVPixelBufferUnlockBaseAddress(buffer, [])
        var result: (Data?, Data)?
        let now = CMClockGetTime(CMClockGetHostTimeClock())
        VTCompressionSessionEncodeFrame(session, imageBuffer: buffer, presentationTimeStamp: now, duration: .invalid,
                                        frameProperties: whole ? [kVTEncodeFrameOptionKey_ForceKeyFrame: true] as CFDictionary : nil,
                                        infoFlagsOut: nil) { status, _, sample in
            if status == noErr, let sample { result = Self.parts(sample) }
        }
        VTCompressionSessionCompleteFrames(session, untilPresentationTimeStamp: now)    // so that it holds none back
        return result
    }

    /// Macs put the size in front of each piece. Decoders of a stream want a mark there.
    private static func parts(_ sample: CMSampleBuffer) -> (Data?, Data)? {
        let mark = Data([0, 0, 0, 1])
        guard let format = CMSampleBufferGetFormatDescription(sample), let block = CMSampleBufferGetDataBuffer(sample) else { return nil }
        var frame = Data(count: CMBlockBufferGetDataLength(block)), at = 0
        guard frame.withUnsafeMutableBytes({ CMBlockBufferCopyDataBytes(block, atOffset: 0, dataLength: $0.count, destination: $0.baseAddress!) }) == noErr
        else { return nil }
        while at + 4 <= frame.count {
            let size = frame[at..<at + 4].reduce(0) { $0 << 8 | Int($1) }
            frame.replaceSubrange(at..<at + 4, with: mark)
            at += 4 + size
        }
        let notes = (CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[CFString: Any]])?.first
        if notes?[kCMSampleAttachmentKey_NotSync] as? Bool == true { return (nil, frame) }
        var config = Data()
        for i in 0..<2 {
            var start: UnsafePointer<UInt8>?, size = 0
            guard CMVideoFormatDescriptionGetH264ParameterSetAtIndex(format, parameterSetIndex: i, parameterSetPointerOut: &start, parameterSetSizeOut: &size,
                                                                     parameterSetCountOut: nil, nalUnitHeaderLengthOut: nil) == noErr, let start else { return nil }
            config += mark + Data(bytes: start, count: size)
        }
        return (config, frame)
    }
}

/// The size of the video for a display of this size, as Studio's own helper has it.
func size(for display: CGSize, in room: (width: Int, height: Int)) -> (Int, Int) {
    var most = (Double(room.width), Double(room.height))
    if most.0 <= 0 || most.1 <= 0 { most = (display.width, display.height) }
    if most.0 < display.width / 2 || most.1 < display.height / 2 { most = (most.0 * 2, most.1 * 2) }
    let scale = max(min(1, min(most.0, 4096) / display.width, min(most.1, 4096) / display.height), 128 / min(display.width, display.height))
    let width = (Int((display.width * scale).rounded()) + 7) / 8 * 8
    return (width, (Int((Double(width) * display.height / display.width).rounded()) + 1) / 2 * 2)
}

func write(_ data: Data) {
    data.withUnsafeBytes { bytes in
        var done = 0
        while done < bytes.count {
            let n = Darwin.write(1, bytes.baseAddress! + done, bytes.count - done)
            if n <= 0 { exit(0) }
            done += n
        }
    }
}

func watch() {  // the app's pictures, one at a time: it draws no more for this than Studio takes
    while true {
        state.lock.lock()
        while !state.on || state.app.isEmpty { state.lock.wait() }
        let app = state.app
        state.lock.unlock()
        guard let line = Direct("\(bus)/\(app).screen") else { Thread.sleep(forTimeInterval: 0.05); continue }
        state.lock.withLock { state.line = line }
        while state.lock.withLock({ state.on && state.app == app }), let image = line.picture() {
            state.lock.lock()
            if state.app == app { state.newest = image; state.lock.broadcast() }
            while state.newest != nil && state.on && state.app == app { state.lock.wait() }
            state.lock.unlock()
        }
        state.lock.withLock { if state.line === line { state.line = nil } }
    }
}

func film() {
    var encoder: Encoder?, last: CGImage?, shape = (app: "", width: 0, height: 0), display = Display(width: 0, height: 0, rotation: 0)
    var again = 0, next = Date.distantPast
    while true {
        state.lock.lock()
        while !(state.on && (state.newest != nil || last != nil && (state.ask || again > 0))) {
            state.lock.wait()
        }
        // A picture that stays is sent a few times more, and gets sharper with that.
        if state.newest == nil && !state.ask && state.lock.wait(until: Date() + 0.1) && state.newest == nil { state.lock.unlock(); continue }
        guard state.on, let image = state.newest ?? last else { state.lock.unlock(); continue }
        again = state.newest != nil ? 3 : again - 1
        let app = state.app, room = state.room
        var whole = state.ask
        state.ask = false
        last = image
        state.newest = nil
        state.lock.broadcast()
        state.lock.unlock()

        if shape != (app, image.width, image.height) {
            if let reply = Link(app)?.ask("display"), let told = try? JSONDecoder().decode(Display.self, from: reply) { display = told }
            if (display.width, display.height) != (image.width, image.height) { display = Display(width: image.width, height: image.height, rotation: 0) }
            shape = (app, image.width, image.height)
        }
        let (width, height) = size(for: CGSize(width: image.width, height: image.height), in: room)
        if encoder?.width != width || encoder?.height != height { encoder = Encoder(width, height); whole = true }
        guard let made = encoder?.encode(image, whole: whole) else { encoder = nil; Thread.sleep(forTimeInterval: 0.05); continue }
        let turned = display.rotation / 90 % 2 != 0
        for (kind, data) in [(0, made.config), (1, made.frame)] {
            guard let data else { continue }
            let head = [kind, turned ? display.height : display.width, turned ? display.width : display.height, display.rotation / 90, rate, data.count]
            write(head.map { Int32($0) }.withUnsafeBytes { Data($0) } + data)
        }
        let wait = next.timeIntervalSinceNow    // no more than 60 a second
        if wait > 0 { Thread.sleep(forTimeInterval: wait) }
        next = max(Date(), next) + 1.0 / 62
    }
}

signal(SIGPIPE, SIG_IGN)
for work in [watch, film] {
    let thread = Thread(block: work)
    thread.qualityOfService = .userInteractive
    thread.start()
}
while let text = readLine() {
    let words = text.split(separator: " "), numbers = words.dropFirst().map { Double($0) ?? 0 }
    if words.first == "touch", numbers.count == 5, let kind = Touch.Kind(rawValue: Int32(numbers[0])) {
        state.lock.withLock { state.line }?.send(Touch(kind: kind, x: numbers[1], y: numbers[2], dx: numbers[3], dy: numbers[4], time: ProcessInfo.processInfo.systemUptime))
        continue
    }
    state.lock.lock()
    let before = state.line
    switch words.first {
    case "app" where words.count == 2 && state.app != words[1]: (state.app, state.line, state.newest) = (String(words[1]), nil, nil); before?.stop()
    case "room" where numbers.count == 2: state.room = (Int(numbers[0]), Int(numbers[1])); state.ask = true
    case "start": (state.on, state.ask) = (true, true)
    case "stop": state.on = false; before?.stop()
    default: break
    }
    state.lock.broadcast()
    state.lock.unlock()
}
