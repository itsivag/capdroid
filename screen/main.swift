// capdroid-screen: one emulator-style window that shows whichever apksim app is in front.
//
// Apps run without windows of their own. This reads their frames and sends touches and keys over
// apksim's control socket. `capdroid home` starts it and decides which apps run:
//   stdin,  JSON lines: {"home":I} {"splash":TITLE,"instance":I,"look":FILE,"icon":FILE,"from":[X,Y,WIDTH]} (it starts; its icon was there)
//                       {"show":I,"title":TITLE,"icon":FILE} (it has drawn) {"gone":I}
//                       {"front":I} {"tray":true} (the home screen now shows the notification tray over an app)
//                       {"trayOpen":BOOL} (the notification tray opened or closed) {"popup":NOTE} {"popdown":ID}
//                       {"night":BOOL} {"size":SKIN} {"rotate":true} {"status":[FILE…]} (small icons for the status bar)
//                       {"pip":PIP} {"pipGone":true} (the small picture of an app over the others: see pip.swift)
//                       {"sheet":true} (the home screen is about to show a sheet over what is on screen; answered with "backdrop")
//                       {"toggle":I} {"minimize":I} {"panel":{"x":X,"y":Y,"width":W,"height":H,"corner":R,"dim":BOOL}} {"panelGone":true}
//                       (the desktop: an app's icon on the taskbar was clicked, an app goes back, and what the home screen shows over the windows)
//   stdout, lines:      "close I", "front I" (now on screen), "device NAME" (the skin apps now run in),
//                       "navigation buttons|gestures", "skin hidden|shown", "home" (the user went home),
//                       "note open|dismiss|action|reply ID …" (a notification that popped up), "shade I PICTURE" (the tray was pulled down over I, which looks like that)
//                       "backdrop I PICTURE" (I is on screen and looks like that; no picture for the home screen),
//                       "pip close I", "pip press I N" (a button on the small picture; "front I" opens it),
//                       "desk" (the desktop starts or has no window in use), "visible I…" (the windows on the desktop that can be seen),
//                       "install [FILE…]" (APKs to install, as JSON), "volume PERCENT"
//   arguments:          --place FILE (remembers the window), --bars TOP BOTTOM (system bar heights in display pixels),
//                       --skin FOLDER WIDTH HEIGHT (and the size of its display; several can be chosen from the menu),
//                       --buttons (instead of gestures), --icons FOLDER (with the wallpaper.jpg)
import AppKit
import ImageIO
import UniformTypeIdentifiers

// MARK: - Control socket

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

// MARK: - Mirroring one app

/// Copies one app's display to `onFrame` and delivers input to it, on its own thread.
final class Mirror {
    let instance: String
    private let onFrame: (CGImage) -> Void
    private let lock = NSCondition()
    private var pending: [String] = []
    private var stopped = false
    private let path: String?
    private var direct: Direct?         // the quick way, for apps that have it
    private var newest: CGImage?        // on its way to the main thread

    var heard: (Int, Int, Int, Bool) -> Void = { _, _, _, _ in }   // see Direct
    var kept: ([CGRect]) -> Void = { _ in }

    init(_ instance: String, display: CGSize?, onFrame: @escaping (CGImage) -> Void) {
        self.instance = instance
        path = options.place.map { $0.deletingLastPathComponent().path + "/bus/\(instance).screen" }
        wanted = display.map { ($0, false) }
        self.onFrame = onFrame
        let thread = Thread { [weak self] in while let self, self.step() {} }
        thread.qualityOfService = .userInteractive
        thread.start()
    }

    /// The text selected in the app, unless it is in a password field.
    func selection(_ then: @escaping (String?) -> Void) {
        DispatchQueue.global(qos: .userInitiated).async { [instance] in
            var text: String?
            defer { DispatchQueue.main.async { [text] in then(text) } }
            guard let ime = Link(instance)?.ask("input ime"), let views = Link(instance)?.ask("dump-views"),
                  let state = try? JSONSerialization.jsonObject(with: ime) as? [String: Any],
                  let tree = try? JSONSerialization.jsonObject(with: views) else { return }
            let kind = Int((state["editorInputType"] as? String ?? "").dropFirst(2), radix: 16) ?? 0
            if [0x81, 0x91, 0xe1, 0x12].contains(kind & 0xff) { return }
            func find(_ node: Any) -> String? {
                if let list = node as? [Any] { return list.lazy.compactMap(find).first }
                guard let view = node as? [String: Any] else { return nil }
                if view["focused"] as? Bool == true, let text = view["text"] as? String,
                   let ends = view["selection"] as? [Int], ends.count == 2, let from = ends.min(), let to = ends.max(),
                   from >= 0, from < to, to <= text.utf16.count {
                    return (text as NSString).substring(with: NSRange(location: from, length: to - from))
                }
                return view.values.lazy.filter { $0 is [Any] || $0 is [String: Any] }.compactMap(find).first
            }
            text = find(tree)
        }
    }

    func stop() { lock.withLock { stopped = true; direct?.stop(); lock.signal() } }

    func touch(_ t: Touch) {
        if let direct = lock.withLock({ direct }) { direct.send(t) }
        else if t.kind == .hover || t.kind == .leave { return } else if t.kind == .scroll { scroll(at: "\(Int(t.x)) \(Int(t.y))", t.dx, t.dy) } else { send(t.command) }
    }

    func show(bars: Int) { lock.withLock { direct }?.show(bars: bars) }
    func set(_ stream: Int, to volume: Int) { lock.withLock { direct }?.set(stream, to: volume) }

    /// If pictures come quicker than the window shows them, only the newest matters.
    private func deliver(_ image: CGImage) {
        let waiting = lock.withLock { defer { newest = image }; return newest != nil }
        if waiting { return }
        DispatchQueue.main.async { [self] in
            if let image = lock.withLock({ defer { newest = nil }; return newest }) { onFrame(image) }
        }
    }

    /// Take the direct line if the app has one. False if it has not, or not yet.
    private func goDirect() -> Bool {
        guard let path, let line = Direct(path) else { return false }
        line.heard = { [weak self] stream, now, most, show in DispatchQueue.main.async { self?.heard(stream, now, most, show) } }
        line.kept = { [weak self] areas in DispatchQueue.main.async { self?.kept(areas) } }
        let go = lock.withLock { if !stopped { direct = line }; return !stopped }
        guard go else { return false }
        let thread = Thread { [weak self] in
            while let image = line.picture() { self?.deliver(image) }
            guard let self else { return }
            self.lock.withLock { self.direct = nil; self.lock.signal() }
        }
        thread.qualityOfService = .userInteractive
        thread.start()
        return true
    }

    func send(_ command: String) {
        lock.withLock {
            // Only the newest position of a drag matters.
            if command.hasPrefix("input move"), pending.last?.hasPrefix("input move") == true { pending.removeLast() }
            pending.append(command)
            lock.signal()
        }
    }

    /// Scroll by this much, together with what the app has not got to yet.
    private func scroll(at place: String, _ x: CGFloat, _ y: CGFloat) {
        lock.withLock {
            var x = Double(x), y = Double(y)
            let start = "input scroll \(place) "
            if let last = pending.last, last.hasPrefix(start) {
                let old = last.dropFirst(start.count).split(separator: " ").compactMap { Double($0) }
                if old.count == 2 { y += old[0]; x += old[1]; pending.removeLast() }
            }
            pending.append(start + String(format: "%.3f %.3f", y, x))
            lock.signal()
        }
    }

    private var wanted: (display: CGSize, upright: Bool)?

    /// Give the app a display of this size, unless it has it. `upright` also undoes a rotation.
    func resize(_ display: CGSize, upright: Bool) { lock.withLock { wanted = (display, upright); lock.signal() } }

    private struct Display: Decodable { let width, height, rotation: Int }

    private func fit(_ wanted: (display: CGSize, upright: Bool)) {
        guard let reply = Link(instance)?.ask("display"), let now = try? JSONDecoder().decode(Display.self, from: reply) else { return }
        let width = Int(wanted.display.width), height = Int(wanted.display.height)
        let natural = now.rotation % 180 == 0 ? (now.width, now.height) : (now.height, now.width)
        if now.rotation != 0 && (wanted.upright || natural != (width, height)) { _ = Link(instance)?.ask("rotate 0") }
        if natural != (width, height) { _ = Link(instance)?.ask("resize \(width) \(height)") }
    }

    private var lastFrame = Data(), lastVsync = Data()
    private var idle = 0.0, nextLook = Date.distantPast

    /// Deliver input, then fetch a frame if something may have changed. False when stopped.
    private func step() -> Bool {
        lock.lock()
        let commands = pending
        pending = []
        let done = stopped, size = wanted
        wanted = nil
        lock.unlock()
        if let size, !done { fit(size); nextLook = .distantPast }
        // Input already accepted, such as the end of a touch, is still delivered.
        if done && commands.isEmpty { return false }
        let quick = !done && (lock.withLock { direct != nil } || goDirect())
        if quick && commands.isEmpty { // the pictures come by themselves
            lock.lock()
            while pending.isEmpty && wanted == nil && !stopped && direct != nil { lock.wait() }
            lock.unlock()
            return true
        }
        guard let link = Link(instance) else { Thread.sleep(forTimeInterval: 0.1); return !done }
        for command in commands { _ = link.ask(command) }
        if done { return false }
        if quick { return true }

        // The vsync count moves whenever the app draws. Video can bypass it, so also look now and then.
        let vsync = link.ask("vsync").map(Self.delivered) ?? lastVsync
        if !commands.isEmpty || vsync != lastVsync || Date() >= nextLook {
            lastVsync = vsync
            if let png = link.ask("screenshot"), png != lastFrame {
                lastFrame = png
                idle = 0
                if let source = CGImageSourceCreateWithData(png as CFData, nil),
                   let image = CGImageSourceCreateImageAtIndex(source, 0, [kCGImageSourceShouldCacheImmediately: true] as CFDictionary) {
                    deliver(image)
                }
            } else {
                idle = min(0.5, idle * 2 + 0.02)
            }
            nextLook = Date() + idle
        }
        lock.lock()
        if pending.isEmpty && wanted == nil && !stopped && idle > 0 { lock.wait(until: Date() + min(idle, 0.03)) }
        lock.unlock()
        return true
    }

    private static func delivered(_ reply: Data) -> Data {
        let words = String(decoding: reply, as: UTF8.self).split(whereSeparator: \.isWhitespace)
        return Data((words.first { $0.hasPrefix("delivered=") } ?? "").utf8)
    }
}

// MARK: - APKs from the Mac

enum Apks {
    static let endings = ["apk", "apks", "xapk", "apkm"]

    static func among(_ files: [URL]) -> [URL] { files.filter { endings.contains($0.pathExtension.lowercased()) } }

    static func on(_ board: NSPasteboard) -> [URL] {
        among(board.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL] ?? [])
    }
}

/// APKs can be dropped on the screen, which then has an outline.
extension ScreenView {
    override func draggingEntered(_ drag: NSDraggingInfo) -> NSDragOperation {
        guard !Apks.on(drag.draggingPasteboard).isEmpty, drag.draggingSourceOperationMask.contains(.copy) else { return [] }
        outline.isHidden = false
        return .copy
    }
    override func draggingExited(_ drag: NSDraggingInfo?) { outline.isHidden = true }
    override func draggingEnded(_ drag: NSDraggingInfo) { outline.isHidden = true }
    override func performDragOperation(_ drag: NSDraggingInfo) -> Bool {
        let files = Apks.on(drag.draggingPasteboard)
        if !files.isEmpty { install(files) }
        return !files.isEmpty
    }
}

// MARK: - The phone's screen

