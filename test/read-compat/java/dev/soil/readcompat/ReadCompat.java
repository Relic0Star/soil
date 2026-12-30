package dev.soil.readcompat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.ChunkStorage;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.common.Mod;

/** Test only. The hooks match a private ChunkPos by identity, never a world chunk. */
@Mod("soilreadcompat")
public final class ReadCompat {
    private static final AtomicInteger writes = new AtomicInteger(), hooks = new AtomicInteger(), wrongThread = new AtomicInteger();
    private static volatile ChunkPos watched;

    public ReadCompat() {
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, this::started);
    }

    public static void write(ChunkPos pos) {
        if (pos != null && pos == watched) writes.incrementAndGet();
    }

    public static void change(String source, ChunkPos pos, CompoundTag data) {
        if (pos == null || pos != watched || data == null || !"original".equals(data.m_128461_("test_payload"))) return;
        hooks.incrementAndGet();
        if (Thread.currentThread().getName().startsWith("RegionForge-Decode")) wrongThread.incrementAndGet();
        data.m_128359_("test_result", source);
    }

    private void started(ServerStartedEvent event) {
        try {
            Path marker = Path.of(".regionforge-test-only"), variant = Path.of(".soil-read-compat");
            if (!Files.isRegularFile(marker) || !Files.isRegularFile(variant)
                    || !Files.readString(marker).trim().equals("Disposable test server.")) return;
            String mode = Files.readString(variant).trim();
            if (!Set.of("control", "supplier", "storage").contains(mode)) return;
            Path dir = Files.createTempDirectory(Path.of("test-results"), "read-payload-");
            var fixer = event.getServer().m_129933_();
            ChunkPos pos = new ChunkPos(5, -7);
            watched = pos;
            var payload = new CompoundTag();
            payload.m_128359_("test_payload", "original");
            payload.m_128359_("test_result", "original");
            try (var store = new ChunkStorage(dir, fixer, true)) {
                store.m_63502_(pos, payload);
                store.m_63514_();
            }
            // A fresh vanilla worker cannot satisfy this from pendingWrites.
            try (var store = new ChunkStorage(dir, fixer, true)) {
                var read = store.m_223454_(pos).get(15, TimeUnit.SECONDS).orElseThrow();
                System.out.println("RF_READ_RESULT mode=" + mode + " raw=" + read.m_128461_("test_payload")
                        + " result=" + read.m_128461_("test_result") + " writes=" + writes.get()
                        + " hooks=" + hooks.get() + " wrongThread=" + wrongThread.get());
            }
        } catch (Exception failure) {
            throw new IllegalStateException("RF_READ_FAILED", failure);
        } finally {
            watched = null;
        }
    }
}
