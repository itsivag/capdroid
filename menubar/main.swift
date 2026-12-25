// The menu bar icon of "menubar/CapDroid.app": opens, shows and closes the phone without a terminal.
// Runs the copy of capdroid in the app's own Resources folder.
import AppKit
import ServiceManagement

final class Launcher: NSObject, NSApplicationDelegate, NSMenuDelegate {
    private var icon: NSStatusItem!
    private var phone: Process?     // `capdroid home`, if we started it
    private var closing = false
    private var started = Date()
    /// Whether the phone was up for a while, so that a problem did not come from opening it.
    private var opened: Bool { Date().timeIntervalSince(started) > 60 }
    private let folder = URL(fileURLWithPath: ProcessInfo.processInfo.environment["APKBOX_HOME"] ?? NSHomeDirectory() + "/.apkbox")
    private lazy var state = folder.appendingPathComponent("home")
    private var changingMicroG = false  // perhaps downloading it
    private var reopen = false          // once it has closed

    func applicationDidFinishLaunching(_ note: Notification) {
        icon = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        icon.button?.image = NSImage(systemSymbolName: "hat.cap.fill", accessibilityDescription: "CapDroid")
            ?? NSImage(systemSymbolName: "smartphone", accessibilityDescription: "CapDroid")   // before that symbol
        icon.button?.toolTip = "CapDroid"
        let menu = NSMenu()
        menu.delegate = self
        menu.autoenablesItems = false
        icon.menu = menu
        // Opening the app opens the phone, but logging in only brings back the icon.
        let event = NSAppleEventManager.shared().currentAppleEvent
        let login = event?.paramDescriptor(forKeyword: AEKeyword(keyAEPropData))?.enumCodeValue == OSType(keyAELaunchedAsLogInItem)
        if !login { open() }
    }

    /// APKs that the Finder opens with this app. The phone asks whether to install them, once it is open.
    func application(_ app: NSApplication, open files: [URL]) {
        open()
        guard let tool = Bundle.main.url(forResource: "capdroid", withExtension: nil), !files.isEmpty else { return }
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/usr/bin/python3")
        process.arguments = [tool.path, "offer"] + files.map(\.path)
        process.standardInput = FileHandle.nullDevice
        process.standardOutput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice   // if the phone does not open, open() has said why
        try? process.run()
    }

    /// Opened again while already running.
    func applicationShouldHandleReopen(_ app: NSApplication, hasVisibleWindows: Bool) -> Bool { open(); return false }

    /// The phone's window, also when it was opened from a terminal.
    private var window: NSRunningApplication? { window(in: state) }

    private func window(in state: URL) -> NSRunningApplication? {
        guard let text = try? String(contentsOf: state.appendingPathComponent("window.pid"), encoding: .utf8),
              let pid = pid_t(text.trimmingCharacters(in: .whitespacesAndNewlines)),
              let app = NSRunningApplication(processIdentifier: pid),
              app.executableURL?.lastPathComponent == "capdroid-screen", !app.isTerminated else { return nil }
        return app
    }