final class ScreenView: NSView, NSMenuItemValidation {
    var send: (String) -> Void = { _ in }
    var touch: (Touch) -> Void = { _ in }
    var goBack: () -> Void = {}
    var barTint: (NSColor) -> Void = { _ in }   // told the colour that reads well on the bottom bar
    let status = StatusBar()
    var showBars: (Int) -> Void = { _ in }                  // asks the app for bars it has hidden
    var navigationShows: (Bool) -> Void = { _ in }          // or the app has hidden it
    private let topBar = CALayer(), bottomBar = CALayer()
    var install: ([URL]) -> Void = { _ in }
    fileprivate let outline = CALayer()     // while APKs are held over the screen
    var isWindow = false                    // of one app on the desktop
    var isDesk = false { didSet { if isDesk != oldValue { paintBars(); needsLayout = true } } }  // the home screen, below such windows
    var image: CGImage? {
        didSet {
            let was = bottom
            layer?.contents = image
            paintBars()
            if bottom != was || image?.width != oldValue?.width || image?.height != oldValue?.height { needsLayout = true }
        }
    }

    override init(frame: NSRect) {
        super.init(frame: frame)
        wantsLayer = true
        layer?.backgroundColor = .black
        layer?.contentsGravity = .resizeAspect
        layer?.minificationFilter = .trilinear
        outline.isHidden = true
        outline.zPosition = 1
        outline.borderWidth = 5
        outline.borderColor = NSColor.controlAccentColor.cgColor
        outline.backgroundColor = NSColor.controlAccentColor.withAlphaComponent(0.18).cgColor
        outline.cornerCurve = .continuous
        [topBar, bottomBar, outline].forEach { layer?.addSublayer($0) }
        addSubview(status)
        registerForDraggedTypes([.fileURL])
        setAccessibilityElement(true)
        setAccessibilityRole(.group)
        setAccessibilityLabel("Phone screen")
        tick()
        let timer = Timer(timeInterval: 1, repeats: true) { [weak self] _ in self?.tick() }
        RunLoop.main.add(timer, forMode: .common)
    }
    required init?(coder: NSCoder) { fatalError() }

    override var isFlipped: Bool { true }
    override var acceptsFirstResponder: Bool { true }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }

    private func tick() {
        let text = Date().formatted(date: .omitted, time: .shortened)
        if status.clock.stringValue != text { status.clock.stringValue = text; status.needsLayout = true }
    }

    /// What is behind the bars. Apps draw there themselves, but if there is no library in them, apksim covers it with
    /// plain strips. Then the app's own colours continue there instead.
    struct Bars {
        let look: BarLook?
        var top = 0, bottom = 0                 // heights in display pixels, 0 where the app is full screen
        var above: [Int], below: [Int]          // the colours next to them, or at the edges

        init(_ image: CGImage) {
            func pixel(_ x: Int, _ y: Int, wide: Int = 1, high: Int = 1) -> [Int] {
                guard let dot = image.cropping(to: CGRect(x: x - wide / 2, y: y - high / 2, width: wide, height: high)) else { return [0, 0, 0] }
                var rgba = [UInt8](repeating: 0, count: 4)
                CGContext(data: &rgba, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4,
                          space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)?
                    .draw(dot, in: CGRect(x: 0, y: 0, width: 1, height: 1))
                return rgba.prefix(3).map(Int.init)
            }
            func strip(_ y: Int, is colour: [Int]) -> Bool {
                [8, image.width / 3, image.width - 9].allSatisfy { x in
                    zip(pixel(x, y), colour).allSatisfy { abs($0 - $1) <= 3 }
                }
            }
            let height = image.height, slate = [55, 71, 79]
            look = image.look
            if look != nil {
                above = pixel(image.width / 5, 4)
                // As on Android, the handle goes by the picture under it, whatever the app says.
                below = pixel(image.width / 2, height - 20, wide: image.width / 4, high: 8)
                return
            }
            if options.top > 0 && strip(options.top / 2, is: [38, 50, 56]) { top = options.top }
            // Apps that were opened before the navigation changed have a bar of the other height.
            if options.device != nil { bottom = [84, 42].first { strip(height - $0 + 4, is: slate) && strip(height - 4, is: slate) } ?? 0 }
            above = top > 0 ? pixel(12, top + 3) : pixel(image.width / 5, 4)
            below = bottom > 0 ? pixel(12, height - bottom - 3) : pixel(image.width / 5, height - 22)
        }

        static func colour(_ c: [Int]) -> CGColor {
            CGColor(srgbRed: CGFloat(c[0]) / 255, green: CGFloat(c[1]) / 255, blue: CGFloat(c[2]) / 255, alpha: 1)
        }
        var inkAbove: NSColor { look.map { $0.darkStatusIcons ? .black : .white } ?? Self.ink(above) }
        func inkBelow(buttons: Bool) -> NSColor { look.flatMap { look in buttons ? look.darkButtons ? .black : .white : nil } ?? Self.ink(below) }
        /// What can be read on this colour.
        static func ink(_ c: [Int]) -> NSColor { 0.3 * Double(c[0]) + 0.59 * Double(c[1]) + 0.11 * Double(c[2]) > 140 ? .black : .white }
    }

    /// The app without those strips, for its card among the recent apps.
    static func dressed(_ image: CGImage) -> CGImage? {
        if image.look != nil { return image }
        let bars = Bars(image), all = CGRect(x: 0, y: 0, width: image.width, height: image.height)
        guard let c = CGContext(data: nil, width: image.width, height: image.height, bitsPerComponent: 8, bytesPerRow: 0,
                                space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return nil }
        c.draw(image, in: all)
        c.setFillColor(Bars.colour(bars.above))
        c.fill(CGRect(x: 0, y: image.height - bars.top, width: image.width, height: bars.top))
        c.setFillColor(Bars.colour(bars.below))
        c.fill(CGRect(x: 0, y: 0, width: image.width, height: bars.bottom))
        return c.makeImage()
    }

    /// Bars that an app has hidden, back for a moment over a dark film.
    private var visit: Timer?

    private func visitBars() {
        visit?.invalidate()
        let new = Timer(timeInterval: 2.25, repeats: false) { [weak self] _ in self?.endVisit() }
        RunLoop.main.add(new, forMode: .common)
        visit = new
        paintBars()
        needsLayout = true
    }

    func endVisit() {
        guard visit != nil else { return }
        visit?.invalidate()
        visit = nil
        paintBars()
        needsLayout = true
    }

    /// Continue the app's own colours behind the clock and the handle.
    private func paintBars() {
        status.isHidden = image == nil || isWindow || isDesk
        guard let image else { topBar.isHidden = true; bottomBar.isHidden = true; navigationShows(true); return }
        let bars = Bars(image), look = bars.look
        let statusVisits = visit != nil && look?.hidesStatus == true, navigationVisits = visit != nil && look?.hidesNavigation == true
        navigationShows(look?.hidesNavigation != true || navigationVisits)
        let opacity: CGFloat = look?.hidesStatus == true && !statusVisits ? 0 : look?.isDimmed == true ? 0.4 : 1
        if opacity != statusOpacity {
            statusOpacity = opacity
            NSAnimationContext.runAnimationGroup { $0.duration = 0.25; status.animator().alphaValue = opacity }
        }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        let film = CGColor(gray: 0, alpha: 0.4)
        topBar.isHidden = bars.top == 0 && !statusVisits
        bottomBar.isHidden = bars.bottom == 0 && !navigationVisits
        topBar.backgroundColor = statusVisits ? film : Bars.colour(bars.above)
        bottomBar.backgroundColor = navigationVisits ? film : Bars.colour(bars.below)
        CATransaction.commit()
        bottom = navigationVisits ? hasGestures ? 42 : 84 : bars.bottom
        status.tint = statusVisits ? .white : bars.inkAbove
        barTint(navigationVisits ? .white : bars.inkBelow(buttons: !hasGestures))
    }

    private var bottom = 0      // the height of what is drawn behind the bar at the bottom, in display pixels
    private var statusOpacity: CGFloat = 1

    /// Where the display is drawn inside this view.
    var picture: CGRect {
        guard let image, image.width > 0 else { return bounds }
        let scale = min(bounds.width / CGFloat(image.width), bounds.height / CGFloat(image.height))
        let size = CGSize(width: CGFloat(image.width) * scale, height: CGFloat(image.height) * scale)
        return CGRect(x: (bounds.width - size.width) / 2, y: (bounds.height - size.height) / 2,
                      width: size.width, height: size.height)
    }

    override func layout() {
        super.layout()
        let area = picture, scale = image.map { area.width / CGFloat($0.width) } ?? 0.5
        let top = CGFloat(options.top) * scale, bottom = CGFloat(self.bottom) * scale
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        topBar.frame = CGRect(x: area.minX, y: area.minY, width: area.width, height: top)
        bottomBar.frame = Edges.bar(area, height: bottom, atSide: buttonsAtSide)
        outline.frame = area
        outline.cornerRadius = options.device == nil ? 0 : area.width * 0.09
        CATransaction.commit()
        status.margin = options.device == nil ? 16 : 26
        status.frame = CGRect(x: area.minX, y: area.minY, width: area.width, height: max(top, 20))
    }

    /// A place in this view, in display pixels.
    private func pixels(_ p: NSPoint) -> CGPoint? {
        guard let image else { return nil }
        let area = picture
        let x = (p.x - area.minX) / area.width * CGFloat(image.width)
        let y = (p.y - area.minY) / area.height * CGFloat(image.height)
        return CGPoint(x: max(0, min(CGFloat(image.width) - 1, x)), y: max(0, min(CGFloat(image.height) - 1, y)))
    }

    private func touch(_ kind: Touch.Kind, _ p: NSPoint, _ event: NSEvent) {
        if let place = pixels(p) { touch(Touch(kind: kind, x: place.x, y: place.y, time: event.timestamp)) }
    }

    // MARK: Touch

    var pullTray: () -> Bool = { false }            // over the app on screen; false if it cannot be now
    var beginSwipe: (NSPoint) -> Bool = { _ in false }  // from the bottom edge
    var swipe: (NSPoint) -> Void = { _ in }, endSwipe: () -> Void = {}
    var touched: () -> Void = {}
    private(set) var pressedAt = NSPoint.zero   // in the window
    var hasGestures = true { didSet { paintBars() } }          // or buttons
    private let arrow = BackArrow()
    private var from = NSPoint.zero, edge = Edge.none, taken = false
    var trayIsHere: () -> Bool = { false }
    private var began: TimeInterval = 0, last = NSPoint.zero, holdsTray = false

    /// One dp in this view.
    var unit: CGFloat { image.map { picture.width / CGFloat($0.width) * 1.75 } ?? 1 }

    private func edge(at p: NSPoint) -> Edge {
        guard let image, !isWindow, !isDesk else { return .none }
        // Bars that are there for a moment take the sides from the app.
        return Edges.edge(at: p, in: picture, display: CGSize(width: image.width, height: image.height), unit: unit, top: CGFloat(options.top),
                          gestures: hasGestures, kept: visit == nil ? kept : [], lacks: lacks)
    }
    var kept: [CGRect] = []     // where the app does not want the gesture for Back, in display pixels
    private var buttonsAtSide: Bool { image.map { !hasGestures && Edges.buttonsAtSide(CGSize(width: $0.width, height: $0.height)) } ?? false }

    /// Whether a movement from this edge is the gesture that belongs to it.
    private func fits(_ edge: Edge, _ x: CGFloat, _ y: CGFloat) -> Bool {
        switch edge {
        case .none: return false
        case .top: return y > abs(x)
        case .bottom: return -y > abs(x) || abs(x) > abs(y) * 2
        case .left: return x > abs(y)
        case .right: return -x > abs(y)
        }
    }

    /// Whether the app has hidden the bar at this edge. The gestures at the sides belong to the navigation bar.
    private func lacks(_ edge: Edge) -> Bool {
        guard visit == nil, let look = image?.look else { return false }
        return edge == .top ? look.hidesStatus : look.hidesNavigation
    }

    private func take(_ edge: Edge) -> Bool {
        if lacks(edge), let look = image?.look {
            // The first swipe only brings the bars back. It also belongs to the app.
            if look.showsForAMoment { visitBars(); return false }
            if edge == .top || edge == .bottom || !hasGestures { showBars(edge == .top ? 1 : 2) }
            if edge == .top || !hasGestures { return false }
        }
        switch edge {
        case .none: return false
        case .top: return pullTray()
        case .bottom: return beginSwipe(from)
        case .left, .right:
            if arrow.superlayer == nil { layer?.addSublayer(arrow) }
            return true
        }
    }

    private func follow(_ p: NSPoint) {
        switch edge {
        case .top: pull(to: p)
        case .bottom: swipe(p)
        case .left, .right: arrow.follow(edge == .left ? p.x - from.x : from.x - p.x, from: edge, y: from.y, in: picture, unit: unit)
        default: break
        }
    }

    /// The tray comes a moment after the gesture has begun, and then hangs on the finger as it does on the home screen.
    private func pull(to p: NSPoint) {
        last = p
        guard trayIsHere() else { return }
        if !holdsTray, let place = pixels(from) {
            holdsTray = true
            touch(Touch(kind: .down, x: place.x, y: place.y, time: began))
        }
        if let place = pixels(p) { touch(Touch(kind: .move, x: place.x, y: place.y, time: ProcessInfo.processInfo.systemUptime)) }
    }

    /// The tray has come on screen.
    func trayCame() { if edge == .top && (taken || scrollTaken) { pull(to: last) } }

    private func finish() {
        if holdsTray, let place = pixels(last) {
            touch(Touch(kind: .up, x: place.x, y: place.y, time: ProcessInfo.processInfo.systemUptime))
        }
        holdsTray = false
        if edge == .bottom { endSwipe() }
        if arrow.isFar { goBack() }
        arrow.hide()
    }

    override func mouseDown(with event: NSEvent) {
        window?.makeFirstResponder(self)
        pressedAt = event.locationInWindow
        from = convert(event.locationInWindow, from: nil)
        edge = edge(at: from)
        taken = false
        began = event.timestamp
        if edge != .bottom { touched() }
        if edge == .none { endVisit() }
        touch(.down, from, event)
    }
    override func mouseDragged(with event: NSEvent) {
        let p = convert(event.locationInWindow, from: nil), x = p.x - from.x, y = p.y - from.y
        if !taken && edge != .none && hypot(x, y) > 6 {
            if fits(edge, x, y) && take(edge) { taken = true; touch(.cancel, p, event) } else { edge = .none }
        }
        if taken { follow(p) } else { touch(.move, p, event) }
    }
    override func mouseUp(with event: NSEvent) {
        if taken { taken = false; finish(); return }
        touch(.up, convert(event.locationInWindow, from: nil), event)
    }
    override func rightMouseDown(with event: NSEvent) {
        guard isWindow || isDesk else { goBack(); return }
        window?.makeFirstResponder(self)
        pressedAt = event.locationInWindow
        touched()
        touch(.secondary, convert(event.locationInWindow, from: nil), event)
    }

    /// The pointer is here, or no longer (nil).
    func hover(_ event: NSEvent?) {
        if let event { touch(.hover, convert(event.locationInWindow, from: nil), event) }
        else { touch(Touch(kind: .leave, x: 0, y: 0, time: ProcessInfo.processInfo.systemUptime)) }
    }

    // MARK: Trackpad and mouse wheel

    private var fingers = CGVector.zero, scrollTaken = false, scrollEdge = Edge.none

    /// Two fingers move what is under the pointer. From an edge, they make the gestures that one finger makes on a phone.
    override func scrollWheel(with event: NSEvent) {
        let p = convert(event.locationInWindow, from: nil)
        if event.phase == .began { from = p; began = event.timestamp; fingers = .zero; scrollTaken = false; scrollEdge = edge(at: p) }
        if event.phase != [] {
            fingers.dx += event.scrollingDeltaX
            fingers.dy += event.scrollingDeltaY
            if !scrollTaken && scrollEdge != .none && hypot(fingers.dx, fingers.dy) > 6 {
                edge = scrollEdge
                if fits(edge, fingers.dx, fingers.dy) && take(edge) { scrollTaken = true }
                scrollEdge = .none
            }
        }
        if scrollTaken {
            if event.phase != [] { follow(NSPoint(x: from.x + fingers.dx, y: from.y + fingers.dy)) }
            if event.phase == .ended || event.phase == .cancelled { finish() }
            return // and leave out what follows by momentum
        }
        guard scrollEdge == .none, let place = pixels(p) else { return }
        // Android moves 64 dp for one step of a wheel.
        let step = event.hasPreciseScrollingDeltas ? 64 * unit : 1
        if event.phase == [] && event.momentumPhase == [] && event.scrollingDeltaY > 0 && edge(at: p) == .top && pullTray() { return }
        if event.scrollingDeltaX != 0 || event.scrollingDeltaY != 0 {
            touch(Touch(kind: .scroll, x: place.x, y: place.y, dx: -event.scrollingDeltaX / step, dy: event.scrollingDeltaY / step, time: event.timestamp))
        }
    }

    private var zoom: CGFloat = 1

    /// Pinch. The app gets it in one piece at the end, since every pair of fingers could also press what is under it.
    override func magnify(with event: NSEvent) {
        if event.phase == .began { zoom = 1 }
        zoom *= 1 + event.magnification
        guard event.phase == .ended, abs(zoom - 1) > 0.1, let image,
              let place = pixels(convert(event.locationInWindow, from: nil)) else { return }
        // Android wants fingers that are not too close, and ignores their first bit of movement.
        let room = CGFloat(min(image.width, image.height)) / 2 - 8, near = min(170, room / 2)
        let far = min(room, near * max(zoom, 1 / zoom) + 14), radius = Int(far)
        let x = max(radius, min(image.width - radius, Int(place.x))), y = max(radius, min(image.height - radius, Int(place.y)))
        send("input pinch \(x) \(y) \(Int(zoom > 1 ? near : far)) \(Int(zoom > 1 ? far : near)) 200")
    }

    private static let keys: [UInt16: String] = [
        36: "ENTER", 76: "ENTER", 48: "TAB", 51: "DEL", 117: "FORWARD_DEL",
        123: "DPAD_LEFT", 124: "DPAD_RIGHT", 125: "DPAD_DOWN", 126: "DPAD_UP", 115: "MOVE_HOME", 119: "MOVE_END",
    ]

    override func keyDown(with event: NSEvent) {
        if event.keyCode == 53 { goBack(); return }
        if let key = Self.keys[event.keyCode] {
            send("input key " + (event.modifierFlags.contains(.shift) ? "SHIFT+" : "") + key)
        } else if let text = event.characters, !text.isEmpty, !event.modifierFlags.contains(.control) {
            type(text)
        }
    }

    // MARK: Edit menu

    var takeSelection: (_ then: @escaping () -> Void) -> Void = { $0() }  // puts the selected text on the Mac's clipboard

    @objc func undo(_ sender: Any?) { send("input key CTRL+Z") }
    @objc func redo(_ sender: Any?) { send("input key CTRL+SHIFT+Z") }
    @objc func cut(_ sender: Any?) { takeSelection { [weak self] in self?.send("input key CTRL+X") } }
    @objc func copy(_ sender: Any?) { takeSelection { [weak self] in self?.send("input key CTRL+C") } }
    @objc func paste(_ sender: Any?) { if let text = NSPasteboard.general.string(forType: .string) { type(text) } }
    override func selectAll(_ sender: Any?) { send("input key CTRL+A") }

    func validateMenuItem(_ item: NSMenuItem) -> Bool {
        image != nil && (item.action != #selector(paste) || NSPasteboard.general.string(forType: .string) != nil)
    }

    fileprivate func type(_ text: String) {
        guard let json = try? JSONEncoder().encode(text) else { return }
        send("input text " + String(decoding: json, as: UTF8.self))
    }
}

