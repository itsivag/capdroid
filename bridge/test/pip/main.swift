// The small picture in the window, as far as it goes without one.
import AppKit

var failures = 0
func check(_ what: String, _ good: Bool, _ seen: Any? = nil) {
    if !good { failures += 1 }
    print("\(good ? "pass" : "FAIL") window: \(what)" + (good ? "" : "  (\(seen ?? ""))"))
}
func picture(_ w: Int, _ h: Int) -> CGImage {
    CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!.makeImage()!
}
let area = CGRect(x: 0, y: 32, width: 360, height: 700)
let icon = NSBitmapImageRep(cgImage: picture(64, 64)).representation(using: .png, properties: [:])!.base64EncodedString()
func pip(_ w: Int, _ h: Int, _ titles: [String] = []) -> Pip {
    let actions = titles.map { "{\"title\":\"\($0)\",\"enabled\":\($0 != "Off"),\"icon\":\"\(icon)\"}" }.joined(separator: ",")
    return try! JSONDecoder().decode(Pip.self, from: Data("{\"instance\":\"a\",\"width\":\(w),\"height\":\(h),\"actions\":[\(actions)]}".utf8))
}

check("rests at the nearer side", Pip.rest(CGRect(x: 100, y: 300, width: 100, height: 60), in: area, margin: 10).minX == 10 && Pip.rest(CGRect(x: 180, y: 300, width: 100, height: 60), in: area, margin: 10).maxX == 350)
check("clear of the bars", Pip.rest(CGRect(x: 0, y: -50, width: 100, height: 60), in: area, margin: 10).minY == 42 && Pip.rest(CGRect(x: 0, y: 900, width: 100, height: 60), in: area, margin: 10).maxY == 722)

let view = PipView(pip(432, 243, ["Play", "Off"]))
var done: [String] = []
view.open = { done.append("open") }
view.close = { done.append("close") }
view.press = { done.append("press \($0)") }
view.place(in: area, scale: 0.5, unit: 0.875)
view.layoutSubtreeIfNeeded()
check("begins at the bottom right", view.frame == CGRect(x: 360 - 14 - 216, y: 732 - 14 - 121.5, width: 216, height: 121.5), view.frame)
view.image = picture(720, 1560)
check("does not show a picture from before", view.isHidden)
view.image = picture(432, 243)
check("shows the small one", !view.isHidden && view.buttons.allSatisfy(\.isHidden))
view.controls(true)
check("its buttons are inside, and apart", view.buttons.count == 3 && view.buttons.allSatisfy { !$0.isHidden && view.bounds.contains($0.frame) } && !view.buttons[1].frame.intersects(view.buttons[2].frame), view.buttons.map(\.frame))
check("one of them is off", view.buttons.map(\.isEnabled) == [true, true, false])
view.buttons.forEach { $0.performClick(nil) }
check("they do what they say", done == ["close", "press 0"], done)

func mouse(_ type: NSEvent.EventType, _ x: CGFloat, _ y: CGFloat) -> NSEvent {
    NSEvent.mouseEvent(with: type, location: NSPoint(x: x, y: y), modifierFlags: [], timestamp: 0, windowNumber: 0, context: nil, eventNumber: 0, clickCount: 1, pressure: 1)!
}
done = []
view.mouseDown(with: mouse(.leftMouseDown, 200, 100)); view.mouseUp(with: mouse(.leftMouseUp, 201, 100))
check("a click opens it", done == ["open"], done)
let was = view.frame.origin
view.mouseDown(with: mouse(.leftMouseDown, 200, 100)); view.mouseDragged(with: mouse(.leftMouseDragged, 180, 300))
check("it follows the pointer", view.frame.origin == CGPoint(x: was.x - 20, y: was.y - 200) && done == ["open"], view.frame)
view.mouseUp(with: mouse(.leftMouseUp, 180, 300))
check("which does not open it", done == ["open"], done)

view.frame.origin = CGPoint(x: 14, y: 300)
let middle = view.frame.midY
view.change(pip(229, 458))
view.place(in: area, scale: 0.5, unit: 0.875)
check("a new shape stays at its side", view.frame.size == CGSize(width: 114.5, height: 229) && view.frame.minX == 14 && abs(view.frame.midY - middle) < 1 && view.buttons.count == 1, view.frame)
exit(failures == 0 ? 0 : 1)
