// Android emulator skins: a folder with a `layout` file and images of the phone around the screen.
import AppKit
import CoreVideo
import IOSurface

/// One `name { key value ... }` block of a layout file.
final class Block {
    var values: [String: String] = [:]
    var blocks: [(name: String, block: Block)] = []

    subscript(_ name: String) -> Block? { blocks.first { $0.name == name }?.block }
    func number(_ key: String) -> CGFloat { CGFloat(Double(values[key] ?? "") ?? 0) }

    static func parse(_ text: String) -> Block {
        let lines = text.split(whereSeparator: \.isNewline).map { $0.split(separator: "#", omittingEmptySubsequences: false)[0] }
        let spaced = lines.joined(separator: " ").replacingOccurrences(of: "{", with: " { ").replacingOccurrences(of: "}", with: " } ")
        var words = spaced.split(whereSeparator: \.isWhitespace).map(String.init)[...]
        func block() -> Block {
            let b = Block()
            while let word = words.popFirst(), word != "}" {
                guard let next = words.popFirst(), next != "}" else { break }
                if next == "{" { b.blocks.append((word, block())) } else { b.values[word] = next }
            }
            return b
        }
        return block()
    }
}

struct Skin {
    struct Button { let name: String; let rect: CGRect; let image: CGImage; let turned: CGImage }

    let size: CGSize            // the whole picture, upright
    let screen: CGRect          // the display's place in it
    let back: CGImage
    let front: CGImage?         // drawn over the display: corners and camera
    let buttons: [Button]
    let cutOut: Bool            // only the phone is left of the picture
    let corner: CGFloat         // how round the display has to be so that it does not stick out of the phone

    init?(folder: String) {
        let folder = URL(fileURLWithPath: folder)
        guard let text = try? String(contentsOf: folder.appendingPathComponent("layout"), encoding: .utf8) else { return nil }
        let root = Block.parse(text)
        guard let parts = root["parts"], let layout = root["layouts"]?.blocks.first?.block else { return nil }
        func load(_ name: String?) -> CGImage? {
            guard let name, let source = CGImageSourceCreateWithURL(folder.appendingPathComponent(name) as CFURL, nil) else { return nil }
            // Each takes some 16 MB unpacked, and is only looked at now and then: see Phone.
            return CGImageSourceCreateImageAtIndex(source, 0, [kCGImageSourceShouldCache: false] as CFDictionary)
        }
        var screen: CGRect?, back: CGImage?, front: CGImage?, buttons: [Button] = []
        for (_, place) in layout.blocks {
            guard let part = parts[place.values["name"] ?? ""] else { continue }
            let x = place.number("x"), y = place.number("y")
            if let display = part["display"] {
                screen = CGRect(x: x + display.number("x"), y: y + display.number("y"),
                                width: display.number("width"), height: display.number("height"))
            }
            if let image = load(part["background"]?.values["image"]) {
                let shade = part["background"]?.number("shade") ?? 0
                func shaded(_ image: CGImage) -> CGImage {
                    Self.darker(image, CGRect(x: 0, y: 0, width: image.width, height: image.height), by: shade) ?? image
                }
                back = shaded(image)
                front = load(part["foreground"]?.values["mask"] ?? part["foreground"]?.values["image"]).map(shaded)
                for (name, b) in part["buttons"]?.blocks ?? [] {
                    // Without a picture of its own, a button is a part of the phone's picture, and darker while it is pressed.
                    let part = CGRect(x: b.number("x"), y: b.number("y"), width: b.number("width"), height: b.number("height"))
                    guard let image = load(b.values["image"]) ?? Self.darker(back, part), let turned = Self.turn(image) else { continue }
                    buttons.append(Button(name: name, rect: CGRect(x: x + b.number("x"), y: y + b.number("y"),
                                                                   width: CGFloat(image.width), height: CGFloat(image.height)),
                                          image: image, turned: turned))
                }
            }
        }
        guard var screen, screen.width > 0, screen.height > 0, var back else { return nil }
        // The picture's own size: the layout's is a few pixels off for the Pixels, and the frame would not fit the screen.
        var whole = CGSize(width: max(CGFloat(back.width), screen.maxX), height: max(CGFloat(back.height), screen.maxY))
        var isCut = false
        if let text = try? String(contentsOf: folder.appendingPathComponent("outline"), encoding: .utf8),
           case let outline = Block.parse(text), let path = Self.outline(outline) {
            if let old = front { front = Self.mend(old, with: back, screen, outline) ?? old }
            // Keep only what is inside the outline, with room for the pressed look of the side buttons.
            let box = buttons.reduce(path.boundingBox) { $0.union($1.rect) }.integral
            if let cut = Self.cut(back, path, box) {
                back = cut
                isCut = true
                whole = box.size
                screen = screen.offsetBy(dx: -box.minX, dy: -box.minY)
                buttons = buttons.map { Button(name: $0.name, rect: $0.rect.offsetBy(dx: -box.minX, dy: -box.minY),
                                               image: $0.image, turned: $0.turned) }
            }
        }
        self.screen = screen
        self.back = back
        self.front = front
        self.buttons = buttons
        size = whole
        cutOut = isCut
        corner = Self.corner(back, front, screen)
    }

