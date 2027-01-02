// What is at the edges of the phone's screen: the camera's hole in it, the areas that an app keeps from the gesture for
// Back, and the place of the three buttons. No window is needed here, so bridge/test/edges can test it.
import AppKit

enum Edges {
    /// Android puts three buttons at the side of a phone that lies, but not of a tablet: see `atSide` in Bars.java. 1.75 pixels are one dp.
    static func buttonsAtSide(_ display: CGSize) -> Bool { display.width > display.height && display.height / 1.75 < 600 }

    /// Which edge a touch at `p` starts at, on a screen that fills `area` and has `kept` pixels which belong to the app. `unit` is one dp.
    /// Without gestures, only a hidden bar is of interest: `lacks` says at which edge the app has hidden one.
    static func edge(at p: CGPoint, in area: CGRect, display: CGSize, unit: CGFloat, top: CGFloat, gestures: Bool, kept: [CGRect], lacks: (Edge) -> Bool) -> Edge {
        let near = 24 * unit, scale = area.width / max(1, display.width)
        if p.y < area.minY + top * scale { return .top }
        let atSide = !gestures && buttonsAtSide(display)
        if atSide { return p.x > area.maxX - near && lacks(.right) ? .right : .none }
        if p.y > area.maxY - near && (gestures || lacks(.bottom)) { return .bottom }
        guard gestures else { return .none }
        let place = CGPoint(x: (p.x - area.minX) / scale, y: (p.y - area.minY) / scale)
        if kept.contains(where: { $0.contains(place) }) { return .none }
        return p.x < area.minX + near ? .left : p.x > area.maxX - near ? .right : .none
    }

    /// Where the bar goes. `height` as if it were at the bottom.
    static func bar(_ screen: CGRect, height: CGFloat, atSide: Bool) -> CGRect {
        atSide ? CGRect(x: screen.maxX - height, y: screen.minY, width: height, height: screen.height)
            : CGRect(x: screen.minX, y: screen.maxY - height, width: screen.width, height: height)
    }

    /// The camera's hole in a skin's screen, in pixels of a display of this size as it is normally held; nil if there is none, or it
    /// is not clear. The layout file says at most that there is one, so look for it in the picture that lies over the screen.
    static func hole(skin folder: String, display: CGSize) -> CGRect? {
        let folder = URL(fileURLWithPath: folder)
        guard let text = try? String(contentsOf: folder.appendingPathComponent("layout"), encoding: .utf8), let parts = Block.parse(text)["parts"] else { return nil }
        guard let front = parts.blocks.lazy.compactMap({ $0.block["foreground"] }).first, let name = front.values["mask"] ?? front.values["image"],
              let source = CGImageSourceCreateWithURL(folder.appendingPathComponent(name) as CFURL, nil), let image = CGImageSourceCreateImageAtIndex(source, 0, [kCGImageSourceShouldCache: false] as CFDictionary),
              var hole = hole(in: image) else { return nil }
        var size = CGSize(width: image.width, height: image.height)
        if display.width > display.height && size.width < size.height { // a tablet, which lies on its left side
            hole = CGRect(x: hole.minY, y: size.width - hole.maxX, width: hole.height, height: hole.width)
            size = CGSize(width: size.height, height: size.width)
        }
        let across = display.width / size.width, down = display.height / size.height
        return CGRect(x: hole.minX * across, y: hole.minY * down, width: hole.width * across, height: hole.height * down).integral
            .intersection(CGRect(origin: .zero, size: display))
    }

    /// What covers the screen, apart from its corners and a thin line around it. It has to be small and near an edge.
    static func hole(in image: CGImage) -> CGRect? {
        let width = image.width, height = image.height, short = min(width, height), line = max(2, short / 150)
        guard short > 100, let c = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width, space: CGColorSpaceCreateDeviceGray(),
                                             bitmapInfo: CGImageAlphaInfo.alphaOnly.rawValue) else { return nil }
        c.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        guard let alpha = c.data?.assumingMemoryBound(to: UInt8.self) else { return nil }
        var found: [(edge: CGRectEdge, place: CGRect)] = []
        for start in 0..<width * height where alpha[start] >= 64 {
            var left = width, right = -1, top = height, bottom = -1, next = [start]
            func inside(_ x: Int, _ y: Int) -> Bool { x >= line && y >= line && x < width - line && y < height - line }
            guard inside(start % width, start / width) else { continue }
            alpha[start] = 0
            while let at = next.popLast() {
                let x = at % width, y = at / width
                (left, right, top, bottom) = (min(left, x), max(right, x), min(top, y), max(bottom, y))
                for (x, y) in [(x - 1, y), (x + 1, y), (x, y - 1), (x, y + 1)] where inside(x, y) && alpha[y * width + x] >= 64 {
                    alpha[y * width + x] = 0
                    next.append(y * width + x)
                }
            }
            if max(right - left, bottom - top) < short / 100 { continue }
            let sides = left == line || right == width - line - 1, ends = top == line || bottom == height - line - 1
            if sides && ends { continue }   // a corner
            if left == line { left = 0 }
            if top == line { top = 0 }
            if right == width - line - 1 { right = width - 1 }
            if bottom == height - line - 1 { bottom = height - 1 }
            let far: [(CGRectEdge, Int)] = [(.minXEdge, right + 1), (.minYEdge, bottom + 1), (.maxXEdge, width - left), (.maxYEdge, height - top)]
            let near = far.min { $0.1 < $1.1 }!
            let long = near.0 == .minXEdge || near.0 == .maxXEdge ? bottom - top : right - left
            if near.1 > max(width, height) / 8 || long > short * 6 / 10 { return nil }
            found.append((near.0, CGRect(x: left, y: top, width: right - left + 1, height: bottom - top + 1)))
        }
        // Android has one place at each edge. Two holes side by side are one there; anything else is no camera.
        guard let first = found.first, found.allSatisfy({ $0.edge == first.edge }) else { return nil }
        return found.reduce(first.place) { $0.union($1.place) }
    }

    /// For capdroid, instead of the window: a line for each skin, with the size of its display and the hole, or an empty one.
    static func printHoles(_ sizes: [(folder: String, display: CGSize)]) -> Never {
        for (folder, display) in sizes {
            let hole = hole(skin: folder, display: display).map { [display.width, display.height, $0.minX, $0.minY, $0.maxX, $0.maxY] } ?? []
            print(hole.map { "\(Int($0))" }.joined(separator: " "))
        }
        exit(0)
    }
}
