//! What SurfaceFlinger does on a phone, for the one app of this process: keeps the tree of layers, takes the frames that are
//! drawn into them, and puts them together into one picture. Pixels are RGBA, 8 bits each, with the colour already multiplied by alpha.

use std::collections::{BTreeMap, BTreeSet, HashMap, VecDeque};
use std::ffi::{c_char, c_void, CStr};
use std::sync::atomic::{AtomicU64, Ordering::Relaxed};
use std::sync::{Arc, Condvar, Mutex, MutexGuard, Once, OnceLock, Weak};
use std::time::{Duration, Instant};

pub struct Pixels {
    pub width: usize,
    pub height: usize,
    pub data: Vec<u32>,
}

impl Pixels {
    pub fn new(width: usize, height: usize) -> Pixels {
        Pixels { width, height, data: vec![0; width * height] }
    }

    fn canvas(&mut self) -> Canvas<'_> {
        Canvas { width: self.width, height: self.height, data: &mut self.data }
    }
}

/// Where a picture is drawn, whoever has the memory.
struct Canvas<'a> {
    width: usize,
    height: usize,
    data: &'a mut [u32],
}

/// A picture in memory that OpenGL has drawn into, and draws into again once nobody holds this.
pub struct Shared {
    width: usize,
    height: usize,
    data: *const u8,
    row_bytes: usize,
    bottom_up: bool,
    done: unsafe extern "C" fn(*mut c_void),
    owner: *mut c_void,
}

// SAFETY: whoever made it leaves the pixels alone until `done`, which may be called on any thread
unsafe impl Send for Shared {}
unsafe impl Sync for Shared {}

impl Drop for Shared {
    fn drop(&mut self) {
        // SAFETY: as cap_window_show was promised
        unsafe { (self.done)(self.owner) }
    }
}

/// What a layer shows.
#[derive(Clone)]
pub enum Front {
    Own(Arc<Pixels>),
    Shared(Arc<Shared>),
}

impl From<Arc<Pixels>> for Front {
    fn from(p: Arc<Pixels>) -> Front {
        Front::Own(p)
    }
}

impl Front {
    fn size(&self) -> (usize, usize) {
        match self {
            Front::Own(p) => (p.width, p.height),
            Front::Shared(s) => (s.width, s.height),
        }
    }

    /// A row of pixels; 0 is the highest one.
    fn row(&self, y: usize) -> &[u32] {
        match self {
            Front::Own(p) => &p.data[y * p.width..][..p.width],
            Front::Shared(s) => {
                assert!(y < s.height);
                let y = if s.bottom_up { s.height - 1 - y } else { y };
                // SAFETY: the memory has `height` rows, and stays as it is for as long as `s` lives
                unsafe { std::slice::from_raw_parts(s.data.add(y * s.row_bytes).cast(), s.width) }
            }
        }
    }
}

#[derive(Clone, Copy, PartialEq, Debug)]
pub struct Rect {
    pub left: i32,
    pub top: i32,
    pub right: i32,
    pub bottom: i32,
}

impl Rect {
    pub fn and(self, o: Rect) -> Rect {
        Rect { left: self.left.max(o.left), top: self.top.max(o.top), right: self.right.min(o.right), bottom: self.bottom.min(o.bottom) }
    }

    pub fn is_empty(self) -> bool {
        self.left >= self.right || self.top >= self.bottom
    }

    const NONE: Rect = Rect { left: 0, top: 0, right: 0, bottom: 0 };

    fn all(width: usize, height: usize) -> Rect {
        Rect { left: 0, top: 0, right: width as i32, bottom: height as i32 }
    }

    /// The smallest one around both.
    fn with(self, o: Rect) -> Rect {
        if self.is_empty() {
            return o;
        }
        if o.is_empty() {
            return self;
        }
        Rect { left: self.left.min(o.left), top: self.top.min(o.top), right: self.right.max(o.right), bottom: self.bottom.max(o.bottom) }
    }

    fn has(self, o: Rect) -> bool {
        self.and(o) == o
    }

    fn moved(self, x: i32, y: i32) -> Rect {
        Rect { left: self.left + x, top: self.top + y, right: self.right + x, bottom: self.bottom + y }
    }
}

/// What a transaction changes in a layer.
#[derive(Clone, Debug)]
pub enum Change {
    Position(f32, f32),
    Scale(f32, f32),
    Order(i32),
    Relative(i32, i32),
    Alpha(f32),
    Shown(bool),
    Crop(Option<Rect>),
    Color([f32; 3]),
    Opaque(bool),
    Parent(Option<i32>),
}

#[derive(Clone)]
struct Layer {
    name: String,
    parent: Option<i32>,
    handles: u32,
    position: (f32, f32),
    scale: (f32, f32),
    order: i32,
    relative: Option<i32>,
    alpha: f32,
    shown: bool,
    crop: Option<Rect>,
    color: Option<[f32; 3]>,
    opaque: bool,
    front: Option<Front>,
    /// The latest pictures, the last of which is `front`: a number that only this one has, and where it differs from the one before
    pictures: VecDeque<(u64, Rect)>,
}

impl Layer {
    fn size(&self) -> (usize, usize) {
        self.front.as_ref().map_or((0, 0), Front::size)
    }

    fn number(&self) -> u64 {
        self.pictures.back().map_or(0, |p| p.0)
    }

    /// Where the picture differs from the one with this number. None: anywhere.
    fn since(&self, number: u64) -> Option<Rect> {
        let at = self.pictures.iter().position(|p| p.0 == number)?;
        Some(self.pictures.iter().skip(at + 1).fold(Rect::NONE, |all, p| all.with(p.1)))
    }
}

/// So many pictures of a layer are remembered. Who draws the screen has seen one of the last few.
const REMEMBERED: usize = 6;

/// A layer as it was drawn into some memory: where, and which picture.
#[derive(Clone, Copy, PartialEq)]
struct Seen {
    layer: i32,
    at: Place,
    size: (usize, usize),
    opaque: bool,
    color: Option<[f32; 3]>,
    number: u64,
}

/// Memory that still has the screen that was drawn there last.
struct Target {
    id: u64,
    size: (usize, usize),
    seen: Vec<Seen>,
}

/// Where a layer ends up: its place, its size, how much of it is seen, and what may be painted.
#[derive(Clone, Copy, PartialEq)]
struct Place {
    x: f32,
    y: f32,
    sx: f32,
    sy: f32,
    alpha: f32,
    clip: Rect,
}

#[derive(Default)]
pub struct Scene {
    layers: BTreeMap<i32, Layer>,
    last: i32,
    /// Grows with every change that can be seen
    pub version: u64,
    /// How many times the display had something new to show, and for which refreshes there is something
    pub shown: u64,
    slots: BTreeSet<u64>,
    /// The layers as they were at the last of these refreshes: what the display shows. `layers` already has what comes next.
    latched: BTreeMap<i32, Layer>,
    /// The one that was used last is the last.
    targets: Vec<Target>,
    /// Whoever waits for the display has something else to look at
    nudged: bool,
    /// When something changed last, by the clock of now()
    changed: u64,
}

impl Scene {
    /// Call this before a change: what was there until now may be what the last refresh showed.
    fn changing(&mut self, slot: u64) {
        self.count();
        self.changed = now();
        self.version += 1;
        self.slots.insert(slot);
    }

    /// What changes before a refresh of the display comes with that refresh, however much it is.
    fn count(&mut self) -> u64 {
        self.count_to(slot())
    }

    fn count_to(&mut self, now: u64) -> u64 {
        let before = self.shown;
        while self.slots.first().is_some_and(|s| *s < now) {
            self.slots.pop_first();
            self.shown += 1;
        }
        if self.shown != before {
            self.latched = self.layers.clone();
        }
        self.shown
    }

    pub fn add(&mut self, name: &str, parent: Option<i32>) -> i32 {
        self.last += 1;
        self.layers.insert(self.last, Layer {
            name: name.into(), parent, handles: 1, position: (0., 0.), scale: (1., 1.), order: 0, relative: None, alpha: 1., shown: true,
            crop: None, color: None, opaque: false, front: None, pictures: VecDeque::new(),
        });
        self.last
    }

    pub fn hold(&mut self, id: i32) {
        if let Some(l) = self.layers.get_mut(&id) {
            l.handles += 1;
        }
    }

    /// One handle less. A layer without a handle stays for as long as the one it belongs to.
    pub fn release(&mut self, id: i32) {
        let Some(l) = self.layers.get_mut(&id) else { return };
        l.handles = l.handles.saturating_sub(1);
        let parent = l.parent;
        if l.handles == 0 && !parent.is_some_and(|p| self.layers.contains_key(&p)) {
            self.remove(id);
        }
    }

