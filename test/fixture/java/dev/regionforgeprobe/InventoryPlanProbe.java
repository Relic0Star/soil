package dev.regionforgeprobe;

import dev.regionforge.api.InventorySnapshot;
import dev.regionforge.api.RegionScheduler;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.capabilities.ICapabilitySerializable;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.event.AttachCapabilitiesEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemStackHandler;
import net.minecraftforge.items.wrapper.InvWrapper;

/** A test-only application of the public API. Only barrels created by this command can be written. */
final class InventoryPlanProbe {
    private enum Case { APPLY, COUNT, TAG, CAPABILITY, REPLACE, CANCEL, TAG_IN_PLACE, CAP_DATA, RACE }
    private static final ResourceLocation KEY = ResourceLocation.fromNamespaceAndPath("regionforgeprobe", "plan");
    private static final List<Direction> FACES = List.of(Direction.DOWN, Direction.UP, Direction.NORTH, Direction.WEST);
    private volatile boolean active;

    InventoryPlanProbe() {
        var bus = MinecraftForge.EVENT_BUS;
        bus.addListener(this::register);
        bus.addListener(this::starting);
        bus.addListener(this::stopped);
        bus.addGenericListener(ItemStack.class, this::item);
    }

    private void starting(ServerAboutToStartEvent event) { active = fixture(event.getServer()); }
    private void stopped(ServerStoppedEvent event) { active = false; }

    // Keep the provider attached during the second boot, so reload must round-trip real ForgeCaps.
    private void item(AttachCapabilitiesEvent<ItemStack> event) {
        if (!active || !event.getObject().is(Items.PRISMARINE_CRYSTALS)) return;
        var bag = new Bag();
        event.addCapability(KEY, bag);
        event.addListener(bag.view::invalidate);
    }

    private static final class Bag extends ItemStackHandler implements ICapabilitySerializable<CompoundTag> {
        final LazyOptional<IItemHandler> view = LazyOptional.of(() -> this);
        Bag() { super(1); }
        @Override public <T> LazyOptional<T> getCapability(Capability<T> cap, Direction side) {
            return cap == ForgeCapabilities.ITEM_HANDLER ? view.cast() : LazyOptional.empty();
        }
    }

    private static boolean fixture(MinecraftServer server) {
        if (!server.isDedicatedServer()) return false;
        var name = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        return name != null && name.toString().startsWith("rf-inventoryplan-")
                && java.nio.file.Files.isRegularFile(java.nio.file.Path.of(".regionforge-test-only"),
                        java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfinventoryplan")
                .requires(s -> s.hasPermission(4) && fixture(s.getServer()))
                .then(Commands.literal("start").executes(ctx -> start(ctx.getSource().getServer().overworld())))
                .then(Commands.literal("verify").executes(ctx -> verify(ctx.getSource().getServer().overworld()))));
    }

    private record Plan(int best, int steps) {}

    // No target, handler or game objects are captured by the worker.
    private static Plan plan(InventorySnapshot snapshot) {
        require(Thread.currentThread().getName().startsWith("RegionForge-Clock-"));
        var slots = snapshot.slots();
        require(slots.size() == 27);
        try {
            slots.set(0, slots.get(0));
            throw new AssertionError("Mutable inventory snapshot");
        } catch (UnsupportedOperationException expected) { }
        int lane = slots.get(0).count() - 3;
        require(lane >= 0 && lane < 4);
        require(slots.get(0).itemId().equals("minecraft:emerald")
                && slots.get(2).itemId().equals("minecraft:emerald") && slots.get(2).count() == 1);
        require(slots.get(0).variant() == slots.get(4 + lane * 5).variant()
                && slots.get(0).variant() != slots.get(2).variant());
        require(slots.get(24).variant() == slots.get(25).variant()
                && slots.get(24).variant() != slots.get(26).variant());
        require(slots.get(24).count() == 3 && slots.get(25).count() == 6 && slots.get(26).count() == 8);
        int best = 0, steps = 0;
        for (var slot : slots) {
            require(slot.limit() == 64 && slot.empty() == (slot.count() == 0)
                    && slot.empty() == slot.itemId().isEmpty() && slot.empty() == (slot.variant() == 0));
            if (steps >= 24) require(slot.itemId().equals("minecraft:prismarine_crystals"));
            else if (steps > 2 && steps != 4 + lane * 5) require(slot.empty());
            if (slot.itemId().equals("minecraft:emerald") && slot.count() > slots.get(best).count()) best = steps;
            steps++;
        }
        require(slots.get(1).itemId().equals("minecraft:diamond")
                && slots.get(1).count() == 64 && slots.get(best).count() == 14 + lane);
        return new Plan(best, steps);
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("Unexpected inventory plan state");
    }

