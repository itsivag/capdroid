// Picture-in-picture: the small picture of an app over the home screen and other apps. The app draws at this size itself
// (Pip.java); capdroid says which app it is. Here one moves it, opens it, closes it and presses its buttons.
import AppKit

struct Pip: Decodable, Equatable {
    struct Action: Decodable, Equatable { let title: String; let enabled: Bool; let icon: String }  // a PNG as base 64
    let instance: String
    let width, height: Int      // in display pixels
    let actions: [Action]

    /// Where it comes to rest: at the nearer side, clear of the bars. `area` is the screen without them.
    static func rest(_ frame: CGRect, in area: CGRect, margin: CGFloat) -> CGRect {
        let room = area.insetBy(dx: margin, dy: margin)
        let x = frame.midX < area.midX ? room.minX : max(room.minX, room.maxX - frame.width)
        return CGRect(x: x, y: max(room.minY, min(frame.minY, room.maxY - frame.height)), width: frame.width, height: frame.height)
    }

    /// Another shape or another phone: it stays at its side, and its middle where it was.
    static func fit(_ size: CGSize, at old: CGRect?, in area: CGRect, margin: CGFloat) -> CGRect {
        guard let old else { return rest(CGRect(origin: CGPoint(x: area.maxX, y: area.maxY), size: size), in: area, margin: margin) }
        let x = old.midX < area.midX ? area.minX : area.maxX - size.width
        return rest(CGRect(origin: CGPoint(x: x, y: old.midY - size.height / 2), size: size), in: area, margin: margin)
    }
}

final class PipView: NSView {
    var open: () -> Void = {}
    var close: () -> Void = {}
    var press: (Int) -> Void = { _ in }
    private(set) var pip: Pip
    private(set) var buttons: [NSButton] = []   // close, then the app's
    private let picture = CALayer(), shade = CALayer()
    private var from: NSPoint?, start = NSPoint.zero, moved = false
    private var area = CGRect.zero, margin: CGFloat = 0

    var image: CGImage? {
        didSet {
            guard let image else { return }
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            picture.contents = image
            CATransaction.commit()
            if abs(image.width - pip.width) < 2 && abs(image.height - pip.height) < 2 { isHidden = false } // not one from when it was large
        }
    }

    init(_ pip: Pip) {
        self.pip = pip
        super.init(frame: .zero)
        isHidden = true
        wantsLayer = true
        layer?.backgroundColor = .black
        layer?.masksToBounds = true
        layer?.cornerCurve = .continuous
        picture.contentsGravity = .resizeAspect
        shade.backgroundColor = NSColor.black.withAlphaComponent(0.4).cgColor
        [picture, shade].forEach { layer?.addSublayer($0) }
        addTrackingArea(NSTrackingArea(rect: .zero, options: [.mouseEnteredAndExited, .activeInActiveApp, .inVisibleRect], owner: self))
        setAccessibilityElement(true)
        setAccessibilityRole(.button)
        setAccessibilityLabel("Picture-in-picture")
        build()
        controls(false)
    }
    required init?(coder: NSCoder) { fatalError() }

    override var isFlipped: Bool { true }
    override func accessibilityPerformPress() -> Bool { open(); return true }

    func change(_ pip: Pip) {
        let same = pip.actions == self.pip.actions, shown = !shade.isHidden
        self.pip = pip
        if !same { build(); controls(shown) }
    }

    /// `scale` is the size of a display pixel, `unit` that of a dp.
    func place(in area: CGRect, scale: CGFloat, unit: CGFloat) {
        guard from == nil else { return }   // under the pointer
        (self.area, margin) = (area, 16 * unit)
        layer?.cornerRadius = 12 * unit
        frame = Pip.fit(CGSize(width: CGFloat(pip.width) * scale, height: CGFloat(pip.height) * scale), at: frame.isEmpty ? nil : frame, in: area, margin: margin)
        needsLayout = true
    }

    private func build() {
        buttons.forEach { $0.removeFromSuperview() }
        let cross = NSImage(systemSymbolName: "xmark", accessibilityDescription: "Close")!
        buttons = [("Close", cross, true)].map(button) + pip.actions.map {
            button(($0.title, Data(base64Encoded: $0.icon).flatMap(NSImage.init(data:)) ?? NSImage(), $0.enabled))
        }
        buttons.forEach(addSubview)
        needsLayout = true
    }

    private func button(_ it: (title: String, image: NSImage, enabled: Bool)) -> NSButton {
        let b = NSButton(image: it.image, target: self, action: #selector(pressed))
        b.isBordered = false
        b.imageScaling = .scaleProportionallyUpOrDown
        b.contentTintColor = .white
        b.toolTip = it.title
        b.isEnabled = it.enabled
        b.refusesFirstResponder = true
        b.setAccessibilityLabel(it.title)
        return b
    }

    @objc private func pressed(_ b: NSButton) {
        guard let i = buttons.firstIndex(of: b) else { return }
        if i == 0 { close() } else { press(i - 1) }
    }

    override func layout() {
        super.layout()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        (picture.frame, shade.frame) = (bounds, bounds)
        CATransaction.commit()
        let side = min(26, min(bounds.width, bounds.height) / 3.5), own = buttons.dropFirst(), gap = side * 0.5
        buttons.first?.frame = CGRect(x: bounds.maxX - side - 4, y: 4, width: side, height: side).insetBy(dx: side / 5, dy: side / 5)
        var x = bounds.midX - (CGFloat(own.count) * (side + gap) - gap) / 2
        for b in own { b.frame = CGRect(x: x, y: bounds.maxY - side - 6, width: side, height: side); x += side + gap }
    }

    func controls(_ show: Bool) {
        shade.isHidden = !show
        buttons.forEach { $0.isHidden = !show }
    }
    override func mouseEntered(with event: NSEvent) { controls(true) }
    override func mouseExited(with event: NSEvent) { if from == nil { controls(false) } }

    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }
    override func mouseDown(with event: NSEvent) {
        (from, start, moved) = (event.locationInWindow, frame.origin, false)
    }
    override func mouseDragged(with event: NSEvent) {
        guard let from else { return }
        let by = CGPoint(x: event.locationInWindow.x - from.x, y: from.y - event.locationInWindow.y)
        if !moved && hypot(by.x, by.y) < 4 { return }
        moved = true
        setFrameOrigin(NSPoint(x: start.x + by.x, y: start.y + by.y))
    }
    override func mouseUp(with event: NSEvent) {
        guard from != nil else { return }
        from = nil
        if !moved { open(); return }
        NSAnimationContext.runAnimationGroup { $0.duration = 0.2; animator().setFrameOrigin(Pip.rest(frame, in: area, margin: margin).origin) }
    }
}
