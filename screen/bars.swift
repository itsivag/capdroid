// The status bar, and how an app wants it and the navigation bar to look. The volume panel.
import AppKit

/// How the bars are over an app, as the library in it tells with every picture: see bridge/src/dev/apkbox/bridge/Bars.java.
struct BarLook: Equatable {
    let flags: Int32
    /// Nil from an app without the library, or an older one. apksim covers its bars with plain strips then.
    init?(_ flags: Int32) {
        if flags & 4 == 0 { return nil }
        self.flags = flags & 0x1fc
    }
    var hidesStatus: Bool { flags & 8 != 0 }
    var hidesNavigation: Bool { flags & 16 != 0 }
    var darkStatusIcons: Bool { flags & 32 != 0 }
    var darkButtons: Bool { flags & 64 != 0 }
    var showsForAMoment: Bool { flags & 128 != 0 }  // when the user swipes from the edge. Otherwise they come to stay.
    var isDimmed: Bool { flags & 256 != 0 }
}

private var lookKey = 0

extension CGImage {
    /// Goes with the picture, also to the recent apps and back.
    var look: BarLook? {
        get { objc_getAssociatedObject(self, &lookKey) as? BarLook }
        set { objc_setAssociatedObject(self, &lookKey, newValue, .OBJC_ASSOCIATION_RETAIN_NONATOMIC) }
    }
}

/// The clock with the icons of notifications beside it on one side, and Android's signs on the other.
final class StatusBar: NSView {
    let clock = NSTextField(labelWithString: "")
    private let signs = Signs()
    private var notes: [NSImageView] = []
    var tint = NSColor.white { didSet { if tint != oldValue { colour() } } }
    /// Small icons, of which only the shape counts.
    var icons: [NSImage] = [] {
        didSet {
            notes.forEach { $0.removeFromSuperview() }
            notes = icons.prefix(3).map { image in
                image.isTemplate = true
                let view = NSImageView(image: image)
                view.imageScaling = .scaleProportionallyUpOrDown
                view.setAccessibilityElement(false)
                addSubview(view)
                return view
            }
            colour()
            needsLayout = true
        }
    }

    override init(frame: NSRect) {
        super.init(frame: frame)
        wantsLayer = true
        clock.font = .monospacedDigitSystemFont(ofSize: 11, weight: .semibold)
        addSubview(clock)
        addSubview(signs)
    }
    required init?(coder: NSCoder) { fatalError() }

    override var isFlipped: Bool { true }
    override func hitTest(_ point: NSPoint) -> NSView? { nil }

    private func colour() {
        clock.textColor = tint
        signs.tint = tint
        notes.forEach { $0.contentTintColor = tint }
    }

    /// `margin`: room for the round corners.
    var margin: CGFloat = 16 { didSet { if margin != oldValue { needsLayout = true } } }

    /// The camera, from left to right. In a corner, the clock or the signs go beside it.
    var hole: ClosedRange<CGFloat>? { didSet { if hole != oldValue { needsLayout = true } } }

    override func layout() {
        super.layout()
        clock.sizeToFit()
        let y = max(3, (bounds.height - clock.frame.height) / 2), middle = y + clock.frame.height / 2
        var left = margin, right = bounds.width - margin - 38
        if let hole, hole.lowerBound < left + clock.frame.width + 4 { left = max(left, hole.upperBound + 6) }
        if let hole, hole.upperBound > right - 4 { right = min(right, hole.lowerBound - 6 - 38) }
        clock.setFrameOrigin(NSPoint(x: left, y: y))
        var x = clock.frame.maxX + 6
        for note in notes {
            note.frame = NSRect(x: x, y: middle - 6.5, width: 13, height: 13)
            note.isHidden = note.frame.maxX > bounds.width * 0.42 // the camera is in the middle
            x += 17
        }
        signs.frame = NSRect(x: right, y: middle - 6, width: 38, height: 12)
    }

    /// The phone is always connected and charged, as apksim tells its apps.
    private final class Signs: NSView {
        var tint = NSColor.white { didSet { needsDisplay = true } }
        override func draw(_ dirtyRect: NSRect) {
            tint.setFill()
            let fan = NSBezierPath(), foot = NSPoint(x: 8, y: 1.5)
            fan.move(to: foot)
            fan.appendArc(withCenter: foot, radius: 10, startAngle: 45, endAngle: 135)
            fan.close()
            fan.fill()
            NSBezierPath(roundedRect: NSRect(x: 18.5, y: 2, width: 17, height: 9), xRadius: 3, yRadius: 3).fill()
            NSBezierPath(roundedRect: NSRect(x: 36.3, y: 4.5, width: 1.5, height: 4), xRadius: 0.75, yRadius: 0.75).fill()
        }
    }
}

