package capdroid.engine;

import java.util.List;
import java.util.Random;

/** A finger that moves a pixel each millisecond for a second, and then rests. Its events come up to 1.5 ms late. */
class Check {
    private static final long SECOND = 1_000_000_000, DOWN = 5 * SECOND;
    private static boolean failed;

    public static void main(String[] args) {
        for (int hz : new int[] {60, 120}) {
            for (int events : new int[] {60, 90, 120, 125, 240}) {
                moves(hz, events);
            }
        }
        Moves moves = new Moves();
        moves.start(DOWN, 0, 0);
        moves.add(DOWN + 8_000_000, 0, 8);
        moves.add(DOWN + 16_000_000, 0, 16);
        check("all that is left", moves.rest().size() == 2);
        check("and it stays there", moves.take(DOWN + SECOND / 2).stream().allMatch(p -> p.y() == 16));
        System.exit(failed ? 1 : 0);
    }

    private static void moves(int hz, int events) {
        Random random = new Random(1);
        long period = SECOND / hz;
        int empty = 0, back = 0, wrongEnd = 0, restless = 0, repeated = 0;
        double off = 0;
        for (int run = 0; run < 200; run++) {
            Moves moves = new Moves();
            moves.start(DOWN, 0, 0);
            long next = DOWN + SECOND / events, told = DOWN;
            float y = 0, sent = 0;
            int n = 1;
            for (long picture = DOWN + (long) (random.nextDouble() * period); picture < DOWN + SECOND + SECOND / 5; picture += period) {
                while (next < DOWN + SECOND && next + (long) (random.nextDouble() * 1_500_000) <= picture) {
                    boolean first = moves.first();
                    moves.add(next, 0, sent = (next - DOWN) / 1e6f);
                    if (first) {    // as InputDispatcher does
                        told = moves.rest().get(0).time();
                        y = sent;
                    }
                    next = DOWN + ++n * SECOND / events;
                }
                List<Moves.Point> got = moves.take(picture);
                for (Moves.Point p : got) {
                    repeated += p.time() <= told ? 1 : 0;
                    told = p.time();
                }
                boolean steady = picture > DOWN + SECOND / 20 && picture < DOWN + SECOND - SECOND / 20;
                if (steady && got.isEmpty()) {
                    empty++;
                }
                if (!got.isEmpty()) {
                    float now = got.get(got.size() - 1).y();
                    if (steady) {
                        back += now < y ? 1 : 0;
                        off = Math.max(off, Math.abs(now - (picture - Moves.BEFORE - DOWN) / 1e6));
                    }
                    y = now;
                }
            }
            wrongEnd += y == sent ? 0 : 1;
            restless += moves.moving() ? 1 : 0;
        }
        String what = hz + " pictures, " + events + " events a second: ";
        check(what + "each picture has a position", empty == 0);
        check(what + "never back", back == 0);
        check(what + "where the finger was then", off < 6);
        check(what + "no time twice", repeated == 0);
        check(what + "it ends where the finger does", wrongEnd == 0);
        check(what + "and then rests", restless == 0);
    }

    private static void check(String what, boolean fine) {
        failed |= !fine;
        System.out.println((fine ? "pass " : "FAIL ") + what);
    }
}
