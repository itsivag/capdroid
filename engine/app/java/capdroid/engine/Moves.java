package capdroid.engine;

import java.util.ArrayList;
import java.util.List;

/**
 * A finger's movements, as the app gets them: one position for each picture, as on a phone (InputConsumer). The finger's events come at a pace
 * of their own. If each went to the app at once, some pictures would have two of them, and others none, which then would not be drawn at all.
 * So every picture shows where the finger was at the same time before it, which lies between two events, or a little after the last one.
 */
final class Moves {
    /** So long before the picture, in ns: late enough that there mostly is an event after it. */
    static final long BEFORE = 5_000_000;
    private static final long CLOSE = 2_000_000, FAR = 20_000_000, AHEAD = 8_000_000;

    record Point(long time, float x, float y, boolean guessed) {}

    private final List<Point> waiting = new ArrayList<>();
    private Point last, before;     // the newest that came until the last picture, and the one before it
    private Point told;             // what the app knows
    private boolean rests = true;

    /** The finger came down, and the app knows. */
    void start(long time, float x, float y) {
        waiting.clear();
        before = null;
        last = told = new Point(time, x, y, false);
        rests = true;
    }

    void add(long time, float x, float y) {
        waiting.add(new Point(time, x, y, false));
        rests = false;
    }

    /** For the picture of this time: the events until then, and where the finger is. Empty if there is nothing new. */
    List<Point> take(long picture) {
        long until = picture - BEFORE;
        List<Point> all = new ArrayList<>();
        while (!waiting.isEmpty() && waiting.get(0).time <= until) {
            all.add(next());
        }
        Point here = null;
        if (!waiting.isEmpty()) {
            here = between(last, waiting.get(0), until);
        } else if (until - last.time > FAR) {   // it has stopped, and not where it was going to
            here = new Point(until, last.x, last.y, true);
            rests = true;
        } else if (before != null) {
            here = between(before, last, Math.min(until, last.time + Math.min((last.time - before.time) / 2, AHEAD)));
        }
        if (here != null) {
            all.add(here);
        }
        return news(all);
    }

    private Point next() {
        before = last;
        return last = waiting.remove(0);
    }

    /** Whether the finger has only come down until now. Its first movement should not wait: what it touched stands still until then. */
    boolean first() {
        return before == null;
    }

    /** All that is left, for who does not wait for a picture, and before the finger goes up. */
    List<Point> rest() {
        List<Point> all = new ArrayList<>();
        while (!waiting.isEmpty()) {
            all.add(next());
        }
        rests = true;
        return news(all);
    }

    /** Whether the next picture may need something. */
    boolean moving() {
        return !rests;
    }

    /** Without what is no later than what the app knows, and a guess that changes nothing. */
    private List<Point> news(List<Point> all) {
        List<Point> news = new ArrayList<>();
        for (Point p : all) {
            if (p.time > told.time && !(p.guessed && p.x == told.x && p.y == told.y)) {
                news.add(p);
                told = p;
            }
        }
        return news;
    }

    /** On the line through both, or null if they are too close together or too far apart to say. */
    private static Point between(Point a, Point b, long time) {
        if (b.time - a.time < CLOSE || b.time - a.time > FAR) {
            return null;
        }
        float part = (float) (time - a.time) / (b.time - a.time);
        return new Point(time, a.x + (b.x - a.x) * part, a.y + (b.y - a.y) * part, true);
    }
}
