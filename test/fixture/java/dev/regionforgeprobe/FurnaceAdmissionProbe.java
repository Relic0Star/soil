package dev.regionforgeprobe;

import dev.regionforge.api.RegionScheduler;
import java.nio.file.*;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;

/** One bounded owner backlog in a disposable world. The furnace's own cell stays free. */
final class FurnaceAdmissionProbe {
    private static final BlockPos SITE = new BlockPos(386, 80, 386);
    private FurnaceBlockEntity oven;
    private int captured, committed, samples, finished;

    FurnaceAdmissionProbe() {
        MinecraftForge.EVENT_BUS.addListener(this::commands);
        MinecraftForge.EVENT_BUS.addListener(this::frame);
    }

    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfcookadmission").requires(s -> s.hasPermission(4))
                .executes(ctx -> arm(ctx.getSource().getServer())));
    }

    private int arm(MinecraftServer server) {
        var root = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        var level = server.overworld();
        if (!server.isDedicatedServer() || Thread.currentThread() != server.getRunningThread()
                || oven != null || !root.getFileName().toString().matches("rf-cookadmission-[a-z0-9-]{1,30}")
                || !Files.isRegularFile(Path.of(".regionforge-test-only"), LinkOption.NOFOLLOW_LINKS)
                || !level.isLoaded(SITE) || !level.isEmptyBlock(SITE)
                || !level.isLoaded(new BlockPos(-382, 80, -382))) return 0;
        for (int i = 0; i < 24; i++) {
            RegionScheduler.submitIndependent(server, Level.OVERWORLD, -24, -24, world -> {
                // Exceed the 2 ms owner target, even if a park wakes early.
                long end = System.nanoTime() + 3_000_000L;
                for (long left; (left = end - System.nanoTime()) > 0; ) LockSupport.parkNanos(left);
                return ++captured;
            }, n -> n, (world, n) -> committed++);
        }
        level.setBlock(SITE, Blocks.FURNACE.defaultBlockState(), 3);
        oven = (FurnaceBlockEntity) level.getBlockEntity(SITE);
        oven.setItem(0, new ItemStack(Items.IRON_ORE));
        oven.setItem(1, new ItemStack(Items.COAL));
        System.out.println("RF_COOK_ADMISSION_ARMED");
        return 1;
    }

    private void frame(TickEvent.ServerTickEvent event) {
        if (oven == null || event.phase != TickEvent.Phase.END || samples >= 320 || finished >= 6) return;
        var tag = oven.saveWithoutMetadata();
        var output = oven.getItem(2);
        int iron = output.isEmpty() || output.is(Items.IRON_INGOT) ? output.getCount() : -1;
        System.out.println("RF_COOK_SAMPLE captured=" + captured + " tick=" + event.getServer().overworld().getGameTime()
                + " burn=" + tag.getShort("BurnTime") + " cook=" + tag.getShort("CookTime")
                + " input=" + oven.getItem(0).getCount() + " fuel=" + oven.getItem(1).getCount() + " iron=" + iron);
        if (iron > 0) finished++;
        if (++samples == 320 || finished == 6)
            System.out.println("RF_COOK_ADMISSION_END committed=" + committed);
    }
}