    fn remove(&mut self, id: i32) {
        self.changing(slot());
        self.layers.remove(&id);
        let children: Vec<i32> = self.layers.iter().filter(|(_, l)| l.parent == Some(id)).map(|(i, _)| *i).collect();
        for child in children {
            if self.layers[&child].handles == 0 {
                self.remove(child);
            }
        }
    }

    pub fn change(&mut self, id: i32, change: &Change) {
        if self.layers.contains_key(&id) {
            self.changing(slot());
        }
        let Some(l) = self.layers.get_mut(&id) else { return };
        match *change {
            Change::Position(x, y) => l.position = (x, y),
            Change::Scale(x, y) => l.scale = (x, y),
            Change::Order(z) => (l.order, l.relative) = (z, None),
            Change::Relative(to, z) => (l.order, l.relative) = (z, Some(to)),
            Change::Alpha(a) => l.alpha = a.clamp(0., 1.),
            Change::Shown(yes) => l.shown = yes,
            Change::Crop(r) => l.crop = r,
            Change::Color(c) => l.color = Some(c),
            Change::Opaque(yes) => l.opaque = yes,
            Change::Parent(p) => l.parent = p,
        }
        if let Change::Parent(None) = change {
            if self.layers[&id].handles == 0 {
                self.remove(id);
            }
        }
    }

    pub fn show(&mut self, id: i32, frame: impl Into<Front>, slot: u64) {
        if self.layers.contains_key(&id) {
            self.changing(slot);
        }
        let number = self.version;
        if let Some(l) = self.layers.get_mut(&id) {
            l.front = Some(frame.into());
            l.pictures.clear();
            l.pictures.push_back((number, Rect::NONE));
        }
    }

    /// The same for a picture that differs only within `changed` from `before`, if that is what the layer shows.
    fn show_part(&mut self, id: i32, frame: Arc<Pixels>, slot: u64, before: &Arc<Pixels>, changed: Rect) {
        let follows = |l: &Layer| matches!(&l.front, Some(Front::Own(p)) if Arc::ptr_eq(p, before)) && (before.width, before.height) == (frame.width, frame.height);
        if !self.layers.get(&id).is_some_and(follows) {
            return self.show(id, frame, slot);
        }
        self.changing(slot);
        let number = self.version;
        if let Some(l) = self.layers.get_mut(&id) {
            l.front = Some(Front::Own(frame));
            l.pictures.push_back((number, changed));
            if l.pictures.len() > REMEMBERED {
                l.pictures.pop_front();
            }
        }
    }

    /// The layers above or below their parent, the lowest first. A detached layer, whose parent is gone, is not seen.
    fn children(&self, of: Option<i32>) -> Vec<(i32, i32)> {
        let mut found: Vec<(i32, i32)> = self.layers.iter()
            .filter(|(_, l)| match l.relative.filter(|r| self.layers.contains_key(r)) {
                Some(to) => of == Some(to),
                None => l.parent == of,
            })
            .map(|(id, l)| (l.order, *id)).collect();
        found.sort();
        found
    }

    pub fn draw(&self, to: &mut Pixels) {
        self.draw_on(&mut to.canvas());
    }

    fn draw_on(&self, to: &mut Canvas) {
        let clip = Rect::all(to.width, to.height);
        self.paint(&self.seen(clip), clip, to);
    }

    /// As draw, but what the display shows. `id` stands for the memory of `to`, in which nobody else draws: if it has an earlier picture of
    /// the screen, only what differs is drawn. With 0, everything is.
    fn draw_latched(&mut self, to: &mut Canvas, id: u64) {
        std::mem::swap(&mut self.layers, &mut self.latched);
        let (all, size) = (Rect::all(to.width, to.height), (to.width, to.height));
        let seen = self.seen(all);
        let before = self.targets.iter().position(|t| t.id == id).map(|i| self.targets.remove(i)).filter(|t| t.size == size);
        let clip = before.map_or(all, |t| self.differs(&t.seen, &seen, all));
        self.paint(&seen, clip, to);
        if id != 0 {
            self.targets.push(Target { id, size, seen });
            if self.targets.len() > 4 {
                self.targets.remove(0);
            }
        }
        std::mem::swap(&mut self.layers, &mut self.latched);
    }

    /// Where the screen differs between two times.
    fn differs(&self, before: &[Seen], now: &[Seen], all: Rect) -> Rect {
        if before.len() != now.len() || before.iter().zip(now).any(|(b, n)| *b != Seen { number: b.number, ..*n }) {
            return all;
        }
        let changed = before.iter().zip(now).filter(|(b, n)| b.number != n.number).map(|(b, n)| {
            let whole = n.at.of(n.size);
            let part = self.layers[&n.layer].since(b.number).filter(|_| n.at.sx == 1. && n.at.sy == 1.);
            part.map_or(whole, |p| p.moved(whole.left, whole.top)).and(n.at.clip)
        });
        changed.fold(Rect::NONE, Rect::with)
    }

    /// All layers that can be seen, the lowest first.
    fn seen(&self, clip: Rect) -> Vec<Seen> {
        let mut all = Vec::new();
        for (_, id) in self.children(None) {
            self.layer(id, Place { x: 0., y: 0., sx: 1., sy: 1., alpha: 1., clip }, &mut all, 0);
        }
        all
    }

    fn paint(&self, all: &[Seen], clip: Rect, to: &mut Canvas) {
        if clip.is_empty() {
            return;
        }
        // Nothing below a picture that covers it all can be seen
        let covers = |s: &Seen| {
            s.opaque && s.size != (0, 0) && (s.at.alpha * 256.).round() == 256. && s.at.sx == 1. && s.at.sy == 1. && s.at.of(s.size).and(s.at.clip).has(clip)
        };
        let from = all.iter().rposition(covers);
        if from.is_none() {
            for y in clip.top as usize..clip.bottom as usize {
                to.data[y * to.width..][clip.left as usize..clip.right as usize].fill(0xff00_0000);
            }
        }
        for s in &all[from.unwrap_or(0)..] {
            let at = Place { clip: s.at.clip.and(clip), ..s.at };
            match (&self.layers[&s.layer].front, s.color) {
                _ if at.clip.is_empty() => {}
                (Some(front), _) => paint(front, &at, s.opaque, to),
                (None, Some(c)) => fill(c, &at, to),
                _ => {}
            }
        }
    }

    fn layer(&self, id: i32, on: Place, to: &mut Vec<Seen>, deep: u32) {
        let l = &self.layers[&id];
        if !l.shown || deep > 64 {
            return;
        }
        let mut at = Place {
            x: on.x + l.position.0 * on.sx, y: on.y + l.position.1 * on.sy, sx: on.sx * l.scale.0, sy: on.sy * l.scale.1, alpha: on.alpha * l.alpha, clip: on.clip,
        };
        if let Some(c) = l.crop {
            at.clip = at.clip.and(place(&at, c));
        }
        let children = self.children(Some(id));
        for (_, child) in children.iter().filter(|c| c.0 < 0) {
            self.layer(*child, at, to, deep + 1);
        }
        if at.alpha > 0. && !at.clip.is_empty() {
            if l.front.is_some() || l.color.is_some() {
                to.push(Seen { layer: id, at, size: l.size(), opaque: l.opaque, color: l.color, number: l.number() });
            }
        }
        for (_, child) in children.iter().filter(|c| c.0 >= 0) {
            self.layer(*child, at, to, deep + 1);
        }
    }

    pub fn describe(&self) -> String {
        self.layers.iter().map(|(id, l)| {
            let size = l.front.as_ref().map_or("no picture".into(), |p| format!("{}x{}", p.size().0, p.size().1));
            format!("{id} {:?} on {:?} at {:?} order {} {} {size}\n", l.name, l.parent, l.position, l.order, if l.shown { "shown" } else { "hidden" })
        }).collect()
    }
}

impl Place {
    /// Where a picture of this size lies on the screen.
    fn of(&self, (width, height): (usize, usize)) -> Rect {
        let mut r = place(self, Rect::all(width, height));
        // From -0.5, both ends would be rounded away from each other
        if self.sx == 1. {
            r.right = r.left + width as i32;
        }
        if self.sy == 1. {
            r.bottom = r.top + height as i32;
        }
        r
    }
}

fn place(at: &Place, r: Rect) -> Rect {
    Rect {
        left: (at.x + r.left as f32 * at.sx).round() as i32,
        top: (at.y + r.top as f32 * at.sy).round() as i32,
        right: (at.x + r.right as f32 * at.sx).round() as i32,
        bottom: (at.y + r.bottom as f32 * at.sy).round() as i32,
    }
}