    /// The front picture covers the display's corners as far as the phone goes. What is outside the phone, from the corner to its edge, is
    /// see-through in both pictures. The least radius that leaves all of that out.
    private static func corner(_ back: CGImage, _ front: CGImage?, _ screen: CGRect) -> CGFloat {
        let side = Int(min(screen.width, screen.height) / 5)
        func alpha(_ image: CGImage, _ place: CGRect) -> [UInt8]? { // of the corner's square, when the whole picture is at this place
            var out = [UInt8](repeating: 0, count: side * side)
            return out.withUnsafeMutableBytes { bytes -> Bool in
                guard let c = CGContext(data: bytes.baseAddress, width: side, height: side, bitsPerComponent: 8, bytesPerRow: side, space: CGColorSpaceCreateDeviceGray(),
                                        bitmapInfo: CGImageAlphaInfo.alphaOnly.rawValue) else { return false }
                c.draw(image, in: CGRect(x: place.minX, y: CGFloat(side) - place.maxY, width: place.width, height: place.height))
                return true
            } ? out : nil
        }
        var radius = 0
        for (right, bottom) in [(false, false), (true, false), (false, true), (true, true)] {
            let x = right ? screen.maxX - CGFloat(side) : screen.minX, y = bottom ? screen.maxY - CGFloat(side) : screen.minY
            guard let under = alpha(back, CGRect(x: -x, y: -y, width: CGFloat(back.width), height: CGFloat(back.height))),
                  let over = front.map({ alpha($0, CGRect(x: screen.minX - x, y: screen.minY - y, width: screen.width, height: screen.height)) }) ?? [UInt8](repeating: 0, count: side * side)
            else { return 0 }
            // In steps from the corner itself
            var seen = [Bool](repeating: false, count: side * side), next = [(0, 0)], outside: [(Int, Int)] = []
            while let (dx, dy) = next.popLast() {
                guard dx >= 0, dy >= 0, dx < side, dy < side, !seen[dy * side + dx] else { continue }
                seen[dy * side + dx] = true
                let at = (bottom ? side - 1 - dy : dy) * side + (right ? side - 1 - dx : dx)
                if (255 - Int(under[at])) * (255 - Int(over[at])) < 255 * 3 { continue }
                if dx == side - 1 || dy == side - 1 { return 0 }    // nothing separates the display from the outside
                outside.append((dx, dy))
                next += [(dx + 1, dy), (dx - 1, dy), (dx, dy + 1), (dx, dy - 1)]
            }
            for (dx, dy) in outside {
                while radius < side, dx >= radius || dy >= radius || (radius - dx) * (radius - dx) + (radius - dy) * (radius - dy) <= radius * radius { radius += 1 }
            }
        }
        return CGFloat(radius == 0 ? 0 : min(side, radius + 2))
    }