    private static BlockPos pos(int lane, Case sample) {
        return new BlockPos((lane < 2 ? -384 : 384) + 2 + 2 * (sample.ordinal() % 6),
                79, (lane % 2 == 0 ? -384 : 384) + 4 + 2 * (sample.ordinal() / 6));
    }

    private static ItemStack emeralds(int lane, int count, int revision) {
        var stack = new ItemStack(Items.EMERALD, count);
        var route = stack.getOrCreateTagElement("route");
        route.putInt("lane", lane);
        route.putInt("revision", revision);
        return stack;
    }

    private static Bag bag(ItemStack stack) {
        return (Bag) stack.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElseThrow();
    }

    private static ItemStack crystals(int count, int papers) {
        var stack = new ItemStack(Items.PRISMARINE_CRYSTALS, count);
        bag(stack).setStackInSlot(0, new ItemStack(Items.PAPER, papers));
        require(!stack.hasTag());
        return stack;
    }

    private static BarrelBlockEntity create(ServerLevel level, BlockPos pos, int lane) {
        require(level.isEmptyBlock(pos) && level.setBlock(pos, Blocks.BARREL.defaultBlockState(), 3));
        var block = level.getBlockEntity(pos);
        require(block != null && block.getClass() == BarrelBlockEntity.class);
        var barrel = (BarrelBlockEntity) block;
        barrel.setItem(0, emeralds(lane, 3 + lane, 1));
        barrel.setItem(1, new ItemStack(Items.DIAMOND, 64)); // Not a candidate.
        barrel.setItem(2, emeralds(lane, 1, 7));
        barrel.setItem(4 + lane * 5, emeralds(lane, 14 + lane, 1));
        barrel.setItem(24, crystals(3, 1));
        barrel.setItem(25, crystals(6, 1));
        barrel.setItem(26, crystals(8, 2));
        barrel.setChanged();
        return barrel;
    }

    private static int start(ServerLevel level) {
        var owner = level.getServer().getRunningThread();
        require(Thread.currentThread() == owner && fixture(level.getServer()));
        for (int i=0; i<4; i++) for (var sample : Case.values()) {
            var pos = pos(i,sample);
            require(level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null && level.isEmptyBlock(pos));
        }
        for (int i=0; i<4; i++) for (var sample : Case.values()) submit(level, owner, i, sample);
        return 1;
    }

    private static IItemHandler handler(BarrelBlockEntity barrel, Direction face) {
        return barrel.getCapability(ForgeCapabilities.ITEM_HANDLER, face).resolve().orElse(null);
    }

    // An unchanged Anvil file alone cannot prove that the live capability was restored.
    private static int verify(ServerLevel level) {
        require(Thread.currentThread() == level.getServer().getRunningThread() && fixture(level.getServer()));
        int checked = 0;
        for (int lane=0; lane<4; lane++) for (var sample : Case.values()) {
            var pos = pos(lane,sample);
            require(level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null);
            var view = handler((BarrelBlockEntity)level.getBlockEntity(pos), FACES.get(lane));
            require(view != null && view.getSlots() == 27);
            for (int i=24; i<=26; i++) {
                var stack = view.getStackInSlot(i);
                require(stack.is(Items.PRISMARINE_CRYSTALS) && !stack.hasTag());
                var paper = bag(stack).getStackInSlot(0);
                int count = i < 26 ? 1 : (sample == Case.CAP_DATA ? 3 : 2);
                require(paper.is(Items.PAPER) && paper.getCount() == count);
                checked++;
            }
        }
        System.out.println("RF_PLAN_VERIFIED capabilities=" + checked);
        return checked;
    }

