// Videos of the phone's screen, saved where the screenshots go.
import AVFoundation
import AppKit

/// Makes a video of these views, which lie over each other, and of the picture below them. Without sound.
final class Recorder {
    let file: URL
    private let writer: AVAssetWriter, input: AVAssetWriterInput, adaptor: AVAssetWriterInputPixelBufferAdaptor
    private let size: CGSize
    private let views: [NSView]
    private let picture: () -> CGImage?     // the app on the screen, at its full size
    private let busy: () -> Bool            // whether something else than that picture may be moving
    private let line = DispatchQueue(label: "recorder", qos: .userInitiated)
    private let start = CACurrentMediaTime()
    private let awake = ProcessInfo.processInfo.beginActivity(options: .userInitiated, reason: "Recording the phone’s screen")
    private var timer: Timer?
    private var shown: CGImage?             // in the newest frame
    private var drawn = -1.0, cost = 0.0, sent = -1.0

    var seconds: Double { CACurrentMediaTime() - start }
    /// What went wrong while it was recording.
    var problem: Error? { writer.status == .failed ? writer.error : nil }

    init(_ file: URL, size whole: CGSize, views: [NSView], picture: @escaping () -> CGImage?, busy: @escaping () -> Bool) throws {
        self.file = file
        self.views = views
        self.picture = picture
        self.busy = busy
        size = CGSize(width: Int(whole.width) & ~1, height: Int(whole.height) & ~1) // H.264 has only even sizes
        writer = try AVAssetWriter(outputURL: file, fileType: .mp4)
        writer.movieFragmentInterval = CMTime(seconds: 5, preferredTimescale: 600)  // so that the file can be played even if this program is killed
        input = AVAssetWriterInput(mediaType: .video, outputSettings: [
            AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: size.width, AVVideoHeightKey: size.height,
            AVVideoColorPropertiesKey: [AVVideoColorPrimariesKey: AVVideoColorPrimaries_ITU_R_709_2, AVVideoTransferFunctionKey: AVVideoTransferFunction_ITU_R_709_2,
                                        AVVideoYCbCrMatrixKey: AVVideoYCbCrMatrix_ITU_R_709_2],
            // Frames in their own order: with others, the end of a video with few frames often did not fit its fragments, and was lost (-16341).
            AVVideoCompressionPropertiesKey: [AVVideoAverageBitRateKey: Int(size.width * size.height * 8), AVVideoExpectedSourceFrameRateKey: 60,
                                              AVVideoAllowFrameReorderingKey: false]])
        input.expectsMediaDataInRealTime = true
        adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA, kCVPixelBufferWidthKey as String: size.width,
            kCVPixelBufferHeightKey as String: size.height, kCVPixelBufferIOSurfacePropertiesKey as String: [:] as [String: Any]])
        writer.add(input)
        guard writer.startWriting() else { throw writer.error ?? CocoaError(.fileWriteUnknown) }
        writer.startSession(atSourceTime: .zero)
        step()
        let timer = Timer(timeInterval: 1 / 60, repeats: true) { [weak self] _ in self?.step() }
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer
    }

    /// A frame, if there is something new to see. Drawing takes at most half of the main thread's time.
    private func step() {
        let now = seconds
        guard now >= drawn + cost * 2, let image = picture() else { return }
        guard image !== shown || busy() || now > drawn + 0.25 else { return }  // the clock and the bars change without a new picture
        shown = image
        drawn = now
        add(at: now)
        cost = seconds - now
    }

    private func add(at time: Double) {
        guard let pool = adaptor.pixelBufferPool, time > sent else { return }
        var made: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(nil, pool, &made)
        guard let buffer = made else { return }
        CVPixelBufferLockBaseAddress(buffer, [])
        if let c = CGContext(data: CVPixelBufferGetBaseAddress(buffer), width: Int(size.width), height: Int(size.height), bitsPerComponent: 8,
                             bytesPerRow: CVPixelBufferGetBytesPerRow(buffer), space: CGColorSpace(name: CGColorSpace.sRGB)!,
                             bitmapInfo: CGImageAlphaInfo.noneSkipFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) { draw(in: c) }
        CVPixelBufferUnlockBaseAddress(buffer, [])
        sent = time
        line.async { [input, adaptor] in
            if input.isReadyForMoreMediaData { adaptor.append(buffer, withPresentationTime: CMTime(seconds: time, preferredTimescale: 60000)) }
        }
    }

    private func draw(in c: CGContext) {
        c.setFillColor(.black)
        c.fill(CGRect(origin: .zero, size: size))
        guard let shown, let first = views.first, first.bounds.width > 0 else { return }
        // Turned, or in another size than at the start, it is as large as fits.
        let whole = CGSize(width: shown.width, height: shown.height), scale = min(size.width / whole.width, size.height / whole.height)
        // An odd size loses its last line of pixels instead of getting blurred.
        let part = abs(scale - 1) < 0.01 ? whole : CGSize(width: whole.width * scale, height: whole.height * scale)
        let area = CGRect(x: ((size.width - part.width) / 2).rounded(.up), y: ((size.height - part.height) / 2).rounded(.up), width: part.width, height: part.height)
        c.interpolationQuality = scale == 1 ? .none : .medium
        c.draw(shown, in: area)     // also behind the corners, which are round on the screen
        c.clip(to: area)
        for view in views where !view.isHidden && view.alphaValue > 0 {
            guard let layer = view.layer else { continue }
            c.saveGState()
            c.translateBy(x: area.minX, y: view.isFlipped ? area.maxY : area.minY)
            c.scaleBy(x: area.width / view.bounds.width, y: area.height / view.bounds.height * (view.isFlipped ? -1 : 1))
            (layer.presentation() ?? layer).render(in: c)
            c.restoreGState()
        }
    }

    /// Finish the file. The picture is for showing that it is there.
    func stop(_ then: @escaping (Error?) -> Void) {
        timer?.invalidate()
        timer = nil
        let end = max(seconds, sent + 0.05)
        add(at: end - 0.02)     // the last picture may have been there for a while
        line.async { [self] in
            guard writer.status == .writing else { answer { then(self.writer.error ?? CocoaError(.fileWriteUnknown)) }; return }
            input.markAsFinished()
            writer.endSession(atSourceTime: CMTime(seconds: end, preferredTimescale: 60000))
            writer.finishWriting { self.answer { then(self.writer.status == .completed ? nil : self.writer.error) } }
        }
    }

    /// On the main thread. Not through the main queue, which stands still if quitting began on it.
    private func answer(_ work: @escaping () -> Void) {
        RunLoop.main.perform(inModes: [.common]) { [awake] in
            ProcessInfo.processInfo.endActivity(awake)
            work()
        }
        CFRunLoopWakeUp(CFRunLoopGetMain())
    }
}
