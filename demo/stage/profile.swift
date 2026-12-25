// Writes the Terminal profile for the demo: profile FILE.terminal COMMAND FONTSIZE COLUMNS ROWS
import AppKit
let a = CommandLine.arguments
func pack(_ o: Any) -> Data { try! NSKeyedArchiver.archivedData(withRootObject: o, requiringSecureCoding: false) }
let d: [String: Any] = [
    "name": (a[1] as NSString).lastPathComponent.replacingOccurrences(of: ".terminal", with: ""), "type": "Window Settings", "ProfileCurrentVersion": 2.07,
    "Font": pack(NSFont(name: "Menlo-Regular", size: CGFloat(Double(a[3])!))!), "FontAntialias": true,
    "BackgroundColor": pack(NSColor(srgbRed: 0.07, green: 0.09, blue: 0.13, alpha: 1)), "TextColor": pack(NSColor(srgbRed: 0.90, green: 0.93, blue: 0.97, alpha: 1)),
    "CursorColor": pack(NSColor(srgbRed: 0.24, green: 0.86, blue: 0.52, alpha: 1)), "CommandString": a[2], "RunCommandAsShell": true, "shellExitAction": 0,
    "columnCount": Int(a[4])!, "rowCount": Int(a[5])!, "ShowActiveProcessInTitle": false, "ShowDimensionsInTitle": false, "ShowShellCommandInTitle": false,
    "ShowRepresentedURLInTitle": false, "ShowTTYNameInTitle": false, "ShowWindowSettingsNameInTitle": false, "ShowCommandKeyInTitle": false, "WindowTitle": "Terminal", "Bell": false]
try! PropertyListSerialization.data(fromPropertyList: d, format: .xml, options: 0).write(to: URL(fileURLWithPath: a[1]))