/// Lets Edit > Emoji & Symbols type into the app. Ordinary keys go through keyDown.
extension ScreenView: NSTextInputClient {
    func insertText(_ string: Any, replacementRange: NSRange) {
        type((string as? NSAttributedString)?.string ?? string as? String ?? "")
    }
    func setMarkedText(_ string: Any, selectedRange: NSRange, replacementRange: NSRange) {}
    func unmarkText() {}
    func selectedRange() -> NSRange { NSRange(location: 0, length: 0) }
    func markedRange() -> NSRange { NSRange(location: NSNotFound, length: 0) }
    func hasMarkedText() -> Bool { false }
    func attributedSubstring(forProposedRange range: NSRange, actualRange: NSRangePointer?) -> NSAttributedString? { nil }
    func validAttributesForMarkedText() -> [NSAttributedString.Key] { [] }
    func characterIndex(for point: NSPoint) -> Int { NSNotFound }
    /// Where the emoji panel opens: over the lower part of the phone.
    func firstRect(forCharacterRange range: NSRange, actualRange: NSRangePointer?) -> NSRect {
        window?.convertToScreen(convert(NSRect(x: bounds.midX, y: bounds.maxY * 0.6, width: 1, height: 1), to: nil)) ?? .zero
    }
}

// MARK: - Window

struct Options {
    var device: Device?     // the skin to start with
    var sizes: [(folder: String, display: CGSize)] = [] // all skins, in the order the menu lists them
    var top = 0, bottom = 0
    var buttons = false // three buttons instead of gestures
    var place: URL?     // file that remembers the size and position
    var icons: URL?     // folder with the home screen's wallpaper.jpg

    init(_ arguments: [String]) {
        if let i = arguments.firstIndex(of: "--bars"), arguments.count > i + 2 {
            top = Int(arguments[i + 1]) ?? 0
            bottom = Int(arguments[i + 2]) ?? 0
        }
        buttons = arguments.contains("--buttons")
        if let i = arguments.firstIndex(of: "--icons"), arguments.count > i + 1 { icons = URL(fileURLWithPath: arguments[i + 1]) }
        if let i = arguments.firstIndex(of: "--place"), arguments.count > i + 1 { place = URL(fileURLWithPath: arguments[i + 1]) }
        for i in arguments.indices where arguments[i] == "--skin" && arguments.count > i + 3 {
            sizes.append((arguments[i + 1], CGSize(width: Int(arguments[i + 2]) ?? 720, height: Int(arguments[i + 3]) ?? 1560)))
        }
        let last = arguments.firstIndex(of: "--device").flatMap { arguments.count > $0 + 1 ? arguments[$0 + 1] : nil }
        for skin in sizes.filter({ Self.name($0.folder) == last }) + sizes where device == nil { device = Self.load(skin) }
    }

    static func name(_ folder: String) -> String { URL(fileURLWithPath: folder).lastPathComponent }

    static func load(_ skin: (folder: String, display: CGSize)) -> Device? {
        let device = Device(folder: skin.folder, display: skin.display)
        if device == nil { FileHandle.standardError.write(Data("capdroid: cannot read the skin in \(skin.folder)\n".utf8)) }
        return device
    }
}

struct Message: Decodable {
    var home, splash, instance, look, show, title, gone, front, icon, size, popdown: String?
    var from: [CGFloat]?
    var tray, trayOpen, night, rotate, sheet: Bool?
    var status: [String]?
    var popup: Note?
    var pip: Pip?
    var pipGone: Bool?
    var minimize, toggle: String?   // an app's window on the desktop
    var panel: Panel?       // what the home screen has over them
    var panelGone: Bool?
    var problem: String?    // why another phone did not open
    var camera: String?     // "mac", "off", or a picture's path
}

