// The window's side, as far as it goes without a window: the hole in a skin's picture, the gesture for Back beside areas of the
// app, and the place of the three buttons.
import AppKit

final class PopUpArea: NSView {}    // skin.swift knows these by name only
final class Overview: NSView {}

var failures = 0
func check(_ what: String, _ good: Bool, _ seen: Any? = nil) {
    if !good { failures += 1 }
    print("\(good ? "pass" : "FAIL") window: \(what)" + (good ? "" : "  (\(seen ?? ""))"))
}

/// A skin's overlay: round corners, a thin line around the screen, and `parts`, with the origin at the top left.
func overlay(_ size: CGSize, _ parts: [CGRect], opaque: Bool = false) -> CGImage {
    let c = CGContext(data: nil, width: Int(size.width), height: Int(size.height), bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    let all = CGRect(origin: .zero, size: size)
    c.translateBy(x: 0, y: size.height)
    c.scaleBy(x: 1, y: -1)
    c.addRect(all)
    if !opaque { c.addPath(CGPath(roundedRect: all.insetBy(dx: 2, dy: 2), cornerWidth: 100, cornerHeight: 100, transform: nil)) }
    c.fillPath(using: .evenOdd)
    parts.forEach { c.fillEllipse(in: $0) }
    return c.makeImage()!
}
let tall = CGSize(width: 1440, height: 3120)
func near(_ a: CGRect?, _ b: CGRect) -> Bool { a.map { abs($0.minX - b.minX) < 3 && abs($0.minY - b.minY) < 3 && abs($0.maxX - b.maxX) < 3 && abs($0.maxY - b.maxY) < 3 } ?? false }
func hole(_ parts: CGRect..., opaque: Bool = false) -> CGRect? { Edges.hole(in: overlay(tall, parts, opaque: opaque)) }

let middle = CGRect(x: 680, y: 32, width: 80, height: 80)
check("a hole in the middle", near(hole(middle), middle), hole(middle))
check("one in a corner's reach", near(hole(CGRect(x: 90, y: 60, width: 80, height: 80)), CGRect(x: 90, y: 60, width: 80, height: 80)))
check("two side by side are one", near(hole(middle, CGRect(x: 800, y: 32, width: 80, height: 80)), CGRect(x: 680, y: 32, width: 200, height: 80)))
let notch = hole(CGRect(x: 1410, y: 1500, width: 60, height: 120))
check("a notch reaches to the edge", notch?.maxX == 1440 && abs(notch!.minX - 1410) < 3, notch)
check("no hole", hole() == nil)
check("a covered screen is not a hole", hole(opaque: true) == nil)
check("nor is something in the middle", hole(CGRect(x: 600, y: 1500, width: 80, height: 80)) == nil)
check("nor something large", hole(CGRect(x: 100, y: 40, width: 1200, height: 200)) == nil)
check("nor a hole with something else", hole(middle, CGRect(x: 600, y: 2990, width: 80, height: 80)) == nil)

let folder = FileManager.default.temporaryDirectory.appendingPathComponent("edges-\(getpid())")
try! FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
defer { try? FileManager.default.removeItem(at: folder) }
func save(_ image: CGImage, _ name: String) {
    let file = CGImageDestinationCreateWithURL(folder.appendingPathComponent(name) as CFURL, "public.png" as CFString, 1, nil)!
    CGImageDestinationAddImage(file, image, nil)
    CGImageDestinationFinalize(file)
}
save(overlay(tall, [middle]), "front.png")
save(overlay(CGSize(width: 1640, height: 3320), [], opaque: true), "back.png")
try! """
parts { portrait { background { image back.png } foreground { mask front.png } }  device { display { width 1440 height 3120 x 0 y 0 } } }
layouts { portrait { width 1640 height 3320 part1 { name portrait x 0 y 0 } part2 { name device x 100 y 100 } } }
""".write(to: folder.appendingPathComponent("layout"), atomically: true, encoding: .utf8)
let phone = CGSize(width: 720, height: 1560)
check("from a skin, in display pixels", near(Edges.hole(skin: folder.path, display: phone), CGRect(x: 340, y: 16, width: 40, height: 40)))
save(overlay(tall, [CGRect(x: 1410, y: 1500, width: 60, height: 120)]), "front.png")
let lying = Edges.hole(skin: folder.path, display: CGSize(width: 1560, height: 720))
check("of a tablet that lies", lying?.minY == 0 && abs(lying!.minX - 750) < 3 && abs(lying!.maxY - 15) < 3, lying)

// Touches on a phone whose picture is half as large as its display
let area = CGRect(x: 10, y: 20, width: 360, height: 780), unit: CGFloat = 0.875
func edge(_ x: CGFloat, _ y: CGFloat, _ kept: [CGRect] = [], gestures: Bool = true, away: [Edge] = [], display: CGSize = phone, in area: CGRect = area) -> Edge {
    Edges.edge(at: CGPoint(x: x, y: y), in: area, display: display, unit: unit, top: 63, gestures: gestures, kept: kept, lacks: { away.contains($0) })
}
let left = CGRect(x: 0, y: 400, width: 53, height: 200), full = CGRect(x: 0, y: 0, width: 53, height: 1560)
check("Back from the sides", edge(12, 300) == .left && edge(368, 300) == .right && edge(190, 300) == .none)
check("not where the app keeps it", edge(12, 20 + 210, [left]) == .none && edge(12, 20 + 290, [left]) == .none)
check("but beside, and on the other side", edge(12, 20 + 190, [left]) == .left && edge(12, 20 + 310, [left]) == .left && edge(368, 20 + 250, [left]) == .right)
check("the top and the bottom are never the app's", edge(12, 25, [full]) == .top && edge(12, 795, [full]) == .bottom && edge(12, 400, [full]) == .none)
check("buttons have no gestures", edge(12, 300, gestures: false) == .none && edge(190, 795, gestures: false) == .none && edge(190, 795, gestures: false, away: [.bottom, .right]) == .bottom)
let flat = CGSize(width: 1560, height: 720), wide = CGRect(x: 0, y: 0, width: 780, height: 360)
check("lying, the hidden buttons come from the right", edge(778, 200, gestures: false, away: [.bottom, .right], display: flat, in: wide) == .right
      && edge(400, 358, gestures: false, away: [.bottom, .right], display: flat, in: wide) == .none && edge(778, 200, gestures: false, display: flat, in: wide) == .none)
check("a tablet's buttons stay below", !Edges.buttonsAtSide(CGSize(width: 2014, height: 1260)) && Edges.buttonsAtSide(flat) && !Edges.buttonsAtSide(phone))

// The bar itself
let names = ["back", "home", "recent"], buttons = names.map { NSButton(title: $0, target: nil, action: nil) }
let bar = NavigationBar(buttons, showsButtons: true)
func order(_ key: (NSRect) -> CGFloat) -> [String] { buttons.sorted { key($0.convert($0.bounds, to: bar)) < key($1.convert($1.bounds, to: bar)) }.map(\.title) }
func place(_ frame: CGRect, atSide: Bool) { bar.atSide = atSide; bar.frame = frame; bar.layoutSubtreeIfNeeded() }
place(Edges.bar(CGRect(x: 0, y: 0, width: 360, height: 780), height: 42, atSide: false), atSide: false)
check("the bar is below", bar.frame == CGRect(x: 0, y: 738, width: 360, height: 42) && order(\.midX) == names, bar.frame)
place(Edges.bar(wide, height: 42, atSide: true), atSide: true)
check("lying, it is on the right, with Back below", bar.frame == CGRect(x: 738, y: 0, width: 42, height: 360) && order { -$0.midY } == names, order { -$0.midY })
let sizes = buttons.map { $0.frame.size }
check("and its buttons share it", sizes.allSatisfy { abs($0.height - 120) < 12 && abs($0.width - 42) < 1 }, sizes)
place(CGRect(x: 0, y: 738, width: 360, height: 42), atSide: false)
check("and back", order(\.midX) == names && buttons.allSatisfy { abs($0.frame.height - 42) < 1 && $0.frame.width > 100 }, buttons.map(\.frame))

// The whole phone, not in a window
save(overlay(tall, [middle]), "front.png")
let device = Device(folder: folder.path, display: phone)!, screen = NSView()
place(.zero, atSide: false)
let view = PhoneView(device, onScreen: [screen], bar: bar) { _ in }
func lay(turned: Bool) {
    view.turned = turned
    view.frame = CGRect(origin: .zero, size: view.size(scale: 0.25))
    view.needsLayout = true
    view.layoutSubtreeIfNeeded()
}
lay(turned: false)
check("a standing phone has its buttons below", abs(bar.frame.maxY - screen.frame.maxY) < 1 && abs(bar.frame.width - screen.frame.width) < 1 && abs(bar.frame.height - 42) < 1, (bar.frame, screen.frame))
lay(turned: true)
check("a lying one on the right", abs(bar.frame.maxX - screen.frame.maxX) < 1 && abs(bar.frame.height - screen.frame.height) < 1 && abs(bar.frame.width - 42) < 1, (bar.frame, screen.frame))
bar.showsButtons = false
lay(turned: true)
check("the handle is always below", abs(bar.frame.maxY - screen.frame.maxY) < 1 && abs(bar.frame.width - screen.frame.width) < 1 && abs(bar.frame.height - 21) < 1, (bar.frame, screen.frame))
exit(failures == 0 ? 0 : 1)
