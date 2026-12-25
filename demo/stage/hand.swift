// The hand in the demo videos: moves the real mouse smoothly, presses keys, and finds and places windows.
// hand check | windows | place PID INDEX X Y W H | play   (play reads one action per line; coordinates are screen points)
//   move X Y [S] · click [X Y] · double X Y · right X Y · drag X1 Y1 X2 Y2 [S] [HOLD] · key CMD+N · type TEXT · wait S
// play writes one JSON line per action, with the time in ms since 1970, for OpenScreen's setPointerTrack.
import AppKit
import ApplicationServices

setvbuf(stdout, nil, _IOLBF, 0)
let source = CGEventSource(stateID: .hidSystemState)
func at() -> CGPoint { CGEvent(source: nil)!.location }
func nap(_ s: Double) { usleep(UInt32(max(0, s) * 1_000_000)) }
func send(_ type: CGEventType, _ p: CGPoint, _ button: CGMouseButton = .left, clicks: Int64 = 1) {
    let e = CGEvent(mouseEventSource: source, mouseType: type, mouseCursorPosition: p, mouseButton: button)!
    e.setIntegerValueField(.mouseEventClickState, value: clicks)
    e.post(tap: .cghidEventTap)
}
/// A real click also makes its app the active one; macOS does not do that for a scripted one.
func activate(at p: CGPoint) {
    for w in CGWindowListCopyWindowInfo([.optionOnScreenOnly, .excludeDesktopElements], kCGNullWindowID) as! [[String: Any]] where w[kCGWindowLayer as String] as? Int == 0 {
        let b = w[kCGWindowBounds as String] as! [String: Double]
        guard CGRect(x: b["X"]!, y: b["Y"]!, width: b["Width"]!, height: b["Height"]!).contains(p) else { continue }
        if let app = NSRunningApplication(processIdentifier: w[kCGWindowOwnerPID as String] as! pid_t), app.activationPolicy == .regular { app.activate(); nap(0.12) }
        return
    }
}
func note(_ what: String, _ p: CGPoint, click: Bool = false) {
    print("{\"at\":\(Int(Date().timeIntervalSince1970 * 1000)),\"do\":\"\(what)\",\"x\":\(Int(p.x)),\"y\":\(Int(p.y)),\"click\":\(click)}")
}
/// Starts and ends slowly, like a hand.
func glide(to end: CGPoint, _ seconds: Double, _ type: CGEventType = .mouseMoved) {
    let start = at(), began = Date()
    while true {
        let t = min(1, Date().timeIntervalSince(began) / max(seconds, 0.01)), e = t * t * t * (t * (6 * t - 15) + 10)
        send(type, CGPoint(x: start.x + (end.x - start.x) * e, y: start.y + (end.y - start.y) * e))
        if t >= 1 { return }
        nap(1.0 / 120)
    }
}
func press(_ p: CGPoint, _ button: CGMouseButton = .left, times: Int64 = 1) {
    let (down, up): (CGEventType, CGEventType) = button == .left ? (.leftMouseDown, .leftMouseUp) : (.rightMouseDown, .rightMouseUp)
    for n in 1...times { send(down, p, button, clicks: n); nap(0.06); send(up, p, button, clicks: n); nap(0.05) }
}
let codes: [String: CGKeyCode] = ["1": 18, "2": 19, "3": 20, "4": 21, "5": 23, "N": 45, "S": 1, "R": 15, "L": 37, "W": 13, "ENTER": 36, "ESC": 53, "SPACE": 49, "DELETE": 51, "LEFT": 123, "RIGHT": 124, "UP": 126, "DOWN": 125]
func key(_ name: String) {
    let parts = name.uppercased().split(separator: "+").map(String.init)
    guard let code = codes[parts.last!] else { fputs("unknown key \(name)\n", stderr); exit(2) }
    var flags: CGEventFlags = []
    for p in parts.dropLast() { flags.insert(["CMD": .maskCommand, "SHIFT": .maskShift, "ALT": .maskAlternate, "CTRL": .maskControl][p] ?? []) }
    for down in [true, false] { let e = CGEvent(keyboardEventSource: source, virtualKey: code, keyDown: down)!; e.flags = flags; e.post(tap: .cghidEventTap); nap(0.04) }
}
func type(_ text: String) {
    for c in text {
        let units = Array(String(c).utf16)
        for down in [true, false] {
            let e = CGEvent(keyboardEventSource: source, virtualKey: 0, keyDown: down)!
            e.keyboardSetUnicodeString(stringLength: units.count, unicodeString: units); e.flags = []; e.post(tap: .cghidEventTap)
        }
        nap(Double.random(in: 0.025...0.06))
    }
}