final class PhoneWindow: NSWindow {
    /// Turning the phone and choosing another screen size.
    override func animationResizeTime(_ newFrame: NSRect) -> TimeInterval { 0.2 }

    /// With Stage Manager on, macOS may ignore this. Then hide the app, so that the button always does something.
    override func miniaturize(_ sender: Any?) {
        super.miniaturize(sender)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { [weak self] in
            if let self, !self.isMiniaturized, self.isVisible { NSApp.hide(nil) }
        }
    }
}

/// How the window was left.
struct Place: Codable {
    var frame: CGRect
    var turned = false
    var scale: CGFloat?     // of a phone that fits its window; nil when tiled or without a skin
    var device: String?     // the skin; capdroid reads it to start with the same one
    var hidden: Bool?       // the skin is not shown
    var other: CGFloat?     // the scale of the desktop if this is a phone's, or the other way round
}

final class Emulator: NSObject, NSApplicationDelegate, NSWindowDelegate, NSMenuItemValidation {
    private var window: NSWindow!
    private let screen = ScreenView()
    private let overview = Overview() // recent apps, over the screen
    private let cover = Cover()       // with the splash, over both
    private var splash: Splash?
    private var home: String?
    private var tasks: [Task] = []    // most recently used first
    private var mirror: Mirror?
    private var waiting = false       // a splash is up
    private var waitingFor: String?   // the app it is for
    private var frameSize = CGSize.zero
    private let barHeight: CGFloat = 44
    private var phone: PhoneView?     // when a skin is used
    private let popUps = PopUpArea()
    private lazy var desk = DesktopView(over: screen)   // apps in windows, over the home screen
    private var onDesk: Bool { device.map { Desk.isIt($0.name) } ?? false }
    private let dark = NSView()       // the screen, switched off
    private var cameras: Cameras?

    func applicationDidFinishLaunching(_ note: Notification) {
        buildMenu()
        NSWindow.allowsAutomaticWindowTabbing = false // there is one phone
        window = PhoneWindow(contentRect: NSRect(x: 0, y: 0, width: 360, height: 800 + barHeight),
                          styleMask: [.titled, .closable, .miniaturizable, .resizable], backing: .buffered, defer: false)
        window.collectionBehavior.insert(.fullScreenPrimary)
        window.title = "Home"
        window.isReleasedWhenClosed = false
        window.contentMinSize = NSSize(width: 220, height: 220)
        window.delegate = self

        screen.install = { [weak self] in self?.install($0) }
        prepareDesk()
        screen.send = { [weak self] in self?.mirror?.send($0) }
        screen.goBack = { [weak self] in self?.back() }
        screen.showBars = { [weak self] in self?.mirror?.show(bars: $0) }
        screen.navigationShows = { [weak self] in
            guard let self, self.navigationAway == $0 else { return }
            self.navigationAway = !$0
            self.tint(self.barColour)
        }
        popUps.addSubview(volumePanel)
        popUps.resized = { [weak self] in self?.placePip() }
        volumePanel.autoresizingMask = [.minXMargin]
        volumePanel.changed = { [weak self] stream, now, most in
            self?.mirror?.set(stream, to: now)
            self?.tellVolume(stream, now, of: most)
        }
        screen.pullTray = { [weak self] in self?.pullTray() ?? false }
        screen.touch = { [weak self] in self?.mirror?.touch($0) }
        screen.trayIsHere = { [weak self] in self.map { $0.trayOverApp && $0.mirror?.instance == $0.home } ?? false }
        screen.touched = { [weak self] in self?.settleOrder(); self?.touchedDesk() }
        screen.hasGestures = !options.buttons || options.device == nil
        screen.beginSwipe = { [weak self] in self?.beginSwipe($0) ?? false }
        screen.swipe = { [weak self] in if self?.closingTray == false { self?.overview.swipe(to: $0) } }
        screen.endSwipe = { [weak self] in self?.endSwipe() }
        cover.goHome = { [weak self] in self?.goHome() }
        overview.open = { [weak self] in self?.front($0, keepOrder: true) }
        overview.chosen = { [weak self] in self?.settleOrder() }
        overview.goHome = { [weak self] in self?.goHome() }
        overview.changed = { [weak self] in self?.report("recents \($0 ? "open" : "closed")") }
        overview.close = { [weak self] in self?.report("close \($0)") }
        screen.takeSelection = { [weak self] then in
            self?.inUse?.selection { text in
                if let text {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(text, forType: .string)
                }
                then()
            }
        }
        // What is on the phone's screen looks the same in light and dark mode.
        [screen, overview, cover].forEach { $0.appearance = NSAppearance(named: .darkAqua) }
        cover.wantsLayer = true
        cover.isHidden = true
        dark.isHidden = true
        if let device = options.device { layOut(device) } else { layOutPlain() }
        if !restorePlace() {
            window.center()
            // Not right over the first phone
            let area = window.screen?.visibleFrame ?? window.frame, step = CGFloat(Link.phone - 1) * 60
            window.setFrameOrigin(NSPoint(x: min(window.frame.minX + step, area.maxX - window.frame.width), y: window.frame.minY))
        }
        showTime()
        if let place = options.place { cameras = Cameras(place.deletingLastPathComponent().appendingPathComponent("bus")) { [weak self] in self?.used } }
        start()
        placed = true
        window.makeKeyAndOrderFront(nil)
        window.makeFirstResponder(screen)
        NSApp.activate(ignoringOtherApps: true)

        Thread { // commands from capdroid; it is gone when stdin ends
            while let line = readLine() {
                if let message = try? JSONDecoder().decode(Message.self, from: Data(line.utf8)) {
                    DispatchQueue.main.async { self.handle(message) }
                }
            }
            DispatchQueue.main.async { NSApp.terminate(nil) }
        }.start()
    }

