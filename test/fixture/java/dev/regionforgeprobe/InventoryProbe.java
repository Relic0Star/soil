package dev.regionforgeprobe;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.EnchantmentTableBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.capabilities.ICapabilitySerializable;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.event.AttachCapabilitiesEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemStackHandler;

/** Only rf-inventory-* worlds attach these providers, including during chunk reload. */
public final class InventoryProbe {
    private static final ResourceLocation KEY = ResourceLocation.fromNamespaceAndPath("regionforgeprobe", "inventory");
    private static volatile Run run;

    /** Called by the fixture's passive hook before a cooldown-only hopper tick. */
    public static void hopperTick(Level level, HopperBlockEntity hopper) {
        var r = run;
        if (r == null || !r.measuring || level.dimension() != Level.OVERWORLD) return;
        r.cooldowns.incrementAndGet();
        if (Thread.currentThread() != r.owner) r.cooldownWrong.incrementAndGet();
    }

    InventoryProbe() {
        var bus = MinecraftForge.EVENT_BUS;
        bus.addListener(this::starting);
        bus.addListener(this::stopped);
        bus.addListener(this::commands);
        bus.addListener(this::frame);
        bus.addGenericListener(ItemStack.class, this::item);
        bus.addGenericListener(BlockEntity.class, this::block);
    }

    private void starting(ServerAboutToStartEvent event) {
        var server = event.getServer();
        if (!server.isDedicatedServer()) return;
        var world = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        if (world != null && world.toString().startsWith("rf-inventory-")) run = new Run(server.getRunningThread());
    }

    private void stopped(ServerStoppedEvent event) { run = null; }

    private void item(AttachCapabilitiesEvent<ItemStack> event) {
        var r = run;
        if (r == null || !event.getObject().is(Items.PRISMARINE_CRYSTALS)) return;
        r.note(r.copies);
        var bag = r.new Handler(null);
        event.addCapability(KEY, bag);
        event.addListener(bag.view::invalidate);
    }

