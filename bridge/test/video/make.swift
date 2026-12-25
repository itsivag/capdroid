// make OUT W H FPS SECONDS [avc|hevc] [turn=DEGREES] [sound] [709|601] [full] [still] [baseline]
// A video whose pictures say which one they are: four colours in the corners, turned by one corner every second,
// and in the middle eight fields, white or black, with the picture's number. The sound is a tone in the first tenth of every second.
import AVFoundation
let a = CommandLine.arguments, w = Int(a[2])!, h = Int(a[3])!, fps = Int32(a[4])!, frames = Int(Double(a[5])! * Double(fps)), more = Set(a[6...])
let out = URL(fileURLWithPath: a[1])
try? FileManager.default.removeItem(at: out)
let writer = try! AVAssetWriter(outputURL: out, fileType: a[1].hasSuffix("mov") ? .mov : .mp4)
let matrix = more.contains("601") ? AVVideoYCbCrMatrix_ITU_R_601_4 : AVVideoYCbCrMatrix_ITU_R_709_2
var compression: [String: Any] = [AVVideoAverageBitRateKey: w * h * 4, AVVideoMaxKeyFrameIntervalKey: Int(fps)]
if more.contains("baseline") { compression[AVVideoProfileLevelKey] = AVVideoProfileLevelH264BaselineAutoLevel; compression[AVVideoAllowFrameReorderingKey] = false }
let video = AVAssetWriterInput(mediaType: .video, outputSettings: [AVVideoCodecKey: more.contains("hevc") ? AVVideoCodecType.hevc : .h264, AVVideoWidthKey: w, AVVideoHeightKey: h,
    AVVideoCompressionPropertiesKey: compression,
    AVVideoColorPropertiesKey: [AVVideoColorPrimariesKey: more.contains("601") ? AVVideoColorPrimaries_SMPTE_C : AVVideoColorPrimaries_ITU_R_709_2, AVVideoTransferFunctionKey: AVVideoTransferFunction_ITU_R_709_2, AVVideoYCbCrMatrixKey: matrix]])
let turn = Int(more.first { $0.hasPrefix("turn=") }?.dropFirst(5) ?? "0")!
video.transform = CGAffineTransform(rotationAngle: CGFloat(turn) * .pi / 180)
video.expectsMediaDataInRealTime = false
// YUV made here, so that nothing else decides about the colours
let (kr, kb) = more.contains("601") ? (0.299, 0.114) : (0.2126, 0.0722), full = more.contains("full")
let input = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: video, sourcePixelBufferAttributes: [
    kCVPixelBufferPixelFormatTypeKey as String: full ? kCVPixelFormatType_420YpCbCr8BiPlanarFullRange : kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange, kCVPixelBufferWidthKey as String: w, kCVPixelBufferHeightKey as String: h])