    /// A part of a picture, by a share of 0 to 1 darker; nil for none.
    private static func darker(_ image: CGImage?, _ part: CGRect, by share: CGFloat = 0.45) -> CGImage? {
        guard share > 0, part.width > 0, part.height > 0, let cut = image?.cropping(to: part),
              let c = CGContext(data: nil, width: cut.width, height: cut.height, bitsPerComponent: 8, bytesPerRow: 0,
                                space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        let all = CGRect(x: 0, y: 0, width: cut.width, height: cut.height)
        c.draw(cut, in: all)
        c.setBlendMode(.sourceAtop)
        c.setFillColor(CGColor(gray: 0, alpha: share))
        c.fill(all)
        return c.makeImage()
    }

    /// The phone's outline: a `body` with rounded corners, and `bump` blocks for what sticks out of it.
    private static func outline(_ root: Block) -> CGPath? {
        guard let body = root["body"], body.number("width") > 0, body.number("height") > 0 else { return nil }
        var shape = rounded(body)
        for (name, bump) in root.blocks where name == "bump" {
            let points = (bump.values["points"] ?? "").split(separator: ";").compactMap { pair -> CGPoint? in
                let n = pair.split(separator: ",").compactMap { Double($0) }
                return n.count == 2 ? CGPoint(x: n[0], y: n[1]) : nil
            }
            if points.count > 2 { shape = shape.union(closed(points)) }
        }
        return shape
    }

    private static func closed(_ points: [CGPoint]) -> CGPath {
        let p = CGMutablePath()
        p.addLines(between: points)
        p.closeSubpath()
        return p
    }

    /// The body's rounded rectangle, or one that lies further in by `inset`.
    private static func rounded(_ body: Block, inset: CGFloat = 0) -> CGPath {
        let r = CGRect(x: body.number("x"), y: body.number("y"), width: body.number("width"), height: body.number("height"))
            .insetBy(dx: inset, dy: inset)
        let corner = max(0, body.number("corner") - inset), curve = max(1, body.number("curve"))  // curve 2 is a circle, more is squarer
        let steps = 48
        // One corner, as distances from the two sides that meet there.
        let arc = (0...steps).map { i -> CGPoint in
            let a = CGFloat(i) / CGFloat(steps) * .pi / 2
            return CGPoint(x: corner * (1 - pow(max(0, cos(a)), 2 / curve)), y: corner * (1 - pow(max(0, sin(a)), 2 / curve)))
        }
        var points = arc.map { CGPoint(x: r.minX + $0.x, y: r.minY + $0.y) }
        points += arc.reversed().map { CGPoint(x: r.maxX - $0.x, y: r.minY + $0.y) }
        points += arc.map { CGPoint(x: r.maxX - $0.x, y: r.maxY - $0.y) }
        points += arc.reversed().map { CGPoint(x: r.minX + $0.x, y: r.maxY - $0.y) }
        return closed(points)
    }

    /// The overlay's outer corners lie on the phone's metal frame, and may not match it: use the frame's own pixels there.
    private static func mend(_ front: CGImage, with back: CGImage, _ screen: CGRect, _ outline: Block) -> CGImage? {
        guard let body = outline["body"], body.number("frame") > 0,
              let c = CGContext(data: nil, width: Int(screen.width), height: Int(screen.height), bitsPerComponent: 8, bytesPerRow: 0,
                                space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
        else { return nil }
        let all = CGRect(origin: .zero, size: screen.size)
        c.draw(front, in: all)
        var flip = CGAffineTransform(a: 1, b: 0, c: 0, d: -1, tx: -screen.minX, ty: screen.maxY)
        guard let inside = rounded(body, inset: body.number("frame")).copy(using: &flip) else { return nil }
        c.addRect(all)
        c.addPath(inside)
        c.clip(using: .evenOdd)
        // The inner shape reaches past the screen on all sides, where even-odd would select it again; nothing is drawn there.
        c.draw(back, in: CGRect(x: -screen.minX, y: screen.maxY - CGFloat(back.height), width: CGFloat(back.width), height: CGFloat(back.height)))
        return c.makeImage()
    }

    /// The part of the image inside the path, cropped to the box. Coordinates run down from the top.
    private static func cut(_ image: CGImage, _ path: CGPath, _ box: CGRect) -> CGImage? {
        guard let c = CGContext(data: nil, width: Int(box.width), height: Int(box.height), bitsPerComponent: 8, bytesPerRow: 0,
                                space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
        else { return nil }
        var flip = CGAffineTransform(a: 1, b: 0, c: 0, d: -1, tx: -box.minX, ty: box.maxY)
        guard let clip = path.copy(using: &flip) else { return nil }
        c.addPath(clip)
        c.clip()
        c.draw(image, in: CGRect(x: -box.minX, y: box.maxY - CGFloat(image.height), width: CGFloat(image.width), height: CGFloat(image.height)))
        return c.makeImage()
    }

    /// The picture as it looks with the phone lying on its left side, as in Android's 90° rotation.
    private static func turn(_ image: CGImage) -> CGImage? {
        guard let c = CGContext(data: nil, width: image.height, height: image.width, bitsPerComponent: 8, bytesPerRow: 0,
                                space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
        else { return nil }
        lay(c, image)
        c.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
        return c.makeImage()
    }

    static func lay(_ c: CGContext, _ image: CGImage) {
        c.translateBy(x: CGFloat(image.height), y: 0)
        c.rotate(by: .pi / 2)
    }
}

/// A skin and the screen that apps get in it, in pixels. A tablet's screen is wider than high, so its skin is shown turned.
final class Device {
    let name: String, display: CGSize
    private let folder: String
    private var loaded: Skin?   // only the one on show stays in memory
    private let hole: CGRect?   // the camera's, in the display as it is normally held
    var lying: Bool { display.width > display.height }

    init?(folder: String, display: CGSize) {
        guard let skin = Plain.skin(folder, display) ?? Skin(folder: folder) else { return nil }
        loaded = skin
        self.folder = folder
        self.display = display
        name = URL(fileURLWithPath: folder).lastPathComponent
        hole = Edges.hole(skin: folder, display: display)
    }

    var skin: Skin {
        if let loaded { return loaded }
        let skin = Plain.skin(folder, display) ?? Skin(folder: folder) ?? Skin(edge: 10, display: display)! // the last: its files are gone
        loaded = skin
        return skin
    }

    /// Another one is on show.
    func putAway() { loaded = nil }

    /// The camera's hole on the screen as it is turned now, in parts of the screen's width and height.
    func hole(turned: Bool) -> CGRect? {
        guard let hole else { return nil }
        let r = CGRect(x: hole.minX / display.width, y: hole.minY / display.height, width: hole.width / display.width, height: hole.height / display.height)
        if turned == lying { return r }
        return lying ? CGRect(x: 1 - r.maxY, y: r.minX, width: r.height, height: r.width) : CGRect(x: r.minY, y: 1 - r.maxX, width: r.height, height: r.width)
    }

    /// The part of the skin's picture on show: all of it, or only the screen.
    func area(bare: Bool) -> CGRect { bare ? skin.screen : CGRect(origin: .zero, size: skin.size) }

    /// Whether a frame has this device's size, in either orientation.
    func fits(_ frame: CGSize) -> Bool { frame == display || frame == CGSize(width: display.height, height: display.width) }
}

/// An image that lets clicks through to whatever is under it.
final class Picture: NSView {
    var image: CGImage? { didSet { layer?.contents = image } }
    override init(frame: NSRect) {
        super.init(frame: frame)
        wantsLayer = true
        layer?.contentsGravity = .resize
        layer?.minificationFilter = .trilinear
    }
    required init?(coder: NSCoder) { fatalError() }
    override func hitTest(_ point: NSPoint) -> NSView? { nil }
}

/// A picture of the phone. Only what is on show is kept, in the size that it has there: the skin's own are several times as large.
final class Phone: NSView {
    private var image: CGImage?, turned = false, changed = false, later: Timer?, shown: IOSurface?
    override init(frame: NSRect) {
        super.init(frame: frame)
        wantsLayer = true
        layer?.contentsGravity = .resize
    }
    required init?(coder: NSCoder) { fatalError() }
    override func hitTest(_ point: NSPoint) -> NSView? { nil }

    func show(_ image: CGImage?, turned: Bool) {
        if image === self.image && turned == self.turned { return }
        (self.image, self.turned, changed) = (image, turned, true)
        needsLayout = true
    }

    override func layout() {
        super.layout()
        if changed { draw(); return }
        // While the window is resized, the one there is gets stretched.
        later?.invalidate()
        let timer = Timer(timeInterval: 0.15, repeats: false) { [weak self] _ in self?.draw() }
        RunLoop.main.add(timer, forMode: .common)
        later = timer
    }
    override func setFrameSize(_ size: NSSize) {
        if size != frame.size { needsLayout = true }
        super.setFrameSize(size)
    }
    override func viewDidChangeBackingProperties() { super.viewDidChangeBackingProperties(); needsLayout = true }
    override func viewDidUnhide() { super.viewDidUnhide(); needsLayout = true }

    private func draw() {
        guard let image else { layer?.contents = nil; (shown, changed) = (nil, false); return }
        let size = convertToBacking(bounds).size, whole = turned ? CGSize(width: image.height, height: image.width) : CGSize(width: image.width, height: image.height)
        let width = min(Int(size.width.rounded()), Int(whole.width)), height = min(Int(size.height.rounded()), Int(whole.height))
        guard width > 0, height > 0, window != nil, !isHiddenOrHasHiddenAncestor else { return }
        if !changed, let shown, shown.width == width, shown.height == height { return }
        // A surface goes to the screen as it is. Of an image, Core Animation would make a copy.
        guard let space = CGColorSpace(name: CGColorSpace.sRGB),
              let surface = IOSurface(properties: [.width: width, .height: height, .bytesPerElement: 4, .pixelFormat: kCVPixelFormatType_32BGRA]) else { return }
        if let list = space.copyPropertyList() { IOSurfaceSetValue(surface, "IOSurfaceColorSpace" as CFString, list) }
        surface.lock(options: [], seed: nil)
        defer { surface.unlock(options: [], seed: nil) }
        guard let c = CGContext(data: surface.baseAddress, width: width, height: height, bitsPerComponent: 8, bytesPerRow: surface.bytesPerRow, space: space,
                                bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) else { return }
        c.clear(CGRect(x: 0, y: 0, width: width, height: height))
        c.interpolationQuality = .high
        c.scaleBy(x: CGFloat(width) / whole.width, y: CGFloat(height) / whole.height)
        if turned { Skin.lay(c, image) }
        c.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
        layer?.contents = surface
        (shown, changed) = (surface, false)
    }
}

/// A button on the side of the phone. Its picture shows only while it is pressed.
final class SideButton: NSView {
    let button: Skin.Button
    private let picture = Picture()
    private let action: (String) -> Void
    var pictureFrame = CGRect.zero { didSet { needsLayout = true } }
    var turned = false { didSet { picture.image = turned ? button.turned : button.image } }

    init(_ button: Skin.Button, action: @escaping (String) -> Void) {
        self.button = button
        self.action = action
        super.init(frame: .zero)
        picture.image = button.image
        picture.isHidden = true
        addSubview(picture)
        toolTip = ["power": "Screen on or off", "volume-up": "Volume up", "volume-down": "Volume down"][button.name]
        setAccessibilityElement(true)
        setAccessibilityRole(.button)
        setAccessibilityLabel(toolTip ?? button.name)
    }
    required init?(coder: NSCoder) { fatalError() }

    override var isFlipped: Bool { true }
    override func layout() { super.layout(); picture.frame = convert(pictureFrame, from: superview) }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }
    private var again: Timer?
    override func mouseDown(with event: NSEvent) {
        picture.isHidden = false
        action(button.name)
        guard button.name.hasPrefix("volume") else { return }
        // Held, it goes on.
        let timer = Timer(fire: Date() + 0.5, interval: 0.1, repeats: true) { [weak self] _ in self.map { $0.action($0.button.name) } }
        RunLoop.main.add(timer, forMode: .common)
        again = timer
    }
    override func mouseUp(with event: NSEvent) { picture.isHidden = true; again?.invalidate(); again = nil }
    override func viewDidMoveToWindow() { if window == nil { again?.invalidate(); again = nil } }
    override func accessibilityPerformPress() -> Bool { action(button.name); return true }
}

/// The phone: puts the screen and its buttons in the right places. Drag its frame to move the window.
/// Above it is room for the window's title bar, and on its right for the side bar.
final class PhoneView: NSView {
    var device: Device {
        didSet {
            guard device !== oldValue else { return }
            putSides()
            arrange()
        }
    }
    private var skin: Skin { device.skin }
    /// Hears where the camera is along the screen's top edge.
    var holeMoved: (ClosedRange<CGFloat>?) -> Void = { _ in }
    var turned = false { didSet { if turned != oldValue { arrange() } } }
    /// Without the skin: only the screen, with rounded corners.
    var bare = false { didSet { if bare != oldValue { arrange() } } }
    /// Full screen has no room for the title bar, because macOS shows it at the top of the screen.
    var fullScreen = false { didSet { needsLayout = true } }
    private let back = Phone(), front = Phone()
    let onScreen: [NSView]     // fill the display
    private let bar: NavigationBar     // at the display's bottom edge
    private let title = NSVisualEffectView()  // behind the window's own title and buttons
    private var sides: [SideButton] = []
    /// The buttons beside the phone.
    var sideBar: SideBar? {
        didSet {
            oldValue?.removeFromSuperview()
            if let sideBar { sideBar.translatesAutoresizingMaskIntoConstraints = true; addSubview(sideBar) }
            needsLayout = true
        }
    }
    private var beside: CGFloat { sideBar == nil ? 0 : SideBar.gap + SideBar.width }   // the width it takes
    private let press: (String) -> Void

    static let titleHeight: CGFloat = 32, strip = titleHeight + 6

    init(_ device: Device, onScreen: [NSView], bar: NavigationBar, press: @escaping (String) -> Void) {
        self.device = device
        self.press = press
        turned = device.lying
        self.onScreen = onScreen
        self.bar = bar
        super.init(frame: .zero)
        title.material = .titlebar
        title.state = .followsWindowActiveState
        title.wantsLayer = true
        title.layer?.cornerRadius = 10
        title.layer?.masksToBounds = true
        for view in [title, back] + onScreen + [bar, front] {
            view.translatesAutoresizingMaskIntoConstraints = true // placed by layout() below
            addSubview(view)
        }
        putSides()
        arrange()
    }
    required init?(coder: NSCoder) { fatalError() }

    private func putSides() {
        sides.forEach { $0.removeFromSuperview() }
        sides = skin.buttons.map { SideButton($0, action: press) }
        for side in sides {
            side.translatesAutoresizingMaskIntoConstraints = true
            addSubview(side)
        }
    }

    override var isFlipped: Bool { true }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }
    override func mouseDown(with event: NSEvent) { window?.performDrag(with: event) }

    /// The phone's size in skin pixels.
    var pictureSize: CGSize {
        let size = device.area(bare: bare).size
        return turned ? CGSize(width: size.height, height: size.width) : size
    }

    /// Where the display is in this view.
    var display: CGRect { place(skin.screen) }

    /// The largest scale at which all of it fits there, or with that width alone.
    func scale(in room: CGSize) -> CGFloat { min(scale(width: room.width), (room.height - Self.strip) / pictureSize.height) }
    func scale(width: CGFloat) -> CGFloat { (width - beside) / pictureSize.width }

    /// The content size that fits the phone, its title bar and the side bar exactly.
    func size(scale: CGFloat) -> CGSize {
        // Windows have whole points. The width decides, so that the phone does not move sideways in the window while that is resized.
        let width = (pictureSize.width * scale).rounded()
        return CGSize(width: width + beside, height: (width * pictureSize.height / pictureSize.width).rounded(.up) + Self.strip)
    }

    /// Where the phone is: as large as fits below the title bar, never stretched.
    var picture: CGRect {
        let top = fullScreen ? 0 : Self.strip, room = CGSize(width: max(1, bounds.width - beside), height: max(1, bounds.height - top))
        let scale = min(room.width / pictureSize.width, room.height / pictureSize.height)
        let size = CGSize(width: pictureSize.width * scale, height: pictureSize.height * scale)
        return CGRect(x: (room.width - size.width) / 2, y: top + (fullScreen ? (room.height - size.height) / 2 : 0),
                      width: size.width, height: size.height)
    }

    private func arrange() {
        back.show(skin.back, turned: turned)
        front.show(skin.front, turned: turned)
        sides.forEach { $0.turned = turned; $0.isHidden = bare }
        back.isHidden = bare
        front.isHidden = bare
        for view in onScreen {
            view.layer?.masksToBounds = bare || skin.corner > 0 || view is PopUpArea || view is Overview
        }
        needsLayout = true
    }

    /// Skin coordinates (upright) to this view.
    private func place(_ r: CGRect) -> CGRect {
        let area = picture, scale = area.width / pictureSize.width, shown = device.area(bare: bare)
        let p = turned ? CGRect(x: r.minY - shown.minY, y: shown.maxX - r.maxX, width: r.height, height: r.width)
            : r.offsetBy(dx: -shown.minX, dy: -shown.minY)
        return CGRect(x: area.minX + p.minX * scale, y: area.minY + p.minY * scale, width: p.width * scale, height: p.height * scale)
    }

    override func layout() {
        super.layout()
        title.frame = CGRect(x: 0, y: 0, width: bounds.width, height: Self.titleHeight)
        title.isHidden = fullScreen
        if let sideBar { sideBar.frame = CGRect(x: picture.maxX + SideBar.gap, y: max(picture.minY, picture.maxY - sideBar.height), width: SideBar.width, height: sideBar.height) }
        back.frame = place(CGRect(origin: .zero, size: skin.size))
        // On whole pixels, so that no app content shows through at the edge of the overlay.
        let screen = backingAlignedRect(place(skin.screen), options: .alignAllEdgesNearest)
        for view in onScreen {
            view.frame = screen
            view.layer?.cornerRadius = bare ? 12 : skin.corner * picture.width / pictureSize.width
        }
        front.frame = screen
        let hole = bare ? nil : device.hole(turned: turned)
        holeMoved(hole.flatMap { $0.minY < 0.1 ? $0.minX * screen.width...$0.maxX * screen.width : nil })
        let height = min(screen.width, screen.height) * bar.height / min(device.display.width, device.display.height)
        let shown = turned == device.lying ? device.display : CGSize(width: device.display.height, height: device.display.width)
        bar.atSide = bar.showsButtons && Edges.buttonsAtSide(shown)
        bar.frame = Edges.bar(screen, height: height, atSide: bar.atSide)
        for side in sides {
            let picture = place(side.button.rect)
            side.frame = picture.insetBy(dx: turned ? 0 : -7, dy: turned ? -7 : 0) // easier to hit
            side.pictureFrame = picture
        }
        window?.invalidateShadow()
    }

    // MARK: Title bar

    private var monitors: [Any] = []

    /// Follow the pointer, also over other apps: the empty area around the phone lets clicks through to them.
    override func viewDidMoveToWindow() {
        super.viewDidMoveToWindow()
        monitors.forEach(NSEvent.removeMonitor)
        monitors = []
        guard window != nil else { return }
        window?.acceptsMouseMovedEvents = true
        for plate in [title, sideBar].compactMap({ $0?.layer }) {
            plate.borderWidth = NSWorkspace.shared.accessibilityDisplayShouldIncreaseContrast ? 1 : 0
            plate.borderColor = NSColor.gray.cgColor
        }
        let kinds: NSEvent.EventTypeMask = [.mouseMoved, .leftMouseUp]
        if let m = NSEvent.addGlobalMonitorForEvents(matching: kinds, handler: { [weak self] _ in self?.pointerMoved() }) { monitors.append(m) }
        if let m = NSEvent.addLocalMonitorForEvents(matching: kinds, handler: { [weak self] in self?.pointerMoved(); return $0 }) { monitors.append(m) }
    }

    private func pointerMoved() {
        guard let window, window.isVisible, NSEvent.pressedMouseButtons == 0 else { return }
        if fullScreen { window.ignoresMouseEvents = false; return }
        let pointer = convert(window.mouseLocationOutsideOfEventStream, from: nil)
        let over = picture.contains(pointer) || sideBar?.frame.contains(pointer) == true, inTitle = title.frame.contains(pointer)
        let nearEdge = bounds.insetBy(dx: -8, dy: -8).contains(pointer) && !bounds.insetBy(dx: 5, dy: 5).contains(pointer)
        let through = !over && !inTitle && !nearEdge
        if window.ignoresMouseEvents != through { window.ignoresMouseEvents = through }
    }
}