/// Multiplies all four channels of a pixel by a / 256.
#[inline]
fn scale(p: u32, a: u32) -> u32 {
    let low = ((p & 0x00ff_00ff) * a >> 8) & 0x00ff_00ff;
    let high = ((p >> 8 & 0x00ff_00ff) * a) & 0xff00_ff00;
    low | high
}

#[inline]
fn over(top: u32, under: u32) -> u32 {
    match top >> 24 {
        255 => top,
        a => top.wrapping_add(scale(under, 256 - a)),
    }
}

fn fill(c: [f32; 3], at: &Place, to: &mut Canvas) {
    let channel = |v: f32| (v.clamp(0., 1.) * at.alpha * 255.).round() as u32;
    let pixel = channel(1.) << 24 | channel(c[2]) << 16 | channel(c[1]) << 8 | channel(c[0]);
    for y in at.clip.top as usize..at.clip.bottom as usize {
        let row = y * to.width;
        for p in &mut to.data[row + at.clip.left as usize..row + at.clip.right as usize] {
            *p = over(pixel, *p);
        }
    }
}

fn paint(from: &Front, at: &Place, opaque: bool, to: &mut Canvas) {
    let (width, height) = from.size();
    let whole = at.of((width, height));
    let seen = whole.and(at.clip);
    if seen.is_empty() || width == 0 || height == 0 {
        return;
    }
    let alpha = (at.alpha * 256.).round() as u32;
    let same = at.sx == 1. && at.sy == 1.;
    for y in seen.top..seen.bottom {
        let row = y as usize * to.width;
        let out = &mut to.data[row + seen.left as usize..row + seen.right as usize];
        let sy = if same { y - whole.top } else { ((y - whole.top) as f32 / at.sy) as i32 };
        let source = from.row((sy as usize).min(height - 1));
        if same {
            let start = (seen.left - whole.left) as usize;
            let source = &source[start..start + out.len()];
            if alpha == 256 && opaque {
                out.iter_mut().zip(source).for_each(|(p, s)| *p = *s | 0xff00_0000);
            } else if alpha == 256 {
                out.iter_mut().zip(source).for_each(|(p, s)| *p = over(*s, *p));
            } else {
                let solid = if opaque { 0xff00_0000 } else { 0 };
                out.iter_mut().zip(source).for_each(|(p, s)| *p = over(scale(*s | solid, alpha), *p));
            }
        } else {
            for (i, p) in out.iter_mut().enumerate() {
                let sx = ((seen.left - whole.left) as f32 + i as f32) / at.sx;
                let s = source[(sx as usize).min(width - 1)] | if opaque { 0xff00_0000 } else { 0 };
                *p = over(if alpha == 256 { s } else { scale(s, alpha) }, *p);
            }
        }
    }
}

// ---- for C++ -------------------------------------------------------------------------------------------------------------------

struct Screen {
    scene: Mutex<Scene>,
    changed: Condvar,
}

static SCREEN: Screen = Screen {
    scene: Mutex::new(Scene { layers: BTreeMap::new(), last: 0, version: 0, shown: 0, slots: BTreeSet::new(), latched: BTreeMap::new(), targets: Vec::new(), nudged: false, changed: 0 }),
    changed: Condvar::new(),
};

fn scene() -> MutexGuard<'static, Scene> {
    SCREEN.scene.lock().unwrap_or_else(|e| e.into_inner())
}

pub type Transaction = Vec<(i32, Change)>;

/// The display's refreshes in a second, in thousandths
static RATE: AtomicU64 = AtomicU64::new(60_000);

/// From one refresh to the next, in nanoseconds: the same whole number as in vsync.cpp, as they count from when the Mac started.
fn period() -> u64 {
    1_000_000_000_000 / RATE.load(Relaxed)
}

/// So long after a vsync the app's frames are drawn, in nanoseconds: the longest of late, as it is forgotten slowly.
static DRAWN: AtomicU64 = AtomicU64::new(u64::MAX / 2);

/// Apps begin to draw when vsync.cpp tells them, at each multiple of the period. The display takes what is there this much later, so that
/// it gets the frame that was just begun, if that took no longer. What draws fast is shown earlier.
fn later() -> u64 {
    let period = period();
    (DRAWN.load(Relaxed) + period / 8).clamp(period / 3, period * 3 / 4)
}

/// A frame is ready now. If it is too late for its refresh, that waits for it at once, for as long as a refresh ever waits.
fn drawn() {
    let (took, longest) = (now() % period(), DRAWN.load(Relaxed).min(period()));
    DRAWN.store(if took > longest { took } else { longest - (longest - took) / 64 }, Relaxed);
}

/// The clock of systemTime(), which vsync.cpp uses: it stops while the Mac sleeps. CLOCK_MONOTONIC does not, and runs a little faster, so
/// that the display would take its pictures at another moment after each vsync from one hour to the next.
fn now() -> u64 {
    extern "C" {
        fn clock_gettime_nsec_np(clock: u32) -> u64;
    }
    const CLOCK_UPTIME_RAW: u32 = 8;
    // SAFETY: it only returns a number
    unsafe { clock_gettime_nsec_np(CLOCK_UPTIME_RAW) }
}

/// With CAPDROID_TRACE, writes when something happened to the log, for engine/benchmarks: a name, the time, and a number.
fn trace(what: &str, number: u64) {
    static ON: OnceLock<bool> = OnceLock::new();
    if *ON.get_or_init(|| std::env::var_os("CAPDROID_TRACE").is_some()) {
        eprintln!("TRACE {what} {} {number}", now());
    }
}

/// Which refresh of the display is next.
fn slot() -> u64 {
    now().saturating_sub(later()) / period()
}

/// Until the refresh with this number.
fn until(slot: u64) -> Duration {
    Duration::from_nanos((slot * period() + later() + 1).saturating_sub(now()))
}

#[no_mangle]
pub extern "C" fn cap_screen_rate(rate: f32) {
    RATE.store((f64::from(rate.clamp(1.0, 1000.0)) * 1000.0).round() as u64, Relaxed);
}

/// Lets go of the frames that are only there to draw the next ones into, once nothing has been drawn for a while. A cursor that blinks and
/// a clock with seconds draw more often than that. macOS gets the memory back at once, as the engine says so (MallocLargeCache in main.rs).
struct Still {
    of: Mutex<Drawing>,
    begun: Condvar,
}

struct Drawing {
    spares: Vec<Weak<Spare>>,
    /// The last time, until the frames are let go of
    last: Option<Instant>,
}

static STILL: Still = Still { of: Mutex::new(Drawing { spares: Vec::new(), last: None }), begun: Condvar::new() };

impl Still {
    const AFTER: Duration = Duration::from_secs(3);

    fn of(&self) -> MutexGuard<'_, Drawing> {
        self.of.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn add(&self, spare: &Arc<Spare>) {
        let mut of = self.of();
        of.spares.retain(|s| s.strong_count() > 0);
        of.spares.push(Arc::downgrade(spare));
    }

    fn drawn(&'static self) {
        static THREAD: Once = Once::new();
        THREAD.call_once(|| {
            // Without it, the frames stay
            let _ = std::thread::Builder::new().name("capdroid still".into()).spawn(|| self.watch());
        });
        if self.of().last.replace(Instant::now()).is_none() {
            self.begun.notify_one();
        }
    }

    fn watch(&self) {
        let mut of = self.of();
        loop {
            let Some(last) = of.last else {
                of = self.begun.wait(of).unwrap_or_else(|e| e.into_inner());
                continue;
            };
            let left = Still::AFTER.saturating_sub(last.elapsed());
            drop(of);
            if left.is_zero() {
                self.let_go();
            } else {
                std::thread::sleep(left);
            }
            of = self.of();
            if left.is_zero() && of.last == Some(last) {
                of.last = None;
            }
        }
    }

    fn let_go(&self) {
        // What the display showed before is held until somebody asks for what it shows now, which nobody does for an app in the background
        scene().count();
        let spares: Vec<_> = self.of().spares.iter().filter_map(Weak::upgrade).collect();
        for spare in spares {
            let frames = std::mem::take(&mut *spare.lock().unwrap_or_else(|e| e.into_inner()));
            drop(frames);
        }
    }
}

/// How often the display has had something new to show.
#[no_mangle]
pub extern "C" fn cap_screen_shown() -> u64 {
    scene().count()
}