writer.add(video)
var audio: AVAssetWriterInput?
if more.contains("sound") {
    audio = AVAssetWriterInput(mediaType: .audio, outputSettings: [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 44100, AVNumberOfChannelsKey: 2, AVEncoderBitRateKey: 128000])
    audio!.expectsMediaDataInRealTime = false
    writer.add(audio!)
}
writer.startWriting()
writer.startSession(atSourceTime: .zero)
func yuv(_ c: (Double, Double, Double)) -> (UInt8, UInt8, UInt8) {
    let y = kr * c.0 + (1 - kr - kb) * c.1 + kb * c.2, u = (c.2 - y) / (2 * (1 - kb)), v = (c.0 - y) / (2 * (1 - kr))
    return full ? (UInt8((y * 255).rounded()), UInt8((128 + u * 255).rounded()), UInt8((128 + v * 255).rounded())) : (UInt8((16 + y * 219).rounded()), UInt8((128 + u * 224).rounded()), UInt8((128 + v * 224).rounded()))
}
let colors = [(200.0, 40.0, 40.0), (40.0, 200.0, 40.0), (40.0, 40.0, 200.0), (200.0, 200.0, 40.0)].map { yuv(($0.0 / 255, $0.1 / 255, $0.2 / 255)) }, white = yuv((1, 1, 1)), black = yuv((0, 0, 0))
func picture(_ n: Int) -> CVPixelBuffer {
    var made: CVPixelBuffer?
    CVPixelBufferPoolCreatePixelBuffer(nil, input.pixelBufferPool!, &made)
    let b = made!
    CVPixelBufferLockBaseAddress(b, [])
    let y = CVPixelBufferGetBaseAddressOfPlane(b, 0)!.assumingMemoryBound(to: UInt8.self), c = CVPixelBufferGetBaseAddressOfPlane(b, 1)!.assumingMemoryBound(to: UInt8.self)
    let ys = CVPixelBufferGetBytesPerRowOfPlane(b, 0), cs = CVPixelBufferGetBytesPerRowOfPlane(b, 1), second = more.contains("still") ? 0 : n / Int(fps)
    func color(_ px: Int, _ py: Int) -> (UInt8, UInt8, UInt8) {
        if py >= h * 3 / 8 && py < h * 5 / 8 && px >= w / 10 && px < w * 9 / 10 { // eight fields, 10% of the width each
            return n >> (7 - (px * 10 / w - 1)) & 1 == 1 ? white : black
        }
        let corner = py < h / 2 ? (px < w / 2 ? 0 : 1) : (px < w / 2 ? 3 : 2) // clockwise
        return colors[(corner + second) % 4]
    }
    for j in 0..<h { for i in 0..<w { y[j * ys + i] = color(i, j).0 } }
    for j in 0..<h / 2 { for i in 0..<w / 2 { let k = color(i * 2, j * 2); c[j * cs + 2 * i] = k.1; c[j * cs + 2 * i + 1] = k.2 } }
    CVPixelBufferUnlockBaseAddress(b, [])
    return b
}
let group = DispatchGroup()
group.enter()
var n = 0
video.requestMediaDataWhenReady(on: DispatchQueue(label: "video")) {
    while video.isReadyForMoreMediaData {
        if n == frames { video.markAsFinished(); group.leave(); return }
        input.append(picture(n), withPresentationTime: CMTime(value: CMTimeValue(n), timescale: fps))
        n += 1
    }
}
if let audio {
    group.enter()
    var at = 0
    var description = AudioStreamBasicDescription(mSampleRate: 44100, mFormatID: kAudioFormatLinearPCM, mFormatFlags: kAudioFormatFlagIsSignedInteger | kAudioFormatFlagIsPacked, mBytesPerPacket: 4, mFramesPerPacket: 1, mBytesPerFrame: 4, mChannelsPerFrame: 2, mBitsPerChannel: 16, mReserved: 0)
    var format: CMAudioFormatDescription?
    CMAudioFormatDescriptionCreate(allocator: nil, asbd: &description, layoutSize: 0, layout: nil, magicCookieSize: 0, magicCookie: nil, extensions: nil, formatDescriptionOut: &format)
    let all = frames * 44100 / Int(fps)
    audio.requestMediaDataWhenReady(on: DispatchQueue(label: "audio")) {
        while audio.isReadyForMoreMediaData {
            if at >= all { audio.markAsFinished(); group.leave(); return }
            let count = min(4410, all - at)
            var samples = [Int16](repeating: 0, count: count * 2)
            for i in 0..<count where (at + i) % 44100 < 4410 { let s = Int16(12000 * sin(Double(at + i) * 2 * .pi * 880 / 44100)); samples[2 * i] = s; samples[2 * i + 1] = s }
            var block: CMBlockBuffer?, sample: CMSampleBuffer?
            CMBlockBufferCreateWithMemoryBlock(allocator: nil, memoryBlock: nil, blockLength: count * 4, blockAllocator: nil, customBlockSource: nil, offsetToData: 0, dataLength: count * 4, flags: kCMBlockBufferAssureMemoryNowFlag, blockBufferOut: &block)
            CMBlockBufferReplaceDataBytes(with: samples, blockBuffer: block!, offsetIntoDestination: 0, dataLength: count * 4)
            CMAudioSampleBufferCreateReadyWithPacketDescriptions(allocator: nil, dataBuffer: block!, formatDescription: format!, sampleCount: count, presentationTimeStamp: CMTime(value: CMTimeValue(at), timescale: 44100), packetDescriptions: nil, sampleBufferOut: &sample)
            audio.append(sample!)
            at += count
        }
    }
}
group.wait()
let done = DispatchSemaphore(value: 0)
writer.finishWriting { done.signal() }
done.wait()
if writer.status != .completed { print("failed: \(String(describing: writer.error))"); exit(1) }
