// The desktop: apps in windows of their own that overlap, move and change their size, as Android has them on large screens.
// Below them is the home screen with the wallpaper, and over them its taskbar and what opens from there. All of these are
// parts of the one picture that the home screen draws (launcher/src/dev/apkbox/home/Taskbar.java).
import AppKit

/// Sizes in display pixels, at 280 dpi.
enum Desk {
    static let name = "Desktop", display = CGSize(width: 2240, height: 1400)
    static let taskbar: CGFloat = 98                                // 56 dp, as in Taskbar.java
    static let first = CGSize(width: 1400, height: 950)             // of an app that has just opened. capdroid starts apps in it too.
    static let upright = CGSize(width: 700, height: 1230)           // of one that only stands upright
    static let least = CGSize(width: 560, height: 420)
    static var work: CGRect { CGRect(x: 0, y: 0, width: display.width, height: display.height - taskbar) }

    static func isIt(_ folder: String) -> Bool { folder == name }
}

/// What the home screen shows over the windows: where, how round, and whether the rest gets darker.
struct Panel: Decodable, Equatable {
    var x, y, width, height, corner: CGFloat; var dim: Bool?
    var rect: CGRect { CGRect(x: x, y: y, width: width, height: height) }
}

/// A colour with the app's icon, while there is nothing better to show of it: it starts, or it is getting another size.
private final class Veil: NSView {
    private let icon = CALayer()
    private var side: CGFloat = 0
    init(_ look: SplashLook, unit: CGFloat) {
        super.init(frame: .zero)
        wantsLayer = true
        layer?.backgroundColor = ScreenView.Bars.colour(look.background)
        icon.contents = look.frames.last
        icon.contentsGravity = .resizeAspect
        icon.minificationFilter = .trilinear
        side = look.size
        layer?.addSublayer(icon)
    }
    required init?(coder: NSCoder) { fatalError() }
    var unit: CGFloat = 1 { didSet { needsLayout = true } }
    override var isFlipped: Bool { true }
    override func layout() {
        super.layout()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        let side = min(side * unit * 0.8, bounds.width * 0.6, bounds.height * 0.6)
        icon.frame = CGRect(x: (bounds.width - side) / 2, y: (bounds.height - side) / 2, width: side, height: side)
        CATransaction.commit()
    }
}

/// A button in the bar above an app.
private final class CaptionButton: NSButton {
    private var isUnder = false { didSet { needsDisplay = true } }
    override func updateTrackingAreas() {
        super.updateTrackingAreas()
        trackingAreas.forEach(removeTrackingArea)
        addTrackingArea(NSTrackingArea(rect: .zero, options: [.mouseEnteredAndExited, .activeInKeyWindow, .inVisibleRect], owner: self))
    }
    override func mouseEntered(with event: NSEvent) { isUnder = true }
    override func mouseExited(with event: NSEvent) { isUnder = false }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }
    override func draw(_ dirtyRect: NSRect) {
        if isUnder || isHighlighted {
            (contentTintColor ?? .white).withAlphaComponent(isHighlighted ? 0.24 : 0.12).setFill()
            NSBezierPath(ovalIn: bounds.insetBy(dx: 1, dy: 1)).fill()
        }
        super.draw(dirtyRect)
    }
}

/// One app's window.
final class AppWindow: NSView {
    enum Shape: Equatable { case free, whole, left, right }
    let instance: String
    let content = ScreenView()
    fileprivate(set) var mirror: Mirror?
    fileprivate(set) var isAway = false                 // minimized
    fileprivate(set) var shape = Shape.free
    fileprivate var place = CGRect.zero                 // in display pixels, as it is now
    fileprivate var before = CGRect.zero                // of a window that fills the screen or a half: where it goes back to
    var title: String { didSet { name.stringValue = title; setAccessibilityLabel(title) } }
    private let look: SplashLook

    private let clip = NSView(), caption = NSView()
    private let name = NSTextField(labelWithString: ""), icon = NSImageView()
    private var veil: Veil?
    private var isReady = false
    private var waits: CGSize?                          // the size of the picture that lifts the veil
    private var buttons: [CaptionButton] = []
    fileprivate unowned let desk: DesktopView

