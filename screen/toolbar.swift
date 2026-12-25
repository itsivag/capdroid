// The buttons beside the phone.
import AppKit

/// A strip of buttons, one above the other. Drag it between them to move the window.
final class SideBar: NSVisualEffectView {
    static let width: CGFloat = 40, gap: CGFloat = 8   // the gap is between it and the phone
    private static let edge: CGFloat = 4, button: CGFloat = 32, between: CGFloat = 13

    private let groups: [[NSButton]]
    private var lines: [NSBox] = []

    /// Groups of buttons, with a line between two groups.
    init(_ groups: [[NSButton]]) {
        self.groups = groups
        super.init(frame: .zero)
        material = .titlebar
        state = .followsWindowActiveState
        wantsLayer = true
        layer?.cornerRadius = 10
        layer?.masksToBounds = true
        for button in groups.joined() {
            button.bezelStyle = .accessoryBarAction
            button.isBordered = true
            button.showsBorderOnlyWhileMouseInside = true
            button.symbolConfiguration = NSImage.SymbolConfiguration(pointSize: 15, weight: .regular)
            button.translatesAutoresizingMaskIntoConstraints = true
            addSubview(button)
        }
        for _ in groups.dropFirst() {
            let line = NSBox()
            line.boxType = .separator
            line.translatesAutoresizingMaskIntoConstraints = true
            lines.append(line)
            addSubview(line)
        }
        dim(false)
        setAccessibilityElement(true)
        setAccessibilityRole(.toolbar)
        setAccessibilityLabel("Phone")
    }
    required init?(coder: NSCoder) { fatalError() }

    /// As the title bar does in a window that is not in use.
    func dim(_ off: Bool) { groups.joined().forEach { $0.contentTintColor = ($0 as? SideBarButton)?.isOn == true ? .systemRed : off ? .tertiaryLabelColor : nil } }

    var height: CGFloat {
        2 * Self.edge + CGFloat(groups.joined().count) * Self.button + CGFloat(lines.count) * Self.between
    }

    override var isFlipped: Bool { true }
    override func layout() {
        super.layout()
        var y = Self.edge
        for (i, group) in groups.enumerated() {
            if i > 0 {
                lines[i - 1].frame = NSRect(x: 10, y: y + Self.between / 2 - 0.5, width: Self.width - 20, height: 1)
                y += Self.between
            }
            for button in group {
                button.frame = NSRect(x: Self.edge, y: y, width: Self.button, height: Self.button)
                y += Self.button
            }
        }
    }
}

/// Works with the first click, also while another app is in front, as the phone itself does.
final class SideBarButton: NSButton {
    var isOn = false    // red, because something goes on until it is clicked again
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }
}