/// A layer's drawing surface. The app draws into `back`, and cap_window_post shows that. Each frame continues the one before, so what the app
/// does not draw again is copied from there first: see `keep`. When it scrolls, it draws nearly everything again.
pub struct Window {
    /// The refresh for which it has drawn last
    slot: u64,
    layer: i32,
    size: (usize, usize),
    /// The last frame
    front: Option<Arc<Pixels>>,
    back: Option<Back>,
    /// Earlier frames, and where they differ from `front`. One that the screen does not show any longer is drawn into again.
    spare: Arc<Spare>,
    /// The last frame, if OpenGL has drawn it: `front` does not have it
    shared: Option<Arc<Shared>>,
    pub frames: u64,
}

type Spare = Mutex<Vec<(Arc<Pixels>, Rect)>>;

struct Back {
    pixels: Pixels,
    /// Where it may differ from the last frame, and is not meant to
    stale: Rect,
    /// Where it was drawn into
    drawn: Rect,
    /// Whoever draws gets all of the last frame, and may ask for it again
    kept: bool,
}

/// So many frames besides the last are enough: the one that the display still shows, and one to draw into.
const SPARE: usize = 2;

impl Window {
    /// Makes the last frame one of the processor's, if it was OpenGL's.
    fn own(&mut self) {
        let Some(shared) = self.shared.take() else { return };
        let (from, mut own) = (Front::Shared(shared), Pixels::new(0, 0));
        (own.width, own.height) = from.size();
        (0..own.height).for_each(|y| own.data.extend_from_slice(from.row(y)));
        self.forget();
        self.size = (own.width, own.height);
        self.front = Some(Arc::new(own));
    }

    fn forget(&mut self) {
        (self.front, self.back) = (None, None);
        self.spares().clear();
    }

    fn spares(&self) -> MutexGuard<'_, Vec<(Arc<Pixels>, Rect)>> {
        self.spare.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Something to draw the next frame into. What it has is right only after `keep`.
    fn begin(&mut self) -> &mut Back {
        self.own();
        let (width, height) = self.size;
        let mut back = self.back.take().unwrap_or_else(|| {
            let mut spare = self.spare.lock().unwrap_or_else(|e| e.into_inner());
            let free = spare.iter().position(|(p, _)| Arc::strong_count(p) == 1).map(|i| spare.remove(i));
            drop(spare);
            let again = free.and_then(|(p, stale)| Some((Arc::try_unwrap(p).ok()?, stale)));
            let (pixels, stale) = again.unwrap_or_else(|| (Pixels::new(width, height), Rect::all(width, height)));
            Back { pixels, stale, drawn: Rect::NONE, kept: false }
        });
        // Of a frame that was begun and never shown
        back.stale = back.stale.with(back.drawn);
        (back.drawn, back.kept) = (Rect::NONE, false);
        self.back.insert(back)
    }

    /// Brings what was begun up to the last frame, except where it is drawn again: in `drawn`.
    fn keep(&mut self, drawn: Rect) {
        let (Some(back), (width, height)) = (&mut self.back, self.size) else { return };
        let (drawn, stale) = (drawn.and(Rect::all(width, height)), back.stale);
        let drawn = if drawn.is_empty() { Rect::NONE } else { drawn };
        if !stale.is_empty() {
            let front = self.front.as_ref();
            let mut copy = |y: i32, left: i32, right: i32| {
                if left < right {
                    let row = y as usize * width;
                    let part = row + left as usize..row + right as usize;
                    match front {
                        Some(front) => back.pixels.data[part.clone()].copy_from_slice(&front.data[part]),
                        None => back.pixels.data[part].fill(0),
                    }
                }
            };
            for y in stale.top..stale.bottom {
                if (drawn.top..drawn.bottom).contains(&y) {
                    copy(y, stale.left, stale.right.min(drawn.left));
                    copy(y, stale.left.max(drawn.right), stale.right);
                } else {
                    copy(y, stale.left, stale.right);
                }
            }
        }
        (back.stale, back.drawn) = (Rect::NONE, drawn);
    }

    /// The last frame becomes the one that was begun. Returns the one before, and where they differ.
    fn swap(&mut self) -> (Option<Arc<Pixels>>, Rect) {
        let all = Rect::all(self.size.0, self.size.1);
        let Some(back) = self.back.take() else {
            // Nothing was drawn
            self.front.get_or_insert_with(|| Arc::new(Pixels::new(self.size.0, self.size.1)));
            return (self.front.clone(), Rect::NONE);
        };
        let changed = if back.stale.is_empty() { back.drawn } else { all };
        for (_, stale) in self.spares().iter_mut() {
            *stale = stale.with(changed);
        }
        let before = self.front.replace(Arc::new(back.pixels));
        if let Some(before) = &before {
            let mut spare = self.spares();
            spare.push((before.clone(), changed));
            if spare.len() > SPARE {
                spare.remove(0);
            }
        }
        (before, changed)
    }
}

/// # Safety
/// `name` is a C string.
#[no_mangle]
pub unsafe extern "C" fn cap_layer_new(name: *const c_char, parent: i32) -> i32 {
    let name = CStr::from_ptr(name).to_string_lossy();
    scene().add(&name, (parent != 0).then_some(parent))
}

#[no_mangle]
pub extern "C" fn cap_layer_hold(id: i32) {
    scene().hold(id);
}

#[no_mangle]
pub extern "C" fn cap_layer_release(id: i32) {
    scene().release(id);
    SCREEN.changed.notify_all();
}

#[no_mangle]
pub extern "C" fn cap_transaction_new() -> *mut Transaction {
    Box::into_raw(Box::default())
}

/// # Safety
/// `t` came from cap_transaction_new and is not used again.
#[no_mangle]
pub unsafe extern "C" fn cap_transaction_free(t: *mut Transaction) {
    drop(Box::from_raw(t));
}

/// Adds a change; `what` is its place in `Change`.
/// # Safety
/// `t` came from cap_transaction_new.
#[no_mangle]
pub unsafe extern "C" fn cap_transaction_set(t: *mut Transaction, layer: i32, what: u32, a: f32, b: f32, c: f32, d: f32) {
    let whole = |v: f32| v as i32;
    let change = match what {
        0 => Change::Position(a, b),
        1 => Change::Scale(a, b),
        4 => Change::Alpha(a),
        5 => Change::Shown(a != 0.),
        6 => Change::Crop((a < c && b < d).then_some(Rect { left: whole(a), top: whole(b), right: whole(c), bottom: whole(d) })),
        7 => Change::Color([a, b, c]),
        8 => Change::Opaque(a != 0.),
        _ => return,
    };
    (*t).push((layer, change));
}

/// The same for changes of whole numbers: the order (2), the order next to another layer (3) and the parent (9).
/// # Safety
/// `t` came from cap_transaction_new.
#[no_mangle]
pub unsafe extern "C" fn cap_transaction_order(t: *mut Transaction, layer: i32, what: u32, other: i32, order: i32) {
    (*t).push((layer, match what {
        2 => Change::Order(order),
        3 => Change::Relative(other, order),
        9 => Change::Parent((other != 0).then_some(other)),
        _ => return,
    }));
}

/// # Safety
/// Both came from cap_transaction_new.
#[no_mangle]
pub unsafe extern "C" fn cap_transaction_merge(into: *mut Transaction, from: *mut Transaction) {
    (*into).append(&mut *from);
}

/// # Safety
/// `t` came from cap_transaction_new.
#[no_mangle]
pub unsafe extern "C" fn cap_transaction_empty(t: *const Transaction) -> bool {
    (*t).is_empty()
}

/// # Safety
/// `t` came from cap_transaction_new.
#[no_mangle]
pub unsafe extern "C" fn cap_transaction_apply(t: *mut Transaction) {
    let mut s = scene();
    for (layer, change) in (*t).drain(..) {
        s.change(layer, &change);
    }
    drop(s);
    SCREEN.changed.notify_all();
}

#[no_mangle]
pub extern "C" fn cap_window_new(layer: i32, width: i32, height: i32) -> *mut Window {
    let size = (width.max(1) as usize, height.max(1) as usize);
    let spare = Arc::default();
    STILL.add(&spare);
    Box::into_raw(Box::new(Window { layer, size, front: None, back: None, spare, shared: None, frames: 0, slot: 0 }))
}

/// # Safety
/// `w` came from cap_window_new and is not used again.
#[no_mangle]
pub unsafe extern "C" fn cap_window_free(w: *mut Window) {
    drop(Box::from_raw(w));
}

/// Gives a window another layer or size. Its pixels are new when the size changes.
/// # Safety
/// `w` came from cap_window_new, and nobody draws into it now.
#[no_mangle]
pub unsafe extern "C" fn cap_window_set(w: *mut Window, layer: i32, width: i32, height: i32) {
    let (width, height) = (width.max(1) as usize, height.max(1) as usize);
    (*w).layer = layer;
    if (*w).shared.as_ref().is_some_and(|s| (s.width, s.height) != (width, height)) {
        (*w).shared = None;
    }
    if (*w).size != (width, height) {
        (*w).size = (width, height);
        (*w).forget();
    }
}

