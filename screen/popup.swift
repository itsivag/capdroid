// A notification that shows over the app for a moment, at the top of the phone's screen.
import AppKit

struct Note: Decodable {
    struct Action: Decodable { let title: String; let reply, screen: Bool }
    let id, app, title, text, icon: String
    let actions: [Action]
}

/// Covers the screen, so that they come in from behind its edge. Lets clicks through beside them.
final class PopUpArea: NSView {
    override var isFlipped: Bool { true }
    override var wantsUpdateLayer: Bool { true }
    override init(frame: NSRect) { super.init(frame: frame); wantsLayer = true; layer?.masksToBounds = true }
    required init?(coder: NSCoder) { fatalError() }
    override func hitTest(_ point: NSPoint) -> NSView? { super.hitTest(point).flatMap { $0 === self ? nil : $0 } }
    var resized: () -> Void = {}
    override func setFrameSize(_ size: NSSize) {
        let changed = size != frame.size
        super.setFrameSize(size)
        if changed { resized() }
        if changed { subviews.forEach { ($0 as? PopUp)?.stay(in: bounds) } }
    }
}

final class PopUp: NSView, NSTextFieldDelegate {
    var act: (String) -> Void = { _ in }    // open ID, dismiss ID, action ID INDEX, reply ID INDEX JSON
    var closed: () -> Void = {}
    let note: Note

    private let icon = NSImageView(), stack = NSStackView(), row = NSStackView()
    private let field = NSTextField(), night: Bool, unit: CGFloat
    private var replying: Int?
    private var timer: Timer?
    private var from: NSPoint?, start = NSPoint.zero, sideways: Bool?

