// Recent apps, and the gestures from the bottom of the screen that lead there: the open app shrinks under the pointer,
// and on release goes home, stays among the recent apps, changes to the next app, or opens again.
import AppKit
import CoreImage

struct Task { let instance: String; var title: String; var image: CGImage?; var icon: CGImage? }

/// A number that moves to its target like something on a spring.
struct Spring {
    var value: CGFloat, target: CGFloat, velocity: CGFloat = 0
    init(_ value: CGFloat) { self.value = value; target = value }

    var isResting: Bool { abs(target - value) < 0.001 && abs(velocity) < 0.01 }

    mutating func step(_ time: CGFloat) {
        for _ in 0..<4 { // small steps, so that it stays stable
            velocity += (420 * (target - value) - 38 * velocity) * time / 4
            value += velocity * time / 4
        }
        if isResting { jump(target) }
    }
    mutating func jump(_ to: CGFloat) { value = to; target = to; velocity = 0 }
}

private func mix(_ a: CGFloat, _ b: CGFloat, _ part: CGFloat) -> CGFloat { a + (b - a) * part }

final class Overview: NSView {
    enum End { case app(Int), home, overview }

    /// What the choices do. The view shows the way there by itself.
    var open: (String) -> Void = { _ in }, close: (String) -> Void = { _ in }, goHome: () -> Void = {}
    var chosen: () -> Void = {}     // an app was opened from here, and not only passed on the way to another
    var night = false { didSet { tone() } }

    private final class Card {
        let task: Task
        let layer = CALayer(), picture = CALayer(), icon = CALayer(), name = CATextLayer()
        var place: Spring           // 0 is the newest, and older ones follow to the left
        var lift = Spring(0)        // up and away
        var isLeaving = false

        init(_ task: Task, at index: Int) {
            self.task = task
            place = Spring(CGFloat(index))
            picture.contents = task.image
            picture.contentsGravity = .resizeAspectFill
            picture.masksToBounds = true
            picture.cornerCurve = .continuous
            picture.minificationFilter = .trilinear
            picture.backgroundColor = NSColor(white: 0.5, alpha: 0.4).cgColor
            icon.contents = task.icon
            icon.minificationFilter = .trilinear
            name.string = task.title
            name.alignmentMode = .center
            name.truncationMode = .end
            layer.shadowOpacity = 0.25
            [picture, icon, name].forEach(layer.addSublayer)
        }
    }

    private var cards: [Card] = []
    private let backdrop = CALayer(), scrim = CALayer(), clear = CATextLayer(), clearShape = CALayer(), empty = CATextLayer()
    private var progress = Spring(0)    // 0: the app fills the screen, 1: it is a card
    private var scroll = Spring(0)      // which card is in the middle
    private var leaving = Spring(0)     // 1: gone home
    private var arriving = Spring(1)    // from the home screen, the cards come in from the side
    private var fromHome = false
    private var timer: Timer?
    private var whenDone: (() -> Void)?

    /// The recent apps are open, not just passing by.
    private(set) var isOpen = false { didSet { if isOpen != oldValue { changed?(isOpen) } } }
    var changed: ((Bool) -> Void)?

    override init(frame: NSRect) {
        super.init(frame: frame)
        wantsLayer = true
        layer?.masksToBounds = true
        isHidden = true
        backdrop.contentsGravity = .resizeAspectFill
        clear.string = "Clear all"
        empty.string = "No recent items"
        clear.alignmentMode = .center
        empty.alignmentMode = .center
        [backdrop, scrim, empty, clearShape, clear].forEach { layer?.addSublayer($0) }
        tone()
        setAccessibilityElement(true)
        setAccessibilityRole(.group)
        setAccessibilityLabel("Recent apps")
    }
    required init?(coder: NSCoder) { fatalError() }