    // Exact owner-side evidence, including ordinary NBT and any serialized Forge capability data.
    private static List<CompoundTag> contents(IItemHandler view) {
        var items = new ArrayList<CompoundTag>(view.getSlots());
        for (int i=0; i<view.getSlots(); i++) items.add(view.getStackInSlot(i).save(new CompoundTag()).copy());
        return items;
    }

    private static void submit(ServerLevel level, Thread owner, int lane, Case sample) {
        var pos = pos(lane,sample);
        var target = create(level,pos,lane);
        var face = FACES.get(lane);
        var original = handler(target,face);
        require(original != null && original.getClass() == InvWrapper.class && original.getSlots() == 27);
        var before = contents(original);
        for (int attempt=0; attempt<(sample == Case.RACE ? 2 : 1); attempt++) {
            String id = " lane=" + lane + " sample=" + sample + " attempt=" + attempt;
            var job = RegionScheduler.planInventory(target, face, InventoryPlanProbe::plan, (current,plan) -> {
                require(Thread.currentThread() == owner && current == target && !current.isRemoved()
                        && current.getLevel() == level && level.getBlockEntity(pos) == current);
                require(plan.steps == 27 && plan.best == 4 + lane * 5);
                require(sample == Case.APPLY || sample == Case.RACE);
                require(handler(current,face) == original && before.equals(contents(original)));
                // A known vanilla barrel under this test's control, never a generic third-party handler.
                var small = current.getItem(0).copy();
                var large = current.getItem(plan.best).copy();
                current.setItem(0, large);
                current.setItem(plan.best, small);
                current.setChanged();
                System.out.println("RF_PLAN_COMMIT" + id + " action=SWAP slot=" + plan.best + " steps=" + plan.steps);
            });
            job.result().whenComplete((outcome,error) -> System.out.println("RF_PLAN_RESULT" + id
                    + " outcome=" + (error == null ? outcome : "THREW") + " owner=" + (Thread.currentThread() == owner)));
            if (sample == Case.CANCEL) require(job.cancel());
        }

        // Mutate on the owner in the same command, before any result can be delivered.
        switch (sample) {
            case APPLY, RACE, CANCEL -> { }
            case COUNT -> target.setItem(0, emeralds(lane, 4 + lane, 1));
            case TAG -> target.setItem(4 + lane * 5, emeralds(lane, 14 + lane, 2));
            case TAG_IN_PLACE -> {
                var stack = target.getItem(4 + lane * 5);
                stack.getOrCreateTagElement("route").putInt("revision", 3);
                require(target.getItem(4 + lane * 5) == stack);
            }
            case CAP_DATA -> {
                var stack = target.getItem(26);
                bag(stack).setStackInSlot(0, new ItemStack(Items.PAPER, 3));
                require(target.getItem(26) == stack && !stack.hasTag() && stack.getCount() == 8);
            }
            case CAPABILITY -> {
                target.invalidateCaps();
                target.reviveCaps();
                var fresh = handler(target,face);
                require(fresh != null && fresh != original && before.equals(contents(fresh)));
            }
            case REPLACE -> {
                target.clearContent(); // Do not spill the original cargo as item entities.
                require(level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3));
                var replacement = create(level,pos,lane);
                require(replacement != target && before.equals(contents(handler(replacement,face))));
            }
        }
        if (sample == Case.COUNT || sample == Case.TAG || sample == Case.TAG_IN_PLACE || sample == Case.CAP_DATA) {
            require(handler(target,face) == original && !before.equals(contents(original)));
            target.setChanged();
        }
    }
}
