package dev.regionforgeprobe;

import dev.regionforge.api.InventorySnapshot;
import dev.regionforge.api.RegionScheduler;
import dev.regionforge.api.RegionTask;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.EnchantmentTableBlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.capabilities.ICapabilityProvider;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.event.AttachCapabilitiesEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemStackHandler;

/** Attach a controlled, non-persistent handler only while placing each test table. */
final class InventoryGuardProbe {
    private enum Case { OFF, RESET_CAPTURE, INVALIDATE_CAPTURE, MISSING, SLOTS, BYTES, HANDLER, SWAP_DURING_READ,
        LIMIT, COUNT, READ, VALIDATE, CANCEL, CANCEL_LIMIT, INVALIDATE_LIMIT, CANCEL_RESOLVE, COMMIT, THREAD, AFTER }
    private static final Direction FACE = Direction.EAST;
    private static final ResourceLocation KEY = ResourceLocation.fromNamespaceAndPath("regionforgeprobe", "guard");
    private final ThreadLocal<Endpoint> installing = new ThreadLocal<>();

    InventoryGuardProbe() {
        MinecraftForge.EVENT_BUS.addListener(this::register);
        MinecraftForge.EVENT_BUS.addGenericListener(BlockEntity.class, this::attach);
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("Unexpected inventory guard state");
    }