/// Where the next frame is drawn until cap_window_post. It has what the last one has.
/// # Safety
/// `w` came from cap_window_new.
#[no_mangle]
pub unsafe extern "C" fn cap_window_pixels(w: *mut Window, width: *mut i32, height: *mut i32) -> *mut c_void {
    let w = &mut *w;
    w.own();
    (*width, *height) = (w.size.0 as i32, w.size.1 as i32);
    if !w.back.as_ref().is_some_and(|b| b.kept) {
        w.begin();
        w.keep(Rect::NONE);
    }
    w.back.as_mut().map_or(std::ptr::null_mut(), |back| {
        // Nobody says where it is drawn
        (back.drawn, back.kept) = (Rect::all(w.size.0, w.size.1), true);
        back.pixels.data.as_mut_ptr().cast()
    })
}

/// The same for who says with cap_window_keep what it draws, before it does. `continues`: whether there is a last frame.
/// # Safety
/// `w` came from cap_window_new.
#[no_mangle]
pub unsafe extern "C" fn cap_window_begin(w: *mut Window, width: *mut i32, height: *mut i32, continues: *mut bool) -> *mut c_void {
    let w = &mut *w;
    let pixels = w.begin().pixels.data.as_mut_ptr().cast();
    (*width, *height, *continues) = (w.size.0 as i32, w.size.1 as i32, w.front.is_some());
    pixels
}

/// Everything within these borders is drawn again, and nothing else. There, the memory may have anything now; elsewhere, it has the last frame.
/// # Safety
/// `w` came from cap_window_new, and cap_window_begin was called for this frame.
#[no_mangle]
pub unsafe extern "C" fn cap_window_keep(w: *mut Window, left: i32, top: i32, right: i32, bottom: i32) {
    (*w).keep(Rect { left, top, right, bottom });
}

/// The last frame, for who only looks at it. It stays there until the next cap_window_post.
/// # Safety
/// `w` came from cap_window_new.
#[no_mangle]
pub unsafe extern "C" fn cap_window_last(w: *mut Window, width: *mut i32, height: *mut i32) -> *const c_void {
    let w = &mut *w;
    w.own();
    (*width, *height) = (w.size.0 as i32, w.size.1 as i32);
    let size = w.size;
    w.front.get_or_insert_with(|| Arc::new(Pixels::new(size.0, size.1))).data.as_ptr().cast()
}

/// How many pictures a second the display shows.
#[no_mangle]
pub extern "C" fn cap_screen_rate_now() -> f32 {
    RATE.load(Relaxed) as f32 / 1000.0
}

/// Chooses the refresh for a window's next frame, and waits if it draws faster than the display shows.
///
/// The first picture after a while without any, like the answer to a touch, is shown at once: the margin of later() is there for the one
/// after it, to come as evenly as the others. `alone`: nothing else has to be seen together with it.
fn take_turn(w: &mut Window, in_turn: bool, alone: bool) {
    const WHILE: u64 = 100_000_000;
    trace("drawn", w.slot);
    drawn();
    if in_turn && alone && now().saturating_sub(scene().changed) > WHILE {
        w.slot = slot().saturating_sub(1).max(w.slot);  // a refresh that is over
        return;
    }
    // As on a phone, each frame drawn in turn has a refresh of its own, and who draws faster than the display shows has to wait
    let now = slot();
    w.slot = if in_turn { now.max(w.slot + 1) } else { now.max(w.slot) };
    if w.slot > now {   // or it would take the place of the one before, which has not been shown
        std::thread::sleep(until(w.slot));
    }
}

/// `in_turn`: no picture is left out. Otherwise a newer one replaces one that has not been shown. `alone`: see take_turn.
/// Shows what has been drawn. Returns the number of this frame.
/// # Safety
/// `w` came from cap_window_new, and nobody draws into it now.
#[no_mangle]
pub unsafe extern "C" fn cap_window_post(w: *mut Window, in_turn: bool, alone: bool) -> u64 {
    let w = &mut *w;
    take_turn(w, in_turn, alone);
    w.own();
    let (before, changed) = w.swap();
    STILL.drawn();
    if let Some(frame) = w.front.clone() {
        match before {
            Some(before) => scene().show_part(w.layer, frame, w.slot, &before, changed),
            None => scene().show(w.layer, frame, w.slot),
        }
    }
    trace("posted", w.slot);
    SCREEN.changed.notify_all();
    w.frames += 1;
    w.frames
}

/// The same for a picture that stays where it is. `done` gets `owner` when nobody looks at it any longer.
/// # Safety
/// `w` came from cap_window_new. `data` has `height` rows of `row_bytes`, a multiple of 4, and nobody changes them before `done`.
#[no_mangle]
pub unsafe extern "C" fn cap_window_show(
    w: *mut Window, data: *const c_void, width: i32, height: i32, row_bytes: i32, bottom_up: bool, done: unsafe extern "C" fn(*mut c_void),
    owner: *mut c_void, in_turn: bool, alone: bool,
) -> u64 {
    let w = &mut *w;
    take_turn(w, in_turn, alone);
    let frame = Arc::new(Shared {
        width: width.max(0) as usize, height: height.max(0) as usize, data: data.cast(), row_bytes: row_bytes as usize, bottom_up, done, owner,
    });
    w.shared = Some(frame.clone());
    (w.front, w.size) = (None, (frame.width, frame.height));
    w.spares().clear();
    STILL.drawn();
    scene().show(w.layer, Front::Shared(frame), w.slot);
    SCREEN.changed.notify_all();
    w.frames += 1;
    w.frames
}

/// Waits until the screen is newer than `seen`, for at most `ms`. Returns what it is now.
#[no_mangle]
pub extern "C" fn cap_screen_wait(seen: u64, ms: u32) -> u64 {
    let until = Instant::now() + Duration::from_millis(ms.into());
    let mut s = scene();
    while s.version == seen {
        let left = until.saturating_duration_since(Instant::now());
        if left.is_zero() {
            break;
        }
        s = SCREEN.changed.wait_timeout(s, left).map(|(s, _)| s).unwrap_or_else(|e| e.into_inner().0);
    }
    s.version
}

/// macOS wakes a thread up to 5 ms after its time, to save power, and only one with this policy when it asked for. See vsync.cpp.
fn punctual() {
    #[repr(C)]
    struct Policy {
        period: u32,
        computation: u32,
        constraint: u32,
        preemptible: i32,
    }
    extern "C" {
        fn mach_timebase_info(base: *mut [u32; 2]) -> i32;
        fn pthread_self() -> *mut c_void;
        fn pthread_mach_thread_np(thread: *mut c_void) -> u32;
        fn thread_policy_set(thread: u32, flavor: u32, policy: *const Policy, count: u32) -> i32;
    }
    const THREAD_TIME_CONSTRAINT_POLICY: u32 = 2;
    // SAFETY: as in mach's headers; if it fails, the thread is as it was
    unsafe {
        let mut base = [1, 1];
        mach_timebase_info(&mut base);
        let ticks = |ns: u64| (ns * u64::from(base[1]) / u64::from(base[0])) as u32;
        let policy = Policy { period: ticks(period()), computation: ticks(2_000_000), constraint: ticks(5_000_000), preemptible: 1 };
        thread_policy_set(pthread_mach_thread_np(pthread_self()), THREAD_TIME_CONSTRAINT_POLICY, &policy, 4);
    }
}

/// Ends the wait of cap_screen_wait_shown early, or the next one if nobody waits now.
#[no_mangle]
pub extern "C" fn cap_screen_nudge() {
    scene().nudged = true;
    SCREEN.changed.notify_all();
}

/// Waits until the display shows something newer than `seen` or cap_screen_nudge is called, for at most `ms`. Returns what cap_screen_shown would.
#[no_mangle]
pub extern "C" fn cap_screen_wait_shown(seen: u64, ms: u32) -> u64 {
    thread_local!(static PUNCTUAL: () = punctual());
    PUNCTUAL.with(|_| ());
    let end = Instant::now() + Duration::from_millis(ms.into());
    let mut s = scene();
    loop {
        let left = end.saturating_duration_since(Instant::now());
        if s.count() != seen || left.is_zero() || std::mem::take(&mut s.nudged) {
            return s.shown;
        }
        // Until the next refresh that has something, or until something comes
        let wait = s.slots.first().map_or(left, |next| until(*next + 1).min(left));
        s = SCREEN.changed.wait_timeout(s, wait).map(|(s, _)| s).unwrap_or_else(|e| e.into_inner().0);
    }
}