    private void block(AttachCapabilitiesEvent<BlockEntity> event) {
        var r = run;
        if (r == null || !(event.getObject() instanceof EnchantmentTableBlockEntity table)) return;
        var pos = table.getBlockPos();
        if (!r.sides.contains(pos.atY(79)) || (pos.getY() != 80 && pos.getY() != 78)) return;
        var endpoint = r.new Handler(table);
        event.addCapability(KEY, endpoint);
        event.addListener(endpoint.view::invalidate);
    }

    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfinventory").requires(s -> s.hasPermission(4) && run != null)
                .then(Commands.literal("build").executes(ctx -> run.build(ctx.getSource().getServer().overworld())))
                .then(Commands.literal("report").executes(ctx -> run.report(ctx.getSource().getServer().overworld()))));
    }

    private void frame(TickEvent.ServerTickEvent event) {
        var r = run;
        if (event.phase == TickEvent.Phase.END && r != null && r.measuring) r.inspect(event.getServer().overworld());
    }

    private static final class Run {
        final Thread owner;
        final List<BlockPos> lanes = new ArrayList<>(), sides = new ArrayList<>();
        final AtomicInteger copies = new AtomicInteger(), saves = new AtomicInteger(), loads = new AtomicInteger();
        final AtomicInteger cooldowns = new AtomicInteger(), cooldownWrong = new AtomicInteger();
        final AtomicInteger restored = new AtomicInteger(), wrong = new AtomicInteger(), region = new AtomicInteger();
        final AtomicInteger sideWrong = new AtomicInteger(), simulationErrors = new AtomicInteger();
        final AtomicInteger simExtract = new AtomicInteger(), simInsert = new AtomicInteger();
        final AtomicInteger rejectedExtract = new AtomicInteger(), rejectedInsert = new AtomicInteger();
        final AtomicInteger committedExtract = new AtomicInteger(), committedInsert = new AtomicInteger();
        volatile boolean measuring;
        int invalid, tagged, audits;
        boolean built;

        Run(Thread owner) {
            this.owner = owner;
            for (int x : new int[]{-384,384}) for (int z : new int[]{-384,384}) {
                for (int i=2; i<=12; i+=2) for (int j=2; j<=12; j+=2)
                    lanes.add(new BlockPos(x+i,79,z+j));
                sides.add(new BlockPos(x+14,79,z+14));
            }
        }

        void note(AtomicInteger counter) {
            if (!measuring) return;
            if (counter != null) counter.incrementAndGet();
            if (Thread.currentThread() != owner) wrong.incrementAndGet();
            if (Thread.currentThread().getName().startsWith("RegionForge-Region-")) region.incrementAndGet();
        }

        /** One real nested slot for crystals. Tables only expose the face next to the hopper. */
        final class Handler extends ItemStackHandler implements ICapabilitySerializable<CompoundTag> {
            final BlockEntity block;
            final Direction face;
            final LazyOptional<IItemHandler> view = LazyOptional.of(() -> this);

            Handler(BlockEntity block) {
                super(block == null ? 1 : 2);
                this.block = block;
                face = block == null ? null : block.getBlockPos().getY() == 80 ? Direction.DOWN : Direction.UP;
            }

            @Override public <T> LazyOptional<T> getCapability(Capability<T> cap, Direction side) {
                if (cap != ForgeCapabilities.ITEM_HANDLER) return LazyOptional.empty();
                if (block != null && side != face) {
                    note(sideWrong);
                    return LazyOptional.empty();
                }
                note(null);
                return view.cast();
            }

            @Override public CompoundTag serializeNBT() {
                if (block == null) note(saves);
                return super.serializeNBT();
            }

            @Override public void deserializeNBT(CompoundTag data) {
                if (block == null) {
                    if (!measuring) restored.incrementAndGet();
                    note(loads);
                }
                super.deserializeNBT(data);
            }

            @Override protected void onContentsChanged(int slot) {
                if (block != null) block.setChanged();
            }

            @Override public ItemStack extractItem(int slot, int amount, boolean simulate) {
                if (face != Direction.DOWN || slot == 0) {
                    note(rejectedExtract);
                    return ItemStack.EMPTY;
                }
                int before = getStackInSlot(slot).getCount();
                var result = super.extractItem(slot, amount, simulate);
                if (simulate) {
                    note(simExtract);
                    if (getStackInSlot(slot).getCount() != before) simulationErrors.incrementAndGet();
                } else if (!result.isEmpty()) note(committedExtract);
                return result;
            }

            @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
                if (face != Direction.UP || slot == 0) {
                    note(rejectedInsert);
                    return stack;
                }
                int before = getStackInSlot(slot).getCount(), offered = stack.getCount();
                var rest = super.insertItem(slot, stack, simulate);
                if (simulate) {
                    note(simInsert);
                    if (getStackInSlot(slot).getCount() != before || stack.getCount() != offered) simulationErrors.incrementAndGet();
                } else if (rest.getCount() < offered) note(committedInsert);
                return rest;
            }
        }

        private static ItemStack token(boolean paper, int lane, int count) {
            var stack = new ItemStack(paper ? Items.PAPER : Items.FLINT, count);
            stack.getOrCreateTag().putInt("lane", lane);
            return stack;
        }

        private static Handler endpoint(ServerLevel level, BlockPos pos, Direction side) {
            var block = level.getBlockEntity(pos);
            var handler = block.getCapability(ForgeCapabilities.ITEM_HANDLER, side).resolve().orElseThrow();
            return (Handler) handler;
        }

        private static Container container(ServerLevel level, BlockPos pos) {
            return (Container) level.getBlockEntity(pos);
        }

        int build(ServerLevel level) {
            if (built || Thread.currentThread() != owner) return 0;
            for (var cells : List.of(lanes, sides)) for (var p : cells)
                if (!level.hasChunkAt(p) || !level.isEmptyBlock(p) || !level.isEmptyBlock(p.above())
                        || !level.isEmptyBlock(p.below())) throw new IllegalStateException("Use a fresh, loaded inventory fixture");
            built = true;
            // Keep the 144 barrel routes contiguous so that they can exercise a real machine batch.
            var hopper = Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, Direction.DOWN);
            for (int i=0; i<lanes.size(); i++) {
                var p = lanes.get(i);
                level.setBlock(p.above(), Blocks.BARREL.defaultBlockState(), 3);
                level.setBlock(p.below(), Blocks.BARREL.defaultBlockState(), 3);
                level.setBlock(p, hopper, 3);
                var stack = new ItemStack(Items.PRISMARINE_CRYSTALS, 8);
                var bag = (Handler) stack.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElseThrow();
                bag.setStackInSlot(0, token(false, i+1, 1));
                container(level, p.above()).setItem(0, stack);
            }
            for (int i=0; i<sides.size(); i++) {
                var p = sides.get(i);
                level.setBlock(p.above(), Blocks.ENCHANTING_TABLE.defaultBlockState(), 3);
                level.setBlock(p.below(), Blocks.ENCHANTING_TABLE.defaultBlockState(), 3);
                level.setBlock(p, hopper, 3);
                var source = endpoint(level, p.above(), Direction.DOWN);
                source.setStackInSlot(0, token(true, i+1, 1));
                source.setStackInSlot(1, token(true, i+1, 4));
            }
            measuring = true;
            return 1;
        }

        private boolean valid(ItemStack stack, boolean paper, int lane) {
            return stack.is(paper ? Items.PAPER : Items.FLINT) && stack.hasTag() && stack.getTag().getInt("lane") == lane;
        }

        private final class Counts {
            int source, moving, output, caps, sideSource, sideMoving, sideOutput;
            int items(Container c, int lane, boolean paper) {
                int count = 0;
                for (int slot=0; slot<c.getContainerSize(); slot++) {
                    var stack = c.getItem(slot);
                    if (stack.isEmpty()) continue;
                    count += stack.getCount();
                    if (paper) {
                        if (!valid(stack, true, lane)) invalid++;
                        continue;
                    }
                    if (stack.hasTag()) tagged++;
                    var handler = stack.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
                    if (!stack.is(Items.PRISMARINE_CRYSTALS) || !(handler instanceof Handler)
                            || handler.getSlots() != 1 || !valid(handler.getStackInSlot(0), false, lane)
                            || handler.getStackInSlot(0).getCount() != 1) invalid++;
                    else caps += stack.getCount();
                }
                return count;
            }
        }

        Counts inspect(ServerLevel level) {
            if (Thread.currentThread() != owner) throw new IllegalStateException("Inventory audit off owner");
            // Audit at an owner boundary. Never count diagnostic lookups as transfer callbacks.
            boolean previous = measuring;
            measuring = false;
            var c = new Counts();
            for (int i=0; i<lanes.size(); i++) {
                var p = lanes.get(i);
                int from = c.items(container(level,p.above()),i+1,false);
                int moving = c.items(container(level,p),i+1,false);
                int to = c.items(container(level,p.below()),i+1,false);
                if (from + moving + to != 8) invalid++;
                c.source += from;
                c.moving += moving;
                c.output += to;
            }
            for (int i=0; i<sides.size(); i++) {
                var p = sides.get(i);
                var from = endpoint(level, p.above(), Direction.DOWN);
                var to = endpoint(level, p.below(), Direction.UP);
                var locked = from.getStackInSlot(0);
                var input = from.getStackInSlot(1);
                var output = to.getStackInSlot(1);
                int moving = c.items(container(level,p),i+1,true);
                if (!valid(locked, true, i+1) || locked.getCount() != 1 || !to.getStackInSlot(0).isEmpty()
                        || !input.isEmpty() && !valid(input, true, i+1)
                        || !output.isEmpty() && !valid(output, true, i+1)
                        || input.getCount() + moving + output.getCount() != 4) invalid++;
                c.sideSource += locked.getCount() + input.getCount();
                c.sideMoving += moving;
                c.sideOutput += output.getCount();
            }
            audits++;
            measuring = previous && (c.output != 1152 || c.sideOutput != 16);
            return c;
        }

        int report(ServerLevel level) {
            var c = inspect(level);
            System.out.println("RF_INVENTORY_RESULT source=" + c.source + " moving=" + c.moving + " output=" + c.output
                    + " caps=" + c.caps + " sideSource=" + c.sideSource + " sideMoving=" + c.sideMoving + " sideOutput=" + c.sideOutput
                    + " invalid=" + invalid + " tagged=" + tagged + " audits=" + audits + " copies=" + copies
                    + " saves=" + saves + " loads=" + loads + " restored=" + restored + " wrong=" + wrong + " region=" + region
                    + " sideWrong=" + sideWrong + " simulationErrors=" + simulationErrors
                    + " cooldowns=" + cooldowns + " cooldownWrong=" + cooldownWrong
                    + " simExtract=" + simExtract + " simInsert=" + simInsert
                    + " rejectedExtract=" + rejectedExtract + " rejectedInsert=" + rejectedInsert
                    + " committedExtract=" + committedExtract + " committedInsert=" + committedInsert);
            return 1;
        }
    }
}