    fileprivate init(_ instance: String, title: String, icon image: CGImage?, look: SplashLook, desk: DesktopView) {
        (self.instance, self.title, self.look, self.desk) = (instance, title, look, desk)
        super.init(frame: .zero)
        wantsLayer = true
        clip.wantsLayer = true
        clip.layer?.masksToBounds = true
        clip.layer?.cornerCurve = .continuous
        content.isWindow = true
        content.appearance = NSAppearance(named: .darkAqua)
        name.stringValue = title
        name.lineBreakMode = .byTruncatingTail
        icon.image = image.map { NSImage(cgImage: $0, size: .zero) }
        icon.imageScaling = .scaleProportionallyUpOrDown
        for view in [clip, caption] { addSubview(view) }
        clip.addSubview(content)
        for view in [icon, name] { caption.addSubview(view) }
        buttons = [button("chevron.backward", "Back", #selector(goBack)), button("minus", "Minimize", #selector(minimize)),
                   button("square", "Maximize", #selector(maximize)), button("xmark", "Close", #selector(close))]
        setAccessibilityElement(true)
        setAccessibilityRole(.group)
        setAccessibilityLabel(title)
        cover()
        tint()
    }
    required init?(coder: NSCoder) { fatalError() }

    private func button(_ symbol: String, _ help: String, _ action: Selector) -> CaptionButton {
        let b = CaptionButton(image: NSImage(systemSymbolName: symbol, accessibilityDescription: help)!, target: self, action: action)
        b.isBordered = false
        b.toolTip = help
        b.refusesFirstResponder = true
        b.imageScaling = .scaleProportionallyDown
        caption.addSubview(b)
        return b
    }

    @objc private func goBack() { desk.focus(self); mirror?.send("back") }
    @objc private func minimize() { desk.minimize(instance) }
    @objc private func maximize() { desk.focus(self); desk.shape(self, shape == .whole ? .free : .whole) }
    @objc private func close() { desk.close(instance) }

    override var isFlipped: Bool { true }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }

    /// The bar's icons go by the app's colour behind them. A window that is not in use has them paler.
    fileprivate func tint() {
        let ink = veil == nil ? content.status.tint : ScreenView.Bars.ink(look.background), used = desk.focused === self
        name.textColor = ink
        for b in buttons where b.contentTintColor != ink { b.contentTintColor = ink }
        caption.alphaValue = used ? 1 : 0.55
        layer?.shadowOpacity = used ? 0.45 : 0.28
    }

    // MARK: Pictures

    /// The app has drawn, so it can be shown from now on.
    fileprivate func connect() {
        isReady = true
        guard mirror == nil, !isAway else { return }
        waits = place.size
        giveUp()
        let new = Mirror(instance, display: place.size) { [weak self] in self?.got($0) }
        new.kept = { [weak self] in self?.content.kept = $0 }
        new.heard = { [weak self] stream, now, most, show in
            if let self, self.desk.focused === self { self.desk.heard(stream, now, most, show) }
        }
        mirror = new
    }

    fileprivate func disconnect() { mirror?.stop(); mirror = nil }

    private func got(_ image: CGImage) {
        guard mirror != nil else { return }
        content.image = image
        desk.pictured(instance, image)
        let size = CGSize(width: image.width, height: image.height)
        if size.width < size.height && place.width > place.height && size == CGSize(width: place.height, height: place.width) {
            desk.stand(self)    // it only stands upright, and has turned the screen
            return
        }
        if waits == size { uncover() }
        tint()
    }

    var isCovered: Bool { veil != nil }

    private func cover() {
        guard veil == nil else { return }
        let new = Veil(look, unit: 1)
        veil = new
        clip.addSubview(new)
        needsLayout = true
    }

    private func uncover() {
        waits = nil
        guard let old = veil else { return }
        veil = nil
        NSAnimationContext.runAnimationGroup({ $0.duration = desk.isCalm ? 0 : 0.18; old.animator().alphaValue = 0 }, completionHandler: { old.removeFromSuperview() })
    }

    /// The window is about to get another size. The app follows once, at the end.
    fileprivate func beginResize() {
        if veil == nil { cover(); veil?.alphaValue = 0; NSAnimationContext.runAnimationGroup { $0.duration = 0.1; veil?.animator().alphaValue = 1 } }
        waits = CGSize(width: -1, height: -1)
    }

    fileprivate func endResize() {
        guard let mirror else { return }
        waits = place.size
        if let image = content.image, image.width == Int(place.width), image.height == Int(place.height) { uncover(); return }
        mirror.resize(place.size, upright: true)
        giveUp()
    }

    /// An app may keep a size of its own.
    private func giveUp() {
        let size = place.size
        DispatchQueue.main.asyncAfter(deadline: .now() + 2) { [weak self] in
            if let self, self.waits == size, self.content.image != nil { self.uncover(); self.tint() }
        }
    }

    /// It was minimized. Meanwhile the app may have got another size.
    fileprivate func connectAgain() {
        if mirror != nil { endResize() } else if isReady { connect() }
    }

    // MARK: Layout

    override func layout() {
        super.layout()
        let scale = desk.scale, dp = scale * 1.75, high = CGFloat(options.top) * scale, flat = shape != .free
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        clip.frame = bounds
        clip.layer?.cornerRadius = flat ? 0 : 12 * dp
        clip.layer?.borderWidth = flat ? 0 : 0.5
        clip.layer?.borderColor = NSColor.gray.withAlphaComponent(0.5).cgColor
        layer?.shadowPath = CGPath(roundedRect: bounds, cornerWidth: flat ? 0 : 12 * dp, cornerHeight: flat ? 0 : 12 * dp, transform: nil)
        layer?.shadowRadius = 14 * dp
        layer?.shadowOffset = CGSize(width: 0, height: 5 * dp)
        CATransaction.commit()
        content.frame = clip.bounds
        veil?.unit = dp
        veil?.frame = clip.bounds
        caption.frame = CGRect(x: 0, y: 0, width: bounds.width, height: high)
        let side = min(high, 32 * dp), y = (high - side) / 2, gap = 2 * dp
        for (i, b) in buttons.enumerated() {
            b.frame = CGRect(x: i == 0 ? gap * 3 : bounds.width - CGFloat(4 - i) * (side + gap) - gap * 2, y: y, width: side, height: side)
            b.symbolConfiguration = .init(pointSize: 11 * dp, weight: .medium)
        }
        buttons[2].image = NSImage(systemSymbolName: shape == .whole ? "square.on.square" : "square", accessibilityDescription: shape == .whole ? "Restore" : "Maximize")
        buttons[2].toolTip = shape == .whole ? "Restore" : "Maximize"
        let small = 18 * dp, left = gap * 3 + side + 4 * dp
        icon.frame = CGRect(x: left, y: (high - small) / 2, width: small, height: small)
        name.font = .systemFont(ofSize: 12.5 * dp, weight: .medium)
        let line = name.intrinsicContentSize.height
        name.frame = CGRect(x: left + small + 6 * dp, y: (high - line) / 2, width: max(0, buttons[1].frame.minX - left - small - 10 * dp), height: line)
    }

    /// Captions take the mouse for moving, except on their buttons.
    fileprivate func target(_ p: NSPoint) -> NSView {
        guard p.y < caption.frame.maxY else { return content }
        return buttons.first { $0.frame.contains(p) } ?? self
    }

    override func mouseDown(with event: NSEvent) { desk.grab(self, event) }
    override func mouseDragged(with event: NSEvent) { desk.drag(event) }
    override func mouseUp(with event: NSEvent) { desk.drop(event) }
}

private final class Flipped: NSView { override var isFlipped: Bool { true } }

/// Everything that is over the wallpaper. Clicks beside the windows go to the home screen below this view.
final class DesktopView: NSView {
    fileprivate(set) var windows: [AppWindow] = []      // from the back to the front, also those that are minimized
    private(set) weak var focused: AppWindow?
    private(set) var panel: Panel?
    var report: (String) -> Void = { _ in }
    var changed: () -> Void = {}                        // another window is in use, or none
    var pictured: (String, CGImage) -> Void = { _, _ in }
    var heard: (Int, Int, Int, Bool) -> Void = { _, _, _, _ in }
    var wire: (AppWindow) -> Void = { _ in }
    unowned let screen: ScreenView                      // with the home screen

    private let bar = CALayer(), dim = CALayer(), over = CALayer(), overShadow = CALayer()   // the home screen's parts over the windows
    private let front = Flipped(), hint = NSView()
    private var newest: CGImage?                        // the home screen as it is. Below the windows it may be an older one.
    private var opened = 0

    init(over screen: ScreenView) {
        self.screen = screen
        super.init(frame: .zero)
        wantsLayer = true
        layer?.masksToBounds = true
        hint.wantsLayer = true
        hint.alphaValue = 0
        hint.layer?.cornerCurve = .continuous
        front.wantsLayer = true
        for layer in [bar, dim, overShadow, over] {
            layer.minificationFilter = .trilinear
            layer.actions = ["contents": NSNull(), "bounds": NSNull(), "position": NSNull(), "hidden": NSNull()]
            front.layer?.addSublayer(layer)
        }
        dim.backgroundColor = CGColor(gray: 0, alpha: 0.4)
        over.masksToBounds = true
        over.cornerCurve = .continuous
        for layer in [dim, over, overShadow] { layer.opacity = 0 }
        addSubview(hint)
        addSubview(front)
        addTrackingArea(NSTrackingArea(rect: .zero, options: [.mouseMoved, .mouseEnteredAndExited, .activeInKeyWindow, .inVisibleRect], owner: self))
        setAccessibilityElement(false)
    }
    required init?(coder: NSCoder) { fatalError() }

    override var isFlipped: Bool { true }
    var isCalm: Bool { NSWorkspace.shared.accessibilityDisplayShouldReduceMotion }
    /// Points for one display pixel.
    var scale: CGFloat { bounds.width / Desk.display.width }

    private func points(_ r: CGRect) -> CGRect { CGRect(x: r.minX * scale, y: r.minY * scale, width: r.width * scale, height: r.height * scale) }
    private func pixels(_ p: NSPoint) -> CGPoint { CGPoint(x: p.x / scale, y: p.y / scale) }

    override func layout() {
        super.layout()
        front.frame = bounds
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        bar.frame = points(CGRect(x: 0, y: Desk.work.maxY, width: Desk.display.width, height: Desk.taskbar))
        dim.frame = bounds
        placePanel()
        CATransaction.commit()
        for window in windows { window.frame = points(window.place); window.needsLayout = true }
    }

    private func placePanel() {
        guard let panel else { return }
        let r = panel.rect
        over.frame = points(r)
        over.cornerRadius = panel.corner * scale
        over.contents = newest?.cropping(to: r)
        overShadow.frame = over.frame
        overShadow.shadowPath = CGPath(roundedRect: over.bounds, cornerWidth: over.cornerRadius, cornerHeight: over.cornerRadius, transform: nil)
        overShadow.shadowOpacity = 0.35
        overShadow.shadowRadius = 24 * scale
        overShadow.shadowOffset = CGSize(width: 0, height: 8 * scale)
    }

    // MARK: The home screen

    /// The home screen has drawn. Returns what goes below the windows: not the panel, which comes in over them by itself.
    func home(_ image: CGImage) {
        newest = image
        guard CGFloat(image.width) == Desk.display.width else { screen.image = image; return }
        bar.contents = image.cropping(to: CGRect(x: 0, y: Desk.work.maxY, width: Desk.display.width, height: Desk.taskbar))
        if let panel { over.contents = image.cropping(to: panel.rect) }
        if panel == nil && !leaving || screen.image == nil { screen.image = image }
    }

    private var leaving = false     // the panel fades away

    func show(_ new: Panel?) {
        guard new != panel else { return }
        let had = panel != nil
        opened += 1
        let turn = opened
        if let new {
            panel = new
            leaving = false
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            placePanel()
            CATransaction.commit()
            if !had { fade(to: 1, rise: 16 * scale * 1.75) }
            dim.opacity = new.dim == true ? 1 : 0
            window?.makeFirstResponder(screen)
        } else {
            panel = nil
            leaving = true
            fade(to: 0, rise: 8 * scale * 1.75)
            dim.opacity = 0
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) { [weak self] in
                guard let self, self.opened == turn else { return }
                self.leaving = false
                if let newest = self.newest { self.home(newest) }
            }
            type()
        }
        changed()
    }

    private func fade(to end: Float, rise: CGFloat) {
        for layer in [over, overShadow] {
            let fade = CABasicAnimation(keyPath: "opacity"), move = CABasicAnimation(keyPath: "transform.translation.y")
            fade.fromValue = layer.presentation()?.opacity ?? layer.opacity
            layer.opacity = end
            // The view is flipped, so a positive distance is further down.
            (move.fromValue, move.toValue) = end == 1 ? (rise, 0) : (0, rise)
            for one in [fade, move] {
                one.duration = isCalm ? 0.01 : end == 1 ? 0.22 : 0.14
                one.timingFunction = CAMediaTimingFunction(controlPoints: 0.05, 0.7, 0.1, 1)
                layer.add(one, forKey: one.keyPath)
            }
        }
    }

    /// Typing goes to the window in use, or to the home screen.
    func type() { if !isHidden { window?.makeFirstResponder(panel == nil ? focused?.content ?? screen : screen) } }

    // MARK: Windows

    func find(_ instance: String) -> AppWindow? { windows.first { $0.instance == instance } }
    var shown: [AppWindow] { windows.filter { !$0.isAway } }

    /// A window with the app's icon in it, where the app will appear.
    @discardableResult
    func open(_ instance: String, title: String, icon: CGImage?, look: SplashLook, away: Bool = false) -> AppWindow {
        if let old = find(instance) { if !away { focus(old) }; return old }
        let new = AppWindow(instance, title: title, icon: icon, look: look, desk: self), room = Desk.work, step: CGFloat = 60
        // Each one a bit further than the last, so that all captions can be seen.
        let taken = windows.map(\.place.origin), size = Desk.first
        var at = CGPoint(x: ((room.width - size.width) / 2 - 2 * step).rounded(), y: ((room.height - size.height) / 2 - 2 * step).rounded())
        for _ in 0..<5 where taken.contains(at) { at.x += step; at.y += step }
        new.place = CGRect(origin: at, size: size)
        if uprights.contains(instance) { new.place = standing(new.place) }
        new.isAway = away
        new.isHidden = away
        windows.append(new)
        addSubview(new, positioned: .below, relativeTo: front)
        wire(new)
        new.frame = points(new.place)
        if !away {
            appear(new)
            focus(new)
        }
        return new
    }

    /// Apps that only stand upright, which is known when they start.
    var uprights: Set<String> = []

    private func appear(_ it: AppWindow) {
        guard !isCalm, let layer = it.layer else { return }
        let fade = CABasicAnimation(keyPath: "opacity"), grow = CABasicAnimation(keyPath: "transform")
        fade.fromValue = 0
        grow.fromValue = shrunk(it, to: 0.92)
        for one in [fade, grow] {
            one.duration = 0.2
            one.timingFunction = CAMediaTimingFunction(controlPoints: 0.05, 0.7, 0.1, 1)
            layer.add(one, forKey: one.keyPath)
        }
    }

    /// Smaller around its middle, and lower by this much.
    private func shrunk(_ it: AppWindow, to part: CGFloat, down: CGFloat = 0) -> CATransform3D {
        let size = it.bounds.size, anchor = it.layer?.anchorPoint ?? .zero
        let x = size.width * (0.5 - anchor.x), y = size.height * (0.5 - anchor.y)
        return CATransform3DTranslate(CATransform3DScale(CATransform3DMakeTranslation(x, y + down, 0), part, part, 1), -x, -y, 0)
    }

    /// The app in this window has drawn.
    func connect(_ instance: String, title: String) {
        guard let it = find(instance) else { return }
        it.title = title
        it.connect()
    }

    /// Show this one before the others, and type into it.
    func focus(_ it: AppWindow?) {
        if let it {
            if it.isAway { it.isAway = false; it.isHidden = false; it.connectAgain(); appear(it) }
            if windows.last !== it {
                windows.removeAll { $0 === it }
                windows.append(it)
                addSubview(it, positioned: .below, relativeTo: front)
            }
        }
        let was = focused
        focused = it
        type()
        guard was !== it else { settle(); return }
        was?.tint()
        it?.tint()
        settle()
        changed()
    }

    private var told = "", toldFront = ""

    /// Tell capdroid which apps can be seen, and which one is in use.
    private func settle() {
        let shown = shown
        let seen = shown.enumerated().filter { i, one in !shown[(i + 1)...].contains { $0.place.contains(one.place) } }.map(\.element.instance)
        let line = (["visible"] + seen).joined(separator: " "), front = focused?.instance ?? ""
        if front != toldFront { toldFront = front; report(front.isEmpty ? "desk" : "front \(front)") }
        if line != told { told = line; report(line) }
    }

    func minimize(_ instance: String) {
        guard let it = find(instance), !it.isAway else { return }
        it.isAway = true
        if isCalm { it.isHidden = true } else {
            let layer = it.layer!, fade = CABasicAnimation(keyPath: "opacity"), move = CABasicAnimation(keyPath: "transform")
            fade.toValue = 0
            move.toValue = shrunk(it, to: 0.6, down: (bounds.height - it.frame.midY) * 0.7)
            CATransaction.begin()
            CATransaction.setCompletionBlock { [weak it] in if let it, it.isAway { it.isHidden = true }; layer.removeAllAnimations() }
            for one in [fade, move] {
                one.duration = 0.2
                one.timingFunction = CAMediaTimingFunction(controlPoints: 0.3, 0, 0.8, 0.15)
                one.fillMode = .forwards
                one.isRemovedOnCompletion = false
                layer.add(one, forKey: one.keyPath)
            }
            CATransaction.commit()
        }
        if focused === it { focus(shown.last) } else { settle() }
    }

    /// Its button on the taskbar was clicked.
    func toggle(_ instance: String) {
        guard let it = find(instance) else { return }
        if focused === it && !it.isAway { minimize(instance) } else { focus(it) }
    }

    /// Only the wallpaper, or all the windows again.
    func toggleAll() {
        let now = shown
        if now.isEmpty {
            for one in cleared.compactMap(find) { one.isAway = false; one.isHidden = false; one.connectAgain(); appear(one) }
            cleared = []
            focus(shown.last)
        } else {
            cleared = now.map(\.instance)
            focused = nil
            now.forEach { minimize($0.instance) }
            type()
            settle()
            changed()
        }
    }
    private var cleared: [String] = []

    func close(_ instance: String) { report("close \(instance)") }

    /// The app has ended.
    func remove(_ instance: String) {
        guard let it = find(instance) else { return }
        it.disconnect()
        windows.removeAll { $0 === it }
        if isCalm || it.isAway || isHidden { it.removeFromSuperview() } else {
            NSAnimationContext.runAnimationGroup({ $0.duration = 0.15; it.animator().alphaValue = 0 }, completionHandler: { it.removeFromSuperview() })
        }
        if focused === it || focused == nil { focused = nil; focus(shown.last) } else { settle() }
    }

    /// The desktop ends.
    func clear() {
        windows.forEach { $0.disconnect(); $0.removeFromSuperview() }
        windows = []
        focused = nil
        panel = nil
        leaving = false
        (told, toldFront, cleared, newest) = ("", "", [], nil)
        for layer in [over, overShadow, dim] { layer.removeAllAnimations(); layer.opacity = 0 }
        for layer in [over, bar] { layer.contents = nil }
    }

    // MARK: Shapes

    private func area(_ shape: AppWindow.Shape, of it: AppWindow) -> CGRect {
        let all = Desk.work, half = (all.width / 2).rounded()
        switch shape {
        case .free: return it.before
        case .whole: return all
        case .left: return CGRect(x: 0, y: 0, width: half, height: all.height)
        case .right: return CGRect(x: half, y: 0, width: all.width - half, height: all.height)
        }
    }

    func shape(_ it: AppWindow, _ shape: AppWindow.Shape) {
        guard shape != it.shape else { return }
        if it.shape == .free { it.before = it.place }
        let to = area(shape, of: it)
        it.shape = shape
        move(it, to: to)
    }

    private func move(_ it: AppWindow, to place: CGRect) {
        let resizes = it.place.size != place.size
        it.place = place
        if resizes { it.beginResize() }
        if isCalm {
            it.frame = points(place)
            if resizes { it.endResize() }
        } else {
            NSAnimationContext.runAnimationGroup({
                $0.duration = 0.24
                $0.timingFunction = CAMediaTimingFunction(controlPoints: 0.05, 0.7, 0.1, 1)
                it.animator().frame = points(place)
            })
            if resizes { it.endResize() }   // it can be ready by the time the window is
        }
        it.needsLayout = true
        settle()
    }

    /// An app that only stands upright gets a window like a phone.
    fileprivate func stand(_ it: AppWindow) {
        it.shape = .free
        move(it, to: standing(it.place))
    }

    private func standing(_ place: CGRect) -> CGRect {
        let size = Desk.upright, room = Desk.work
        let x = max(0, min(room.width - size.width, place.midX - size.width / 2)).rounded()
        return CGRect(origin: CGPoint(x: x, y: ((room.height - size.height) / 2).rounded()), size: size)
    }

    // MARK: Mouse

    private struct Grab {
        let it: AppWindow, from: CGPoint, place: CGRect
        var edges: (left: Bool, right: Bool, top: Bool, bottom: Bool)
        var moved = false
        var isResize: Bool { edges.left || edges.right || edges.top || edges.bottom }
    }
    private var grab: Grab?
    private var goal = AppWindow.Shape.free             // what letting go here makes of the window

    private func edges(_ it: AppWindow, _ p: NSPoint) -> (left: Bool, right: Bool, top: Bool, bottom: Bool)? {
        guard it.shape == .free else { return nil }
        let r = it.frame, out: CGFloat = 5, inside: CGFloat = 3, corner: CGFloat = 14
        guard r.insetBy(dx: -out, dy: -out).contains(p), !r.insetBy(dx: inside, dy: inside).contains(p) else { return nil }
        let nearX = p.y < r.minY + inside || p.y >= r.maxY - inside ? corner : inside, nearY = p.x < r.minX + inside || p.x >= r.maxX - inside ? corner : inside
        return (p.x < r.minX + nearX, p.x >= r.maxX - nearX, p.y < r.minY + nearY, p.y >= r.maxY - nearY)
    }

    /// The window here, and its edges if the pointer is at one. Nil where the home screen is.
    private func under(_ p: NSPoint) -> (it: AppWindow, edges: (left: Bool, right: Bool, top: Bool, bottom: Bool)?)? {
        if panel != nil || !bounds.contains(p) || p.y >= Desk.work.maxY * scale { return nil }
        for it in windows.reversed() where !it.isAway {
            if let edges = edges(it, p) { return (it, edges) }
            if it.frame.contains(p) { return (it, nil) }
        }
        return nil
    }

    override func hitTest(_ point: NSPoint) -> NSView? {
        guard !isHidden else { return nil }
        let p = convert(point, from: superview)
        guard let (it, edges) = under(p) else { return nil }
        return edges != nil ? it : it.target(convert(p, to: it))
    }

    fileprivate func grab(_ it: AppWindow, _ event: NSEvent) {
        let p = convert(event.locationInWindow, from: nil), edges = edges(it, p) ?? (false, false, false, false)
        focus(it)
        grab = Grab(it: it, from: pixels(p), place: it.place, edges: edges)
        if event.clickCount == 2 && !grab!.isResize { grab = nil; shape(it, it.shape == .whole ? .free : .whole) }
    }

    fileprivate func drag(_ event: NSEvent) {
        guard var now = grab else { return }
        let p = pixels(convert(event.locationInWindow, from: nil)), it = now.it
        var dx = p.x - now.from.x, dy = p.y - now.from.y
        if !now.moved {
            guard hypot(dx, dy) * scale > 3 else { return }
            now.moved = true
            if now.isResize { it.beginResize() } else if it.shape != .free {
                // Off the edge it is as large as before, still under the pointer.
                let part = (now.from.x - it.place.minX) / it.place.width, size = it.before.size
                it.shape = .free
                it.beginResize()
                now = Grab(it: it, from: now.from, place: CGRect(x: (now.from.x - part * size.width).rounded(), y: it.place.minY, width: size.width, height: size.height),
                           edges: now.edges, moved: true)
                it.place = now.place
                it.needsLayout = true
            }
            grab = now
        }
        dx = dx.rounded()
        dy = dy.rounded()
        var r = now.place
        if now.isResize {
            let least = Desk.least, room = Desk.work
            if now.edges.left { let x = max(0, min(r.maxX - least.width, r.minX + dx)); r = CGRect(x: x, y: r.minY, width: r.maxX - x, height: r.height) }
            if now.edges.right { r.size.width = max(least.width, min(room.maxX, r.maxX + dx) - r.minX) }
            if now.edges.top { let y = max(0, min(r.maxY - least.height, r.minY + dy)); r = CGRect(x: r.minX, y: y, width: r.width, height: r.maxY - y) }
            if now.edges.bottom { r.size.height = max(least.height, min(room.maxY, r.maxY + dy) - r.minY) }
        } else {
            // The caption stays in reach.
            r.origin = CGPoint(x: max(200 - r.width, min(Desk.work.maxX - 200, r.minX + dx)), y: max(0, min(Desk.work.maxY - 70, r.minY + dy)))
            let near: CGFloat = 24
            suggest(p.y <= near / 2 ? .whole : p.x <= near ? .left : p.x >= Desk.work.maxX - near ? .right : .free, for: it)
        }
        it.place = r
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        it.frame = points(r)
        CATransaction.commit()
    }

    fileprivate func drop(_ event: NSEvent) {
        guard let last = grab else { return }
        grab = nil
        let it = last.it, goal = goal
        suggest(.free, for: it)
        guard last.moved else { return }
        if last.isResize { it.endResize(); settle(); return }
        if goal != .free {
            it.before = last.place.size == it.place.size ? last.place : it.place
            it.shape = goal
            move(it, to: area(goal, of: it))
            return
        }
        it.endResize()
        settle()
    }

    /// Shows where the window goes if the user lets go of it now.
    private func suggest(_ shape: AppWindow.Shape, for it: AppWindow) {
        guard shape != goal else { return }
        goal = shape
        if shape != .free {
            hint.layer?.backgroundColor = NSColor.controlAccentColor.withAlphaComponent(0.28).cgColor
            hint.layer?.borderColor = NSColor.controlAccentColor.withAlphaComponent(0.8).cgColor
            hint.layer?.borderWidth = 1.5
            hint.layer?.cornerRadius = 16 * scale * 1.75
            addSubview(hint, positioned: .below, relativeTo: it)
            if hint.alphaValue == 0 { hint.frame = it.frame }
        }
        NSAnimationContext.runAnimationGroup {
            $0.duration = isCalm ? 0 : 0.18
            hint.animator().alphaValue = shape == .free ? 0 : 1
            if shape != .free { hint.animator().frame = points(area(shape, of: it)).insetBy(dx: 6, dy: 6) }
        }
    }

    // The pointer without a button

    private weak var hovered: ScreenView?

    override func mouseMoved(with event: NSEvent) {
        let p = convert(event.locationInWindow, from: nil), found = under(p)
        switch found?.edges {
        case nil: NSCursor.arrow.set()
        case (true, _, true, _)?, (_, true, _, true)?: Self.diagonal(down: true).set()
        case (true, _, _, true)?, (_, true, true, _)?: Self.diagonal(down: false).set()
        case (_, _, true, _)?, (_, _, _, true)?: NSCursor.resizeUpDown.set()
        default: NSCursor.resizeLeftRight.set()
        }
        var target: ScreenView? = bounds.contains(p) ? screen : nil
        if let found { target = found.edges == nil && found.it.target(convert(p, to: found.it)) === found.it.content ? found.it.content : nil }
        if hovered !== target { hovered?.hover(nil) }
        hovered = target
        target?.hover(event)
    }
    override func mouseExited(with event: NSEvent) { hovered?.hover(nil); hovered = nil; NSCursor.arrow.set() }

    private static func diagonal(down: Bool) -> NSCursor {
        if #available(macOS 15, *) { return .frameResize(position: down ? .bottomRight : .bottomLeft, directions: .all) }
        return .crosshair
    }

    // MARK: A picture of all of it

    /// What is on the desktop now, for a screenshot. It is drawn from what the apps drew, not from the Mac's screen.
    func picture() -> CGImage? {
        guard let below = screen.image else { return nil }
        let size = Desk.display
        guard let c = CGContext(data: nil, width: Int(size.width), height: Int(size.height), bitsPerComponent: 8, bytesPerRow: 0,
                                space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue), let layer else { return nil }
        c.draw(below, in: CGRect(origin: .zero, size: size))
        c.translateBy(x: 0, y: size.height)
        c.scaleBy(x: 1 / scale, y: -1 / scale)
        layoutSubtreeIfNeeded()
        layer.render(in: c)
        let image = c.makeImage()
        image?.look = below.look
        return image
    }
}
