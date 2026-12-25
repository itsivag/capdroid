// Goes into the window's program for this test. The window never comes on the Mac's screen: the test sends it what the
// mouse and the keys would, and gets pictures of what it has drawn. A line in, a line out, at a socket.
import AppKit
import AVFoundation

enum Hook {
    static var window: NSWindow { NSApp.windows.first { $0 is PhoneWindow }! }
    static var phone: PhoneView { window.contentView as! PhoneView }
    static var desk: DesktopView { phone.subviews.compactMap { $0 as? DesktopView }.first! }
    static var pressed: NSView?

    static func start() {
        guard let path = ProcessInfo.processInfo.environment["APKBOX_HOOK"] else { return }
        Thread {
            var address = sockaddr_un()
            address.sun_family = sa_family_t(AF_UNIX)
            withUnsafeMutableBytes(of: &address.sun_path) { $0.copyBytes(from: path.utf8) }
            unlink(path)
            let door = socket(AF_UNIX, SOCK_STREAM, 0)
            _ = withUnsafePointer(to: &address) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { bind(door, $0, socklen_t(MemoryLayout<sockaddr_un>.size)) } }
            listen(door, 4)
            while case let fd = accept(door, nil, nil), fd >= 0 {
                let file = fdopen(fd, "r+")!
                while let line = readLine(from: file) {
                    let answer = DispatchQueue.main.sync { run(line.split(separator: " ").map(String.init)) }
                    fputs(answer + "\n", file)
                    fflush(file)
                }
                fclose(file)
            }
        }.start()
    }

    static func readLine(from file: UnsafeMutablePointer<FILE>) -> String? {
        var line: UnsafeMutablePointer<CChar>?, size = 0
        defer { free(line) }
        return getline(&line, &size, file) > 0 ? String(cString: line!).trimmingCharacters(in: .newlines) : nil
    }

    static func point(_ x: String, _ y: String) -> NSPoint { // display pixels to the window's points
        desk.convert(NSPoint(x: Double(x)! * desk.scale, y: Double(y)! * desk.scale), to: nil)
    }
    static func mouse(_ type: NSEvent.EventType, _ p: NSPoint, clicks: Int = 1) -> NSEvent {
        NSEvent.mouseEvent(with: type, location: p, modifierFlags: [], timestamp: ProcessInfo.processInfo.systemUptime, windowNumber: window.windowNumber,
                           context: nil, eventNumber: 0, clickCount: clicks, pressure: 1)!
    }

    static func run(_ w: [String]) -> String {
        guard NSApp.windows.contains(where: { $0 is PhoneWindow && $0.contentView is PhoneView }) else { return "not yet" }
        window.layoutIfNeeded()
        switch w[0] {
        case "down", "double", "right":
            let p = point(w[1], w[2]), event = mouse(w[0] == "right" ? .rightMouseDown : .leftMouseDown, p, clicks: w[0] == "double" ? 2 : 1)
            guard let view = phone.superview!.hitTest(phone.superview!.superview?.convert(p, from: nil) ?? p) else { return "nothing" }
            if let button = view as? NSButton { button.performClick(nil); pressed = nil; return "button \(button.toolTip ?? "")" }
            pressed = view
            if w[0] == "right" { view.rightMouseDown(with: event) } else { view.mouseDown(with: event) }
            return "\(type(of: view))"
        case "drag": pressed?.mouseDragged(with: mouse(.leftMouseDragged, point(w[1], w[2]))); return "ok"
        case "up": pressed?.mouseUp(with: mouse(.leftMouseUp, point(w[1], w[2]))); pressed = nil; return "ok"
        case "move": desk.mouseMoved(with: mouse(.mouseMoved, point(w[1], w[2]))); return "ok"
        case "wheel": // by this many steps, up if positive
            let p = point(w[1], w[2]), event = CGEvent(scrollWheelEvent2Source: nil, units: .line, wheelCount: 1, wheel1: Int32(w[3])!, wheel2: 0, wheel3: 0)!
            event.location = CGPoint(x: p.x, y: NSScreen.screens[0].frame.height - p.y) // an event of no window has the Mac's screen as its place
            phone.superview!.hitTest(phone.superview!.superview?.convert(p, from: nil) ?? p)?.scrollWheel(with: NSEvent(cgEvent: event)!)
            return "ok"
        case "key":
            let text = w.count > 2 ? w[2] : ""
            window.firstResponder?.keyDown(with: NSEvent.keyEvent(with: .keyDown, location: .zero, modifierFlags: [], timestamp: ProcessInfo.processInfo.systemUptime,
                windowNumber: window.windowNumber, context: nil, characters: text, charactersIgnoringModifiers: text, isARepeat: false, keyCode: UInt16(w[1])!)!)
            return "ok"
        case "menu":
            let title = w.dropFirst().joined(separator: " ")
            func find(_ menu: NSMenu) -> NSMenuItem? {
                menu.update()
                for item in menu.items { if item.title == title && item.submenu == nil { return item }; if let sub = item.submenu, let it = find(sub) { return it } }
                return nil
            }
            guard let item = find(NSApp.mainMenu!) else { return "no such item" }
            guard item.isEnabled else { return "off" }
            NSApp.sendAction(item.action!, to: item.target, from: item)
            return "ok"
        case "press": // a button beside the phone
            func buttons(_ view: NSView) -> [SideBarButton] { (view as? SideBarButton).map { [$0] } ?? view.subviews.flatMap(buttons) }
            guard let button = phone.sideBar.map(buttons)?.first(where: { $0.toolTip == w.dropFirst().joined(separator: " ") }) else { return "no such button" }
            button.performClick(nil)
            return "ok"
        case "place": // where the parts of the window are
            func buttons(_ view: NSView) -> [NSButton] { (view as? NSButton).map { [$0] } ?? view.subviews.flatMap(buttons) }
            func box(_ r: NSRect) -> [Double] { [r.minX, r.minY, r.width, r.height].map(Double.init) }
            let bar = phone.sideBar!, room = window.screen?.visibleFrame ?? NSScreen.main?.visibleFrame ?? .zero
            let all: [String: Any] = ["window": box(phone.bounds), "phone": box(phone.picture), "screen": box(phone.display), "bar": box(bar.frame),
                                      "buttons": buttons(bar).map { $0.toolTip ?? "" }, "inside": buttons(bar).allSatisfy { bar.bounds.contains($0.frame) },
                                      "title": window.title, "subtitle": window.subtitle, "room": box(room), "x": Double(window.frame.minX)]
            return String(decoding: try! JSONSerialization.data(withJSONObject: all), as: UTF8.self)
        case "movie": // FILE TIME PICTURE: what a recording has, and its picture at that time
            let movie = AVURLAsset(url: URL(fileURLWithPath: w[1].removingPercentEncoding!)), maker = AVAssetImageGenerator(asset: movie)
            guard let track = movie.tracks(withMediaType: .video).first, let reader = try? AVAssetReader(asset: movie) else { return "{}" }
            let output = AVAssetReaderTrackOutput(track: track, outputSettings: nil)
            reader.add(output)
            reader.startReading()
            var frames = 0
            while let sample = output.copyNextSampleBuffer() { frames += CMSampleBufferGetNumSamples(sample) }
            (maker.requestedTimeToleranceBefore, maker.requestedTimeToleranceAfter) = (.zero, .zero)
            let picture = try? maker.copyCGImage(at: CMTime(seconds: Double(w[2])!, preferredTimescale: 600), actualTime: nil)
            if let picture, let file = CGImageDestinationCreateWithURL(URL(fileURLWithPath: w[3]) as CFURL, "public.png" as CFString, 1, nil) {
                CGImageDestinationAddImage(file, picture, nil)
                CGImageDestinationFinalize(file)
            }
            let all: [String: Any] = ["seconds": movie.duration.seconds, "width": Double(track.naturalSize.width), "height": Double(track.naturalSize.height),
                                      "frames": frames, "sound": !movie.tracks(withMediaType: .audio).isEmpty, "picture": picture != nil]
            return String(decoding: try! JSONSerialization.data(withJSONObject: all), as: UTF8.self)
        case "quit": DispatchQueue.main.async { NSApp.terminate(nil) }; return "ok"
        case "width": // as if the user had given the window this width
            let scale = phone.scale(width: Double(w[1])!)
            window.setContentSize(phone.size(scale: scale))
            return "ok"
        case "state":
            let all: [[String: Any]] = desk.windows.map { it in
                ["app": it.instance, "title": it.title, "x": Double(it.frame.minX / desk.scale).rounded(), "y": Double(it.frame.minY / desk.scale).rounded(),
                 "width": Double(it.frame.width / desk.scale).rounded(), "height": Double(it.frame.height / desk.scale).rounded(),
                 "away": it.isAway, "shape": "\(it.shape)", "used": desk.focused === it, "covered": it.isCovered,
                 "picture": it.content.image.map { [$0.width, $0.height] } ?? []]
            }
            func find<T: NSView>(_ type: T.Type, in view: NSView) -> T? { view as? T ?? view.subviews.lazy.compactMap { find(type, in: $0) }.first }
            let small = find(PipView.self, in: phone).map { v in let r = v.convert(v.bounds, to: desk); return [r.minX, r.minY, r.width, r.height].map { Double($0 / desk.scale).rounded() } }
            let volume = find(VolumePanel.self, in: phone)
            let state: [String: Any] = ["small": small ?? [], "volume": volume.map { !$0.isHidden && $0.alphaValue > 0 } ?? false,
                                        "recents": find(Overview.self, in: phone)?.isOpen ?? false,
                                        "desk": !desk.isHidden, "windows": all, "title": window.title, "panel": desk.panel.map { [$0.x, $0.y, $0.width, $0.height] } ?? [],
                                        "typing": (window.firstResponder as? ScreenView).map { v in desk.windows.first { $0.content === v }?.instance ?? "home" } ?? "",
                                        "size": phone.device.name, "home": [desk.screen.image?.width ?? 0, desk.screen.image?.height ?? 0],
                                        "app": desk.screen.isDesk]
            return String(decoding: try! JSONSerialization.data(withJSONObject: state), as: UTF8.self)
        case "light": // how light this point of the desktop is, 0 to 255
            guard let image = desk.picture(), let c = CGContext(data: nil, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4, space: CGColorSpaceCreateDeviceRGB(),
                                                                bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return "-1" }
            c.draw(image, in: CGRect(x: -Double(w[1])!, y: Double(w[2])! + 1 - Double(image.height), width: Double(image.width), height: Double(image.height)))
            let p = c.data!.assumingMemoryBound(to: UInt8.self)
            return "\((Int(p[0]) + Int(p[1]) + Int(p[2])) / 3)"
        case "picture", "all": // of the desktop, or of the window
            var image: CGImage?
            if w[0] == "picture" { image = desk.picture() } else {
                let size = phone.bounds.size, c = CGContext(data: nil, width: Int(size.width * 2), height: Int(size.height * 2), bitsPerComponent: 8, bytesPerRow: 0,
                                                            space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
                c.translateBy(x: 0, y: size.height * 2)
                c.scaleBy(x: 2, y: -2)
                phone.layer!.render(in: c)
                image = c.makeImage()
            }
            guard let image, let file = CGImageDestinationCreateWithURL(URL(fileURLWithPath: w[1]) as CFURL, "public.png" as CFString, 1, nil) else { return "no picture" }
            CGImageDestinationAddImage(file, image, nil)
            return CGImageDestinationFinalize(file) ? "ok" : "not written"
        default: return "what?"
        }
    }
}