    private func buildMenu() {
        // Dictation needs a Mac text field, which the phone's screen is not.
        UserDefaults.standard.register(defaults: ["NSDisabledDictationMenuItem": true])
        let bar = NSMenu()
        func menu(_ title: String) -> NSMenu {
            let item = NSMenuItem(), menu = NSMenu(title: title)
            item.submenu = menu
            bar.addItem(item)
            return menu
        }
        func add(_ menu: NSMenu, _ title: String, _ action: Selector, _ key: String = "",
                 _ modifiers: NSEvent.ModifierFlags = .command, symbol: String? = nil) {
            let item = menu.addItem(withTitle: title, action: action, keyEquivalent: key)
            item.keyEquivalentModifierMask = modifiers
            item.image = symbol.flatMap { NSImage(systemSymbolName: $0, accessibilityDescription: nil) }
        }
        let app = menu("CapDroid")
        add(app, "About CapDroid", #selector(showAbout))
        app.addItem(.separator())
        let services = NSMenu(title: "Services")
        app.addItem(withTitle: "Services", action: nil, keyEquivalent: "").submenu = services
        app.addItem(.separator())
        add(app, "Hide CapDroid", #selector(NSApplication.hide(_:)), "h")
        add(app, "Hide Others", #selector(NSApplication.hideOtherApplications(_:)), "h", [.command, .option])
        add(app, "Show All", #selector(NSApplication.unhideAllApplications(_:)))
        app.addItem(.separator())
        add(app, "Quit CapDroid", #selector(NSApplication.terminate(_:)), "q")

        let file = menu("File")
        add(file, "New Window", #selector(newWindow), "n", symbol: "plus.rectangle.on.rectangle")
        file.addItem(.separator())
        add(file, "Install App…", #selector(chooseApks), "o", symbol: "square.and.arrow.down")
        file.addItem(.separator())
        add(file, "Close", #selector(NSWindow.performClose(_:)), "w")

        let edit = menu("Edit")
        add(edit, "Undo", #selector(ScreenView.undo), "z")
        add(edit, "Redo", #selector(ScreenView.redo), "z", [.command, .shift])
        edit.addItem(.separator())
        add(edit, "Cut", #selector(NSText.cut(_:)), "x")
        add(edit, "Copy", #selector(NSText.copy(_:)), "c")
        add(edit, "Paste", #selector(NSText.paste(_:)), "v")
        add(edit, "Select All", #selector(NSText.selectAll(_:)), "a")

        let view = menu("View")
        add(view, "Hide Skin", #selector(toggleSkin), "s", [.command, .option])
        add(view, "Show Navigation Buttons", #selector(toggleButtons))
        view.addItem(.separator())
        add(view, "Enter Full Screen", #selector(NSWindow.toggleFullScreen(_:)), "f", [.command, .control])

        let device = menu("Device")
        add(device, "Back", #selector(back), "[", symbol: "chevron.backward")
        add(device, "Home", #selector(pressHome), "h", [.command, .shift], symbol: "circle")
        add(device, "Recent Apps", #selector(toggleRecents), symbol: "square")
        add(device, "Notifications", #selector(showNotifications), symbol: "bell")
        device.addItem(.separator())
        add(device, "Rotate", #selector(rotate), "r", symbol: "rotate.right")
        if !options.sizes.isEmpty {
            let item = device.addItem(withTitle: "Screen Size", action: nil, keyEquivalent: "")
            item.image = NSImage(systemSymbolName: "ipad.and.iphone", accessibilityDescription: nil)
            item.submenu = sizeMenu()
        }
        device.addItem(.separator())
        add(device, "Take Screenshot", #selector(takeScreenshot), "s", symbol: "camera")
        add(device, "Record Screen", #selector(toggleRecording), "r", [.command, .shift], symbol: "record.circle")
        add(device, "Inspect Layout", #selector(inspect), symbol: "square.stack.3d.up")
        device.addItem(.separator())
        add(device, "Volume Up", #selector(volumeUp), symbol: "speaker.plus")
        add(device, "Volume Down", #selector(volumeDown), symbol: "speaker.minus")
        add(device, "Turn Screen Off", #selector(togglePower), symbol: "power")

        let windows = menu("Window")
        add(windows, "Minimize", #selector(NSWindow.performMiniaturize(_:)), "m")
        add(windows, "Zoom", #selector(NSWindow.performZoom(_:)))
        windows.addItem(.separator())
        add(windows, "Bring All to Front", #selector(NSApplication.arrangeInFront(_:)))

        let help = menu("Help")
        add(help, "CapDroid Help", #selector(showHelp), "?")

        NSApp.mainMenu = bar
        NSApp.servicesMenu = services
        NSApp.windowsMenu = windows     // macOS adds its tiling commands here
        NSApp.helpMenu = help
    }

    func validateMenuItem(_ item: NSMenuItem) -> Bool {
        switch item.action {
        case #selector(toggleSkin):
            item.title = phone?.bare == true ? "Show Skin" : "Hide Skin"
            return phone != nil
        case #selector(toggleButtons):
            item.state = navigationBar?.showsButtons != false ? .on : .off
            return phone != nil
        case #selector(togglePower):
            item.title = phone == nil || dark.isHidden ? "Turn Screen Off" : "Turn Screen On"
            return phone != nil
        case #selector(chooseSize(_:) as (NSMenuItem) -> Void):
            let name = item.representedObject as? String
            item.state = name == device?.name ? .on : .off
            return devices.contains { $0.name == name }
        case #selector(back), #selector(pressHome), #selector(toggleRecents): return home != nil
        case #selector(rotate) where onDesk: return false
        case #selector(toggleButtons) where onDesk: return false
        case #selector(rotate), #selector(showNotifications): return mirror != nil && !waiting && !showingRecents
        case #selector(volumeUp), #selector(volumeDown): return mirror != nil
        case #selector(takeScreenshot): return canTakeScreenshot
        case #selector(toggleRecording):
            item.title = recorder == nil ? "Record Screen" : "Stop Recording"
            return recorder != nil || !finishing && screen.image != nil
        case #selector(chooseApks): return home != nil
        case #selector(inspect): return current != nil && !showingRecents
        default: return true
        }
    }

    @objc private func inspect() { current.map { report("inspect \($0)") } }
    @objc private func volumeUp() { press("volume-up") }
    @objc private func volumeDown() { press("volume-down") }
    @objc private func togglePower() { press("power") }

    /// Three buttons at the bottom of the screen, or gestures.
    @objc private func toggleButtons() {
        guard let bar = navigationBar else { return }
        bar.showsButtons.toggle()
        screen.hasGestures = !bar.showsButtons
        phone?.needsLayout = true
        report("navigation \(bar.showsButtons ? "buttons" : "gestures")")
    }

    @objc private func showAbout() {
        let text = NSAttributedString(string: "Runs Android apps with apksim, a part of Google’s Android CLI.",
                                      attributes: [.font: NSFont.systemFont(ofSize: NSFont.smallSystemFontSize), .foregroundColor: NSColor.labelColor])
        NSApp.orderFrontStandardAboutPanel(options: [.credits: text])
        NSApp.activate(ignoringOtherApps: true)
    }

    private var help: NSWindow?

    @objc private func showHelp() {
        if help == nil {
            let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 440, height: 520),
                                  styleMask: [.titled, .closable, .miniaturizable, .resizable], backing: .buffered, defer: false)
            window.title = "CapDroid Help"
            window.isReleasedWhenClosed = false
            window.contentMinSize = NSSize(width: 320, height: 240)
            let scroll = NSTextView.scrollableTextView(), text = scroll.documentView as! NSTextView
            text.isEditable = false
            text.textContainerInset = NSSize(width: 16, height: 16)
            text.textStorage?.setAttributedString(helpText())
            window.contentView = scroll
            window.center()
            help = window
        }
        help?.makeKeyAndOrderFront(nil)
    }

    private func navigation() -> [NSButton] {
        [button("chevron.backward", "Back", #selector(back)), button("circle", "Home", #selector(pressHome)),
         button("square", "Recent Apps", #selector(toggleRecents))]
    }

    private func layOutPlain() {
        let bar = NSStackView(views: navigation() + [button("camera", "Take Screenshot", #selector(takeScreenshot)), recordButton, button("rotate.right", "Rotate", #selector(rotate))])
        bar.distribution = .fillEqually
        for case let b as NSButton in bar.views { b.contentTintColor = .labelColor } // on the window, not on the phone's screen
        for b in bar.views { b.heightAnchor.constraint(equalToConstant: barHeight).isActive = true }
        let content = window.contentView!
        for view in [screen, overview, cover, popUps, bar] {
            view.translatesAutoresizingMaskIntoConstraints = false
            content.addSubview(view)
            NSLayoutConstraint.activate([view.leadingAnchor.constraint(equalTo: content.leadingAnchor),
                                         view.trailingAnchor.constraint(equalTo: content.trailingAnchor)])
        }
        NSLayoutConstraint.activate([
            bar.bottomAnchor.constraint(equalTo: content.bottomAnchor), bar.heightAnchor.constraint(equalToConstant: barHeight),
            screen.topAnchor.constraint(equalTo: content.topAnchor), screen.bottomAnchor.constraint(equalTo: bar.topAnchor),
            cover.topAnchor.constraint(equalTo: screen.topAnchor), cover.bottomAnchor.constraint(equalTo: screen.bottomAnchor),
            popUps.topAnchor.constraint(equalTo: screen.topAnchor), popUps.bottomAnchor.constraint(equalTo: screen.bottomAnchor),
            overview.topAnchor.constraint(equalTo: screen.topAnchor), overview.bottomAnchor.constraint(equalTo: screen.bottomAnchor),
        ])
    }

    /// The window is the skin's picture; the navigation buttons go on the phone's screen.
    private func layOut(_ device: Device) {
        window.styleMask.insert(.fullSizeContentView)
        window.titlebarAppearsTransparent = true
        window.titlebarSeparatorStyle = .none
        window.isOpaque = false
        window.backgroundColor = .clear
        window.hasShadow = true
        let bar = NavigationBar(navigation(), showsButtons: options.buttons)
        tint = { [weak self, weak bar] colour in
            guard let self else { return }
            let covered = self.splash?.isCovering == true
            bar?.isAway = self.navigationAway && !covered && !self.overview.isOpen
            if let splash = self.splash, covered { bar?.tint = splash.ink; return }
            bar?.tint = self.overview.isOpen ? (self.isNight ? .white : .black) : colour
        }
        screen.barTint = { [weak self] in self?.barColour = $0; self?.tint($0) }
        dark.wantsLayer = true
        dark.layer?.backgroundColor = .black
        let phone = PhoneView(device, onScreen: [screen, desk, overview, cover, popUps, dark], bar: bar) { [weak self] in self?.press($0) }
        phone.holeMoved = { [weak self] in self?.screen.status.hole = $0 }
        phone.sideBar = SideBar([navigation(), [button("camera", "Take Screenshot", #selector(takeScreenshot)), recordButton]]) // the rest is in the menus
        self.phone = phone
        self.device = device
        changeDesk()
        devices = [device]
        Thread { // reading the pictures takes a moment
            for skin in options.sizes where Options.name(skin.folder) != device.name {
                if let device = autoreleasepool(invoking: { Options.load(skin) }) {
                    device.putAway()    // it can be read, and is again when it is chosen
                    DispatchQueue.main.async { self.devices.append(device) }
                }
            }
        }.start()
        self.navigationBar = bar
        window.contentView = phone
        fit(turned: device.lying)
    }

    // MARK: Hiding the skin

    @objc private func toggleSkin() {
        guard let phone else { return }
        let fitted = isFitted, frame = window.frame, before = phone.display, scale = phone.picture.width / phone.pictureSize.width
        setBare(!phone.bare)
        if fitted {
            // Keep the screen where it is, and the size it is.
            let size = phone.size(scale: scale)
            phone.setFrameSize(size)
            let after = phone.display
            let place = NSRect(x: frame.minX + before.minX - after.minX, y: frame.maxY - before.minY + after.minY - size.height,
                               width: size.width, height: size.height)
            window.setFrame(inside((window.screen ?? NSScreen.main)?.visibleFrame ?? place, place), display: true)
        }
        window.invalidateShadow()
        rememberPlace()
    }

    private func setBare(_ bare: Bool) {
        phone?.bare = bare
        report("skin \(bare ? "hidden" : "shown")")
        // The power button on the phone's side goes with the skin, so do not leave the screen off.
        if bare && !dark.isHidden { press("power") }
        refreshMenus()
    }

    private var tint: (NSColor) -> Void = { _ in }
    private var barColour = NSColor.white
    private var navigationAway = false      // hidden by the app
    private let volumePanel = VolumePanel()

    /// capdroid gives all apps the same volume, and keeps it.
    private func tellVolume(_ stream: Int, _ now: Int, of most: Int) {
        if stream == 3 && most > 0 { report("volume \(Int((Double(now) / Double(most) * 100).rounded()))") }
    }

    private func volumeChanged(_ stream: Int, _ now: Int, of most: Int, show: Bool) {
        tellVolume(stream, now, of: most)
        guard show, dark.isHidden else { return }
        volumePanel.show(stream, now, of: most, night: isNight, unit: min(screen.frame.width, screen.frame.height) / narrow, in: popUps.bounds)
    }
    private var navigationBar: NavigationBar?

    /// A button on the side of the phone.
    private func press(_ name: String) {
        switch name {
        case "power":
            dark.isHidden.toggle()
            volumePanel.hide(atOnce: true)
            navigationBar?.isHidden = !dark.isHidden || onDesk
            report("screen \(dark.isHidden ? "on" : "off")")
        case "volume-up": inUse?.send("input key VOLUME_UP")
        case "volume-down": inUse?.send("input key VOLUME_DOWN")
        default: break
        }
        refreshMenus()
    }

    /// Item names follow the phone's state, also for assistive apps that read menus without opening them.
    private func refreshMenus() { NSApp.mainMenu?.items.forEach { $0.submenu?.update() } }

    /// Brought to the front, for example from the menu bar icon: come back from the Dock too.
    func applicationDidBecomeActive(_ note: Notification) { if window.isMiniaturized { window.deminiaturize(nil) } }

    /// The side bar dims with the title bar.
    func windowDidBecomeMain(_ note: Notification) { phone?.sideBar?.dim(false) }
    func windowDidResignMain(_ note: Notification) { phone?.sideBar?.dim(true) }

    func windowWillClose(_ note: Notification) {
        if saving != nil { savePlace() }
        NSApp.terminate(nil)
    }

    private func button(_ symbol: String, _ help: String, _ action: Selector) -> NSButton {
        let image = NSImage(systemSymbolName: symbol, accessibilityDescription: help)!
        let b = SideBarButton(image: image, target: self, action: action)
        b.isBordered = false
        b.contentTintColor = .white
        b.toolTip = help
        b.refusesFirstResponder = !NSApp.isFullKeyboardAccessEnabled // typing belongs to the phone
        return b
    }

    private func handle(_ m: Message) {
        if let instance = m.home { if home == nil { waitingFor = instance }; home = instance; goHome(); DispatchQueue.main.asyncAfter(deadline: .now() + 1) { self.prepareOverview() } }
        if let instance = m.front { front(instance) }
        if m.tray == true, !onDesk, let home, !waiting, !showingRecents {
            let title = window.title // still that of the app under the tray
            let under = mirror?.instance
            front(home)
            window.title = title
            trayOverApp = true
            underTray = under
            screen.trayCame()
        }
        if m.sheet == true { prepareSheet() }
        if let problem = m.problem {
            let alert = NSAlert()
            alert.messageText = "The new phone can’t be opened."
            alert.informativeText = problem.prefix(1).uppercased() + problem.dropFirst()
            alert.beginSheetModal(for: window)
        }
        if let camera = m.camera { cameras?.source = camera }
        if let open = m.trayOpen { trayOpen = open; if open { popUp?.hide() } }
        if let status = m.status { screen.status.icons = status.compactMap { NSImage(contentsOfFile: $0) } }
        if let night = m.night { overview.night = night; tint(barColour) }
        if m.rotate == true { rotate() }
        if let size = m.size { chooseSize(size) }
        if let note = m.popup { pop(note) }
        if let pip = m.pip { showPip(pip) }
        if m.pipGone == true { dropPip() }
        if let instance = m.minimize { desk.minimize(instance) }
        if let instance = m.toggle { overview.hide(); desk.toggle(instance) }
        if onDesk, m.panel != nil || m.panelGone == true { desk.show(m.panel) }
        if let id = m.popdown, popUp?.note.id == id { popUp?.hide() }
        if let title = m.splash, let instance = m.instance { splash(instance, title, m) }
        if let instance = m.show {
            if !tasks.contains(where: { $0.instance == instance }) {
                tasks.append(Task(instance: instance, title: m.title ?? instance,
                                  icon: m.icon.flatMap { picture(URL(fileURLWithPath: $0)) }))
            }
            desk.connect(instance, title: m.title ?? instance)
            // If the user went elsewhere while it was loading, leave them there.
            if waitingFor == instance { splash?.afterOpening { [weak self] in if self?.waitingFor == instance { self?.front(instance) } } }
        }
        if let instance = m.gone {
            let wasFront = mirror?.instance == instance
            if mirror?.instance == home && !waiting { window.title = "Home" } // it was under the tray
            tasks.removeAll { $0.instance == instance }
            if small?.pip.instance == instance { dropPip() }
            cards[instance] = nil
            if onDesk { desk.remove(instance); overview.remove(instance); return }
            if waitingFor == instance || (wasFront && !waiting && !showingRecents) { goHome() } else { overview.remove(instance) }
        }
    }

    /// Show an app (or the home screen) and stop mirroring the previous one.
    /// `keepOrder`: the user is going through the recent apps, whose order changes only once one of them is used.
    private func front(_ instance: String, keepOrder: Bool = false) {
        if onDesk && instance != home { showWindow(instance); return }
        // A splash stays until the app's first picture is here, unless there is one from before.
        let starts = splash != nil && waitingFor == instance && !tasks.contains { $0.instance == instance && $0.image != nil }
        if !starts { uncover() }
        if !keepOrder { settleOrder(); overview.hide() }
        pulled = nil
        trayOverApp = false
        if let i = tasks.firstIndex(where: { $0.instance == instance }) {
            window.title = tasks[i].title
            if !keepOrder { tasks.insert(tasks.remove(at: i), at: 0) }
            if let image = tasks[i].image { show(image) } else if !starts { screen.image = nil }
        } else {
            window.title = "Home"
            if let homeImage, homeImage.width == Int(frameSize.width) { show(homeImage) }
        }
        window.makeFirstResponder(screen)
        if small?.pip.instance == instance { dropPip() }
        if mirror?.instance == instance { return }
        report("front \(instance)")
        mirror?.stop()
        screen.endVisit()
        screen.kept = []
        mirror = Mirror(instance, display: device?.display) { [weak self] image in
            guard let self, self.mirror?.instance == instance else { return }
            if let i = self.tasks.firstIndex(where: { $0.instance == instance }) { self.tasks[i].image = image }
            else if instance == self.home && !self.trayOpen { self.homeImage = image }
            if self.onDesk { self.showDesk(image) } else { self.show(image) }
            self.leaveSplash(image)
        }
        mirror?.kept = { [weak self] areas in if self?.mirror?.instance == instance { self?.screen.kept = areas } }
        mirror?.heard = { [weak self] stream, now, most, show in
            if self?.mirror?.instance == instance { self?.volumeChanged(stream, now, of: most, show: show) }
        }
    }

    // Picture-in-picture

    private var small: PipView?
    private var smallMirror: Mirror?

    private func showPip(_ pip: Pip) {
        if small?.pip.instance != pip.instance {
            dropPip()
            let view = PipView(pip), instance = pip.instance
            view.open = { [weak self] in self?.front(instance) }
            view.close = { [weak self] in self?.dropPip(); self?.report("pip close \(instance)") }
            view.press = { [weak self] in self?.report("pip press \(instance) \($0)") }
            small = view
            popUps.addSubview(view, positioned: .below, relativeTo: volumePanel)
            // Its size is the app's own affair, so without a display here.
            smallMirror = Mirror(instance, display: nil) { [weak self] in if self?.small === view { view.image = $0 } }
        }
        small?.change(pip)
        placePip()
    }

    private func placePip() {
        guard let small, let image = screen.image else { return }
        let area = screen.picture, scale = area.width / CGFloat(image.width), unit = screen.unit
        let top = CGFloat(options.top) * scale, bar = (onDesk ? 56 : screen.hasGestures ? 24 : 48) * unit
        let aside = !screen.hasGestures && Edges.buttonsAtSide(CGSize(width: image.width, height: image.height))
        small.place(in: CGRect(x: area.minX, y: area.minY + top, width: area.width - (aside ? bar : 0), height: area.height - top - (aside ? 0 : bar)), scale: scale, unit: unit)
    }

    private func dropPip() {
        smallMirror?.stop()
        small?.removeFromSuperview()
        (small, smallMirror) = (nil, nil)
    }

    private var homeImage: CGImage?
    private var trayOpen = false        // the notification tray, on the home screen or over an app

    /// The app on screen is in use, so it is the most recent one.
    private func settleOrder() {
        guard let i = tasks.firstIndex(where: { $0.instance == mirror?.instance }), i > 0 else { return }
        tasks.insert(tasks.remove(at: i), at: 0)
    }

    private func show(_ image: CGImage) {
        screen.image = image
        let size = CGSize(width: image.width, height: image.height)
        guard size != frameSize else { return }
        let first = frameSize == .zero, turned = size.width > size.height, was = frameSize.width > frameSize.height
        frameSize = size
        defer { placePip() }
        if let phone, let device {
            // Frames from before a change of device say nothing about how the phone is held.
            if device.fits(size) && turned != phone.turned { fit(turned: turned) }
        } else if turned != was || (first && !restored) {
            fit(turned: turned)
        }
    }

    // MARK: Size and position

    private var placed = false          // the first size is set, so changes are worth remembering
    private var scale: CGFloat? {       // the phone's size as the user left it, or the desktop's
        get { onDesk ? scales.desk : scales.phone }
        set { if onDesk { scales.desk = newValue } else { scales.phone = newValue } }
    }
    private var scales: (phone: CGFloat?, desk: CGFloat?)
    private var saving: DispatchWorkItem?
    private var isFullScreen: Bool { window.styleMask.contains(.fullScreen) }

    /// Whether the window has the phone's shape, and not one that tiling gave it.
    private var isFitted: Bool {
        guard let phone, !isFullScreen else { return false }
        let size = window.frame.size
        return abs(phone.size(scale: phone.scale(width: size.width)).height - size.height) < 12 // macOS rounds sizes when it restores them
    }

    /// Size the window for the display's shape, keeping its top centre in place.
    private func fit(turned: Bool) {
        guard let area = (window.screen ?? NSScreen.main)?.visibleFrame else { return }
        let size: CGSize
        if let phone {
            // A tiled or full-screen window keeps its size; the phone turns inside it.
            let keep = placed && turned != phone.turned && !isFitted
            phone.turned = turned
            if keep || isFullScreen { return }
            let largest = phone.scale(in: area.size)
            size = phone.size(scale: min(scale ?? largest * 0.97, largest))
        } else {
            if isFullScreen { return }
            let room = CGSize(width: area.width * 0.95, height: area.height * 0.95 - barHeight - 28)
            let scale = min(0.5, room.width / frameSize.width, room.height / frameSize.height)
            size = CGSize(width: frameSize.width * scale, height: frameSize.height * scale + barHeight)
        }
        let old = window.frame, whole = phone != nil ? size : window.frameRect(forContentRect: NSRect(origin: .zero, size: size)).size
        let place = inside(area, NSRect(x: old.midX - whole.width / 2, y: old.maxY - whole.height, width: whole.width, height: whole.height))
        window.setFrame(place, display: true, animate: placed && phone != nil && window.isVisible && !NSWorkspace.shared.accessibilityDisplayShouldReduceMotion)
        window.invalidateShadow()
    }

    private func inside(_ area: NSRect, _ r: NSRect) -> NSRect {
        NSRect(x: max(area.minX, min(area.maxX - r.width, r.minX)), y: max(area.minY, min(area.maxY - r.height, r.minY)),
               width: r.width, height: r.height)
    }

    private func restorePlace() -> Bool {
        guard let file = options.place, let data = try? Data(contentsOf: file),
              let all = try? JSONDecoder().decode([String: Place].self, from: data),
              let old = all[phone == nil ? "plain" : "skin"],
              let area = NSScreen.screens.max(by: { overlap($0, old.frame) < overlap($1, old.frame) })?.visibleFrame else { return false }
        setBare(old.hidden ?? false)
        scales = onDesk ? (old.other, nil) : (nil, old.other)
        if phone != nil, let oldScale = old.scale {
            scale = oldScale
            let middle = old.frame
            window.setFrameOrigin(NSPoint(x: middle.midX - window.frame.width / 2, y: middle.maxY - window.frame.height))
            fit(turned: device?.lying ?? false)
        } else {
            let size = CGSize(width: min(old.frame.width, area.width), height: min(old.frame.height, area.height))
            window.setFrame(inside(area, NSRect(x: old.frame.minX, y: old.frame.maxY - size.height, width: size.width, height: size.height)), display: true)
        }
        restored = true
        return true
    }
    private var restored = false

    private func overlap(_ screen: NSScreen, _ r: NSRect) -> CGFloat {
        let i = screen.frame.intersection(r)
        return i.isNull ? 0 : i.width * i.height
    }

    private func rememberPlace() {
        guard placed, !isFullScreen, !window.isMiniaturized, options.place != nil else { return }
        saving?.cancel()
        let work = DispatchWorkItem { [weak self] in self?.savePlace() }
        saving = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.4, execute: work)
    }

    private func savePlace() {
        guard let file = options.place, !isFullScreen else { return }
        var all = (try? Data(contentsOf: file)).flatMap { try? JSONDecoder().decode([String: Place].self, from: $0) } ?? [:]
        all[phone == nil ? "plain" : "skin"] = Place(frame: window.frame, turned: phone?.turned ?? false, scale: isFitted ? scale : nil,
                                                      device: device?.name, hidden: phone?.bare, other: onDesk ? scales.phone : scales.desk)
        try? JSONEncoder().encode(all).write(to: file, options: .atomic)
    }

    func windowDidMove(_ note: Notification) { rememberPlace() }
    func windowDidResize(_ note: Notification) { rememberPlace() }

    // MARK: Which device

    private var device: Device?         // what the apps run in
    private var devices: [Device] = []

    /// The screen sizes to choose from, named after their skins.
    private func sizeMenu() -> NSMenu {
        let menu = NSMenu(title: "Screen Size")
        for (i, skin) in options.sizes.enumerated() {
            let name = Options.name(skin.folder)
            let item = menu.addItem(withTitle: name.replacingOccurrences(of: "_", with: " "), action: #selector(chooseSize(_:) as (NSMenuItem) -> Void),
                                    keyEquivalent: i < 9 ? "\(i + 1)" : "")
            item.representedObject = name
            item.target = self
        }
        return menu
    }

    @objc private func chooseSize(_ item: NSMenuItem) { (item.representedObject as? String).map(chooseSize) }

    /// Run the apps in this size from now on: the one on show at once, the others when they come to the front.
    private func chooseSize(_ name: String) {
        guard let phone, let new = devices.first(where: { $0.name == name }), new !== device else { return }
        let fitted = isFitted   // a tiled or full-screen window keeps its size
        let top = leaveDesk(for: new), old = device
        device = new
        phone.device = new
        old?.putAway()
        phone.turned = new.lying
        if fitted { fit(turned: new.lying) }
        window.invalidateShadow()
        report("device \(new.name)")
        mirror?.resize(new.display, upright: true)
        changeDesk(top)
        rememberPlace()
        refreshMenus()
    }

    // MARK: Resizing by hand

    private var grip: Grip?     // while the user drags an edge or corner; macOS also reports its own tiling as a live resize

    /// While the user drags an edge or corner, keep the phone's shape. Tiling may give the window any size.
    func windowWillResize(_ window: NSWindow, to size: NSSize) -> NSSize {
        guard let phone, let grip, !isFullScreen else { return size }
        let whole = phone.pictureSize, largest = phone.scale(in: (window.screen ?? NSScreen.main)?.visibleFrame.size ?? size)
        return phone.size(scale: min(largest, max(200 / min(whole.width, whole.height), grip.scale(NSEvent.mouseLocation))))
    }

    func windowWillStartLiveResize(_ note: Notification) {
        guard let phone, NSEvent.pressedMouseButtons & 1 == 1 else { return }
        // A tiled window goes back to the phone's shape, at the size the phone has in it.
        grip = Grip(window.frame, NSEvent.mouseLocation, whole: phone.pictureSize, scale: phone.picture.width / phone.pictureSize.width)
    }

    func windowDidEndLiveResize(_ note: Notification) {
        grip = nil
        if let phone, isFitted { scale = phone.scale(width: window.frame.width) }
        window.invalidateShadow()
        rememberPlace()
    }

    /// Zoom makes the phone as large as the screen allows.
    func windowWillUseStandardFrame(_ window: NSWindow, defaultFrame: NSRect) -> NSRect {
        guard let phone else { return defaultFrame }
        let size = phone.size(scale: phone.scale(in: defaultFrame.size))
        return inside(defaultFrame, NSRect(x: window.frame.midX - size.width / 2, y: defaultFrame.maxY - size.height,
                                           width: size.width, height: size.height))
    }

    func windowWillEnterFullScreen(_ note: Notification) {
        guard let phone else { return }
        fittedBefore = isFitted
        window.backgroundColor = .black
        phone.fullScreen = true
    }

    func windowDidExitFullScreen(_ note: Notification) {
        guard let phone else { return }
        window.backgroundColor = .clear
        phone.fullScreen = false
        if fittedBefore && !isFitted { fit(turned: phone.turned) } // turned, or given another size, in full screen
    }
    private var fittedBefore = false    // the window had the phone's shape before full screen

    // MARK: Buttons

    @objc private func back() {
        if waiting || showingRecents { overview.hide(); if !onDesk { goHome() }; return }
        inUse?.send("back")
    }

    /// The button, also over the recent apps.
    @objc private func pressHome() {
        if showingRecents { overview.hide(); tint(barColour) }
        goHome()
    }

    private func goHome() {
        guard let home else { return }
        if onDesk && mirror?.instance == home { uncover(); overview.hide(); desk.toggleAll(); return }
        report("home")
        settleOrder()
        if mirror?.instance == home { mirror?.send("input key HOME") } // closes what is open there, such as the drawer
        front(home, keepOrder: true)
    }

    private var pulled: Date?
    private var trayOverApp = false     // the home screen is only there for the tray
    private var underTray: String?

    /// The app that the user has before them, which may use the camera.
    private var used: String? {
        !dark.isHidden || window.isMiniaturized || NSApp.isHidden || waiting ? nil : onDesk ? desk.focused?.instance : trayOverApp ? underTray : mirror?.instance
    }

    /// The home screen draws the notification tray. Over an app it needs to know what the app looks like.
    private func pullTray() -> Bool {
        if let pulled, Date().timeIntervalSince(pulled) < 1.5 { return true } // on its way
        guard !showingRecents, let (app, picture) = backdrop() else { return false }
        report("shade \(app) \(picture)")
        pulled = Date()
        return true
    }

    /// The app on screen and a file with a picture of it, for the home screen to draw something over.
    private func backdrop() -> (app: String, picture: String)? {
        guard let app = mirror?.instance, app != home, home != nil, !waiting, let image = screen.image,
              let place = options.place else { return nil }
        let picture = place.deletingLastPathComponent().appendingPathComponent("backdrop.jpg")
        guard let file = CGImageDestinationCreateWithURL(picture as CFURL, "public.jpeg" as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(file, image, [kCGImageDestinationLossyCompressionQuality: 0.95] as CFDictionary)
        return CGImageDestinationFinalize(file) ? (app, picture.path) : nil
    }

    // MARK: Installing apps, which happens in a sheet that the home screen draws

    private func prepareSheet() {
        guard let home else { return }
        if showingRecents { overview.hide() }
        if let (app, picture) = backdrop() { report("backdrop \(app) \(picture)") } else { report("backdrop \(home)") }
    }

    private func install(_ files: [URL]) {
        guard let paths = try? JSONEncoder().encode(files.map(\.path)) else { return }
        report("install " + String(decoding: paths, as: UTF8.self))
        NSApp.activate(ignoringOtherApps: true)
    }

    private var chooser: NSOpenPanel?

    /// Another phone, in a process of its own. capdroid opens it.
    @objc private func newWindow() { report("new") }

    @objc private func chooseApks() {
        if let chooser { chooser.makeKeyAndOrderFront(nil); return }
        let panel = NSOpenPanel()
        panel.title = "Install App"
        panel.message = "Choose an APK, or all the APKs that make up one app."
        panel.prompt = "Install"
        panel.allowsMultipleSelection = true
        panel.allowedContentTypes = Apks.endings.compactMap { UTType(filenameExtension: $0) }
        chooser = panel
        panel.begin { [weak self] answer in
            self?.chooser = nil
            if answer == .OK { self?.install(panel.urls) }
        }
    }

    @objc private func showNotifications() {
        if waiting || showingRecents { return }
        if onDesk { mirror?.send("input tap \(Int(Desk.display.width) - 60) \(Int(Desk.display.height - Desk.taskbar / 2))"); return }
        if !pullTray(), mirror?.instance == home { mirror?.send("input swipe 300 8 300 \(Int(frameSize.height * 0.6)) 200") }
    }

    @objc private func rotate() {
        guard !waiting && !showingRecents && !onDesk else { return }
        let turned = frameSize.width > frameSize.height
        mirror?.send(turned == (device?.lying ?? false) ? "rotate 90" : "rotate 0") // 0 is how the device is normally held
    }

    // MARK: Screenshots

    /// Only an app or the home screen: not while one starts, among the recent apps, or with the screen off.
    private var canTakeScreenshot: Bool { screen.image != nil && !waiting && !showingRecents && dark.isHidden }
    private var thumbnail: Thumbnail?

    // MARK: Recording

    private var recorder: Recorder? {
        didSet {
            let on = recorder != nil, title = on ? "Stop Recording" : "Record Screen"
            recordButton.image = NSImage(systemSymbolName: on ? "stop.circle.fill" : "record.circle", accessibilityDescription: title)
            recordButton.toolTip = title
            recordButton.isOn = on
            if let phone { phone.sideBar?.dim(!window.isMainWindow) } else { recordButton.contentTintColor = on ? .systemRed : .labelColor }
        }
    }
    private lazy var recordButton = button("record.circle", "Record Screen", #selector(toggleRecording)) as! SideBarButton
    private var recordClock: Timer?
    private var finishing = false       // the file, which quitting waits for

    @objc private func toggleRecording() {
        if recorder != nil { stopRecording(); return }
        guard !finishing, let image = onDesk ? desk.picture() : screen.image else { NSSound.beep(); return }
        thumbnail?.removeFromSuperview()
        do {
            let views: [NSView] = phone?.onScreen ?? [screen, overview, cover, popUps]
            recorder = try Recorder(Shot.name("Recording", "mp4", in: Shot.folder), size: CGSize(width: image.width, height: image.height), views: views,
                                    picture: { [weak self] in self?.screen.image },
                                    busy: { [weak self] in
                guard let self else { return false }
                return self.onDesk || !self.overview.isHidden || !self.cover.isHidden || self.popUps.subviews.contains { !$0.isHidden && $0.alphaValue > 0 }
            })
            showTime()
            let clock = Timer(timeInterval: 0.5, repeats: true) { [weak self] _ in self?.showTime() }
            RunLoop.main.add(clock, forMode: .common)
            recordClock = clock
            announce("Recording started")
        } catch { complain("The phone’s screen could not be recorded.", error) }
    }

    /// In the title bar, how long it has been recording.
    private func showTime() {
        let name = Link.phone > 1 ? "Phone \(Link.phone)" : ""
        guard let recorder else { window.subtitle = name; return }
        if recorder.problem != nil { stopRecording(); return }     // such as a full disk
        let time = Int(recorder.seconds)
        window.subtitle = (name.isEmpty ? "" : name + ", ") + String(format: "Recording %d:%02d", time / 60, time % 60)
    }

    private func stopRecording(_ then: @escaping () -> Void = {}) {
        guard let done = recorder else { then(); return }
        recordClock?.invalidate()
        recordClock = nil
        recorder = nil
        finishing = true
        showTime()
        let last = onDesk ? desk.picture() : screen.image.flatMap(ScreenView.dressed)
        done.stop { [self] error in
            finishing = false
            if let error { complain("The recording could not be saved.", error) } else if let last {
                present(last, "Recording", done.file)
            }
            then()
        }
    }

    func applicationShouldTerminate(_ app: NSApplication) -> NSApplication.TerminateReply {
        guard recorder != nil || finishing else { return .terminateNow }
        stopRecording()
        let timer = Timer(timeInterval: 0.05, repeats: true) { [self] timer in if !finishing { timer.invalidate(); app.reply(toApplicationShouldTerminate: true) } }
        RunLoop.main.add(timer, forMode: .common)
        return .terminateLater
    }

    private func announce(_ text: String) {
        NSAccessibility.post(element: window!, notification: .announcementRequested, userInfo: [.announcement: text])
    }

    /// The new file, small in the corner for a moment, unless it would be in a recording there.
    private func present(_ image: CGImage, _ what: String, _ file: URL) {
        thumbnail?.removeFromSuperview()
        if recorder != nil { announce("\(what) saved"); return }
        let new = Thumbnail(image, what, file: file, in: popUps.bounds)
        popUps.addSubview(new)
        new.leave(after: 4)
        thumbnail = new
        announce("\(what) saved")
    }

    private func complain(_ text: String, _ error: Error) {
        let alert = NSAlert(error: error)
        alert.messageText = text
        alert.informativeText = error.localizedDescription + "\n\nIf macOS asked about access to a folder and you declined, you can allow it in System Settings > Privacy & Security > Files & Folders."
        alert.beginSheetModal(for: window)
    }

    @objc private func takeScreenshot() {
        guard canTakeScreenshot, let image = onDesk ? desk.picture() : screen.image.flatMap(ScreenView.dressed) else { NSSound.beep(); return }
        do {
            let file = try Shot.save(image, of: window.title, in: Shot.folder)
            present(image, "Screenshot", file)
            flash()
        } catch { complain("The screenshot could not be saved.", error) }
    }

    private func flash() {
        guard !NSWorkspace.shared.accessibilityDisplayShouldReduceMotion, let layer = popUps.layer else { return }
        let light = CALayer()
        light.frame = layer.bounds
        light.backgroundColor = .white
        light.opacity = 0
        layer.addSublayer(light)
        let fade = CABasicAnimation(keyPath: "opacity")
        fade.fromValue = 0.7
        fade.duration = 0.3
        CATransaction.begin()
        CATransaction.setCompletionBlock { light.removeFromSuperlayer() }
        light.add(fade, forKey: nil)
        CATransaction.commit()
    }

    // MARK: Recent apps

    private var showingRecents: Bool { overview.isOpen }

    @objc private func toggleRecents() {
        if showingRecents && onDesk { overview.hide(); desk.type() } else if showingRecents { mirror.map { front($0.instance) } } else if home != nil, !waiting {
            settleOrder()
            prepareOverview()
            overview.show(dressed, current: current, behind: wallpaper)
            tint(barColour)
        }
    }

    /// The app on screen, or nil on the home screen.
    private var current: String? { onDesk ? desk.focused?.instance : tasks.first { $0.instance == mirror?.instance }?.instance }

    private var dressed: [Task] {
        tasks.map {
            var task = $0
            if let image = task.image, cards[task.instance]?.from !== image {
                cards[task.instance] = ScreenView.dressed(image).map { (image, $0) }
            }
            task.image = task.image.flatMap { _ in cards[task.instance]?.card }
            return task
        }
    }
    private var cards: [String: (from: CGImage, card: CGImage)] = [:]   // most apps look as they did last time

    private var closingTray = false

    private func beginSwipe(_ p: NSPoint) -> Bool {
        guard home != nil, !waiting, !showingRecents else { return false }
        closingTray = trayOpen
        if trayOpen { return true }
        prepareOverview()
        overview.beginSwipe(p, dressed, current: current, behind: wallpaper)
        return true
    }

    private func endSwipe() {
        if closingTray { closeTray() } else { overview.endSwipe(); tint(barColour) }
        closingTray = false
    }

    /// Back closes what is open in the tray first, so it can take a few.
    private func closeTray(_ tries: Int = 4) {
        guard trayOpen, tries > 0 else { return }
        mirror?.send("back")
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { [weak self] in self?.closeTray(tries - 1) }
    }

    private var isNight: Bool { overview.night }
    private var wallpaper: CGImage?, wallpaperDate: Date?

    /// The display's shorter side in dp.
    private var narrow: CGFloat { min(frameSize.width, frameSize.height) / 1.75 }

    private func prepareOverview() {
        overview.narrow = narrow
        guard let folder = options.icons else { return }
        let file = folder.appendingPathComponent("wallpaper.jpg")
        let date = (try? FileManager.default.attributesOfItem(atPath: file.path))?[.modificationDate] as? Date
        if date != wallpaperDate { wallpaperDate = date; wallpaper = picture(file).flatMap(Overview.blurred) }
    }

    private func picture(_ file: URL) -> CGImage? {
        CGImageSourceCreateWithURL(file as CFURL, nil).flatMap { CGImageSourceCreateImageAtIndex($0, 0, nil) }
    }

    // MARK: Pop-ups

    private var popUp: PopUp?

    /// Show a notification over whatever is on screen. A newer one takes the place of an older one.
    private func pop(_ note: Note) {
        guard dark.isHidden else { return }
        popUp?.removeFromSuperview()
        let new = PopUp(note, night: overview.night, unit: min(screen.frame.width, screen.frame.height) / narrow)
        new.act = { [weak self] in self?.report("note \($0)") }
        new.closed = { [weak self, weak new] in
            guard let self, self.popUp === new else { return }
            self.popUp = nil
            if self.onDesk && !self.overview.isOpen { self.desk.type(); return }
            self.window.makeFirstResponder(self.overview.isOpen ? self.overview : self.screen)
        }
        popUps.addSubview(new)
        popUp = new
        new.show(in: popUps.bounds)
    }

    // MARK: Covers

    private func uncover() {
        waiting = false
        waitingFor = nil
        cover.isHidden = true
        cover.isPassed = false
        splash?.removeFromSuperview()
        splash = nil
        tint(barColour)
    }

    /// The phone itself starts, with its own icon.
    private func start() {
        let look = SplashLook(background: [18, 26, 41], icon: NSApp.applicationIconImage.cgImage(forProposedRect: nil, context: nil, hints: nil))
        cover(with: Splash(nil, title: "the phone", look: look, picture: nil, launcherIcon: nil, origin: nil, over: screen, dp: 411), atOnce: true)
    }

    private func plainLook(_ icon: CGImage?) -> SplashLook { SplashLook(background: isNight ? [0, 0, 0] : [255, 255, 255], icon: icon) }

    private func splash(_ instance: String, _ title: String, _ m: Message) {
        let icon = m.icon.flatMap { picture(URL(fileURLWithPath: $0)) }
        let before = tasks.first { $0.instance == instance }?.image.flatMap(ScreenView.dressed)
        let plain = plainLook(icon), look = before != nil ? nil : m.look.flatMap { SplashLook(URL(fileURLWithPath: $0), night: isNight) } ?? plain
        if look?.isUpright == true { desk.uprights.insert(instance) }
        if onDesk { overview.hide(); desk.open(instance, title: title, icon: icon, look: look ?? plain); return }
        // The icon is only in sight on the home screen.
        let atHome = mirror?.instance == home && !waiting && !showingRecents && !trayOpen
        let origin = m.from.flatMap { atHome && $0.count == 3 ? CGRect(x: $0[0], y: $0[1], width: $0[2], height: $0[2]) : nil }
        cover(with: Splash(instance, title: title, look: look, picture: before, launcherIcon: icon, origin: origin, over: screen, dp: narrow > 0 ? narrow : 411))
    }

    private func cover(with new: Splash, atOnce: Bool = false) {
        uncover()
        splash = new
        waiting = true
        waitingFor = new.instance
        new.frame = cover.bounds
        cover.addSubview(new)
        cover.isHidden = false
        new.covers = { [weak self] in self.map { $0.tint($0.barColour) } }
        new.open(atOnce: atOnce)
    }

    /// The app that the splash is for has drawn.
    private func leaveSplash(_ image: CGImage) {
        guard let splash, waitingFor == mirror?.instance || splash.isLeaving else { return }
        if splash.isLeaving { splash.update(image); return }
        splash.leave(for: image, ink: screen.status.tint, started: { [weak self] in
            guard let self else { return }
            self.waiting = false        // the app can be used from here on
            self.waitingFor = nil
            self.cover.isPassed = true
            self.refreshMenus()
        }, done: { [weak self, weak splash] in if let self, self.splash === splash { self.uncover() } })
    }

    // MARK: The desktop

    private func prepareDesk() {
        desk.isHidden = true
        desk.report = { [weak self] in self?.report($0) }
        desk.heard = { [weak self] in self?.volumeChanged($0, $1, of: $2, show: $3) }
        desk.changed = { [weak self] in
            guard let self, self.onDesk else { return }
            self.window.title = self.desk.focused?.title ?? "Home"
            if let i = self.tasks.firstIndex(where: { $0.instance == self.desk.focused?.instance }) { self.tasks.insert(self.tasks.remove(at: i), at: 0) }
            self.refreshMenus()
        }
        desk.pictured = { [weak self] instance, image in
            if let self, let i = self.tasks.firstIndex(where: { $0.instance == instance }) { self.tasks[i].image = image }
        }
        desk.wire = { [weak self] it in
            let view = it.content
            view.send = { [weak it] in it?.mirror?.send($0) }
            view.touch = { [weak it] in it?.mirror?.touch($0) }
            view.goBack = { [weak it] in it?.mirror?.send("back") }
            view.showBars = { [weak it] in it?.mirror?.show(bars: $0) }
            view.touched = { [weak self, weak it] in if let it { self?.desk.focus(it) } }
            view.install = { [weak self] in self?.install($0) }
            view.takeSelection = self?.screen.takeSelection ?? { $0() }
        }
    }

    /// What Back, the volume keys and the clipboard are for.
    private var inUse: Mirror? { onDesk && desk.panel == nil ? desk.focused?.mirror ?? mirror : mirror }

    /// A click beside the windows. On the taskbar it is no reason to leave the window in use.
    private func touchedDesk() {
        guard onDesk, desk.panel == nil else { return }
        let inBar = screen.convert(screen.pressedAt, from: nil).y >= Desk.work.maxY * desk.scale
        if inBar { DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { [weak self] in if self?.desk.panel == nil { self?.desk.type() } } }
        else { desk.focus(nil) }
    }

    private func showDesk(_ image: CGImage) {
        frameSize = CGSize(width: image.width, height: image.height)
        desk.home(image)
        if let phone, let device, device.fits(frameSize), phone.turned != device.lying { fit(turned: device.lying) }
        placePip()
    }

    /// Bring an app's window to the front. It gets one if it has none, as when it was opened in another size.
    private func showWindow(_ instance: String) {
        overview.hide()
        guard let task = tasks.first(where: { $0.instance == instance }) else { return }
        if small?.pip.instance == instance { dropPip() }
        desk.open(instance, title: task.title, icon: task.icon, look: plainLook(task.icon))
        desk.connect(instance, title: task.title)
    }

    /// The apps go on in another size. Returns the one that is in use.
    private func leaveDesk(for new: Device) -> String? {
        if onDesk {
            let top = desk.focused?.instance
            uncover()
            desk.clear()
            return top
        }
        let top = trayOverApp ? underTray : mirror?.instance
        return Desk.isIt(new.name) && top != home ? top : nil
    }

    /// The size has changed, perhaps to that of the desktop or from it.
    private func changeDesk(_ top: String? = nil) {
        let was = !desk.isHidden
        desk.isHidden = !onDesk
        screen.isDesk = onDesk
        navigationBar?.isHidden = onDesk || !dark.isHidden
        if onDesk {
            uncover()
            overview.hide()
            if let home, mirror?.instance != home { front(home, keepOrder: true) }
            homeImage = nil
            for task in tasks.reversed() where task.instance != top { // the others wait on the taskbar
                desk.open(task.instance, title: task.title, icon: task.icon, look: plainLook(task.icon), away: true)
                desk.connect(task.instance, title: task.title)
            }
            if let top { showWindow(top) } else { desk.focus(nil) }
        } else if was, let home {
            homeImage = nil
            screen.hasGestures = navigationBar?.showsButtons != true
            if let top { front(top) } else { report("front \(home)"); window.title = "Home" }
        }
    }

    private func report(_ line: String) {
        print(line)
        fflush(stdout)
    }
}

/// The text of the Help window.
func helpText() -> NSAttributedString {
    let text = NSMutableAttributedString()
    func add(_ string: String, _ style: NSFont.TextStyle, space: CGFloat) {
        let paragraph = NSMutableParagraphStyle()
        paragraph.paragraphSpacing = space
        text.append(NSAttributedString(string: string + "\n", attributes: [
            .font: NSFont.preferredFont(forTextStyle: style), .foregroundColor: NSColor.labelColor, .paragraphStyle: paragraph]))
    }
    for (title, lines) in [
        ("Open and Install Apps", ["Click an app on the home screen to open it.",
            "To install an app, drop its APK on the phone, or choose File > Install App. If an app comes as several APKs, take them all together.",
            "Android Studio and Terminal can install apps too. The phone appears there as a device named capdroid.",
            "To uninstall an app, press and hold its icon. This also deletes its data."]),
        ("Move Around", ["Drag with the mouse as you would with a finger, or move two fingers on the trackpad.",
            "Go home: swipe up from the bottom edge of the phone’s screen.",
            "See recent apps: swipe up from the bottom edge and hold. Swipe an app up to close it.",
            "Change apps: swipe left or right along the bottom edge.",
            "Go back: swipe in from the left or right edge, right-click, or press Esc. On the desktop, right-click opens a menu instead.",
            "See notifications: swipe down from the top edge.",
            "To use buttons instead, choose View > Show Navigation Buttons. The Device menu has all of these too."]),
        ("Change the Screen Size", ["Choose Device > Screen Size to switch between the phone, the tablets and the desktop.",
            "Some apps start their current screen again when the size changes.",
            "Resizing the window only makes the picture larger or smaller."]),
        ("Use the Desktop", ["Choose Device > Screen Size > Desktop. Apps open in windows, and several can be in sight at the same time.",
            "Drag a window by its top to move it. Drag an edge or corner to change its size.",
            "Drag a window to the left or right side for half the screen, or to the top for all of it. A double-click on its top does that too.",
            "Click an app on the taskbar to show it or put it away. The button with the dots shows all apps. You can also just type an app’s name on the empty desktop.",
            "Click the clock for notifications and quick settings.",
            "Right-click an app’s icon to pin it to the taskbar, close it or uninstall it."]),
        ("Take a Screenshot", ["Choose Device > Take Screenshot, or click the camera beside the phone. The picture is saved where your Mac saves its own screenshots, usually the desktop.",
            "To find the file, click the small picture that appears for a moment."]),
        ("Record the Screen", ["Choose Device > Record Screen, or click the round button beside the phone. Click it again to stop. The video is saved where your screenshots go. It has no sound.",
            "The title bar shows how long you have been recording."]),
        ("Hide the Frame", ["To see only the screen, choose View > Hide Skin."]),
        ("Close the Phone", ["Closing the window also closes the apps that are open in it."]),
    ] {
        add(title, .headline, space: 4)
        for (i, line) in lines.enumerated() { add(line, .body, space: i == lines.count - 1 ? 16 : 6) }
    }
    return text
}

if CommandLine.arguments.contains("--camera") { CameraProcess.run() } // see camera.swift
let options = Options(CommandLine.arguments)
if CommandLine.arguments.contains("--holes") { Edges.printHoles(options.sizes) }
let app = NSApplication.shared
let emulator = Emulator()
app.delegate = emulator
app.setActivationPolicy(.regular)
app.run()
