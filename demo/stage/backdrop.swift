// A plain backdrop over everything else on the screen, behind the windows of the demo. Ends with SIGTERM.
import AppKit
final class Back: NSWindow { override var canBecomeKey: Bool { false }; override var canBecomeMain: Bool { false } }
final class Fill: NSView {
    override func draw(_ r: NSRect) { NSGradient(starting: NSColor(srgbRed: 0.80, green: 0.88, blue: 0.98, alpha: 1), ending: NSColor(srgbRed: 0.72, green: 0.90, blue: 0.80, alpha: 1))!.draw(in: bounds, angle: -50) }
    override func shouldDelayWindowOrdering(for event: NSEvent) -> Bool { true }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }
    override func mouseDown(with event: NSEvent) { NSApp.preventWindowOrdering() }   // stays behind, and nothing below it gets the click
}
/// A file as on the desktop, to drag onto a phone: backdrop FILE X Y
final class File: NSView, NSDraggingSource {
    let url: URL
    init(_ path: String, _ x: CGFloat, _ y: CGFloat) {
        url = URL(fileURLWithPath: path); super.init(frame: NSRect(x: x - 60, y: NSScreen.main!.frame.height - y - 60, width: 120, height: 120))
    }
    required init?(coder: NSCoder) { fatalError() }
    private var icon: NSImage { NSWorkspace.shared.icon(forFile: url.path) }
    override func draw(_ r: NSRect) {
        icon.draw(in: NSRect(x: 24, y: 34, width: 72, height: 72))
        let style = NSMutableParagraphStyle(); style.alignment = .center
        (url.lastPathComponent as NSString).draw(in: NSRect(x: 0, y: 8, width: 120, height: 20), withAttributes: [.font: NSFont.systemFont(ofSize: 13, weight: .medium), .paragraphStyle: style, .foregroundColor: NSColor(white: 0.12, alpha: 1)])
    }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }
    override func shouldDelayWindowOrdering(for event: NSEvent) -> Bool { true }
    override func mouseDown(with event: NSEvent) { NSApp.preventWindowOrdering() }
    override func mouseDragged(with event: NSEvent) {
        let item = NSDraggingItem(pasteboardWriter: url as NSURL); item.setDraggingFrame(NSRect(x: 24, y: 34, width: 72, height: 72), contents: icon)
        beginDraggingSession(with: [item], event: event, source: self)
    }
    func draggingSession(_ s: NSDraggingSession, sourceOperationMaskFor c: NSDraggingContext) -> NSDragOperation { .copy }
    func draggingSession(_ s: NSDraggingSession, endedAt p: NSPoint, operation: NSDragOperation) { FileHandle.standardError.write("dropped at \(p): \(operation.rawValue)\n".data(using: .utf8)!) }
}
let app = NSApplication.shared; app.setActivationPolicy(.accessory)
let w = Back(contentRect: NSScreen.main!.frame, styleMask: .borderless, backing: .buffered, defer: false)
w.title = "Backdrop"; w.contentView = Fill(); w.collectionBehavior = [.stationary, .ignoresCycle]; w.hasShadow = false
let a = CommandLine.arguments
if a.count > 3 { w.contentView!.addSubview(File(a[1], Double(a[2])!, Double(a[3])!)) }
w.orderFrontRegardless(); app.run()
