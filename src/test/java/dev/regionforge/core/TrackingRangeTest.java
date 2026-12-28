package dev.regionforge.core;

import java.util.Random;
import static dev.regionforge.core.TrackingFrame.Update.*;

/** Compare the fast outer bound to the exact horizontal range used by the tracker.
 * Only an impossible pair with a known missing viewer may skip removal. */
final class TrackingRangeTest {
    private int assertions;
    private void check(boolean valid) {
        if (!valid) throw new AssertionError("missed or spurious tracking update");
        assertions++;
    }

    int run() {
        var viewer = new Object();
        long bit = TrackingFrame.mask(viewer);
        for (double limit : new double[]{16, 80, 96, 128, 160, 512, 528}) {
            for (double sign : new double[]{-1, 1}) {
                for (long history : new long[]{-1L, bit, 0L}) {
                    check(TrackingFrame.update(sign * limit, 0, limit, history, viewer) == CHECK);
                    check(TrackingFrame.update(0, sign * limit, limit, history, viewer) == CHECK);
                    check(TrackingFrame.update(Math.nextDown(limit), 0, limit, history, viewer) == CHECK);
                    check(TrackingFrame.update(Math.nextUp(limit), 0, limit, history, viewer)
                            == (history == 0 ? ABSENT : REMOVE));
                    check(TrackingFrame.update(sign * limit, 1, limit, history, viewer)
                            == (history == 0 ? ABSENT : REMOVE));
                }
            }
        }
        // Integer 3-4-5 triangle at the exact circular boundary.
        check(TrackingFrame.update(48, -64, 80, 0L, viewer) == CHECK);
        check(TrackingFrame.update(48, -65, 80, 0L, viewer) == ABSENT);
        check(TrackingFrame.update(48, -65, 80, bit | 5, viewer) == REMOVE);
        check(TrackingFrame.update(120, 20, 80, 0L, null) == CHECK);
        for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            check(TrackingFrame.update(invalid, 12, 80, 0L, viewer) == CHECK);
            check(TrackingFrame.update(12, invalid, 80, 0L, viewer) == CHECK);
            check(TrackingFrame.update(600, 400, invalid, 0L, viewer) == CHECK);
        }
        check(TrackingFrame.update(117, 20, 0, 0L, viewer) == CHECK);
        check(TrackingFrame.update(117, 20, -16, 0L, viewer) == CHECK);

        var random = new Random(235119L);
        var observers = new Object[64];
        for (int i = 0; i < observers.length; i++) observers[i] = new Object();
        for (int round = 0; round < 512; round++) {
            int distance = 2 + random.nextInt(32);
            double cap = distance * 16;
            long history = 0L;
            int paired = random.nextInt(observers.length + 1);
            for (int i = 0; i < paired; i++) history |= TrackingFrame.mask(observers[i]);
            for (int i = 0; i < observers.length; i++) {
                double dx = random.nextDouble(-700, 700);
                double dz = random.nextDouble(-700, 700);
                int withPassengers = random.nextInt(1, 1025);
                double range = Math.min(withPassengers, distance * 16);
                var action = TrackingFrame.update(dx, dz, cap, history, observers[i]);
                boolean inside = dx * dx + dz * dz <= range * range;
                check(!inside || action == CHECK);
                check(action != ABSENT || i >= paired);
                check((action == CHECK) == (dx * dx + dz * dz <= cap * cap));
                check(action != REMOVE || TrackingFrame.mightSee(history, observers[i]));
            }
        }
        System.out.println("PASS tracking range, exact boundary, viewer masks and conservative fallback");
        return assertions;
    }
    public static void main(String[] args) { System.out.println("checks " + new TrackingRangeTest().run()); }
}
