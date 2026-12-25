import Foundation

var failed = false
func check(_ what: String, _ good: Bool, _ seen: Any = "") { print(good ? "pass" : "FAIL", what, good ? "" : seen); if !good { failed = true } }

for (name, whole) in [("phone", CGSize(width: 1400, height: 3000)), ("foldable", CGSize(width: 2201, height: 2268)), ("tablet", CGSize(width: 2798, height: 1837))] {
    let frame = CGRect(x: 100, y: 100, width: whole.width * 0.2, height: whole.height * 0.2 + 38)
    func widths(_ from: CGPoint, _ move: (CGFloat) -> CGPoint) -> [CGFloat] {
        let grip = Grip(frame, from, whole: whole, scale: 0.2)
        return (0...200).map { let m = move(CGFloat($0) / 2); return grip.scale(CGPoint(x: from.x + m.x, y: from.y + m.y)) * whole.width }
    }
    func step(_ w: [CGFloat]) -> CGFloat { zip(w.dropFirst(), w).map { abs($0 - $1) }.max()! }
    let right = widths(CGPoint(x: frame.maxX - 2, y: frame.midY)) { CGPoint(x: $0, y: 7 * sin($0)) }
    check("\(name): the right edge follows the pointer", abs(right.last! - right[0] - 100) < 0.01 && step(right) < 0.51, right.last!)
    let left = widths(CGPoint(x: frame.minX + 2, y: frame.midY)) { CGPoint(x: -$0, y: 0) }
    check("\(name): the left edge grows to the left", abs(left.last! - left[0] - 100) < 0.01, left.last!)
    let below = widths(CGPoint(x: frame.midX, y: frame.minY + 2)) { CGPoint(x: 9 * sin($0), y: -$0) }
    check("\(name): the lower edge follows the pointer", abs((below.last! - below[0]) * whole.height / whole.width - 100) < 0.01, below.last!)
    // A hand does not keep to the diagonal. The size used to jump between what the width and what the height asked for.
    let corner = widths(CGPoint(x: frame.maxX - 2, y: frame.minY + 2)) { CGPoint(x: $0 * 0.6 + 3 * sin($0 / 3), y: -$0 - 3 * cos($0 / 3)) }
    check("\(name): a corner never jumps", step(corner) < 1.5, step(corner))
    check("\(name): a corner grows", corner.last! > corner[0] + 30, corner.last!)
    let along = widths(CGPoint(x: frame.maxX, y: frame.minY)) { CGPoint(x: $0, y: -$0 * whole.height / whole.width) }
    check("\(name): along the diagonal it stays under the pointer", abs(along.last! - along[0] - 100) < 0.01, along.last!)
}
exit(failed ? 1 : 0)
