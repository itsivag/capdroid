// What shows while an app starts, as on Android 12 and later: its icon grows into a screen in the app's own colours, which
// opens up from the top once the app has drawn. The home screen reads the look from the app's theme (Splashes.java).
// The numbers are those of Android's window manager (SplashscreenContentDrawer, SplashScreenExitAnimationUtils).
import AppKit

/// How an app's splash looks, by day or by night.
struct SplashLook {
    var background: [Int]
    var frames: [CGImage] = []      // one, or an animation
    var duration = 0.0              // of the animation
    var size: CGFloat = 160         // of the icon, in dp
    var branding: CGImage?
    var isUpright = false           // the app only stands upright

    private struct File: Decodable {
        struct Look: Decodable { var background, icon: String; var branding: String?; var size: CGFloat; var frames, columns, ms: Int }
        var light, dark: Look
        var upright: Bool?
    }

    init(background: [Int], icon: CGImage?) {
        self.background = background
        frames = icon.map { [$0] } ?? []
    }

    /// nil if the home screen has not got to this app yet.
    init?(_ file: URL, night: Bool) {
        guard let data = try? Data(contentsOf: file), let both = try? JSONDecoder().decode(File.self, from: data) else { return nil }
        let look = night ? both.dark : both.light
        isUpright = both.upright == true
        guard let colour = Int(look.background.dropFirst(), radix: 16) else { return nil }
        func read(_ name: String) -> CGImage? {
            CGImageSourceCreateWithURL(file.deletingLastPathComponent().appendingPathComponent(name) as CFURL, nil)
                .flatMap { CGImageSourceCreateImageAtIndex($0, 0, nil) }
        }
        background = [colour >> 16 & 255, colour >> 8 & 255, colour & 255]
        size = look.size
        duration = Double(look.ms) / 1000
        branding = look.branding.flatMap(read)
        if let sheet = read(look.icon), look.columns > 0 {
            let side = sheet.width / look.columns
            frames = (0..<max(1, look.frames)).compactMap {
                sheet.cropping(to: CGRect(x: $0 % look.columns * side, y: $0 / look.columns * side, width: side, height: side))
            }
        }
    }
}

/// Android's PathInterpolator: how far along at a moment, both from 0 to 1.
private struct Curve {
    let x1, y1, x2, y2: CGFloat
    init(_ x1: CGFloat, _ y1: CGFloat, _ x2: CGFloat, _ y2: CGFloat) { (self.x1, self.y1, self.x2, self.y2) = (x1, y1, x2, y2) }

    func callAsFunction(_ x: CGFloat) -> CGFloat {
        if x <= 0 { return 0 }
        if x >= 1 { return 1 }
        func at(_ t: CGFloat, _ a: CGFloat, _ b: CGFloat) -> CGFloat { 3 * t * (1 - t) * ((1 - t) * a + t * b) + t * t * t }
        var low: CGFloat = 0, high: CGFloat = 1
        for _ in 0..<20 {
            let middle = (low + high) / 2
            if at(middle, x1, x2) < x { low = middle } else { high = middle }
        }
        return at((low + high) / 2, y1, y2)
    }
}

final class Splash: NSView {
    let instance: String?
    /// The colour that reads well on its bottom edge.
    let ink: NSColor
    private(set) var isOpen = false, isLeaving = false
    /// It has reached the edges of the screen.
    var covers = {}
    var isCovering: Bool { opened > 0.95 && left < 0.8 }

    private let look: SplashLook?           // nil: only a picture of the app, which is running already
    private let phone: ScreenView
    private let dp: CGFloat                 // the display's shorter side
    private let origin: CGRect?             // the icon on the home screen, in display pixels
    private let calm = NSWorkspace.shared.accessibilityDisplayShouldReduceMotion
    private let app = CALayer(), hole = CALayer()   // under the splash as it leaves: the app, and what it has yet to move over
    private let stage = CALayer(), page = CALayer(), icon = CALayer(), branding = CALayer(), launcherIcon = CALayer()
    private let status = StatusBar()
    private let shown = Date()
    private var opened: CGFloat = 0, left: CGFloat = 0   // how far along
    private var whenOpen: [() -> Void] = []

