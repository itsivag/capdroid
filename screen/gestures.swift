// Android's gestures at the edges of the screen, for the mouse and for two fingers on the trackpad.
import AppKit

/// Which edge a touch started at. The app gets the touch until it turns out to be a gesture.
enum Edge { case none, top, bottom, left, right }

/// The arrow that shows at the side while going back.
final class BackArrow: CALayer {
    private let arrow = CAShapeLayer()
    private(set) var isFar = false   // letting go now goes back

    override init() {
        super.init()
        arrow.fillColor = nil
        arrow.lineCap = .round
        arrow.lineJoin = .round
        addSublayer(arrow)
        opacity = 0
    }
    override init(layer: Any) { super.init(layer: layer) }
    required init?(coder: NSCoder) { fatalError() }

    /// `distance` from the edge, `y` where the touch began, `unit` one dp.
    func follow(_ distance: CGFloat, from edge: Edge, y: CGFloat, in area: CGRect, unit: CGFloat) {
        let part = min(1, max(0, distance / (48 * unit))), stretch = max(0, min(1, (distance - 48 * unit) / (120 * unit)))
        let far = part >= 1
        if far != isFar { NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .now) }
        isFar = far
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        let height = 48 * unit, width = (32 + 24 * stretch) * unit, inset = (part * 40 - 32) * unit
        frame = CGRect(x: edge == .left ? area.minX + inset : area.maxX - inset - width,
                       y: min(max(area.minY, y - height / 2), area.maxY - height), width: width, height: height)
        cornerRadius = min(width, height) / 2
        backgroundColor = (far ? NSColor(red: 0.76, green: 0.87, blue: 1, alpha: 1) : NSColor(white: 0.92, alpha: 1)).cgColor
        opacity = Float(part)
        let size = 5 * unit, middle = CGPoint(x: width / 2, y: height / 2), path = CGMutablePath()
        path.addLines(between: [CGPoint(x: middle.x + size / 2, y: middle.y - size), CGPoint(x: middle.x - size / 2, y: middle.y),
                                CGPoint(x: middle.x + size / 2, y: middle.y + size)])
        arrow.path = path
        arrow.lineWidth = 2 * unit
        arrow.strokeColor = NSColor(white: 0.1, alpha: 1).cgColor
        CATransaction.commit()
    }

    func hide() { opacity = 0; isFar = false }
}

/// What is at the bottom of the phone's screen: the handle for gestures, or the three buttons, which stay at the bottom of the phone when it lies.
final class NavigationBar: NSView {
    private let buttons: NSStackView, handle = CALayer()
    var showsButtons: Bool { didSet { buttons.isHidden = !showsButtons; handle.isHidden = showsButtons } }
    var tint = NSColor.white { didSet { colour() } }
    /// Back is still next to the phone's left side then, which is below.
    var atSide = false {
        didSet {
            guard atSide != oldValue else { return }
            let all = buttons.views
            all.forEach(buttons.removeView)
            for b in all.reversed() { buttons.addArrangedSubview(b) }
            buttons.orientation = atSide ? .vertical : .horizontal
            NSLayoutConstraint.deactivate(across)
            across = buttons.views.map { atSide ? $0.widthAnchor.constraint(equalTo: buttons.widthAnchor) : $0.heightAnchor.constraint(equalTo: buttons.heightAnchor) }
            NSLayoutConstraint.activate(across)
            needsLayout = true
        }
    }
    private var across: [NSLayoutConstraint] = []

    /// In display pixels.
    var height: CGFloat { showsButtons ? 84 : 42 }

    init(_ buttons: [NSButton], showsButtons: Bool) {
        self.buttons = NSStackView(views: buttons)
        self.showsButtons = showsButtons
        super.init(frame: .zero)
        wantsLayer = true
        self.buttons.distribution = .fillEqually
        across = buttons.map { $0.heightAnchor.constraint(equalTo: self.buttons.heightAnchor) }
        NSLayoutConstraint.activate(across)
        self.buttons.isHidden = !showsButtons
        self.buttons.translatesAutoresizingMaskIntoConstraints = true
        addSubview(self.buttons)
        handle.isHidden = showsButtons
        layer?.addSublayer(handle)
    }
    required init?(coder: NSCoder) { fatalError() }

    override var isFlipped: Bool { true }
    override func layout() {
        super.layout()
        buttons.frame = bounds
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        let unit = bounds.height / 24
        handle.frame = CGRect(x: bounds.midX - 54 * unit, y: bounds.midY - 2 * unit, width: 108 * unit, height: 4 * unit)
        handle.cornerRadius = 2 * unit
        CATransaction.commit()
    }
    override func hitTest(_ point: NSPoint) -> NSView? { showsButtons && !isAway ? super.hitTest(point) : nil }

    /// The app in front has hidden it.
    var isAway = false {
        didSet {
            guard isAway != oldValue else { return }
            NSAnimationContext.runAnimationGroup { $0.duration = 0.25; animator().alphaValue = isAway ? 0 : 1 }
            setAccessibilityHidden(isAway)
        }
    }

    private func colour() {
        for case let b as NSButton in buttons.views { b.contentTintColor = tint }
        handle.backgroundColor = tint.withAlphaComponent(0.85).cgColor
    }
}

/// Over the screen while an app starts. Nothing to touch, but home is still there.
final class Cover: NSView {
    var goHome: () -> Void = {}
    var isPassed = false    // it is on its way out, and the app under it can be touched
    private var from = NSPoint.zero
    override func hitTest(_ point: NSPoint) -> NSView? { !isPassed && !isHidden && frame.contains(point) ? self : nil }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }
    override func mouseDown(with event: NSEvent) { from = event.locationInWindow }
    override func mouseUp(with event: NSEvent) { if event.locationInWindow.y - from.y > 40 { goHome() } }
    override func rightMouseDown(with event: NSEvent) { goHome() }
}