let args = Array(CommandLine.arguments.dropFirst())
switch args.first {
case "check":
    print("accessibility \(AXIsProcessTrusted())  screen recording \(CGPreflightScreenCaptureAccess())  screen \(NSScreen.main!.frame.size) usable \(NSScreen.main!.visibleFrame)")
case "windows":
    for w in CGWindowListCopyWindowInfo([.optionOnScreenOnly, .excludeDesktopElements], kCGNullWindowID) as! [[String: Any]] where w[kCGWindowLayer as String] as? Int == 0 {
        let b = w[kCGWindowBounds as String] as! [String: Double]
        print(w[kCGWindowOwnerPID as String]!, w[kCGWindowNumber as String]!, Int(b["X"]!), Int(b["Y"]!), Int(b["Width"]!), Int(b["Height"]!), w[kCGWindowOwnerName as String] ?? "", "|", w[kCGWindowName as String] ?? "", separator: "\t")
    }
case "front":    // front [PID]: which app is active, after making this one so
    if args.count > 1 { NSRunningApplication(processIdentifier: pid_t(args[1])!)?.activate(); nap(0.3) }
    print(NSWorkspace.shared.frontmostApplication?.processIdentifier ?? 0)
case "place":
    let n = args.dropFirst().compactMap { Double($0) }
    var list: CFTypeRef?
    AXUIElementCopyAttributeValue(AXUIElementCreateApplication(pid_t(n[0])), kAXWindowsAttribute as CFString, &list)
    guard let windows = list as? [AXUIElement], windows.count > Int(n[1]) else { fputs("no such window, or no Accessibility permission\n", stderr); exit(1) }
    var p = CGPoint(x: n[2], y: n[3]), s = CGSize(width: n[4], height: n[5])
    let w = windows[Int(n[1])]
    AXUIElementSetAttributeValue(w, kAXPositionAttribute as CFString, AXValueCreate(.cgPoint, &p)!)
    AXUIElementSetAttributeValue(w, kAXSizeAttribute as CFString, AXValueCreate(.cgSize, &s)!)
    AXUIElementSetAttributeValue(w, kAXPositionAttribute as CFString, AXValueCreate(.cgPoint, &p)!)
    AXUIElementPerformAction(w, kAXRaiseAction as CFString)
case "play":
    guard AXIsProcessTrusted() else { fputs("needs the Accessibility permission\n", stderr); exit(1) }
    while let line = readLine() {
        let words = line.split(separator: " ", maxSplits: 1).map(String.init)
        guard let verb = words.first, !verb.hasPrefix("#") else { continue }
        let rest = words.count > 1 ? words[1] : "", n = rest.split(separator: " ").compactMap { Double($0) }
        func p(_ i: Int) -> CGPoint { CGPoint(x: n[i], y: n[i + 1]) }
        switch verb {
        case "move": glide(to: p(0), n.count > 2 ? n[2] : 0.6); note("move", at())
        case "click", "right", "double":
            if n.count > 1 { glide(to: p(0), 0.6); nap(0.15) }
            activate(at: at()); note(verb, at(), click: true); press(at(), verb == "right" ? .right : .left, times: verb == "double" ? 2 : 1)
        case "drag":
            glide(to: p(0), 0.6); activate(at: p(0)); nap(0.1); note("drag", at(), click: true)
            send(.leftMouseDown, p(0)); nap(0.05); glide(to: p(2), n.count > 4 ? n[4] : 0.5, .leftMouseDragged)
            // A held hand still trembles; without that, the window below never hears that something is over it.
            if n.count > 5 { let end = Date().addingTimeInterval(n[5]); var k = 0; while Date() < end { k += 1; send(.leftMouseDragged, CGPoint(x: p(2).x + CGFloat(k % 2), y: p(2).y)); nap(0.03) } }
            send(.leftMouseUp, p(2)); note("drop", at())
        case "key": note("key " + rest, at()); key(rest)
        case "type": note("type", at()); type(rest)
        case "wait": nap(n[0])
        case "sync": print("synced")
        default: fputs("unknown action \(verb)\n", stderr); exit(2)
        }
    }
default: fputs("hand check | windows | place | play\n", stderr); exit(2)
}