    /// On its way out, it leaves touches to the screen underneath.
    override func hitTest(_ point: NSPoint) -> NSView? { isOpen ? super.hitTest(point) : nil }
    override var isFlipped: Bool { true }
    override var acceptsFirstResponder: Bool { true }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }
    override func viewDidChangeBackingProperties() { super.viewDidChangeBackingProperties(); arrange() }
    override func layout() { super.layout(); arrange() }

    private func tone() {
        let text = night ? NSColor.white : NSColor(white: 0.1, alpha: 1)
        scrim.backgroundColor = (night ? NSColor(white: 0.05, alpha: 0.55) : NSColor(white: 1, alpha: 0.35)).cgColor
        backdrop.backgroundColor = (night ? NSColor(red: 0.09, green: 0.12, blue: 0.18, alpha: 1) : NSColor(red: 0.77, green: 0.85, blue: 0.95, alpha: 1)).cgColor
        clearShape.backgroundColor = (night ? NSColor(white: 1, alpha: 0.16) : NSColor(white: 1, alpha: 0.75)).cgColor
        ([clear, empty] + cards.map(\.name)).forEach { $0.foregroundColor = text.cgColor }
    }

    // MARK: Coming and going

    /// Get ready with these apps, newest first. `current` is on screen now; without it, the home screen is.
    private func prepare(_ tasks: [Task], current: String?, behind: CGImage?) {
        timer?.invalidate()
        timer = nil
        whenDone = nil
        cards.forEach { $0.layer.removeFromSuperlayer() }
        cards = tasks.enumerated().map { Card($1, at: $0) }
        cards.reversed().forEach { layer?.addSublayer($0.layer) }
        fromHome = current == nil
        progress = Spring(fromHome ? 1 : 0)
        arriving = Spring(fromHome ? 0 : 1)
        scroll = Spring(CGFloat(cards.firstIndex { $0.task.instance == current } ?? 0))
        leaving = Spring(0)
        backdrop.contents = behind
        isOpen = false
        isHidden = false
        tone()
        arrange()
    }

    /// Open the recent apps with a button.
    func show(_ tasks: [Task], current: String?, behind: CGImage?) {
        prepare(tasks, current: current, behind: behind)
        settle(.overview)
    }

    private func settle(_ end: End) {
        whenDone = nil
        arriving.target = 1
        switch end {
        case .app(let index):
            if isOpen { whenDone = chosen }
            isOpen = false
            progress.target = 0
            scroll.target = CGFloat(index)
            open(cards[index].task.instance)
        case .home:
            isOpen = false
            leaving.target = 1
            goHome()
        case .overview:
            isOpen = true
            progress.target = 1
            scroll.target = scroll.value.rounded()
            leaving.target = 0
            window?.makeFirstResponder(self)
            NSAccessibility.post(element: self, notification: .layoutChanged)
        }
        run()
    }

    /// Away at once, for example because an app opened.
    func hide() {
        timer?.invalidate()
        timer = nil
        isOpen = false
        isHidden = true
        cards.forEach { $0.layer.removeFromSuperlayer() }
        cards = []
    }

    /// An app ended.
    func remove(_ instance: String) {
        guard let card = cards.first(where: { $0.task.instance == instance }) else { return }
        drop(card)
    }

    private func drop(_ card: Card) {
        card.isLeaving = true
        card.lift.target = -1.2
        let rest = cards.filter { !$0.isLeaving }
        for (i, other) in rest.enumerated() { other.place.target = CGFloat(i) }
        scroll.target = min(max(0, scroll.target), CGFloat(max(0, rest.count - 1)))
        if rest.isEmpty && isOpen { settle(.home) } else { run() }
    }

    private func closeAll() {
        let all = cards.filter { !$0.isLeaving }
        all.forEach { $0.isLeaving = true; $0.lift.target = -1.2 }
        all.forEach { close($0.task.instance) }
        settle(.home)
    }

    // MARK: Motion

    private func run() {
        if NSWorkspace.shared.accessibilityDisplayShouldReduceMotion {
            [\Overview.progress, \.scroll, \.leaving, \.arriving].forEach { self[keyPath: $0].jump(self[keyPath: $0].target) }
            cards.forEach { $0.place.jump($0.place.target); $0.lift.jump($0.lift.target) }
        }
        guard timer == nil else { return }
        var last = CACurrentMediaTime()
        let timer = Timer(timeInterval: 1 / 120, repeats: true) { [weak self] _ in
            let now = CACurrentMediaTime()
            self?.step(CGFloat(min(0.04, now - last)))
            last = now
        }
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer
    }

    private func step(_ time: CGFloat) {
        progress.step(time); scroll.step(time); leaving.step(time); arriving.step(time)
        cards.forEach { $0.place.step(time); $0.lift.step(time) }
        cards.removeAll { card in
            guard card.isLeaving, card.lift.isResting else { return false }
            card.layer.removeFromSuperlayer()
            return true
        }
        arrange()
        guard [progress, scroll, leaving, arriving].allSatisfy(\.isResting),
              cards.allSatisfy({ $0.place.isResting && $0.lift.isResting }) else { return }
        timer?.invalidate()
        timer = nil
        if !isOpen { hide() }
        whenDone?()
        whenDone = nil
    }

    var narrow: CGFloat = 411       // the display's shorter side, in dp
    private var unit: CGFloat { min(bounds.width, bounds.height) / narrow }   // one dp
    private var small: CGFloat { bounds.width > bounds.height ? 0.6 : 0.68 }  // the size of a card

    /// How far one card is from the next.
    private var spacing: CGFloat {
        let part = min(1, progress.value)
        return mix(bounds.width + 24 * unit, bounds.width * small + 18 * unit, part)
    }

    private func frame(of card: Card) -> CGRect {
        let part = progress.value, size = mix(1, small, part) * mix(1, 0.35, leaving.value)
        let middle = CGPoint(x: bounds.midX - (card.place.value - scroll.value) * spacing - (1 - arriving.value) * bounds.width * 0.8,
                             y: mix(bounds.midY, bounds.height * 0.49, min(1, part)) - max(0, part - 1) * bounds.height * 0.1
                                 + card.lift.value * bounds.height + leaving.value * bounds.height * 0.15)
        return CGRect(x: middle.x - bounds.width * size / 2, y: middle.y - bounds.height * size / 2,
                      width: bounds.width * size, height: bounds.height * size)
    }

    private var clearFrame: CGRect {
        let width = 110 * unit, height = 44 * unit, last = CGFloat(cards.filter { !$0.isLeaving }.count)
        let x = bounds.midX - (last - scroll.value) * spacing + bounds.width * small / 2 - width / 2
        return CGRect(x: x - width / 2, y: bounds.midY - height / 2, width: width, height: height)
    }

    private func arrange() {
        guard !isHidden, bounds.width > 0 else { return }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        let part = min(1, max(0, progress.value)), sharpness = window?.backingScaleFactor ?? 2
        let shown = Float((fromHome ? arriving.value : 1) * (1 - leaving.value))
        backdrop.frame = bounds
        scrim.frame = bounds
        backdrop.opacity = shown
        scrim.opacity = shown * Float(part)
        for card in cards {
            let f = frame(of: card)
            card.layer.frame = f
            card.layer.opacity = Float(1 - leaving.value) * (card.isLeaving ? Float(max(0, 1 + card.lift.value)) : 1)
            card.picture.frame = card.layer.bounds
            card.picture.cornerRadius = 26 * unit * part
            card.layer.shadowRadius = 10 * unit
            card.layer.shadowPath = CGPath(roundedRect: card.layer.bounds, cornerWidth: min(26 * unit * part, f.width / 2),
                                           cornerHeight: min(26 * unit * part, f.height / 2), transform: nil)
            let icon = 40 * unit, text = 15 * unit
            card.icon.frame = CGRect(x: f.width / 2 - icon / 2, y: -icon - 30 * unit, width: icon, height: icon)
            card.name.frame = CGRect(x: 0, y: -text - 9 * unit, width: f.width, height: text * 1.3)
            card.name.fontSize = 13 * unit
            card.name.font = NSFont.systemFont(ofSize: 13, weight: .medium)
            card.name.contentsScale = sharpness
            card.icon.opacity = Float(max(0, part * 2 - 1))
            card.name.opacity = card.icon.opacity
        }
        let none = cards.allSatisfy(\.isLeaving)
        for (text, size) in [(clear, 14 * unit), (empty, 16 * unit)] {
            text.fontSize = size
            text.font = NSFont.systemFont(ofSize: size, weight: .medium)
            text.contentsScale = sharpness
        }
        clearShape.frame = clearFrame
        clearShape.cornerRadius = clearFrame.height / 2
        clear.frame = CGRect(x: clearFrame.minX, y: clearFrame.midY - 9 * unit, width: clearFrame.width, height: 20 * unit)
        clearShape.opacity = none ? 0 : shown * Float(part)
        clear.opacity = clearShape.opacity
        empty.frame = CGRect(x: 0, y: bounds.midY - 12 * unit, width: bounds.width, height: 24 * unit)
        empty.opacity = none ? shown * Float(part) : 0
        CATransaction.commit()
    }

    // MARK: The gesture from the bottom edge

    private var from = NSPoint.zero, startScroll: CGFloat = 0
    private var trail: [(time: TimeInterval, point: NSPoint)] = []

    private func remember(_ p: NSPoint) {
        let now = ProcessInfo.processInfo.systemUptime
        trail.append((now, p))
        trail.removeAll { now - $0.time > 0.12 }
    }

    /// Points per second, over the last moment. Zero once the pointer rests.
    private var speed: CGVector {
        let now = ProcessInfo.processInfo.systemUptime
        guard let first = trail.first(where: { now - $0.time <= 0.12 }), let last = trail.last, last.time - first.time > 0.008 else { return .zero }
        let time = CGFloat(now - first.time)
        return CGVector(dx: (last.point.x - first.point.x) / time, dy: (last.point.y - first.point.y) / time)
    }

    func beginSwipe(_ p: NSPoint, _ tasks: [Task], current: String?, behind: CGImage?) {
        prepare(tasks, current: current, behind: behind)
        from = p
        startScroll = scroll.value
        trail = []
        remember(p)
    }

    func swipe(to p: NSPoint) {
        remember(p)
        let up = max(0, from.y - p.y) / bounds.height, across = (p.x - from.x) / bounds.width
        if fromHome {
            arriving.jump(min(1, up / 0.35))
        } else {
            let part = up / 0.3
            progress.jump(part > 1 ? 1 + (part - 1) * 0.4 : part)
            // Never far past the first and last app.
            let last = CGFloat(max(0, cards.count - 1)), want = startScroll + across * bounds.width / spacing
            scroll.jump(want < 0 ? want * 0.3 : want > last ? last + (want - last) * 0.3 : want)
        }
        arrange()
    }

    func endSwipe() {
        let v = speed, up = max(0, from.y - (trail.last?.point.y ?? from.y)) / bounds.height, across = (trail.last?.point.x ?? from.x) - from.x
        let current = Int(startScroll)
        let rests = abs(v.dy) < bounds.height * 0.2 && abs(v.dx) < bounds.width * 0.4
        if fromHome {
            settle(up > 0.12 && rests ? .overview : .home)
        } else if up < 0.12 && abs(across) > bounds.width * 0.12 && abs(across) + abs(v.dx) * 0.15 > bounds.width * 0.25 {
            settle(.app(min(max(0, current + (across > 0 ? 1 : -1)), cards.count - 1)))
        } else if rests && up > 0.1 {
            settle(.overview)
        } else if v.dy < -bounds.height * 0.3 {
            settle(.home)
        } else {
            settle(up > 0.3 ? .overview : .app(current))
        }
    }

    // MARK: Touching the cards

    private enum Drag { case none, undecided(Card?), scroll(CGFloat), lift(Card), bottom }
    private var drag = Drag.none

    func begin(_ p: NSPoint) {
        from = p
        trail = []
        remember(p)
        drag = p.y > bounds.height - 28 * unit ? .bottom : .undecided(cards.last { !$0.isLeaving && frame(of: $0).contains(p) })
    }

    func move(to p: NSPoint) {
        remember(p)
        let x = p.x - from.x, y = p.y - from.y
        if case .undecided(let card) = drag, hypot(x, y) > 5 {
            if let card, y < 0, -y > abs(x) { drag = .lift(card) } else if abs(x) >= abs(y) { drag = .scroll(scroll.value) }
        }
        switch drag {
        case .scroll(let start):
            let last = CGFloat(cards.count), want = start + x / spacing
            scroll.jump(want < 0 ? want * 0.3 : want > last ? last + (want - last) * 0.3 : want)
            arrange()
        case .lift(let card):
            card.lift.jump(min(0.03, y / bounds.height))
            arrange()
        default: break
        }
    }

    func end() {
        let v = speed, last = trail.last?.point ?? from
        switch drag {
        case .undecided(let card):
            if let card, let index = cards.firstIndex(where: { $0 === card }) { settle(.app(index)) }
            else if clearFrame.contains(last) && !cards.isEmpty { closeAll() }
            else { settle(.home) }
        case .scroll:
            let count = CGFloat(cards.filter { !$0.isLeaving }.count)
            scroll.target = min(max(0, (scroll.value + v.dx * 0.25 / spacing).rounded()), count > 0 ? count - 0.25 : 0)
            scroll.velocity = v.dx / spacing
            run()
        case .lift(let card):
            if card.lift.value < -0.2 || v.dy < -bounds.height * 0.6 {
                card.lift.velocity = v.dy / bounds.height
                close(card.task.instance)
                drop(card)
            } else {
                card.lift.target = 0
                run()
            }
        case .bottom:
            if from.y - last.y > 40 * unit { settle(.home) }
        case .none: break
        }
        drag = .none
    }

    override func mouseDown(with event: NSEvent) { if isOpen { begin(convert(event.locationInWindow, from: nil)) } }
    override func mouseDragged(with event: NSEvent) { if isOpen { move(to: convert(event.locationInWindow, from: nil)) } }
    override func mouseUp(with event: NSEvent) { if isOpen { end() } }
    override func rightMouseDown(with event: NSEvent) { if isOpen { settle(.home) } }

    private let fingers = Fingers()
    override func scrollWheel(with event: NSEvent) {
        guard isOpen else { return }
        if event.phase == [] && event.momentumPhase == [] { // a mouse wheel
            let last = CGFloat(max(0, cards.count - 1))
            scroll.target = min(max(0, scroll.target + (event.scrollingDeltaY + event.scrollingDeltaX > 0 ? 1 : -1)), last)
            run()
            return
        }
        fingers.follow(event, at: convert(event.locationInWindow, from: nil), down: begin, move: move, up: { self.end() })
    }

    override func keyDown(with event: NSEvent) {
        guard isOpen else { return }
        let count = cards.filter { !$0.isLeaving }.count, index = min(max(0, Int(scroll.target.rounded())), max(0, count - 1))
        switch event.keyCode {
        case 123: scroll.target = CGFloat(min(index + 1, max(0, count - 1))); run()
        case 124: scroll.target = CGFloat(max(0, index - 1)); run()
        case 36, 76, 49: if count > 0 { settle(.app(index)) }
        case 51, 117: if let card = cards.first(where: { !$0.isLeaving && Int($0.place.target) == index }) { close(card.task.instance); drop(card) }
        case 53: settle(.home)
        default: super.keyDown(with: event)
        }
    }

    // MARK: Accessibility

    private final class Element: NSAccessibilityElement {
        var press: () -> Void = {}
        override func accessibilityPerformPress() -> Bool { press(); return true }
    }

    private func element(_ label: String, _ frame: CGRect, _ press: @escaping () -> Void) -> Element {
        let e = Element()
        e.setAccessibilityRole(.button)
        e.setAccessibilityLabel(label)
        e.setAccessibilityParent(self)
        e.setAccessibilityFrame(window?.convertToScreen(convert(frame, to: nil)) ?? .zero)
        e.press = press
        return e
    }

    override func accessibilityChildren() -> [Any]? {
        guard isOpen else { return [] }
        let apps = cards.filter { !$0.isLeaving }.map { card -> Element in
            let e = element(card.task.title, frame(of: card)) { [weak self, weak card] in
                guard let self, let i = self.cards.firstIndex(where: { $0 === card }) else { return }
                self.settle(.app(i))
            }
            e.setAccessibilityCustomActions([NSAccessibilityCustomAction(name: "Close") { [weak self, weak card] in
                guard let self, let card else { return false }
                self.close(card.task.instance)
                self.drop(card)
                return true
            }])
            return e
        }
        return apps + (apps.isEmpty ? [] : [element("Clear all", clearFrame) { [weak self] in self?.closeAll() }])
    }

    /// A picture to put behind the cards.
    static func blurred(_ image: CGImage) -> CGImage? {
        let small = CIImage(cgImage: image).transformed(by: CGAffineTransform(scaleX: 0.125, y: 0.125))
        let soft = small.clampedToExtent().applyingGaussianBlur(sigma: 8).cropped(to: small.extent)
        return CIContext().createCGImage(soft, from: small.extent)
    }
}

/// Turns two fingers on the trackpad into one finger on the phone's screen.
final class Fingers {
    private var start = NSPoint.zero, moved = CGVector.zero, isDown = false

    func follow(_ event: NSEvent, at point: NSPoint, down: (NSPoint) -> Void, move: (NSPoint) -> Void, up: () -> Void) {
        if event.phase == .began { start = point; moved = .zero; isDown = false }
        guard event.phase != [] else { return } // Android has its own momentum
        moved.dx += event.scrollingDeltaX
        moved.dy += event.scrollingDeltaY
        if !isDown && hypot(moved.dx, moved.dy) > 3 { isDown = true; down(start) }
        if isDown { move(NSPoint(x: start.x + moved.dx, y: start.y + moved.dy)) }
        if isDown && (event.phase == .ended || event.phase == .cancelled) { isDown = false; up() }
    }
}
