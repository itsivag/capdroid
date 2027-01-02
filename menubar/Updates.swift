// Finds a newer CapDroid on GitHub, checks it and puts it in the place of this one. Menus and dialogs are in main.swift.
// Everything here waits for its result, so call it outside the main thread.
import CryptoKit
import Foundation

struct Release {
    let version: String, file: URL, size: Int, sha256: String
    var page: URL { Updates.page(version) }
}

struct UpdateProblem: LocalizedError {
    let errorDescription: String?
    var byHand = false      // the user can still replace the app
    init(_ text: String, byHand: Bool = false) { errorDescription = text; self.byHand = byHand }
}

enum Updates {
#if TEST_UPDATES    // only in builds for tests: made-up releases in a folder
    static let latest = URL(string: ProcessInfo.processInfo.environment["CAPDROID_TEST_RELEASE"]!)!
    static let files = latest.deletingLastPathComponent().absoluteString
    /// A test must never open the phone of the person at this Mac: the new app gets the same surroundings, or it does not start.
    static let reopening = ["-n"] + ["HOME", "CFFIXED_USER_HOME", "CAPDROID_TEST_RELEASE", "ANDROID_ADB_SERVER_PORT", "CAPDROID_ENGINE"].flatMap {
        ["--env", "\($0)=\(ProcessInfo.processInfo.environment[$0] ?? "")"]
    }
#else
    static let reopening: [String] = []
    static let latest = URL(string: "https://api.github.com/repos/itsivag/capdroid/releases/latest")!
    static let files = "https://github.com/itsivag/capdroid/releases/download/"
#endif
    static let identifier = "dev.apkbox.home"
    static let limit = 1_000_000_000    // in 1.22.7 it is 200 MB, so more than that has to be installed by hand from there

    static func page(_ version: String) -> URL { URL(string: "https://github.com/itsivag/capdroid/releases/tag/v\(version)")! }

    /// 1.22.7 as numbers. Nil for anything else, such as 1.22, the version of a build from source.
    static func numbers(_ version: String) -> [Int]? {
        let parts = version.split(separator: ".", omittingEmptySubsequences: false)
        let numbers = parts.compactMap { part in part.allSatisfy { ("0"..."9").contains($0) } ? Int(part) : nil }
        return parts.count == 3 && numbers.count == 3 ? numbers : nil
    }

    static func isNewer(_ version: String, than current: String) -> Bool {
        guard let new = numbers(version), let old = numbers(current) else { return false }
        return old.lexicographicallyPrecedes(new)
    }