/// What the display shows: the picture that cap_screen_shown has counted last. Each is there until the next refresh, also if the app has
/// drawn the one after it already.
/// `id` is for this memory only, and nobody else writes into it: then only what has changed since the last time is drawn. 0 draws everything.
/// # Safety
/// `out` has room for width * height pixels.
#[no_mangle]
pub unsafe extern "C" fn cap_screen_draw_shown(out: *mut u32, width: i32, height: i32, id: u64) {
    let (width, height) = (width.max(0) as usize, height.max(0) as usize);
    let mut to = Canvas { width, height, data: std::slice::from_raw_parts_mut(out, width * height) };
    let mut s = scene();
    s.count();
    s.draw_latched(&mut to, id);
    trace("taken", s.shown);
}

/// Draws the whole screen into `out`, which has room for width * height pixels: all that was drawn until now.
/// # Safety
/// See above.
#[no_mangle]
pub unsafe extern "C" fn cap_screen_draw(out: *mut u32, width: i32, height: i32) {
    let picture = picture(width, height);
    std::ptr::copy_nonoverlapping(picture.data.as_ptr(), out, picture.data.len());
}

fn picture(width: i32, height: i32) -> Pixels {
    let mut to = Pixels::new(width.max(0) as usize, height.max(0) as usize);
    scene().draw(&mut to);
    to
}

/// A picture of the screen as a PNG file. Give it back to cap_bytes_free.
/// # Safety
/// `size` can be written to.
#[no_mangle]
pub unsafe extern "C" fn cap_screen_png(width: i32, height: i32, size: *mut usize) -> *mut u8 {
    let file = png(&picture(width, height)).into_boxed_slice();
    *size = file.len();
    Box::into_raw(file).cast()
}

/// # Safety
/// Both came from cap_screen_png.
#[no_mangle]
pub unsafe extern "C" fn cap_bytes_free(bytes: *mut u8, size: usize) {
    drop(Box::from_raw(std::ptr::slice_from_raw_parts_mut(bytes, size)));
}

/// What is on the screen, for a person to read. Free it with cap_text_free.
#[no_mangle]
pub extern "C" fn cap_screen_describe() -> *mut c_char {
    std::ffi::CString::new(scene().describe().replace('\0', "")).unwrap_or_default().into_raw()
}

/// # Safety
/// `text` came from cap_screen_describe.
#[no_mangle]
pub unsafe extern "C" fn cap_text_free(text: *mut c_char) {
    drop(std::ffi::CString::from_raw(text));
}

#[link(name = "z")]
extern "C" {
    fn compress2(to: *mut u8, room: *mut usize, from: *const u8, len: usize, level: i32) -> i32;
    fn compressBound(len: usize) -> usize;
    fn crc32(crc: usize, from: *const u8, len: u32) -> usize;
}

/// A picture as a PNG file.
pub fn png(p: &Pixels) -> Vec<u8> {
    let mut raw = Vec::with_capacity((p.width * 3 + 1) * p.height);
    for row in p.data.chunks(p.width.max(1)) {
        raw.push(0);
        row.iter().for_each(|v| raw.extend_from_slice(&v.to_le_bytes()[..3]));
    }
    // SAFETY: zlib gets the sizes of both buffers, and says how much of the second it used
    let packed = unsafe {
        let mut size = compressBound(raw.len());
        let mut to = vec![0; size];
        compress2(to.as_mut_ptr(), &mut size, raw.as_ptr(), raw.len(), 1);
        to.truncate(size);
        to
    };
    let mut out = b"\x89PNG\r\n\x1a\n".to_vec();
    let mut part = |kind: &[u8], data: &[u8]| {
        let body = [kind, data].concat();
        out.extend((data.len() as u32).to_be_bytes());
        out.extend(&body);
        // SAFETY: the pointer and the length are those of `body`
        out.extend((unsafe { crc32(0, body.as_ptr(), body.len() as u32) } as u32).to_be_bytes());
    };
    let mut head = Vec::from((p.width as u32).to_be_bytes());
    head.extend((p.height as u32).to_be_bytes());
    head.extend([8, 2, 0, 0, 0]);
    part(b"IHDR", &head);
    part(b"IDAT", &packed);
    part(b"IEND", &[]);
    out
}

