// Pictures of the phone's screen, and names for them and for recordings, saved where the Mac keeps its own.
import AppKit
import UniformTypeIdentifiers

enum Shot {
    /// The folder that macOS saves screenshots in: the desktop, unless the user chose another.
    static var folder: URL {
        if let chosen = UserDefaults(suiteName: "com.apple.screencapture")?.string(forKey: "location") {
            let url = URL(fileURLWithPath: (chosen as NSString).expandingTildeInPath)
            if (try? url.resourceValues(forKeys: [.isDirectoryKey]))?.isDirectory == true { return url }
        }
        return FileManager.default.urls(for: .desktopDirectory, in: .userDomainMask)[0]
    }

    static func save(_ image: CGImage, of title: String, in folder: URL) throws -> URL {
        let data = NSMutableData()
        guard let file = CGImageDestinationCreateWithData(data, UTType.png.identifier as CFString, 1, nil) else { throw CocoaError(.fileWriteUnknown) }
        CGImageDestinationAddImage(file, image, nil)
        guard CGImageDestinationFinalize(file) else { throw CocoaError(.fileWriteUnknown) }
        while true {
            let url = name(title, "png", in: folder)
            do {
                try data.write(to: url, options: .withoutOverwriting)
                return url
            } catch CocoaError.fileWriteFileExists {}
        }
    }

    /// A file that is not there yet, named after the title and the time.
    static func name(_ title: String, _ ending: String, in folder: URL) -> URL {
        let date = DateFormatter()
        date.locale = Locale(identifier: "en_US_POSIX")
        date.dateFormat = "yyyy-MM-dd 'at' HH.mm.ss"
        let name = title.replacingOccurrences(of: "/", with: "-").replacingOccurrences(of: ":", with: "-") + " " + date.string(from: Date())
        for n in 1... {
            let url = folder.appendingPathComponent(n == 1 ? "\(name).\(ending)" : "\(name) \(n).\(ending)")
            if !FileManager.default.fileExists(atPath: url.path) { return url }
        }
        fatalError()
    }
}

/// The new screenshot or recording in the corner of the phone's screen for a moment. Click it to see the file in the Finder.
final class Thumbnail: NSButton {
    private let file: URL

    init(_ picture: CGImage, _ what: String = "Screenshot", file: URL, in area: NSRect) {
        self.file = file
        super.init(frame: .zero)
        image = NSImage(cgImage: picture, size: NSSize(width: picture.width, height: picture.height))
        imageScaling = .scaleProportionallyUpOrDown
        isBordered = false
        title = ""
        imagePosition = .imageOnly
        toolTip = "Show in Finder"
        setAccessibilityLabel("\(what) saved. Show in Finder")
        refusesFirstResponder = true
        target = self
        action = #selector(show)
        wantsLayer = true
        layer?.cornerRadius = 8
        layer?.cornerCurve = .continuous
        layer?.masksToBounds = true
        layer?.borderWidth = 2
        layer?.borderColor = .white
        let part = min(area.width, area.height) * 0.28 / CGFloat(min(picture.width, picture.height))
        let size = NSSize(width: CGFloat(picture.width) * part, height: CGFloat(picture.height) * part), edge = min(area.width, area.height) * 0.05
        frame = NSRect(x: area.minX + edge, y: area.maxY - size.height - edge * 1.6, width: size.width, height: size.height)
    }
    required init?(coder: NSCoder) { fatalError() }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }

    @objc private func show() {
        NSWorkspace.shared.activateFileViewerSelecting([file])
        removeFromSuperview()
    }

    func leave(after seconds: TimeInterval) {
        DispatchQueue.main.asyncAfter(deadline: .now() + seconds) { [weak self] in
            NSAnimationContext.runAnimationGroup({ $0.duration = 0.25; self?.animator().alphaValue = 0 }, completionHandler: { self?.removeFromSuperview() })
        }
    }
}
