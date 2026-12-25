// Draws the pictures for the demo phone's gallery: photos FOLDER. All drawn here, so there is nobody's photo in the videos.
import AppKit
let folder = CommandLine.arguments[1]
let looks: [(String, [CGFloat], Bool)] = [("Lisbon", [0.04, 0.60], false), ("Fjord", [0.55, 0.60], true), ("Dunes", [0.09, 0.07], false), ("Forest", [0.42, 0.35], true), ("Evening", [0.80, 0.70], true), ("Meadow", [0.56, 0.25], false)]
// Eighteen more, each a little different, so that large screens are full too.
func view(_ k: Int) -> (String, [CGFloat], Bool) {
    let first = CGFloat((k * 37 + 11) % 100) / 100, second = CGFloat((k * 61 + 45) % 100) / 100
    return ("View \(k + 1)", [first, second], k % 3 == 1)
}
let all: [(String, [CGFloat], Bool)] = looks + (0..<18).map(view)
for (i, (name, hue, water)) in all.enumerated() {
    let w = 1200, h = 1500
    let c = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    func color(_ h: CGFloat, _ s: CGFloat, _ b: CGFloat, _ a: CGFloat = 1) -> CGColor { NSColor(colorSpace: .sRGB, hue: h, saturation: s, brightness: b, alpha: a).cgColor }
    let sky = CGGradient(colorsSpace: nil, colors: [color(0.11, 0.25, 1), color(hue[0], 0.5, 0.93)] as CFArray, locations: [0, 1])!
    c.drawLinearGradient(sky, start: CGPoint(x: 0, y: 550), end: CGPoint(x: 0, y: h), options: [.drawsBeforeStartLocation])
    let sun = CGPoint(x: 260 + (i * 317) % 700, y: 960 + (i * 131) % 260)
    for r in stride(from: 260, to: 90, by: -20) { c.setFillColor(color(0.12, 0.2, 1, 0.07)); c.fillEllipse(in: CGRect(x: sun.x - CGFloat(r), y: sun.y - CGFloat(r), width: CGFloat(2 * r), height: CGFloat(2 * r))) }
    c.setFillColor(color(0.12, 0.12, 1)); c.fillEllipse(in: CGRect(x: sun.x - 85, y: sun.y - 85, width: 170, height: 170))
    for layer in 0..<5 {
        let l = Double(layer), base = 860 - l * 150
        c.move(to: CGPoint(x: 0, y: 0))
        for x in stride(from: 0, through: w, by: 6) {
            let t = Double(x), y = base + sin(t / (260 - l * 30) + Double(i) * 1.7 + l * 2.1) * (120 - l * 14) + sin(t / 71 + l * 3 + Double(i)) * (26 - l * 3)
            c.addLine(to: CGPoint(x: t, y: y))
        }
        c.addLine(to: CGPoint(x: w, y: 0)); c.closePath()
        c.setFillColor(color(hue[1], 0.28 + 0.1 * CGFloat(layer), 0.80 - 0.14 * CGFloat(layer))); c.fillPath()
    }
    if water {
        c.setFillColor(color(hue[0], 0.45, 0.62)); c.fill(CGRect(x: 0, y: 0, width: w, height: 330))
        for k in 0..<26 { c.setFillColor(color(0.12, 0.15, 1, 0.22)); let ww = CGFloat(60 + (k * 73) % 220); let shift = CGFloat((k * 37) % 90 - 45); let left: CGFloat = sun.x - ww / 2 + shift; c.fill(CGRect(x: left, y: CGFloat(310 - k * 12), width: ww, height: 4)) }
    }
    let rep = NSBitmapImageRep(cgImage: c.makeImage()!)
    try! rep.representation(using: .jpeg, properties: [.compressionFactor: 0.9])!.write(to: URL(fileURLWithPath: "\(folder)/\(name).jpg"))
}
