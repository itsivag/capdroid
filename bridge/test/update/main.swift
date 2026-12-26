// The update code without a menu: look | newer NEW OLD | install APP (the latest release over that app, whatever its version)
import Foundation

let words = CommandLine.arguments.dropFirst().map { $0 }
do {
    switch words.first {
    case "newer": print(Updates.isNewer(words[1], than: words[2]))
    case "look": print(try Updates.look().version)
    case "install":
        let app = URL(fileURLWithPath: words[1])
        try Updates.install(Updates.prepare(try Updates.look(), for: app), over: app)
        print("installed")
    default: exit(2)
    }
} catch {
    print("refused\((error as? UpdateProblem)?.byHand == true ? " (by hand)" : ""): \(error.localizedDescription)")
    exit(1)
}