/// What comes up at the side when a volume key is pressed.
final class VolumePanel: NSView {
    enum Kind {
        case media, ring, call, alarm
        /// One of Android's audio streams.
        init(_ stream: Int) { self = stream == 4 ? .alarm : stream == 0 || stream == 6 ? .call : [1, 2, 5].contains(stream) ? .ring : .media }
        func symbol(_ off: Bool) -> String {
            switch self {
            case .media: return off ? "speaker.slash.fill" : "music.note"
            case .ring: return off ? "bell.slash.fill" : "bell.fill"
            case .call: return "phone.fill"
            case .alarm: return "alarm.fill"
            }
        }
        var name: String { ["media": "Media volume", "ring": "Ring volume", "call": "Call volume", "alarm": "Alarm volume"]["\(self)"]! }
    }

    /// The user chose another volume here.
    var changed: (_ stream: Int, _ now: Int, _ most: Int) -> Void = { _, _, _ in }
    private(set) var stream = 3, now = 0, most = 15
    private var before = 0      // to come back from silence
    private let track = CALayer(), level = CALayer(), icon = NSImageView()
    private var unit: CGFloat = 1, timer: Timer?, dragging = false
    private let calm = NSWorkspace.shared.accessibilityDisplayShouldReduceMotion

    override init(frame: NSRect) {
        super.init(frame: frame)
        wantsLayer = true
        isHidden = true
        layer?.cornerCurve = .continuous
        track.masksToBounds = true
        track.cornerCurve = .continuous
        track.addSublayer(level)
        layer?.addSublayer(track)
        icon.imageScaling = .scaleProportionallyUpOrDown
        addSubview(icon)
        shadow = NSShadow()
        layer?.shadowOpacity = 0.25
        setAccessibilityElement(true)
        setAccessibilityRole(.slider)
        addTrackingArea(NSTrackingArea(rect: .zero, options: [.mouseEnteredAndExited, .activeInKeyWindow, .inVisibleRect], owner: self))
    }
    required init?(coder: NSCoder) { fatalError() }