    func menuNeedsUpdate(_ menu: NSMenu) {
        menu.removeAllItems()
        func add(_ title: String, _ action: Selector, enabled: Bool = true, on: Bool = false) {
            let item = menu.addItem(withTitle: title, action: action, keyEquivalent: "")
            item.target = self
            item.isEnabled = enabled
            item.state = on ? .on : .off
        }
        let shown = window != nil, busy = phone != nil && (closing || !shown)  // busy: on its way up or down
        add(shown ? "Show Phone" : "Open Phone", #selector(open), enabled: !busy)
        add("Close Phone", #selector(close), enabled: shown && !busy)
        menu.addItem(.separator())
        add(changingMicroG ? "Setting Up microG…" : usesMicroG || hasMicroG ? "Use microG" : "Use microG…", #selector(toggleMicroG),
            enabled: !changingMicroG && !busy, on: usesMicroG)
        add("Open at Login", #selector(toggleLogin), on: SMAppService.mainApp.status == .enabled)
        menu.addItem(.separator())
        add("About CapDroid", #selector(about))
        add("Quit CapDroid", #selector(quit))
    }

    @objc private func open() {
        if let window {
            window.unhide()
            window.activate(options: [.activateAllWindows])
            return
        }
        guard phone == nil, let tool = Bundle.main.url(forResource: "capdroid", withExtension: nil) else { return }
        // Errors go to a file, which keeps working if this app quits first.
        let log = state.appendingPathComponent("menubar.log")
        try? FileManager.default.createDirectory(at: state, withIntermediateDirectories: true)
        FileManager.default.createFile(atPath: log.path, contents: nil)
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/usr/bin/python3")
        process.arguments = [tool.path, "home"]
        process.standardInput = FileHandle.nullDevice
        process.standardOutput = FileHandle.nullDevice
        process.standardError = try? FileHandle(forWritingTo: log)
        process.terminationHandler = { [weak self] ended in
            DispatchQueue.main.async {
                guard let self else { return }
                let wasOpen = self.opened
                self.phone = nil
                self.closing = false
                let again = self.reopen
                self.reopen = false
                if again {
                    self.open()
                } else if ended.terminationStatus != 0 {
                    self.complain(wasOpen ? "The phone closed because of a problem." : "CapDroid can’t open the phone.",
                                  self.reason(in: log), log: log, again: self.open)
                }
            }
        }
        do {
            try process.run()
            phone = process
            started = Date()
        } catch {
            complain("CapDroid can’t open the phone.", error.localizedDescription, again: open)
        }
    }

    @objc private func close() {
        closing = phone != nil
        window?.terminate()  // capdroid then closes the apps
    }

    // MARK: microG, which stands in for Google Play services

    /// On unless it was turned off, as in capdroid.
    private var usesMicroG: Bool {
        guard let data = try? Data(contentsOf: folder.appendingPathComponent("config.json")),
              let config = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return true }
        return config["microg"] as? Bool ?? true
    }

    /// Whether it was downloaded before.
    private var hasMicroG: Bool {
        let files = (try? FileManager.default.contentsOfDirectory(atPath: folder.appendingPathComponent("microg").path)) ?? []
        return files.filter { $0.hasSuffix(".apk") }.count >= 2
    }

    @objc private func toggleMicroG() {
        let on = !usesMicroG
        if on && !hasMicroG {
            let alert = NSAlert()
            alert.messageText = "Download microG?"
            alert.informativeText = "microG is a free replacement for Google Play services, which many apps need. "
                + "CapDroid downloads 113 MB from the microG project on GitHub."
            alert.addButton(withTitle: "Download")
            alert.addButton(withTitle: "Cancel")
            NSApp.activate(ignoringOtherApps: true)
            guard alert.runModal() == .alertFirstButtonReturn else { return }
        }
        guard let tool = Bundle.main.url(forResource: "capdroid", withExtension: nil) else { return }
        let process = Process(), errors = Pipe()
        process.executableURL = URL(fileURLWithPath: "/usr/bin/python3")
        process.arguments = [tool.path, "microg", on ? "on" : "off"]
        process.standardInput = FileHandle.nullDevice
        process.standardOutput = FileHandle.nullDevice
        process.standardError = errors
        changingMicroG = true
        DispatchQueue.global().async {
            var text = ""
            do {
                try process.run()
                text = String(decoding: errors.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
                process.waitUntilExit()
            } catch { text = error.localizedDescription }
            let done = text.isEmpty && process.terminationStatus == 0
            DispatchQueue.main.async {
                self.changingMicroG = false
                if !done {
                    self.complain("CapDroid can’t turn \(on ? "on" : "off") microG.", self.reason(text), again: self.toggleMicroG)
                } else if self.window != nil {
                    self.offerReopening(on)
                }
            }
        }
    }

    private func offerReopening(_ on: Bool) {
        let alert = NSAlert()
        alert.messageText = "Reopen the phone to \(on ? "start" : "stop") using microG?"
        alert.informativeText = "Your apps will close. If you choose Later, the change applies the next time you open the phone."
        alert.addButton(withTitle: "Reopen")
        alert.addButton(withTitle: "Later")
        NSApp.activate(ignoringOtherApps: true)
        guard alert.runModal() == .alertFirstButtonReturn else { return }
        if phone != nil { reopen = true; close(); return }
        // It was opened from a terminal: wait until that one is gone.
        close()
        Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] timer in
            guard let self, self.window != nil || FileManager.default.fileExists(atPath: self.state.appendingPathComponent("window.pid").path)
            else { timer.invalidate(); self?.open(); return }
        }
    }

    @objc private func about() {
        NSApp.activate(ignoringOtherApps: true)
        NSApp.orderFrontStandardAboutPanel(options: [.applicationName: "CapDroid"])
    }

    @objc private func toggleLogin() {
        let service = SMAppService.mainApp
        do {
            if service.status == .enabled { try service.unregister() } else { try service.register() }
        } catch {
            complain(service.status == .enabled ? "CapDroid can’t stop opening at login." : "CapDroid can’t open at login.",
                     error.localizedDescription, again: toggleLogin)
        }
        if service.status == .requiresApproval { SMAppService.openSystemSettingsLoginItems() }
    }

    /// Also closes the phones, unless it was opened from a terminal.
    @objc private func quit() {
        if phone != nil {
            close()
            (2...9).forEach { window(in: folder.appendingPathComponent("\($0)/home"))?.terminate() } // from File > New Window
        }
        NSApp.terminate(nil)
    }

    /// The log's own explanation, as a sentence.
    private func reason(in log: URL) -> String { reason((try? String(contentsOf: log, encoding: .utf8)) ?? "") }

    private func reason(_ output: String) -> String {
        let lines = output.split(separator: "\n").map(String.init)
        guard var text = lines.last(where: { $0.hasPrefix("capdroid: ") }).map({ String($0.dropFirst(8)) }) ?? lines.last else { return "" }
        text = text.prefix(1).uppercased() + text.dropFirst().prefix(240)
        return ".!?".contains(text.last ?? ".") ? text : text + "."
    }

    /// Something is missing that the user can get. Stays until they try again or give up.
    private func ask(_ title: String, _ text: String, _ help: String?, again: () -> Void, _ get: () -> Void) {
        let alert = NSAlert()
        alert.messageText = title
        alert.informativeText = text
        if let help { alert.addButton(withTitle: help) }
        alert.addButton(withTitle: "Try Again")
        alert.addButton(withTitle: "Cancel")
        NSApp.activate(ignoringOtherApps: true)
        var answer = alert.runModal().rawValue - NSApplication.ModalResponse.alertFirstButtonReturn.rawValue + (help == nil ? 1 : 0)
        while answer == 0 {
            get()
            answer = alert.runModal().rawValue - NSApplication.ModalResponse.alertFirstButtonReturn.rawValue
        }
        if answer == 1 { again() }
    }

    /// Asks to try again. `log` holds the details, if there are any.
    private func complain(_ title: String, _ text: String, log: URL? = nil, again: () -> Void) {
        if text.contains("Android CLI (the android command) is not installed") {
            return ask("CapDroid needs Google’s Android CLI.", "It is free and runs the apps. Install it from Google’s download page, then try again. "
                + "If you are asked, choose the one for a Mac with Apple chip.", "Open Download Page", again: again) {
                NSWorkspace.shared.open(URL(string: "https://developer.android.com/tools/agents/android-cli/download")!)
            }
        }
        if text.contains("macOS blocked a part of CapDroid") {
            return ask("macOS blocked a part of CapDroid.", "CapDroid is not registered with Apple. If you got it from the project’s own GitHub page and trust it, "
                + "open Privacy & Security in System Settings, scroll down and click Open Anyway. Then try again.", "Open System Settings", again: again) {
                NSWorkspace.shared.open(URL(string: "x-apple.systempreferences:com.apple.settings.PrivacySecurity.extension")!)
            }
        }
        if text.contains("xcode-select") {  // what macOS's python3 says without them
            return ask("CapDroid needs Apple’s command line tools.", "They contain Python, which CapDroid runs on. macOS should be asking whether to install them. "
                + "Try again when that is done.", nil, again: again) {}
        }
        let alert = NSAlert()
        alert.messageText = title
        alert.informativeText = text
        alert.addButton(withTitle: "Try Again")
        alert.addButton(withTitle: "Cancel")
        if log != nil { alert.addButton(withTitle: "Show Log") }
        NSApp.activate(ignoringOtherApps: true)
        switch alert.runModal() {
        case .alertFirstButtonReturn: again()
        case .alertThirdButtonReturn: if let log { NSWorkspace.shared.open(log) }
        default: break
        }
    }
}

let app = NSApplication.shared
let launcher = Launcher()
app.delegate = launcher
app.setActivationPolicy(.accessory)
app.run()