    /// `unit` is one dp.
    init(_ note: Note, night: Bool, unit: CGFloat) {
        self.note = note
        self.night = night
        self.unit = unit
        super.init(frame: .zero)
        wantsLayer = true
        appearance = NSAppearance(named: night ? .darkAqua : .aqua)
        layer?.backgroundColor = (night ? NSColor(red: 0.13, green: 0.15, blue: 0.18, alpha: 1) : .white).cgColor
        layer?.cornerRadius = 26 * unit
        layer?.cornerCurve = .continuous
        shadow = NSShadow()
        layer?.shadowOpacity = 0.3
        layer?.shadowRadius = 8 * unit
        layer?.shadowOffset = CGSize(width: 0, height: -3 * unit)

        icon.image = NSImage(contentsOfFile: note.icon)
        icon.imageScaling = .scaleProportionallyUpOrDown
        let app = label(note.app, 12, .regular, 0.65), title = label(note.title, 14.5, .semibold, 1), text = label(note.text, 14, .regular, 0.8)
        text.maximumNumberOfLines = 2
        text.lineBreakMode = .byWordWrapping
        text.cell?.truncatesLastVisibleLine = true
        row.spacing = 18 * unit
        for (i, action) in note.actions.prefix(3).enumerated() {
            let b = NSButton(title: action.title, target: self, action: #selector(press))
            b.tag = i
            b.isBordered = false
            b.attributedTitle = NSAttributedString(string: action.title, attributes: [
                .font: NSFont.systemFont(ofSize: 14 * unit, weight: .medium), .foregroundColor: accent])
            row.addArrangedSubview(b)
        }
        stack.orientation = .vertical
        stack.alignment = .leading
        stack.spacing = 2 * unit
        ([app, title] + (note.text.isEmpty ? [] : [text]) + (note.actions.isEmpty ? [] : [row])).forEach(stack.addArrangedSubview)
        if !note.actions.isEmpty { stack.setCustomSpacing(10 * unit, after: note.text.isEmpty ? title : text) }
        for view in [icon, stack] { view.translatesAutoresizingMaskIntoConstraints = false; addSubview(view) }
        NSLayoutConstraint.activate([
            icon.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 16 * unit), icon.topAnchor.constraint(equalTo: topAnchor, constant: 16 * unit),
            icon.widthAnchor.constraint(equalToConstant: 36 * unit), icon.heightAnchor.constraint(equalToConstant: 36 * unit),
            stack.leadingAnchor.constraint(equalTo: icon.trailingAnchor, constant: 14 * unit),
            stack.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -18 * unit),
            stack.topAnchor.constraint(equalTo: topAnchor, constant: 13 * unit), stack.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -14 * unit),
        ])
        addTrackingArea(NSTrackingArea(rect: .zero, options: [.inVisibleRect, .activeAlways, .mouseEnteredAndExited], owner: self))
        setAccessibilityElement(true)
        setAccessibilityRole(.group)
        setAccessibilityLabel("Notification from \(note.app): \(note.title). \(note.text)")
        wait(5)
    }
    required init?(coder: NSCoder) { fatalError() }

    private var accent: NSColor { night ? NSColor(red: 0.66, green: 0.78, blue: 0.98, alpha: 1) : NSColor(red: 0.04, green: 0.34, blue: 0.82, alpha: 1) }

    private func label(_ text: String, _ size: CGFloat, _ weight: NSFont.Weight, _ strength: CGFloat) -> NSTextField {
        let l = NSTextField(labelWithString: text)
        l.font = .systemFont(ofSize: size * unit, weight: weight)
        l.textColor = (night ? NSColor.white : .black).withAlphaComponent(strength)
        l.lineBreakMode = .byTruncatingTail
        l.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        return l
    }

    override var isFlipped: Bool { true }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }

    // MARK: Coming and going

    private var place = NSRect.zero

    /// Come in from above.
    func show(in area: NSRect) {
        let width = min(area.width - 20 * unit, 420 * unit)
        frame.size.width = width
        widthAnchor.constraint(equalToConstant: width).isActive = true
        layoutSubtreeIfNeeded() // so that the text knows where to wrap
        place = NSRect(x: area.midX - width / 2, y: area.minY + 40 * unit, width: width, height: fittingSize.height)
        translatesAutoresizingMaskIntoConstraints = true
        frame = place.offsetBy(dx: 0, dy: -place.height - 20 * unit)
        move(to: place, 1)
        NSAccessibility.post(element: self, notification: .announcementRequested, userInfo: [
            .announcement: "\(note.app): \(note.title). \(note.text)", .priority: NSAccessibilityPriorityLevel.medium.rawValue])
    }

    /// The phone was turned, or its window resized.
    func stay(in area: NSRect) {
        guard !isGone else { return }
        place.origin = NSPoint(x: area.midX - place.width / 2, y: area.minY + 40 * unit)
        frame = place
    }

    private func move(to frame: NSRect, _ alpha: CGFloat, then: (() -> Void)? = nil) {
        NSAnimationContext.runAnimationGroup({ context in
            context.duration = NSWorkspace.shared.accessibilityDisplayShouldReduceMotion ? 0 : 0.25
            context.timingFunction = CAMediaTimingFunction(controlPoints: 0.2, 0, 0, 1)
            animator().frame = frame
            animator().alphaValue = alpha
        }, completionHandler: then)
    }

    private var isGone = false

    /// It stays in the tray, unless `dismiss`.
    func hide(by offset: CGVector? = nil) {
        guard !isGone else { return }
        isGone = true
        timer?.invalidate()
        let away = offset ?? CGVector(dx: 0, dy: -place.maxY)
        move(to: frame.offsetBy(dx: away.dx, dy: away.dy), 0) { [self] in removeFromSuperview(); closed() }
    }

    private func wait(_ seconds: Double) {
        timer?.invalidate()
        let timer = Timer(timeInterval: seconds, repeats: false) { [weak self] _ in self?.hide() }
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer
    }
    override func mouseEntered(with event: NSEvent) { timer?.invalidate() }
    override func mouseExited(with event: NSEvent) { if replying == nil && from == nil { wait(2) } }

    // MARK: Buttons and reply

    @objc private func press(_ sender: NSButton) {
        guard note.actions[sender.tag].reply else { act("action \(note.id) \(sender.tag)"); hide(); return }
        timer?.invalidate()
        replying = sender.tag
        row.arrangedSubviews.forEach { $0.removeFromSuperview() }
        field.placeholderString = note.actions[sender.tag].title
        field.font = .systemFont(ofSize: 14 * unit)
        field.bezelStyle = .roundedBezel
        field.delegate = self
        field.controlSize = .large
        let send = NSButton(image: NSImage(systemSymbolName: "paperplane.fill", accessibilityDescription: "Send")!, target: self, action: #selector(sendReply))
        send.isBordered = false
        send.contentTintColor = accent
        row.addArrangedSubview(field)
        row.addArrangedSubview(send)
        row.widthAnchor.constraint(equalTo: stack.widthAnchor).isActive = true
        window?.makeFirstResponder(field)
        layoutSubtreeIfNeeded()
        place.size.height = fittingSize.height
        frame = place
    }

    @objc private func sendReply() {
        guard let replying, !field.stringValue.isEmpty, let json = try? JSONEncoder().encode(field.stringValue) else { return }
        act("reply \(note.id) \(replying) \(String(decoding: json, as: UTF8.self))")
        hide()
    }

    func control(_ control: NSControl, textView: NSTextView, doCommandBy selector: Selector) -> Bool {
        switch selector {
        case #selector(insertNewline): sendReply(); return true
        case #selector(cancelOperation): hide(); return true
        default: return false
        }
    }

    // MARK: Touch

    private func drag(_ x: CGFloat, _ y: CGFloat) {
        if sideways == nil && hypot(x, y) > 5 { sideways = abs(x) > abs(y) }
        guard let sideways else { return }
        frame = sideways ? place.offsetBy(dx: x, dy: 0) : place.offsetBy(dx: 0, dy: min(0, y))
        alphaValue = sideways ? max(0.2, 1 - abs(x) / place.width) : 1
    }

    /// Up puts it away, and to the side also removes the notification.
    private func drop() {
        let x = frame.minX - place.minX, y = frame.minY - place.minY
        if sideways == true && abs(x) > place.width * 0.3 {
            act("dismiss \(note.id)")
            hide(by: CGVector(dx: x > 0 ? place.width : -place.width, dy: 0))
        } else if sideways == false && y < -14 * unit {
            hide()
        } else {
            move(to: place, 1)
            wait(3)
        }
        sideways = nil
    }

    override func mouseDown(with event: NSEvent) { from = event.locationInWindow; sideways = nil; timer?.invalidate() }
    override func mouseDragged(with event: NSEvent) {
        if let from { drag(event.locationInWindow.x - from.x, from.y - event.locationInWindow.y) }
    }
    override func mouseUp(with event: NSEvent) {
        defer { from = nil }
        if sideways == nil && replying == nil { act("open \(note.id)"); hide() } else { drop() }
    }
    override func rightMouseDown(with event: NSEvent) { hide() }

    private var fingers = CGVector.zero
    override func scrollWheel(with event: NSEvent) {
        if event.phase == .began { fingers = .zero; sideways = nil; timer?.invalidate() }
        guard event.phase != [] else { return }
        fingers.dx += event.scrollingDeltaX
        fingers.dy += event.scrollingDeltaY
        drag(fingers.dx, fingers.dy)
        if event.phase == .ended || event.phase == .cancelled { drop() }
    }

    override func accessibilityPerformPress() -> Bool { act("open \(note.id)"); hide(); return true }
}
