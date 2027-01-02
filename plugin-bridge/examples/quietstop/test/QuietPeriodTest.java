package example.quietstop;

import static example.quietstop.QuietPeriod.Result.*;

public final class QuietPeriodTest {
    private static int checks;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Check "+(checks+1));
        checks++;
    }
    public static void main(String[] args) {
        var period=new QuietPeriod();
        long start=Long.MAX_VALUE-50L;
        check(period.tick(start,7,false)==CANCEL);
        period.start(start,7);
        try { period.start(start,7);throw new AssertionError(); }
        catch (IllegalStateException expected) { checks++; }
        for(int i=0;i<60;i++) check(period.tick(start+1_000_000L*i,7,false)==WAIT);
        check(period.tick(start+2_999_999_999L,7,false)==WAIT);
        check(period.tick(start+3_000_000_000L,7,false)==READY);
        check(!period.active());
        check(period.tick(start+4_000_000_000L,7,false)==CANCEL);
        period.start(0,10);
        for(int i=0;i<59;i++) check(period.tick(4_000_000_000L,10,false)==WAIT);
        check(period.tick(4_000_000_000L,11,false)==CANCEL);
        check(!period.active());
        period.start(0,12);
        check(period.tick(5_000_000_000L,12,true)==CANCEL);
        period.start(0,13);
        period.cancel();
        check(period.tick(3_000_000_000L,13,false)==CANCEL);
        period.start(0,13);
        for(int i=0;i<59;i++) check(period.tick(3_000_000_000L,13,false)==WAIT);
        check(period.tick(3_000_000_000L,13,false)==READY);
        System.out.println("PASS "+checks+" SoilQuietStop checks");
    }
}