    /// `picture`: what the app looked like last, if it is running. `launcherIcon` lies at `origin`.
    init(_ instance: String?, title: String, look: SplashLook?, picture: CGImage?, launcherIcon: CGImage?, origin: CGRect?, over phone: ScreenView, dp: CGFloat) {
        self.instance = instance
        self.look = look
        self.phone = phone
        self.dp = dp
        self.origin = origin
        let edges = picture.map { ScreenView.Bars($0) }
        ink = ScreenView.Bars.ink(look?.background ?? edges?.below ?? [0, 0, 0])
        super.init(frame: phone.bounds)
        autoresizingMask = [.width, .height]
        wantsLayer = true
        layer?.masksToBounds = true
        status.tint = look.map { ScreenView.Bars.ink($0.background) } ?? edges?.inkAbove ?? .white
        status.icons = phone.status.icons
        addSubview(status)
        page.contents = picture
        page.backgroundColor = look.map { ScreenView.Bars.colour($0.background) }
        icon.contents = look?.frames.first
        branding.contents = look?.branding
        self.launcherIcon.contents = launcherIcon
        hole.backgroundColor = page.backgroundColor
        app.isHidden = true
        hole.isHidden = true
        stage.masksToBounds = true
        [icon, branding].forEach(page.addSublayer)
        [page, self.launcherIcon].forEach(stage.addSublayer)
        for (i, each) in [app, hole, stage].enumerated() { layer?.insertSublayer(each, at: UInt32(i)) }
        for each in [app, page, icon, branding, self.launcherIcon] {
            each.minificationFilter = .trilinear
            each.contentsGravity = .resizeAspect
        }
        setAccessibilityElement(true)
        setAccessibilityRole(.group)
        setAccessibilityLabel("Opening \(title)")
    }
    required init?(coder: NSCoder) { fatalError() }

    override var isFlipped: Bool { true }
    override func layout() { super.layout(); draw() }

    // MARK: Coming and going

    /// Grow out of the icon, or appear if there is none in sight. `at once`: it is the first thing on the screen.
    func open(atOnce: Bool = false) {
        play(max(look?.duration ?? 0, 0))
        let ease = Curve(0.2, 0, 0, 1)
        animate(atOnce ? 0 : origin != nil && !calm ? 0.4 : 0.15, { [unowned self] in
            let before = isCovering
            opened = ease($0)
            if isCovering && !before { covers() }
        }) { [weak self] in
            guard let self else { return }
            self.isOpen = true
            self.whenOpen.forEach { $0() }
            self.whenOpen = []
        }
    }

    func afterOpening(_ then: @escaping () -> Void) { if isOpen { then() } else { whenOpen.append(then) } }

    /// The app has drawn. Its icon may still move for a while, but the app does not wait for all of that.
    func leave(for picture: CGImage, ink: NSColor, started: @escaping () -> Void, done: @escaping () -> Void) {
        guard !isLeaving else { return }
        isLeaving = true
        latest = picture
        let ready = Date().timeIntervalSince(shown), moving = look?.duration ?? 0
        let least = moving <= ready || ready >= 0.5 ? ready : moving > 0.5 || ready < 0.4 ? 0.4 : 0.5
        DispatchQueue.main.asyncAfter(deadline: .now() + max(0, least - ready)) { [weak self] in
            guard let self, self.superview != nil else { return }
            self.app.contents = self.latest.flatMap(ScreenView.dressed)
            self.app.isHidden = false
            self.hole.isHidden = self.calm
            self.appInk = ink
            self.reveals = true
            started()
            self.animate(self.calm ? 0.15 : self.iconGone + Self.reveal, { [unowned self] in self.left = $0 }, done)
        }
    }

    /// What the app drew meanwhile.
    func update(_ picture: CGImage) {
        latest = picture
        guard reveals else { return }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        app.contents = ScreenView.dressed(picture)
        CATransaction.commit()
    }

    private var latest: CGImage?, reveals = false, appInk = NSColor.white
    private static let fade = 0.133, wait = 0.083, reveal = 0.266
    private var iconGone: Double { icon.contents == nil ? 0 : Self.wait }

    // MARK: Drawing

    private static let fading = Curve(0.15, 0, 1, 1), widening = Curve(0, 0, 0.4, 1), vanishing = Curve(0, 0, 0.8, 1), rising = Curve(0, 0, 0, 1)