    /// The latest release, whether or not it is newer.
    static func look() throws -> Release {
        let file = try fetch(latest, limit: 5_000_000)
        defer { try? FileManager.default.removeItem(at: file) }
        guard let release = try? JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any],
              let tag = release["tag_name"] as? String, tag.hasPrefix("v"), numbers(String(tag.dropFirst())) != nil
        else { throw UpdateProblem("GitHub gave an answer that CapDroid does not understand.") }
        let version = String(tag.dropFirst())
        guard let asset = (release["assets"] as? [[String: Any]])?.first(where: { $0["name"] as? String == "CapDroid-\(version).dmg" }),
              let address = asset["browser_download_url"] as? String, address.hasPrefix(files), let url = URL(string: address),
              let size = asset["size"] as? Int, (1...limit).contains(size),
              let digest = asset["digest"] as? String, digest.hasPrefix("sha256:")
        else { throw UpdateProblem("CapDroid \(version) has no download that CapDroid can check.", byHand: true) }
        return Release(version: version, file: url, size: size, sha256: String(digest.dropFirst(7)).lowercased())
    }

    /// Why this app cannot be replaced where it is, or nil.
    static func obstacle(_ app: URL) -> UpdateProblem? {
        let path = app.resolvingSymlinksInPath().path
        if path.contains("/AppTranslocation/") || path.hasPrefix("/Volumes/") {
            return UpdateProblem("CapDroid can only update itself in the Applications folder. Move it there, or get the new version by hand.", byHand: true)
        }
        let files = FileManager.default
        return files.isWritableFile(atPath: path) && files.isWritableFile(atPath: app.deletingLastPathComponent().path) ? nil
            : UpdateProblem("CapDroid may not change the folder that it is in.", byHand: true)
    }

    /// Downloads and checks a release. Returns the new app, in a folder of its own on the disk of the old one. Changes nothing else.
    static func prepare(_ release: Release, for app: URL) throws -> URL {
        if let problem = obstacle(app) { throw problem }
        let files = FileManager.default
        let image = try fetch(release.file, limit: release.size)
        defer { try? files.removeItem(at: image) }
        let data = try Data(contentsOf: image, options: .mappedIfSafe)
        guard data.count == release.size, SHA256.hash(data: data).map({ String(format: "%02x", $0) }).joined() == release.sha256
        else { throw UpdateProblem("The download is damaged: its checksum is not the one on GitHub.") }

        let mount = files.temporaryDirectory.appendingPathComponent("capdroid-update-\(UUID().uuidString)")
        try files.createDirectory(at: mount, withIntermediateDirectories: true)
        defer { try? files.removeItem(at: mount) }
        guard run("/usr/bin/hdiutil", "attach", "-quiet", "-nobrowse", "-noautoopen", "-readonly", "-mountpoint", mount.path, image.path)
        else { throw UpdateProblem("macOS cannot open the download.") }
        defer { if !run("/usr/bin/hdiutil", "detach", "-quiet", mount.path) { run("/usr/bin/hdiutil", "detach", "-quiet", "-force", mount.path) } }

        let folder = try files.url(for: .itemReplacementDirectory, in: .userDomainMask, appropriateFor: app, create: true)
        do {
            let new = folder.appendingPathComponent("CapDroid.app")
            try files.copyItem(at: mount.appendingPathComponent("CapDroid.app"), to: new)
            try check(new, version: release.version)
            return new
        } catch {
            try? files.removeItem(at: folder)
            throw error
        }
    }

    /// Whether this is the CapDroid that was announced, whole, and for this macOS.
    static func check(_ app: URL, version: String) throws {
        let info = NSDictionary(contentsOf: app.appendingPathComponent("Contents/Info.plist")) as? [String: Any] ?? [:]
        guard info["CFBundleIdentifier"] as? String == identifier, info["CFBundleShortVersionString"] as? String == version
        else { throw UpdateProblem("The download is not CapDroid \(version).") }
        guard run("/usr/bin/codesign", "--verify", "--deep", "--strict", app.path)
        else { throw UpdateProblem("The download is damaged: its signature does not match.") }
        let needs = (info["LSMinimumSystemVersion"] as? String ?? "14.0").split(separator: ".").compactMap { Int($0) } + [0, 0, 0]
        guard ProcessInfo.processInfo.isOperatingSystemAtLeast(.init(majorVersion: needs[0], minorVersion: needs[1], patchVersion: needs[2]))
        else { throw UpdateProblem("CapDroid \(version) needs macOS \(info["LSMinimumSystemVersion"] ?? "")." ) }
    }

    /// Swaps the apps, so that there is a whole one at each moment. If it fails, the old one is still there.
    static func install(_ new: URL, over app: URL) throws {
        defer { discard(new) }
        do {
            _ = try FileManager.default.replaceItemAt(app, withItemAt: new, options: .usingNewMetadataOnly)
        } catch {
            throw UpdateProblem("macOS did not let CapDroid replace itself: \(error.localizedDescription)", byHand: true)
        }
    }

    static func discard(_ new: URL) { try? FileManager.default.removeItem(at: new.deletingLastPathComponent()) }

    /// Downloads to a temporary file. Says nothing about the user or the Mac.
    private static func fetch(_ url: URL, limit: Int) throws -> URL {
        let settings = URLSessionConfiguration.ephemeral
        settings.timeoutIntervalForRequest = 20
        settings.timeoutIntervalForResource = 3600
        settings.httpAdditionalHeaders = ["User-Agent": "CapDroid"]
        let session = URLSession(configuration: settings), done = DispatchSemaphore(value: 0)
        defer { session.invalidateAndCancel() }
        var result: Result<URL, Error> = .failure(UpdateProblem("The download did not finish."))
        session.downloadTask(with: url) { file, response, error in
            defer { done.signal() }
            if let error { result = .failure(UpdateProblem("CapDroid cannot reach GitHub: \(error.localizedDescription)")); return }
            if let status = (response as? HTTPURLResponse)?.statusCode, status != 200 {
                result = .failure(UpdateProblem(status == 403 || status == 429 ? "GitHub wants CapDroid to wait before it asks again. Try later."
                    : "GitHub did not give an answer (\(status)).")); return
            }
            guard let file else { return }
            let kept = FileManager.default.temporaryDirectory.appendingPathComponent("capdroid-update-\(UUID().uuidString).dmg")
            result = Result {   // the file is gone once this returns
                let size = try FileManager.default.attributesOfItem(atPath: file.path)[.size] as? Int ?? .max
                guard size <= limit else { throw UpdateProblem("The download is damaged: it is too large.") }
                try FileManager.default.moveItem(at: file, to: kept)
                return kept
            }
        }.resume()
        done.wait()
        return try result.get()
    }

    @discardableResult
    private static func run(_ tool: String, _ words: String...) -> Bool {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: tool)
        process.arguments = words
        process.standardInput = FileHandle.nullDevice
        process.standardOutput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice
        guard (try? process.run()) != nil else { return false }
        process.waitUntilExit()
        return process.terminationStatus == 0
    }
}
