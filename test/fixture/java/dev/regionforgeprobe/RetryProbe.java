package dev.regionforgeprobe;

import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.levelgen.LegacyRandomSource;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Create real vanilla POI retries on the owner, then retain them across
 * subsequent worker and owner ticks. A counting source makes an illegal
 * draw visible even on a machine where a concurrent RNG race is rare.
 */
final class RetryProbe {
    private final Thread owner = Thread.currentThread();
    private final AtomicInteger worker = new AtomicInteger(), serial = new AtomicInteger();
    private final AtomicInteger correct = new AtomicInteger(), wrong = new AtomicInteger();
    private final Object[] retries = new Object[4];
    private final Method attempt;

    private final class CheckedSource extends LegacyRandomSource {
        CheckedSource() { super(1234L); }
        @Override public int next(int bits) {
            // Never race the real shared generator, including on an unfixed build.
            if (Thread.currentThread()==owner) correct.incrementAndGet();
            else wrong.incrementAndGet();
            return 0;
        }
    }

    RetryProbe() {
        try {
            Class<?> retry = Class.forName("net.minecraft.world.entity.ai.behavior.AcquirePoi$JitteredLinearRetry");
            var constructor = retry.getDeclaredConstructor(RandomSource.class,long.class);
            constructor.setAccessible(true);
            attempt = retry.getDeclaredMethod("m_22380_",long.class);
            attempt.setAccessible(true);
            var source = new CheckedSource();
            for (int i=0;i<retries.length;i++) retries[i]=constructor.newInstance(source,0L);
            if (correct.get()!=retries.length) throw new IllegalStateException("POI owner source was bypassed");
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot exercise the Forge 1.20.1 retry",e);
        }
    }

    void sample(Villager villager) {
        for (int i=0;i<retries.length;i++) {
            if (!villager.getTags().contains("rf_retry_"+i)) continue;
            try {
                attempt.invoke(retries[i],villager.level().getGameTime());
                if (Thread.currentThread()==owner) serial.incrementAndGet();
                else worker.incrementAndGet();
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("POI retry failed",e);
            }
            return;
        }
    }

    String report() {
        return " retryWorkers="+worker+" retrySerial="+serial+" retryOwnerDraws="+correct+" retryUnsafe="+wrong;
    }
}