    private func draw() {
        let full = phone.picture, unit = min(full.width, full.height) / dp
        guard full.width > 0, full.height > 0 else { return }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        defer { CATransaction.commit() }

        // Growing. The page is scaled to the stage, which cuts off the rest.
        var area = full
        if let origin, !calm, let size = phone.image.map({ CGSize(width: $0.width, height: $0.height) }), opened < 1 {
            let from = CGRect(x: full.minX + origin.minX * full.width / size.width, y: full.minY + origin.minY * full.height / size.height,
                              width: origin.width * full.width / size.width, height: origin.height * full.height / size.height)
            func mix(_ a: CGFloat, _ b: CGFloat) -> CGFloat { a + (b - a) * opened }
            area = CGRect(x: mix(from.minX, full.minX), y: mix(from.minY, full.minY), width: mix(from.width, full.width), height: mix(from.height, full.height))
            stage.cornerRadius = max(from.width / 2 * (1 - opened), 28 * unit * sin(.pi * opened))
            let side = from.width * (1 + opened)
            launcherIcon.frame = CGRect(x: (area.width - side) / 2, y: (area.height - side) / 2, width: side, height: side)
            launcherIcon.opacity = Float(1 - min(1, opened / 0.35))
            page.opacity = Float(launcherIcon.contents == nil ? 1 : min(1, opened / 0.15))
        } else {
            stage.cornerRadius = 0
            launcherIcon.opacity = 0
            page.opacity = Float(opened)
        }
        stage.frame = area
        let scale = max(area.width / full.width, area.height / full.height)
        page.setAffineTransform(.identity)
        page.bounds = CGRect(origin: .zero, size: full.size)
        page.position = CGPoint(x: area.width / 2, y: area.height / 2)
        page.setAffineTransform(CGAffineTransform(scaleX: scale, y: scale))
        let side = (look?.size ?? 0) * unit
        icon.frame = CGRect(x: (full.width - side) / 2, y: (full.height - side) / 2, width: side, height: side)
        branding.frame = CGRect(x: full.width / 2 - 100 * unit, y: full.height - 140 * unit, width: 200 * unit, height: 80 * unit)

        status.clock.stringValue = phone.status.clock.stringValue
        status.margin = phone.status.margin
        status.hole = phone.status.hole
        status.frame = phone.status.frame
        status.isHidden = area.minY > status.frame.midY || opened < 0.5

        // Leaving. The app comes up a little while the splash opens in a circle around the middle of the top edge.
        guard reveals else { return }
        if calm {
            app.frame = full
            stage.opacity = Float(1 - left)
            if left > 0.5 { status.tint = appInk; status.alphaValue = phone.status.alphaValue }
            return
        }
        let time = Double(left) * (iconGone + Self.reveal), shows = 1 - Self.fading(CGFloat(time / Self.fade))
        icon.opacity = Float(shows)
        branding.opacity = Float(shows)
        let part = CGFloat((time - iconGone) / Self.reveal), below = 20 * unit * (1 - Self.rising(part))
        if part > 0.25 { status.tint = appInk; status.alphaValue = phone.status.alphaValue } // the app shows there now
        app.frame = full.offsetBy(dx: 0, dy: below)
        hole.frame = CGRect(x: full.minX, y: full.minY, width: full.width, height: below)
        let radius = max(1, 1.25 * hypot(full.height, full.width / 2) * Self.widening(part))
        let gone = CGColor(gray: 0, alpha: 1 - Self.vanishing(part)), mask = (stage.mask as? CAGradientLayer) ?? CAGradientLayer()
        mask.type = .radial
        mask.frame = stage.bounds
        mask.colors = [gone, gone, CGColor(gray: 0, alpha: 1)]
        mask.locations = [0, 0.8, 1]
        mask.startPoint = CGPoint(x: 0.5, y: 0)
        mask.endPoint = CGPoint(x: 0.5 + radius / full.width, y: radius / full.height)
        stage.mask = mask
    }

    /// The app's own animated icon, once.
    private func play(_ duration: Double) {
        guard let frames = look?.frames, frames.count > 1 else { return }
        if calm { icon.contents = frames.last; return }
        let move = CAKeyframeAnimation(keyPath: "contents")
        move.values = frames
        move.calculationMode = .discrete
        move.duration = duration
        icon.contents = frames.last
        icon.add(move, forKey: "icon")
    }

    private var link: CADisplayLink?, begun = 0.0, lasts = 0.0
    private var step: (CGFloat) -> Void = { _ in }, end: () -> Void = {}

    /// macOS may stop the display link while the window is out of sight, so the end does not depend on it.
    private func animate(_ duration: Double, _ step: @escaping (CGFloat) -> Void, _ end: @escaping () -> Void) {
        link?.invalidate()
        (self.step, self.end, begun, lasts) = (step, end, CACurrentMediaTime(), duration)
        step(0)
        draw()
        if duration == 0 { finish(); return }
        link = displayLink(target: self, selector: #selector(tick))
        link?.add(to: .main, forMode: .common)
        let mine = begun
        DispatchQueue.main.asyncAfter(deadline: .now() + duration + 0.1) { [weak self] in
            if let self, self.link != nil, self.begun == mine { self.finish() }
        }
    }

    @objc private func tick(_ link: CADisplayLink) {
        let part = (CACurrentMediaTime() - begun) / lasts
        if part >= 1 { finish() } else { step(CGFloat(part)); draw() }
    }

    private func finish() {
        link?.invalidate()
        link = nil
        step(1)
        draw()
        let done = end
        end = {}
        done()
    }

    override func viewDidMoveToSuperview() { if superview == nil { link?.invalidate(); link = nil } }
}