    private static boolean fixture(MinecraftServer server) {
        var name = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        return server.isDedicatedServer() && name != null && name.toString().startsWith("rf-inventoryguard-")
                && Files.isRegularFile(Path.of(".regionforge-test-only"), LinkOption.NOFOLLOW_LINKS);
    }

    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfinventoryguard")
                .requires(s -> s.hasPermission(4) && fixture(s.getServer()))
                .then(Commands.literal("stopped").executes(c -> submit(c.getSource().getServer().overworld(), Case.OFF)))
                .then(Commands.literal("start").executes(c -> {
                    for (var sample : Case.values()) if (sample != Case.OFF && sample != Case.AFTER)
                        submit(c.getSource().getServer().overworld(), sample);
                    return 1;
                }))
                .then(Commands.literal("after").executes(c -> submit(c.getSource().getServer().overworld(), Case.AFTER))));
    }

    private void attach(AttachCapabilitiesEvent<BlockEntity> event) {
        var endpoint = installing.get();
        if (endpoint == null || !(event.getObject() instanceof EnchantmentTableBlockEntity table)
                || !table.getBlockPos().equals(endpoint.pos)) return;
        endpoint.target = table;
        event.addCapability(KEY, endpoint);
        event.addListener(() -> endpoint.view.invalidate());
    }

    private static final class Endpoint implements ICapabilityProvider {
        final Thread owner = Thread.currentThread();
        final IllegalStateException marker = new IllegalStateException("controlled inventory callback");
        final Case sample;
        final BlockPos pos;
        EnchantmentTableBlockEntity target;
        RegionTask task;
        LazyOptional<IItemHandler> view;
        int queries, commits, limit = 1024;
        boolean poisoned;

        Endpoint(Case sample) {
            this.sample = sample;
            pos = new BlockPos(385 + sample.ordinal() % 8, 79, 386 + sample.ordinal() / 8);
            replace();
        }

        void replace() {
            int slots = switch (sample) { case SLOTS -> 257; case AFTER -> 256; case BYTES -> 2; default -> 1; };
            var handler = new ItemStackHandler(slots) {
                @Override public ItemStack getStackInSlot(int slot) {
                    require(Thread.currentThread() == owner);
                    if (poisoned) System.out.println("RF_GUARD_LATE sample=" + sample + " callback=stack");
                    if (sample == Case.SWAP_DURING_READ && task != null) replace();
                    return super.getStackInSlot(slot);
                }
                @Override public int getSlotLimit(int slot) {
                    require(Thread.currentThread() == owner);
                    if (sample == Case.VALIDATE && task != null) throw marker;
                    if (sample == Case.CANCEL_LIMIT && task != null) poisoned = task.cancel();
                    if ((sample == Case.INVALIDATE_LIMIT && task != null)
                            || (sample == Case.INVALIDATE_CAPTURE && queries != 0)) {
                        view.invalidate();
                        poisoned = true;
                    }
                    if (sample == Case.RESET_CAPTURE && queries != 0) {
                        // Run first, before other jobs are submitted. Both commands finish inside this getter.
                        var server = ((ServerLevel) target.getLevel()).getServer();
                        var source = server.createCommandSourceStack().withSuppressedOutput();
                        require(server.getCommands().performPrefixedCommand(source,"regionforge off") == 1);
                        require(server.getCommands().performPrefixedCommand(source,"regionforge auto") == 1);
                        poisoned = true;
                    }
                    return limit;
                }
            };
            for (int i = 0; i < (sample == Case.BYTES ? 2 : 1); i++) {
                var stack = new ItemStack(Items.EMERALD, 385);
                // Each item fits individually. Their combined evidence exceeds 256 KiB.
                if (sample == Case.BYTES) stack.getOrCreateTag().putByteArray("proof" + i, new byte[140 * 1024]);
                handler.setStackInSlot(i, stack);
            }
            view = LazyOptional.of(() -> handler);
        }

        @Override public <T> LazyOptional<T> getCapability(Capability<T> cap, Direction side) {
            if (cap != ForgeCapabilities.ITEM_HANDLER) return LazyOptional.empty();
            queries++;
            require(Thread.currentThread() == owner && side == FACE);
            if (sample == Case.READ) throw marker;
            if (sample == Case.CANCEL && task != null) require(task.cancel());
            if (sample == Case.CANCEL_RESOLVE && queries == 3) {
                require(task.cancel());
                return LazyOptional.<IItemHandler>of(() -> {
                    System.out.println("RF_GUARD_LATE sample=" + sample + " callback=resolve");
                    return view.resolve().orElseThrow();
                }).cast();
            }
            return sample == Case.MISSING ? LazyOptional.empty() : view.cast();
        }
    }

    private static int plan(InventorySnapshot snapshot) {
        require(Thread.currentThread().getName().startsWith("RegionForge-Clock-"));
        var slots = snapshot.slots();
        var first = slots.get(0);
        require(first.itemId().equals("minecraft:emerald") && first.count() == 385 && first.limit() == 1024);
        if (slots.size() == 256) require(slots.get(255).empty() && slots.get(255).limit() == 1024);
        return slots.size();
    }

    private int submit(ServerLevel level, Case sample) {
        require(fixture(level.getServer()) && Thread.currentThread() == level.getServer().getRunningThread());
        var e = new Endpoint(sample);
        var chunk = level.getChunkSource().getChunkNow(e.pos.getX() >> 4, e.pos.getZ() >> 4);
        require(chunk != null && level.isEmptyBlock(e.pos));
        installing.set(e);
        try { require(level.setBlock(e.pos, Blocks.ENCHANTING_TABLE.defaultBlockState(), 3)); }
        finally { installing.remove(); }
        require(e.target != null && e.target.getLevel() == level && chunk.getBlockEntities().get(e.pos) == e.target);
        if (sample == Case.THREAD) {
            CompletableFuture.runAsync(() -> {
                try { RegionScheduler.planInventory(e.target, FACE, InventoryGuardProbe::plan, (b,r) -> require(false)); }
                catch (IllegalStateException expected) {
                    System.out.println("RF_GUARD_THREAD rejected=true queries=" + e.queries);
                    return;
                }
                System.out.println("RF_GUARD_THREAD rejected=false");
            });
            return 1;
        }
        e.task = RegionScheduler.planInventory(e.target, FACE, InventoryGuardProbe::plan, (current, size) -> {
            e.commits++;
            require(Thread.currentThread() == e.owner && current == e.target && !e.task.cancel());
            if (sample == Case.COMMIT) throw e.marker;
            require(sample == Case.AFTER && size == 256);
        });
        e.task.result().whenComplete((value, error) -> {
            if (error instanceof CompletionException) error = error.getCause();
            String result = error == null ? value.name() : error == e.marker ? "EXPECTED_ERROR" : "UNEXPECTED";
            System.out.println("RF_GUARD_RESULT sample=" + sample + " outcome=" + result + " queries=" + e.queries
                    + " commits=" + e.commits + " owner=" + (Thread.currentThread() == e.owner) + " closed=" + !e.task.cancel());
        });
        // Change only one predicate before the owner can receive the completed plan.
        switch (sample) {
            case HANDLER -> e.replace(); // Old optional remains valid, new handler has identical contents.
            case LIMIT -> e.limit--;
            case COUNT -> e.view.resolve().orElseThrow().getStackInSlot(0).setCount(129); // Same Count byte as 385.
            default -> { }
        }
        return 1;
    }
}
