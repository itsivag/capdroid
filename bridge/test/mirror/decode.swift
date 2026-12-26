// Reads parts of a video, each with its size (32 bits) in front, as a decoder in Android Studio gets them: one picture has to come out of
// each at once. Prints the size of each picture, and the colours in the middle of its four quarters.
import VideoToolbox

var format: CMVideoFormatDescription?, session: VTDecompressionSession?
let input = FileHandle.standardInput
setbuf(stdout, nil)
func pieces(_ data: Data) -> [Data] {
    var starts: [Int] = [], bytes = [UInt8](data), found: [Data] = []
    for i in 0..<max(0, bytes.count - 3) where bytes[i] == 0 && bytes[i + 1] == 0 && bytes[i + 2] == 0 && bytes[i + 3] == 1 { starts.append(i + 4) }
    for (i, start) in starts.enumerated() { found.append(Data(bytes[start..<(i + 1 < starts.count ? starts[i + 1] - 4 : bytes.count)])) }
    bytes = []
    return found
}
while let head = try? input.read(upToCount: 4), head.count == 4 {
    let size = Int(head.withUnsafeBytes { $0.loadUnaligned(as: UInt32.self) })
    var data = Data()
    while data.count < size, let more = try? input.read(upToCount: size - data.count), !more.isEmpty { data += more }
    let parts = pieces(data), sets = parts.filter { [7, 8].contains($0[0] & 31) }
    if sets.count == 2 {
        let raw = sets.map { [UInt8]($0) }
        raw[0].withUnsafeBufferPointer { a in raw[1].withUnsafeBufferPointer { b in
            var made: CMVideoFormatDescription?
            CMVideoFormatDescriptionCreateFromH264ParameterSets(allocator: nil, parameterSetCount: 2, parameterSetPointers: [a.baseAddress!, b.baseAddress!],
                                                                parameterSetSizes: [a.count, b.count], nalUnitHeaderLength: 4, formatDescriptionOut: &made)
            format = made
        } }
        session = nil
        VTDecompressionSessionCreate(allocator: nil, formatDescription: format!, decoderSpecification: nil,
                                     imageBufferAttributes: [kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA] as CFDictionary,
                                     outputCallback: nil, decompressionSessionOut: &session)
    }
    var frame = Data()
    for part in parts where ![7, 8].contains(part[0] & 31) { frame += withUnsafeBytes(of: UInt32(part.count).bigEndian) { Data($0) } + part }
    var block: CMBlockBuffer?, sample: CMSampleBuffer?, length = frame.count, said = "nothing"
    CMBlockBufferCreateWithMemoryBlock(allocator: nil, memoryBlock: nil, blockLength: length, blockAllocator: nil, customBlockSource: nil, offsetToData: 0,
                                       dataLength: length, flags: kCMBlockBufferAssureMemoryNowFlag, blockBufferOut: &block)
    frame.withUnsafeBytes { _ = CMBlockBufferReplaceDataBytes(with: $0.baseAddress!, blockBuffer: block!, offsetIntoDestination: 0, dataLength: length) }
    CMSampleBufferCreateReady(allocator: nil, dataBuffer: block, formatDescription: format, sampleCount: 1, sampleTimingEntryCount: 0, sampleTimingArray: nil,
                              sampleSizeEntryCount: 1, sampleSizeArray: &length, sampleBufferOut: &sample)
    if let session, let sample {
        VTDecompressionSessionDecodeFrame(session, sampleBuffer: sample, flags: [], infoFlagsOut: nil) { status, _, image, _, _ in
            guard status == noErr, let image else { said = "error \(status)"; return }
            CVPixelBufferLockBaseAddress(image, .readOnly)
            let w = CVPixelBufferGetWidth(image), h = CVPixelBufferGetHeight(image), row = CVPixelBufferGetBytesPerRow(image)
            let at = CVPixelBufferGetBaseAddress(image)!.assumingMemoryBound(to: UInt8.self)
            said = "\(w) \(h)" + [(1, 1), (3, 1), (1, 3), (3, 3)].map { x, y in
                let p = at + h * y / 4 * row + w * x / 4 * 4
                return " \(p[2]) \(p[1]) \(p[0])"
            }.joined()
            CVPixelBufferUnlockBaseAddress(image, .readOnly)
        }
    }
    print(said)
}