/// The names of all layers with a picture, and its size. For tests.
pub fn pictures(s: &Scene) -> HashMap<String, (usize, usize)> {
    s.layers.values().filter_map(|l| l.front.as_ref().map(|p| (l.name.clone(), p.size()))).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    const RED: u32 = 0xff00_00ff;
    const GREEN: u32 = 0xff00_ff00;
    const BLACK: u32 = 0xff00_0000;

    fn plain(w: usize, h: usize, p: u32) -> Arc<Pixels> {
        Arc::new(Pixels { width: w, height: h, data: vec![p; w * h] })
    }

    fn drawn(s: &Scene) -> Pixels {
        let mut to = Pixels::new(4, 4);
        s.draw(&mut to);
        to
    }

    /// Tests run at the same time, and there is one screen: who draws on that one holds this.
    static ONE_AT_A_TIME: Mutex<()> = Mutex::new(());

    #[test]
    fn later_layers_lie_on_top_and_order_wins() {
        let mut s = Scene::default();
        let (a, b) = (s.add("a", None), s.add("b", None));
        s.show(a, plain(4, 4, RED), 0);
        s.show(b, plain(2, 2, GREEN), 0);
        s.change(b, &Change::Position(1., 1.));
        let p = drawn(&s);
        assert_eq!([p.data[0], p.data[5], p.data[10], p.data[15]], [RED, GREEN, GREEN, RED]);
        s.change(a, &Change::Order(1));
        assert_eq!(drawn(&s).data[5], RED);
    }

    #[test]
    fn the_display_keeps_a_picture_until_its_next_refresh() {
        let mut s = Scene::default();
        let a = s.add("a", None);
        let (next, mut to) = (slot() + 1000, Pixels::new(4, 4));
        s.show(a, plain(4, 4, RED), next);
        assert_eq!(s.count_to(next), 0);
        s.draw_latched(&mut to.canvas(), 1);
        assert_eq!((to.data[0], drawn(&s).data[0]), (BLACK, RED));
        assert_eq!(s.count_to(next + 1), 1);
        s.show(a, plain(4, 4, GREEN), next + 1);
        s.draw_latched(&mut to.canvas(), 1);
        assert_eq!((to.data[0], drawn(&s).data[0]), (RED, GREEN));
        assert_eq!(s.count_to(next + 2), 2);
        s.draw_latched(&mut to.canvas(), 1);
        assert_eq!(to.data[0], GREEN);
    }

    #[test]
    fn half_seen() {
        let mut s = Scene::default();
        let a = s.add("a", None);
        s.show(a, plain(4, 4, 0xffff_ffff), 0);
        s.change(a, &Change::Alpha(0.5));
        let v = drawn(&s).data[0];
        assert!(v >> 24 >= 254 && (126..=129).contains(&(v & 0xff)), "{v:x}");
        s.change(a, &Change::Alpha(0.));
        assert_eq!(drawn(&s).data[0], BLACK);
    }

    #[test]
    fn a_child_moves_with_its_parent_and_is_cropped_by_it() {
        let mut s = Scene::default();
        let a = s.add("a", None);
        let b = s.add("b", Some(a));
        s.show(b, plain(4, 4, GREEN), 0);
        s.change(a, &Change::Position(1., 0.));
        s.change(a, &Change::Crop(Some(Rect { left: 0, top: 0, right: 2, bottom: 1 })));
        let p = drawn(&s);
        assert_eq!(p.data[..8], [BLACK, GREEN, GREEN, BLACK, BLACK, BLACK, BLACK, BLACK]);
        s.change(a, &Change::Shown(false));
        assert_eq!(drawn(&s).data[1], BLACK);
    }

    #[test]
    fn a_negative_order_lies_below_the_parent() {
        let mut s = Scene::default();
        let a = s.add("window", None);
        let hole = Arc::new(Pixels { width: 2, height: 1, data: vec![RED, 0] });
        s.show(a, hole, 0);
        let b = s.add("video", Some(a));
        s.show(b, plain(4, 4, GREEN), 0);
        s.change(b, &Change::Order(-1));
        assert_eq!(drawn(&s).data[..2], [RED, GREEN]);
    }

    #[test]
    fn scaled_and_outside_of_the_screen() {
        let mut s = Scene::default();
        let a = s.add("a", None);
        s.show(a, Arc::new(Pixels { width: 2, height: 1, data: vec![RED, GREEN] }), 0);
        s.change(a, &Change::Scale(4., 4.));
        s.change(a, &Change::Position(-2., -1.));
        assert_eq!(drawn(&s).data[..4], [RED, RED, GREEN, GREEN]);
    }

    #[test]
    fn a_layer_goes_with_its_last_handle_unless_it_belongs_to_another() {
        let mut s = Scene::default();
        let a = s.add("a", None);
        let b = s.add("b", Some(a));
        s.release(b);
        assert_eq!(s.layers.len(), 2);
        s.hold(a);
        s.release(a);
        assert_eq!(s.layers.len(), 2);
        s.release(a);
        assert_eq!(s.layers.len(), 0);
    }

    #[test]
    fn a_window_shows_only_what_was_posted() {
        let _mine = ONE_AT_A_TIME.lock().unwrap_or_else(|e| e.into_inner());
        // SAFETY: everything comes from the functions that made it
        unsafe {
            let layer = cap_layer_new(c"w".as_ptr(), 0);
            let w = cap_window_new(layer, 2, 2);
            let (mut width, mut height) = (0, 0);
            let p = cap_window_pixels(w, &mut width, &mut height).cast::<u32>();
            assert_eq!((width, height), (2, 2));
            let mut screen = [0; 4];
            *p = RED;
            cap_screen_draw(screen.as_mut_ptr(), 2, 2);
            assert_eq!(screen[0], BLACK);
            let before = cap_screen_wait(u64::MAX, 0);
            for i in 1..=5 {
                assert_eq!(cap_window_post(w, true, false), i);
            }
            assert!(cap_screen_wait(before, 1000) > before);
            let p = cap_window_pixels(w, &mut width, &mut height).cast::<u32>();
            assert_eq!(*p, RED);
            *p = GREEN;
            cap_screen_draw(screen.as_mut_ptr(), 2, 2);
            assert_eq!(screen[0], RED);
            cap_window_free(w);
            cap_layer_release(layer);
        }
    }

    #[test]
    fn a_picture_of_opengl_stays_where_it_is_until_the_next_one() {
        let _mine = ONE_AT_A_TIME.lock().unwrap_or_else(|e| e.into_inner());
        static DONE: AtomicU64 = AtomicU64::new(0);
        unsafe extern "C" fn done(owner: *mut c_void) {
            DONE.fetch_add(owner as u64, Relaxed);
        }
        let at = |p: &[u32]| p.as_ptr().cast::<c_void>();
        // The display shows a picture until its next refresh, also if there is a newer one
        let refresh = || {
            scene().count_to(u64::MAX);
        };
        // Two rows of two pixels and one that is not part of them, the lowest row first
        let (first, second) = ([GREEN, GREEN, 0, RED, RED, 0], [RED; 6]);
        let mut s = Scene::default();
        let a = s.add("a", None);
        let frame = Shared { width: 2, height: 2, data: at(&first).cast(), row_bytes: 12, bottom_up: true, done, owner: 1 as *mut c_void };
        s.show(a, Front::Shared(Arc::new(frame)), 0);
        let p = drawn(&s);
        assert_eq!([p.data[0], p.data[1], p.data[2], p.data[4], p.data[5]], [RED, RED, BLACK, GREEN, GREEN]);
        assert_eq!(DONE.load(Relaxed), 0);
        s.show(a, plain(1, 1, RED), 0);
        assert_eq!(DONE.load(Relaxed), 0);
        s.count_to(u64::MAX);
        assert_eq!(DONE.load(Relaxed), 1);
        // SAFETY: both pictures outlive the window and the layer
        unsafe {
            let layer = cap_layer_new(c"gl".as_ptr(), 0);
            let w = cap_window_new(layer, 1, 1);
            assert_eq!(cap_window_show(w, at(&first), 2, 2, 12, true, done, 10 as *mut c_void, false, false), 1);
            assert_eq!(cap_window_show(w, at(&second), 2, 2, 12, true, done, 100 as *mut c_void, false, false), 2);
            refresh();
            assert_eq!(DONE.load(Relaxed), 11);
            assert_eq!(cap_window_show(w, at(&first), 2, 2, 12, true, done, 1000 as *mut c_void, false, false), 3);
            // Whoever reads the window or draws into it with the processor finds the last picture, the right way up
            let (mut width, mut height) = (0, 0);
            let p = cap_window_pixels(w, &mut width, &mut height).cast::<u32>();
            assert_eq!((width, height, *p, *p.add(3)), (2, 2, RED, GREEN));
            cap_window_free(w);
            refresh();
            assert_eq!(DONE.load(Relaxed), 111);
            cap_layer_release(layer);
            refresh();
            assert_eq!(DONE.load(Relaxed), 1111);
        }
    }

    #[test]
    fn a_file_that_others_can_read() {
        let file = png(&Pixels { width: 1, height: 1, data: vec![RED] });
        assert_eq!(&file[..8], b"\x89PNG\r\n\x1a\n");
        assert_eq!(&file[file.len() - 12..], [0, 0, 0, 0, b'I', b'E', b'N', b'D', 0xae, 0x42, 0x60, 0x82]);
    }

    #[test]
    fn who_waits_for_the_display_wakes_at_the_refresh() {
        let _one = ONE_AT_A_TIME.lock().unwrap_or_else(|e| e.into_inner());
        // SAFETY: as in C++
        unsafe {
            let layer = cap_layer_new(c"waits".as_ptr(), 0);
            let w = cap_window_new(layer, 1, 1);
            std::thread::sleep(Duration::from_nanos(2 * period()));
            let seen = cap_screen_shown();
            assert_eq!(cap_screen_wait_shown(seen, 1), seen, "nothing came");
            cap_window_post(w, true, false);
            let due = until((*w).slot + 1);
            let start = Instant::now();
            assert!(cap_screen_wait_shown(seen, 1000) > seen);
            assert!(start.elapsed() + Duration::from_millis(1) >= due, "not before the refresh");
            assert!(start.elapsed() < due + Duration::from_millis(50), "{:?}", start.elapsed());
            cap_window_free(w);
            cap_layer_release(layer);
        }
    }

    #[test]
    fn frames_go_once_nothing_is_drawn() {
        let _mine = ONE_AT_A_TIME.lock().unwrap_or_else(|e| e.into_inner());
        // SAFETY: everything comes from the functions that made it
        unsafe {
            let layer = cap_layer_new(c"still".as_ptr(), 0);
            let w = cap_window_new(layer, 2, 2);
            let (mut width, mut height) = (0, 0);
            let mut draw = |color: u32| {
                *cap_window_pixels(w, &mut width, &mut height).cast::<u32>() = color;
                cap_window_post(w, false, false);
                scene().count_to(u64::MAX);     // the display shows it
            };
            [RED, GREEN, RED].into_iter().for_each(&mut draw);
            let kept = (*w).spares().iter().map(|s| Arc::downgrade(&s.0)).collect::<Vec<_>>();
            assert!(!kept.is_empty());
            std::thread::sleep(Still::AFTER / 2);
            assert_eq!((*w).spares().len(), kept.len(), "too early");
            std::thread::sleep(Still::AFTER);
            assert!((*w).spares().is_empty() && kept.iter().all(|f| f.strong_count() == 0), "somebody still holds one");
            assert!(STILL.of().last.is_none(), "it sleeps until something is drawn");
            [GREEN, RED, GREEN].into_iter().for_each(&mut draw);
            assert_eq!(((*w).spares().len(), *cap_window_last(w, &mut width, &mut height).cast::<u32>()), (kept.len(), GREEN));
            cap_window_free(w);
            cap_layer_release(layer);
        }
    }

    #[test]
    fn who_waits_for_the_display_can_be_called_away() {
        let _one = ONE_AT_A_TIME.lock().unwrap_or_else(|e| e.into_inner());
        scene().count_to(u64::MAX);
        let (seen, start) = (cap_screen_shown(), Instant::now());
        cap_screen_nudge();
        assert_eq!(cap_screen_wait_shown(seen, 5000), seen, "called before the wait");
        let other = std::thread::spawn(|| {
            std::thread::sleep(Duration::from_millis(30));
            cap_screen_nudge();
        });
        assert_eq!(cap_screen_wait_shown(seen, 5000), seen, "called during the wait");
        assert!(start.elapsed() >= Duration::from_millis(30) && start.elapsed() < Duration::from_secs(2));
        cap_screen_wait_shown(seen, 20);
        assert!(start.elapsed() >= Duration::from_millis(50), "only once");
        assert!(other.join().is_ok());
    }

    #[test]
    fn the_first_picture_after_a_while_is_shown_at_once() {
        let _one = ONE_AT_A_TIME.lock().unwrap_or_else(|e| e.into_inner());
        DRAWN.store(period() / 2, Relaxed); // so that the display takes its pictures 10 ms after each vsync
        // SAFETY: as in C++
        unsafe {
            let layer = cap_layer_new(c"first".as_ptr(), 0);
            let w = cap_window_new(layer, 1, 1);
            // Just after a vsync, when there is the longest wait
            let post = |in_turn, alone| {
                std::thread::sleep(Duration::from_nanos(period() - now() % period()));
                cap_window_post(w, in_turn, alone);
            };
            let still = || {
                std::thread::sleep(Duration::from_millis(130));
                cap_screen_shown()
            };
            let seen = still();
            post(true, true);
            assert_eq!(cap_screen_shown(), seen + 1, "at once");
            post(true, true);
            assert_eq!(cap_screen_shown(), seen + 1, "the next one waits for its refresh");
            assert_eq!(cap_screen_wait_shown(seen + 1, 1000), seen + 2);
            for (in_turn, alone, what) in [(false, true, "a video"), (true, false, "what comes with something else")] {
                let seen = still();
                post(in_turn, alone);
                assert_eq!(cap_screen_shown(), seen, "{what}");
            }
            cap_window_free(w);
            cap_layer_release(layer);
        }
    }

    #[test]
    fn the_display_waits_for_as_long_as_the_app_draws() {
        let _one = ONE_AT_A_TIME.lock().unwrap_or_else(|e| e.into_inner());
        DRAWN.store(0, Relaxed);
        assert_eq!(later(), period() / 3);
        DRAWN.store(period() / 2, Relaxed);
        assert_eq!(later(), period() / 2 + period() / 8);
        DRAWN.store(u64::MAX / 2, Relaxed);
        assert_eq!(later(), period() * 3 / 4);
        super::drawn();
        assert!(DRAWN.load(Relaxed) <= period());
    }

    /// Numbers that look random and are the same each time.
    struct Dice(u64);

    impl Dice {
        fn to(&mut self, n: usize) -> usize {
            self.0 ^= self.0 << 13;
            self.0 ^= self.0 >> 7;
            self.0 ^= self.0 << 17;
            (self.0 >> 20) as usize % n
        }

        fn pixel(&mut self) -> u32 {
            let a = [0, 128, 255, 255][self.to(4)];
            a << 24 | (self.to(a as usize + 1) as u32) << 16 | (self.to(a as usize + 1) as u32) << 8 | self.to(a as usize + 1) as u32
        }

        fn rect(&mut self, w: usize, h: usize) -> Rect {
            let (left, top) = (self.to(w) as i32, self.to(h) as i32);
            Rect { left, top, right: left + 1 + self.to(w - left as usize) as i32, bottom: top + 1 + self.to(h - top as usize) as i32 }
        }
    }

    /// Two windows draw, move, and come and go in any way; each picture is the same as one where everything is drawn anew.
    #[test]
    fn what_is_kept_is_what_would_be_drawn() {
        let _mine = ONE_AT_A_TIME.lock().unwrap_or_else(|e| e.into_inner());
        unsafe extern "C" fn done(owner: *mut c_void) {
            drop(Box::from_raw(owner.cast::<Vec<u32>>()));
        }
        const W: usize = 23;
        const H: usize = 17;
        let (mut width, mut height, mut continues, mut parts) = (0, 0, false, 0);
        for seed in 1..=60 {
            let mut dice = Dice(0x9e37_79b9_7f4a_7c15u64.wrapping_mul(seed));
            // SAFETY: everything comes from the functions that made it, and all that is written lies within the sizes they gave
            unsafe {
                let layers = [cap_layer_new(c"a".as_ptr(), 0), cap_layer_new(c"b".as_ptr(), 0)];
                let windows = layers.map(|l| cap_window_new(l, W as i32, H as i32));
                let mut meant = [(W, H, vec![0u32; W * H]), (W, H, vec![0u32; W * H])];
                let mut memory = [vec![7u32; W * H], vec![7u32; W * H], vec![7u32; W * H]];
                let mut posted = [false; 2];
                for step in 0..300 {
                    let i = dice.to(2);
                    let (w, (mw, mh, content)) = (windows[i], &mut meant[i]);
                    match dice.to(16) {
                        0..=6 => {
                            let p = cap_window_begin(w, &mut width, &mut height, &mut continues).cast::<u32>();
                            assert_eq!((width as usize, height as usize, continues), (*mw, *mh, posted[i]));
                            let r = if continues { dice.rect(*mw, *mh) } else { Rect::all(*mw, *mh) };
                            cap_window_keep(w, r.left, r.top, r.right, r.bottom);
                            for (x, y) in (r.top..r.bottom).flat_map(|y| (r.left..r.right).map(move |x| (x as usize, y as usize))) {
                                content[y * *mw + x] = dice.pixel();
                                *p.add(y * *mw + x) = content[y * *mw + x];
                            }
                            cap_window_post(w, false, false);
                            posted[i] = true;
                        }
                        7 => {
                            let p = cap_window_pixels(w, &mut width, &mut height).cast::<u32>();
                            assert_eq!(std::slice::from_raw_parts(p, *mw * *mh), &content[..], "seed {seed} step {step}");
                            let at = dice.to(content.len());
                            content[at] = dice.pixel();
                            *p.add(at) = content[at];
                            cap_window_post(w, false, false);
                            posted[i] = true;
                        }
                        8 => {
                            // Begun, and never shown
                            let p = cap_window_begin(w, &mut width, &mut height, &mut continues).cast::<u32>();
                            let r = dice.rect(*mw, *mh);
                            if dice.to(2) == 0 {
                                cap_window_keep(w, r.left, r.top, r.right, r.bottom);
                                *p.add(r.top as usize * *mw + r.left as usize) = dice.pixel();
                            }
                        }
                        9 => {
                            content.iter_mut().for_each(|p| *p = dice.pixel());
                            let owner = Box::into_raw(Box::new(content.clone()));
                            cap_window_show(w, (*owner).as_ptr().cast(), *mw as i32, *mh as i32, *mw as i32 * 4, false, done, owner.cast(), false, false);
                            posted[i] = true;
                        }
                        10 if dice.to(3) == 0 => {
                            let size = (1 + dice.to(W + 4), 1 + dice.to(H + 4));
                            cap_window_set(w, layers[i], size.0 as i32, size.1 as i32);
                            if size != (*mw, *mh) {
                                (*mw, *mh) = size;
                                *content = vec![0; size.0 * size.1];
                                posted[i] = false;
                            }
                        }
                        n => {
                            let change = match n {
                                11 => Change::Position(dice.to(40) as f32 / 2. - 8., dice.to(40) as f32 / 2. - 8.),
                                12 => Change::Alpha([0., 0.5, 1., 1.][dice.to(4)]),
                                13 => Change::Opaque(dice.to(2) == 0),
                                14 => Change::Crop((dice.to(2) == 0).then(|| dice.rect(W, H))),
                                15 if dice.to(3) == 0 => Change::Scale(1.5, 0.5),
                                15 => Change::Scale(1., 1.),
                                _ => Change::Order(dice.to(3) as i32),
                            };
                            scene().change(layers[i], &change);
                        }
                    }
                    if dice.to(20) == 0 {
                        STILL.let_go();
                    }
                    if posted[i] && dice.to(4) == 0 {
                        let p = cap_window_last(w, &mut width, &mut height).cast::<u32>();
                        assert_eq!(std::slice::from_raw_parts(p, meant[i].2.len()), &meant[i].2[..], "seed {seed} step {step}");
                    }
                    if dice.to(3) > 0 {
                        let mut s = scene();
                        s.count_to(u64::MAX);
                        let mut all = Pixels::new(W, H);
                        s.draw_latched(&mut all.canvas(), 0);
                        let n = dice.to(3);
                        let before = s.targets.iter().find(|t| t.id == 100 + n as u64).map(|t| t.seen.clone());
                        if let Some(before) = before {
                            let now = s.seen(Rect::all(W, H));
                            parts += usize::from(s.differs(&before, &now, Rect::all(W, H)) != Rect::all(W, H));
                        }
                        s.draw_latched(&mut Canvas { width: W, height: H, data: &mut memory[n] }, 100 + n as u64);
                        assert_eq!(memory[n], all.data, "seed {seed} step {step}");
                    }
                }
                scene().targets.clear();
                windows.iter().for_each(|w| cap_window_free(*w));
                layers.iter().for_each(|l| cap_layer_release(*l));
            }
        }
        assert!(parts > 1000, "only {parts} were drawn in part");
    }
}
