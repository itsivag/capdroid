// How an app wants the bars, which goes with its picture.
import AppKit

/// How the bars are over an app, as the library in it tells with every picture: see bridge/src/dev/apkbox/bridge/Bars.java.
struct BarLook: Equatable {
    let flags: Int32
    /// Nil from an app without the library, or an older one. apksim covers its bars with plain strips then.
    init?(_ flags: Int32) {
        if flags & 4 == 0 { return nil }
        self.flags = flags & 0x1fc
    }
    var hidesStatus: Bool { flags & 8 != 0 }
    var hidesNavigation: Bool { flags & 16 != 0 }
    var darkStatusIcons: Bool { flags & 32 != 0 }
    var darkButtons: Bool { flags & 64 != 0 }
    var showsForAMoment: Bool { flags & 128 != 0 }  // when the user swipes from the edge. Otherwise they come to stay.
    var isDimmed: Bool { flags & 256 != 0 }
}

private var lookKey = 0

extension CGImage {
    /// Goes with the picture, also to the recent apps and back.
    var look: BarLook? {
        get { objc_getAssociatedObject(self, &lookKey) as? BarLook }
        set { objc_setAssociatedObject(self, &lookKey, newValue, .OBJC_ASSOCIATION_RETAIN_NONATOMIC) }
    }
}
