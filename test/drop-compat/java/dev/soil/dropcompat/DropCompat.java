package dev.soil.dropcompat;

import java.util.concurrent.atomic.AtomicLong;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.fml.common.Mod;

/** Test-only observer. The server lifecycle event identifies the real owner thread. */
@Mod("soildropcompat")
public final class DropCompat {
    private static final AtomicLong updates = new AtomicLong();
    private static final AtomicLong friction = new AtomicLong();
    private static final AtomicLong wrongOwner = new AtomicLong();
    private static volatile Thread owner;

    public DropCompat() {
        MinecraftForge.EVENT_BUS.addListener(this::started);
        MinecraftForge.EVENT_BUS.addListener(this::stopping);
    }

    private void started(ServerStartedEvent event) {
        owner = Thread.currentThread();
        System.out.println("RF_DROP_OVERRIDE_ACTIVE");
    }

    public static void observed(boolean atFriction) {
        Thread expected = owner;
        if (expected == null) return;
        (atFriction ? friction : updates).incrementAndGet();
        if (Thread.currentThread() != expected) wrongOwner.incrementAndGet();
    }

    private void stopping(ServerStoppingEvent event) {
        System.out.println("RF_DROP_OVERRIDE_RESULT updates=" + updates.get()
                + " friction=" + friction.get() + " wrongOwner=" + wrongOwner.get());
        owner = null;
    }
}
