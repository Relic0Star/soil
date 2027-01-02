package dev.regionforge.core;

final class ClockBudgetTest {
    private int checks;

    private void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
        checks++;
    }

    public int run() {
        var budget = new ClockBudget(512);
        budget.observe(20_000_000L, 512, 0);
        check(budget.current() == 512, "one slow pass cut throughput");
        budget.observe(50_000L, 1, 0);
        budget.observe(20_000_000L, 0, 512);
        check(budget.current() == 512, "unrelated spikes accumulated");
        budget.observe(20_000_000L, 0, 512);
        int reduced = budget.current();
        check(reduced > 0 && reduced < 512, "expensive delivery did not back off");
        budget.observe(Long.MAX_VALUE, 0, 0);
        budget.observe(1, 0, 0);
        budget.observe(-1, reduced, reduced);
        check(budget.current() == reduced, "idle or invalid sample changed quota");
        budget.observe(50_000L, 1, 0);
        check(budget.current() > reduced && budget.current() < 512, "light flow did not recover gradually");

        // A steady backlog with a fixed 125 us owner cost per slot should settle.
        for (int pass = 0; pass < 32; pass++)
            budget.observe(125_000L * budget.current(), budget.current(), 0);
        int steady = budget.current();
        check(steady >= 8 && steady <= 16, "steady load missed the 1-2 ms band");
        for (int pass = 0; pass < 16; pass++) {
            budget.observe(125_000L * steady, steady, 0);
            check(budget.current() == steady, "steady backlog oscillated");
        }

        budget.observe(20_000_000L, steady, 0);
        budget.reset();
        check(budget.current() == 512, "restart kept the reduced quota");
        budget.observe(20_000_000L, 512, 0);
        check(budget.current() == 512, "restart kept the previous overrun");

        // A producer-only pass tells us nothing about the price of a commit.
        var alternating = new ClockBudget(512);
        alternating.observe(20_000_000L, 0, 512);
        alternating.observe(100_000L, 512, 0);
        alternating.observe(20_000_000L, 0, 512);
        check(alternating.current() < 512, "cheap intake masked repeated expensive delivery");
        int afterDelivery = alternating.current();
        alternating.observe(20_000_000L, 32, 0);
        alternating.observe(100_000L, 0, 32);
        alternating.observe(20_000_000L, 32, 0);
        check(alternating.current() < afterDelivery, "cheap delivery masked repeated expensive intake");

        var busy = new ClockBudget(512);
        long shortTarget = ClockBudget.TARGET_NANOS / 4;
        busy.observe(shortTarget, 1, 0, shortTarget);
        busy.observe(shortTarget, 1, 0, shortTarget);
        check(busy.current() == 256, "busy passes used the normal timing threshold");
        busy.observe(shortTarget / 2, 1, 0, shortTarget);
        check(busy.current() == 256, "busy pass recovered above its lower threshold");
        busy.observe(shortTarget / 2 - 1, 1, 0, shortTarget);
        check(busy.current() > 256, "cheap busy pass could not recover");

        for (int maximum = 1; maximum <= 512; maximum++) {
            var quota = new ClockBudget(maximum);
            check(quota.current() == maximum, "cold start throttled");
            for (int pass = 0; pass < 32; pass++)
                quota.observe(Long.MAX_VALUE, quota.current(), quota.current());
            check(quota.current() == 1, "lost progress or failed to back off");
            for (int pass = 0; pass < 36; pass++) {
                int before = quota.current();
                quota.observe(10_000L, before, before);
                check(quota.current() >= before && quota.current() <= maximum, "recovery escaped bounds");
            }
            check(quota.current() == maximum, "cheap backlog stayed throttled");
        }
        System.out.println("PASS adaptive clock owner quota, steady load, progress and recovery");
        return checks;
    }

    public static void main(String[] args) { System.out.println("checks " + new ClockBudgetTest().run()); }
}