    override var isFlipped: Bool { true }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }
    /// The icon would not take a click in a window that is not active.
    override func hitTest(_ point: NSPoint) -> NSView? { super.hitTest(point) == nil ? nil : self }

    /// `unit` is one dp.
    func show(_ stream: Int, _ now: Int, of most: Int, night: Bool, unit: CGFloat, in area: CGRect) {
        self.stream = stream
        self.most = max(1, most)
        self.unit = unit
        self.now = now
        appearance = NSAppearance(named: night ? .darkAqua : .aqua)
        layer?.backgroundColor = (night ? NSColor(red: 0.13, green: 0.15, blue: 0.18, alpha: 1) : .white).cgColor
        track.backgroundColor = (night ? NSColor(red: 0.24, green: 0.28, blue: 0.34, alpha: 1) : NSColor(red: 0.84, green: 0.89, blue: 0.97, alpha: 1)).cgColor
        level.backgroundColor = (night ? NSColor(red: 0.66, green: 0.78, blue: 0.98, alpha: 1) : NSColor(red: 0.16, green: 0.37, blue: 0.64, alpha: 1)).cgColor
        let height = min(232 * unit, area.height * 0.7)
        frame = CGRect(x: area.maxX - 72 * unit, y: area.minY + max(48 * unit, area.height * 0.38 - height / 2), width: 60 * unit, height: height)
        layer?.cornerRadius = 30 * unit
        layer?.shadowRadius = 8 * unit
        layer?.shadowOffset = CGSize(width: 0, height: -2 * unit)
        setAccessibilityLabel(Kind(stream).name)
        arrange(slowly: !isHidden)
        stay() // first: it also tells a panel on its way out not to hide this one
        if isHidden || layer?.opacity == 0 {
            isHidden = false
            slide(in: true)
        }
        NSAccessibility.post(element: self, notification: .valueChanged)
    }

    override func accessibilityValue() -> Any? { "\(Int((Double(now) / Double(most) * 100).rounded()))%" }
    override func accessibilityPerformIncrement() -> Bool { set(now + 1); return true }
    override func accessibilityPerformDecrement() -> Bool { set(now - 1); return true }

    private var isNight: Bool { appearance?.name == .darkAqua }

    private func arrange(slowly: Bool) {
        CATransaction.begin()
        CATransaction.setDisableActions(!slowly || calm)
        CATransaction.setAnimationDuration(0.12)
        track.frame = bounds.insetBy(dx: 10 * unit, dy: 10 * unit)
        track.cornerRadius = 20 * unit
        // Even at its lowest, the level leaves room for the icon.
        let least = 40 * unit, height = now == 0 ? 0 : least + (track.bounds.height - least) * CGFloat(now) / CGFloat(most)
        level.frame = CGRect(x: 0, y: track.bounds.height - height, width: track.bounds.width, height: height)
        level.cornerRadius = 8 * unit
        CATransaction.commit()
        icon.image = NSImage(systemSymbolName: Kind(stream).symbol(now == 0), accessibilityDescription: nil)
        icon.frame = NSRect(x: bounds.midX - 9 * unit, y: bounds.height - 40 * unit, width: 18 * unit, height: 18 * unit)
        if now == 0 { icon.contentTintColor = isNight ? .white : NSColor(red: 0.16, green: 0.37, blue: 0.64, alpha: 1) }
        else { icon.contentTintColor = isNight ? NSColor(red: 0.05, green: 0.13, blue: 0.26, alpha: 1) : .white }
    }

    private func slide(in coming: Bool, then: @escaping () -> Void = {}) {
        guard let layer else { return then() }
        let shift = CABasicAnimation(keyPath: "transform.translation.x"), fade = CABasicAnimation(keyPath: "opacity")
        shift.fromValue = coming && !calm ? 40 * unit : 0
        shift.toValue = coming || calm ? 0 : 40 * unit
        fade.fromValue = coming ? 0 : 1
        fade.toValue = coming ? 1 : 0
        let both = CAAnimationGroup()
        both.animations = [shift, fade]
        both.duration = coming ? 0.25 : 0.18
        both.timingFunction = CAMediaTimingFunction(name: coming ? .easeOut : .easeIn)
        layer.opacity = coming ? 1 : 0
        CATransaction.begin()
        CATransaction.setCompletionBlock(then)
        layer.add(both, forKey: "slide")
        CATransaction.commit()
    }

    /// Android takes it away after three seconds without a touch.
    private func stay() {
        timer?.invalidate()
        let new = Timer(timeInterval: 3, repeats: false) { [weak self] _ in self?.hide() }
        RunLoop.main.add(new, forMode: .common)
        timer = new
    }

    func hide(atOnce: Bool = false) {
        timer?.invalidate()
        timer = nil
        if atOnce { isHidden = true; dragging = false; return }
        guard !isHidden, !dragging else { return }
        slide(in: false) { [weak self] in if let self, self.timer == nil { self.isHidden = true } }
    }

    private func set(_ new: Int) {
        let new = max(0, min(most, new))
        stay()
        if new == now { return }
        now = new
        arrange(slowly: true)
        changed(stream, now, most)
        NSAccessibility.post(element: self, notification: .valueChanged)
    }

    private func follow(_ event: NSEvent) {
        let y = convert(event.locationInWindow, from: nil).y, least = 40 * unit
        let part = (track.frame.maxY - least / 2 - y) / (track.frame.height - least)
        set(Int((part * CGFloat(most)).rounded()))
    }

    override func mouseEntered(with event: NSEvent) { if !isHidden { timer?.invalidate() } }
    override func mouseExited(with event: NSEvent) { if !isHidden && !dragging { stay() } }
    override func mouseDown(with event: NSEvent) {
        if icon.frame.insetBy(dx: -6 * unit, dy: -6 * unit).contains(convert(event.locationInWindow, from: nil)) {
            if now > 0 { before = now; set(0) } else { set(before > 0 ? before : most / 2) }
            return
        }
        dragging = true
        follow(event)
    }
    override func mouseDragged(with event: NSEvent) { if dragging { follow(event) } }
    override func mouseUp(with event: NSEvent) { dragging = false; stay() }
    override func rightMouseDown(with event: NSEvent) { hide() }
}
