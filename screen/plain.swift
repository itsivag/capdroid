// The skins that are drawn here, so that nothing has to be downloaded: the desktop, and a phone for who has no skins.
import CoreGraphics

enum Plain {
    /// A plain screen with a thin edge, or nil if this is the folder of a real skin.
    static func skin(_ folder: String, _ display: CGSize) -> Skin? {
        folder == "Desktop" || folder == "Phone" ? Skin(edge: folder == "Desktop" ? 14 : 10, display: display) : nil
    }
}

extension Skin {
    init?(edge: CGFloat, display: CGSize) {
        let inner = CGSize(width: min(display.width, display.height), height: max(display.width, display.height)) // a skin is upright
        let whole = CGSize(width: inner.width + 2 * edge, height: inner.height + 2 * edge)
        func picture(_ size: CGSize) -> CGImage? {
            guard let c = CGContext(data: nil, width: Int(size.width / 2), height: Int(size.height / 2), bitsPerComponent: 8, bytesPerRow: 0,
                                    space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
            c.scaleBy(x: 0.5, y: 0.5)
            let all = CGRect(origin: .zero, size: size)
            c.setFillColor(CGColor(gray: 0.24, alpha: 1))
            c.addPath(CGPath(roundedRect: all, cornerWidth: 34, cornerHeight: 34, transform: nil))
            c.fillPath()
            c.setFillColor(CGColor(gray: 0.05, alpha: 1))
            c.addPath(CGPath(roundedRect: all.insetBy(dx: 3, dy: 3), cornerWidth: 31, cornerHeight: 31, transform: nil))
            c.fillPath()
            return c.makeImage()
        }
        guard let back = picture(whole) else { return nil }
        (size, screen) = (whole, CGRect(origin: CGPoint(x: edge, y: edge), size: inner))
        (self.back, front) = (back, nil)
        (buttons, cutOut, corner) = ([], true, 20)
    }
}
