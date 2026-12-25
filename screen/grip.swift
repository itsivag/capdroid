import CoreGraphics

/// The edge or corner that the user drags. The phone's size follows the pointer alone. What macOS asks for is no use for that: it also has the
/// side that is not dragged, and choosing between width and height at every step makes the window jump.
struct Grip {
    private let start: CGPoint, scale: CGFloat, whole: CGSize
    private let x: CGFloat, y: CGFloat  // -1 for the left or lower edge, 1 for the right or upper one, 0 for neither

    init(_ frame: CGRect, _ pointer: CGPoint, whole: CGSize, scale: CGFloat) {
        start = pointer
        self.scale = scale
        self.whole = whole
        let left = pointer.x - frame.minX, right = frame.maxX - pointer.x, down = pointer.y - frame.minY, up = frame.maxY - pointer.y
        let near: CGFloat = 16, atSide = min(left, right) <= near, atEnd = min(down, up) <= near
        // Near none, the closest counts
        x = atSide || !atEnd && min(left, right) <= min(down, up) ? (left < right ? -1 : 1) : 0
        y = atEnd || x == 0 ? (down < up ? -1 : 1) : 0
    }

    func scale(_ pointer: CGPoint) -> CGFloat {
        let dx = (pointer.x - start.x) * x, dy = (pointer.y - start.y) * y
        if y == 0 { return scale + dx / whole.width }
        if x == 0 { return scale + dy / whole.height }
        // At a corner, the part of the way that goes along the phone's diagonal
        return scale + (dx * whole.width + dy * whole.height) / (whole.width * whole.width + whole.height * whole.height)
    }
}
