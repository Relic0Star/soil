package dev.regionforgeprobe;

import com.google.common.collect.Multimap;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.entity.EntityEvent;
import net.minecraftforge.event.entity.living.LivingBreatheEvent;
import net.minecraftforge.event.entity.living.LivingEquipmentChangeEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.ItemAttributeModifierEvent;
import net.minecraftforge.event.entity.item.ItemExpireEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fluids.FluidType;
import net.minecraftforge.fluids.ForgeFlowingFluid;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.LockSupport;

/** Observe Forge callbacks without depending on the implementation. */
final class ActorProbe {
    private volatile Observation current;
    private final RegistryObject<OwnerItem> ownerItem;
    private final RegistryObject<FluidType> liquidType;
    private final RegistryObject<ForgeFlowingFluid.Source> source;
    private final RegistryObject<ForgeFlowingFluid.Flowing> flowing;
    private final RegistryObject<LiquidBlock> liquidBlock;
    private static final class Observation {
        final Thread owner = Thread.currentThread();
        final Set<String> threads = ConcurrentHashMap.newKeySet();
        final Set<Integer> occupied = ConcurrentHashMap.newKeySet();
        final ConcurrentHashMap<UUID, Integer> last = new ConcurrentHashMap<>();
        final AtomicInteger concurrent = new AtomicInteger(), peak = new AtomicInteger(), events = new AtomicInteger();
        final AtomicInteger collisions = new AtomicInteger(), wrongOwner = new AtomicInteger(), gaps = new AtomicInteger();
        final AtomicInteger moves = new AtomicInteger(), duplicates = new AtomicInteger();
        final AtomicInteger modItemTicks = new AtomicInteger(), modItemWrongOwner = new AtomicInteger();
        final AtomicInteger frictionCalls = new AtomicInteger(), frictionWrongOwner = new AtomicInteger();
        final AtomicInteger fluidCalls = new AtomicInteger(), fluidWrongOwner = new AtomicInteger();
        final AtomicInteger swaps = new AtomicInteger(), restores = new AtomicInteger();
        final AtomicInteger limits = new AtomicInteger(), limitWrongOwner = new AtomicInteger();
        final Map<UUID, ItemStack> original = new ConcurrentHashMap<>();
        volatile ItemEntity rider;
        final AtomicInteger expires = new AtomicInteger(), expireWrongOwner = new AtomicInteger();
        final AtomicInteger falls = new AtomicInteger(), extinguishes = new AtomicInteger(), pushes = new AtomicInteger();
        final AtomicInteger propertyWrongOwner = new AtomicInteger();
        final AtomicInteger ignitions = new AtomicInteger(), fireChecks = new AtomicInteger(), fireWrongOwner = new AtomicInteger();
        final AtomicInteger contacts = new AtomicInteger(), contactWrongOwner = new AtomicInteger();
        final AtomicInteger speeds = new AtomicInteger(), speedWrongOwner = new AtomicInteger();
        final AtomicInteger shapes = new AtomicInteger(), shapeWrongOwner = new AtomicInteger();
        final AtomicInteger typeReads = new AtomicInteger(), typeWrongOwner = new AtomicInteger();
        final AtomicInteger wades = new AtomicInteger(), wetChecks = new AtomicInteger(), animalFriction = new AtomicInteger();
        final AtomicInteger travelWrongOwner = new AtomicInteger();
        final AtomicInteger drownChecks = new AtomicInteger(), drownWrongOwner = new AtomicInteger();
        final AtomicInteger wetBreaths = new AtomicInteger(), dryBreaths = new AtomicInteger(), breathWrongOwner = new AtomicInteger();
        final AtomicInteger wallChecks = new AtomicInteger(), wallShapes = new AtomicInteger(), wallWrongOwner = new AtomicInteger();
        final Set<Long> wallPending = ConcurrentHashMap.newKeySet();
        final Set<UUID> removeNextTick = ConcurrentHashMap.newKeySet();
        final AtomicInteger equips = new AtomicInteger(), unequips = new AtomicInteger(), equipmentWrongOwner = new AtomicInteger();
        final AtomicInteger attributeReads = new AtomicInteger(), attributeEvents = new AtomicInteger();
        final Set<UUID> frictionDrops = ConcurrentHashMap.newKeySet(), fluidDrops = ConcurrentHashMap.newKeySet();
        final long started;
        final PathProbe paths;
        Observation(long started, BlockState liquid) {
            this.started = started;
            this.paths = new PathProbe(liquid);
        }
    }

    // A dynamic, empty shape allows the sheep to stay in place. Only count
    // the empty-context lookup following the suffocation check at this eye.
    private boolean eyeCheck(BlockState state, BlockGetter world, BlockPos pos) {
        var o = current;
        if (o != null && world instanceof ServerLevel) {
            o.wallChecks.incrementAndGet();
            o.wallPending.add(pos.asLong());
            if (Thread.currentThread() != o.owner) o.wallWrongOwner.incrementAndGet();
        }
        return true;
    }

    private final class EyeScreen extends Block {
        EyeScreen() {
            super(BlockBehaviour.Properties.copy(Blocks.GLASS).dynamicShape().noOcclusion()
                    .isSuffocating(ActorProbe.this::eyeCheck));
        }

        @Override public VoxelShape getCollisionShape(BlockState state, BlockGetter world, BlockPos pos, CollisionContext context) {
            var o = current;
            if (o != null && world instanceof ServerLevel && context == CollisionContext.empty()
                    && o.wallPending.remove(pos.asLong())) {
                o.wallShapes.incrementAndGet();
                if (Thread.currentThread() != o.owner) o.wallWrongOwner.incrementAndGet();
            }
            return Shapes.empty();
        }
    }

    private final class Pad extends Block {
        Pad() { super(BlockBehaviour.Properties.copy(Blocks.STONE)); }

        @Override public VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
            var o = current;
            if (o != null && context instanceof EntityCollisionContext collision
                    && collision.getEntity() instanceof ItemEntity item && item.getTags().contains("rf_item")) {
                o.shapes.incrementAndGet();
                if (Thread.currentThread() != o.owner) o.shapeWrongOwner.incrementAndGet();
            }
            return super.getCollisionShape(state, level, pos, context);
        }

        @Override public void updateEntityAfterFallOn(BlockGetter level, Entity entity) {
            var o = current;
            if (o != null && entity instanceof ItemEntity && entity.getTags().contains("rf_item")) {
                o.contacts.incrementAndGet();
                if (Thread.currentThread() != o.owner) o.contactWrongOwner.incrementAndGet();
            }
            super.updateEntityAfterFallOn(level, entity);
        }

        @Override public float getSpeedFactor() {
            var o = current;
            if (o != null) {
                o.speeds.incrementAndGet();
                if (Thread.currentThread() != o.owner) o.speedWrongOwner.incrementAndGet();
            }
            return super.getSpeedFactor();
        }

        @Override public float getFriction(BlockState state, LevelReader level, BlockPos pos, Entity visitor) {
            var o = current;
            if (o != null && visitor instanceof Animal && visitor.getTags().contains("rf_pad")) {
                o.animalFriction.incrementAndGet();
                if (Thread.currentThread() != o.owner) o.travelWrongOwner.incrementAndGet();
            }
            if (o != null && visitor instanceof ItemEntity item && item.getItem().is(Items.APPLE)
                    && item.getTags().contains("rf_item")) {
                o.frictionDrops.add(item.getUUID());
                o.frictionCalls.incrementAndGet();
                if (Thread.currentThread() != o.owner) o.frictionWrongOwner.incrementAndGet();
            }
            return getFriction();
        }
    }

    private final class ProbeLiquid extends PathProbe.ProbeType {
        ProbeLiquid() { super(FluidType.Properties.create().canPushEntity(false).canExtinguish(true)); }

        @Override public boolean canDrownIn(LivingEntity entity) {
            var o = current;
            if (o != null && entity.getTags().contains("rf_wade")) {
                o.drownChecks.incrementAndGet();
                if (Thread.currentThread() != o.owner) o.drownWrongOwner.incrementAndGet();
            }
            return super.canDrownIn(entity);
        }

        private void property(Entity entity, java.util.function.Function<Observation, AtomicInteger> counter) {
            var o = current;
            if (o == null || !(entity instanceof ItemEntity) || !entity.getTags().contains("rf_basin")) return;
            counter.apply(o).incrementAndGet();
            if (Thread.currentThread() != o.owner) o.propertyWrongOwner.incrementAndGet();
        }

        @Override public float getFallDistanceModifier(Entity entity) {
            property(entity, o -> o.falls);
            return super.getFallDistanceModifier(entity);
        }

        @Override public boolean move(FluidState state, LivingEntity entity, Vec3 input, double gravity) {
            if (!(entity instanceof Animal) || !entity.getTags().contains("rf_wade"))
                return super.move(state, entity, input, gravity);
            var o = current;
            if (o != null) {
                o.wades.incrementAndGet();
                if (Thread.currentThread() != o.owner) o.travelWrongOwner.incrementAndGet();
            }
            entity.setDeltaMovement(Vec3.ZERO);
            return true;
        }

        @Override public boolean canExtinguish(Entity entity) {
            var observation = current;
            if (observation != null && entity instanceof Animal && entity.getTags().contains("rf_wade")) {
                observation.wetChecks.incrementAndGet();
                if (Thread.currentThread() != observation.owner) observation.travelWrongOwner.incrementAndGet();
            }
            if (observation != null && entity.isOnFire() && entity.getTags().contains("rf_basin")) {
                observation.fireChecks.incrementAndGet();
                if (Thread.currentThread() != observation.owner) observation.fireWrongOwner.incrementAndGet();
            } else property(entity, o -> o.extinguishes);
            return super.canExtinguish(entity);
        }

        @Override public boolean canPushEntity(Entity entity) {
            property(entity, o -> o.pushes);
            return super.canPushEntity(entity);
        }

        @Override public void setItemMovement(ItemEntity item) {
            var o = current;
            if (o != null && item.getItem().is(Items.APPLE) && item.getTags().contains("rf_basin")) {
                o.fluidDrops.add(item.getUUID());
                o.fluidCalls.incrementAndGet();
                if (Thread.currentThread() != o.owner) o.fluidWrongOwner.incrementAndGet();
                // Force expiration after the worker has admitted a long-lived apple.
                // The Forge listener below extends its lifetime for the next tick.
                if (item.getX() < 0 && item.tickCount % 40 == 0) {
                    // The merge predicate runs between movement and expiration.
                    var replacement = new ItemStack(ownerItem.get());
                    replacement.getOrCreateTag().putBoolean("rf_swap", true);
                    o.original.put(item.getUUID(), item.getItem());
                    o.swaps.incrementAndGet();
                    item.setItem(replacement);
                }
                // Ignite after admission. Entity.move tests the same fluid
                // independently for its sound and its fire immunity timer.
                if (item.getX() > 0 && item.getZ() < 0) {
                    item.setSecondsOnFire(1);
                    o.ignitions.incrementAndGet();
                }
                item.lifespan = item.getAge() + 1;
                if (o.rider != null && !o.rider.isPassenger() && item.getX() > 0 && item.getZ() > 0)
                    o.rider.startRiding(item, true);
            }
            // A stationary, submerged item must receive this callback once per tick.
            item.setDeltaMovement(0, 0, 0);
        }
    }

    private ForgeFlowingFluid.Properties liquidProperties() {
        return new ForgeFlowingFluid.Properties(() -> {
            var o = current;
            if (o != null) {
                o.typeReads.incrementAndGet();
                if (Thread.currentThread() != o.owner) o.typeWrongOwner.incrementAndGet();
            }
            return liquidType.get();
        }, source, flowing).block(liquidBlock);
    }

    private final class OwnerItem extends Item {
        OwnerItem() { super(new Item.Properties().stacksTo(1)); }

        @Override public Multimap<Attribute, AttributeModifier> getAttributeModifiers(EquipmentSlot slot, ItemStack stack) {
            var o = current;
            if (o != null && slot == EquipmentSlot.MAINHAND && equipmentStack(stack)) {
                o.attributeReads.incrementAndGet();
                if (Thread.currentThread() != o.owner) o.equipmentWrongOwner.incrementAndGet();
            }
            return super.getAttributeModifiers(slot, stack);
        }

        @Override public int getMaxStackSize(ItemStack stack) {
            var o = current;
            if (o != null && stack.hasTag() && stack.getTag().getBoolean("rf_swap")) {
                o.limits.incrementAndGet();
                if (Thread.currentThread() != o.owner) o.limitWrongOwner.incrementAndGet();
            }
            return 1;
        }

        @Override public boolean onEntityItemUpdate(ItemStack stack, ItemEntity entity) {
            if (entity.getTags().contains("rf_rider")) return true;
            var o = current;
            if (o != null && entity.getTags().contains("rf_mod_drop")) {
                o.modItemTicks.incrementAndGet();
                if (Thread.currentThread() != o.owner) o.modItemWrongOwner.incrementAndGet();
            }
            return false;
        }
    }

    @SuppressWarnings({"deprecation", "removal"})
    ActorProbe() {
        var bus = FMLJavaModLoadingContext.get().getModEventBus();
        var items = DeferredRegister.create(ForgeRegistries.ITEMS, "regionforgeprobe");
        ownerItem = items.register("owner_item", OwnerItem::new);
        items.register(bus);
        var types = DeferredRegister.create(ForgeRegistries.Keys.FLUID_TYPES, "regionforgeprobe");
        var fluids = DeferredRegister.create(ForgeRegistries.FLUIDS, "regionforgeprobe");
        var blocks = DeferredRegister.create(ForgeRegistries.BLOCKS, "regionforgeprobe");
        liquidType = types.register("owner_liquid", ProbeLiquid::new);
        source = fluids.register("owner_liquid", () -> new ForgeFlowingFluid.Source(liquidProperties()));
        flowing = fluids.register("flowing_owner_liquid", () -> new ForgeFlowingFluid.Flowing(liquidProperties()));
        liquidBlock = blocks.register("owner_liquid", () -> new PathProbe.ProbeBlock(source));
        blocks.register("friction_pad", Pad::new);
        blocks.register("eye_screen", EyeScreen::new);
        types.register(bus);
        fluids.register(bus);
        blocks.register(bus);
        MinecraftForge.EVENT_BUS.addListener(this::commands);
        MinecraftForge.EVENT_BUS.addListener(this::tick);
        MinecraftForge.EVENT_BUS.addListener(this::breathe);
        MinecraftForge.EVENT_BUS.addListener(this::equipment);
        MinecraftForge.EVENT_BUS.addListener(this::attributes);
        MinecraftForge.EVENT_BUS.addListener(this::move);
        MinecraftForge.EVENT_BUS.addListener(this::expire);
    }

    private void breathe(LivingBreatheEvent event) {
        var o = current;
        if (o == null) return;
        var tags = event.getEntity().getTags();
        if (tags.contains("rf_wade")) o.wetBreaths.incrementAndGet();
        else if (tags.contains("rf_pad")) o.dryBreaths.incrementAndGet();
        else return;
        if (Thread.currentThread() != o.owner) {
            o.breathWrongOwner.incrementAndGet();
            return;
        }
        // Wait until the original equipment pass has copied the test item.
        // The next pass must inspect it even with the live hand now empty.
        var entity = event.getEntity();
        if (o.removeNextTick.remove(entity.getUUID()) && equipmentStack(entity.getMainHandItem()))
            entity.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
    }

    private boolean equipmentStack(ItemStack stack) {
        return stack.is(ownerItem.get()) && stack.hasTag() && stack.getTag().getBoolean("rf_equipment");
    }

    private void equipment(LivingEquipmentChangeEvent event) {
        var o = current;
        if (o == null || event.getSlot() != EquipmentSlot.MAINHAND || !event.getEntity().getTags().contains("rf_pad")) return;
        if (event.getFrom().isEmpty() && equipmentStack(event.getTo())) {
            o.equips.incrementAndGet();
            o.removeNextTick.add(event.getEntity().getUUID());
        } else if (equipmentStack(event.getFrom()) && event.getTo().isEmpty()) o.unequips.incrementAndGet();
        else return;
        if (Thread.currentThread() != o.owner) o.equipmentWrongOwner.incrementAndGet();
    }

    private void attributes(ItemAttributeModifierEvent event) {
        var o = current;
        if (o == null || event.getSlotType() != EquipmentSlot.MAINHAND || !equipmentStack(event.getItemStack())) return;
        o.attributeEvents.incrementAndGet();
        if (Thread.currentThread() != o.owner) o.equipmentWrongOwner.incrementAndGet();
    }

    private void expire(ItemExpireEvent event) {
        var o = current;
        var item = event.getEntity();
        if (o == null || !item.getTags().contains("rf_basin")) return;
        o.expires.incrementAndGet();
        if (Thread.currentThread() != o.owner) o.expireWrongOwner.incrementAndGet();
        var original = o.original.remove(item.getUUID());
        if (original != null) {
            if (item.getItem().is(ownerItem.get())) o.restores.incrementAndGet();
            item.setItem(original);
        }
        event.setExtraLife(6000);
        event.setCanceled(true);
    }

    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rflive").requires(src -> src.hasPermission(4))
                .then(Commands.literal("start").executes(ctx -> {
                    var server = ctx.getSource().getServer();
                    MergeProbe.start();
                    current = new Observation(server.overworld().getGameTime(), liquidBlock.get().defaultBlockState());
                    for (var entity : server.overworld().getAllEntities()) {
                        if (!(entity instanceof Animal animal) || !animal.getTags().contains("rf_pad")) continue;
                        if (!animal.getMainHandItem().isEmpty()) throw new IllegalStateException("Expected empty probe hand");
                        var stack = new ItemStack(ownerItem.get());
                        stack.getOrCreateTag().putBoolean("rf_equipment", true);
                        animal.setItemSlot(EquipmentSlot.MAINHAND, stack);
                    }
                    System.out.println("RF_LIVE_STARTED");
                    return 1;
                }))
                .then(Commands.literal("cross").executes(ctx -> {
                    for (var e : ctx.getSource().getServer().overworld().getAllEntities()) {
                        if (!e.getTags().contains("rf_cross")) continue;
                        int x = ((int) Math.floor(e.getX()) >> 4) << 4;
                        e.setPos(x + 15.98, e.getY(), e.getZ());
                        e.setDeltaMovement(0.6, 0.0, 0.0);
                    }
                    return 1;
                }))
                .then(Commands.literal("mount").executes(ctx -> {
                    var o = current;
                    if (o == null || o.rider != null) return 0;
                    var level = ctx.getSource().getServer().overworld();
                    // Spawn after the source drop. The next movement callback
                    // mounts the observer during a previously admitted visit.
                    var rider = new ItemEntity(level, 395.5, 94, 395.5, new ItemStack(ownerItem.get()));
                    rider.addTag("rf_rider");
                    rider.setNeverPickUp();
                    if (!level.addFreshEntity(rider)) return 0;
                    o.rider = rider;
                    return 1;
                }))
                .then(Commands.literal("report").executes(ctx -> report(ctx.getSource().getServer())))
                .then(Commands.literal("stop").executes(ctx -> {
                    report(ctx.getSource().getServer());
                    var o = current;
                    if (o != null && o.rider != null) {
                        o.rider.stopRiding();
                        o.rider.discard();
                    }
                    current = null;
                    MergeProbe.stop();
                    return 1;
                })));
    }

    private void tick(LivingEvent.LivingTickEvent event) {
        var o = current;
        if (o == null) return;
        Entity entity = event.getEntity();
        if (entity.level().dimension() != Level.OVERWORLD || !entity.getTags().contains("rf_live")) return;
        int region = (entity.getX() < 0 ? 0 : 1) + (entity.getZ() < 0 ? 0 : 2);
        boolean entered = o.occupied.add(region);
        if (!entered) o.collisions.incrementAndGet();
        int active = o.concurrent.incrementAndGet();
        try {
            o.peak.accumulateAndGet(active, Math::max);
            o.threads.add(Thread.currentThread().getName());
            int tick = (int) entity.level().getGameTime();
            Integer before = o.last.put(entity.getUUID(), tick);
            if (before != null) {
                if (before == tick) o.duplicates.incrementAndGet();
                if (before + 1 != tick) o.gaps.incrementAndGet();
            }
            // Give independent visitors a short observable overlap window.
            // This probe is never installed for performance measurements.
            if (o.events.incrementAndGet() <= 32) LockSupport.parkNanos(500_000L);
        } finally {
            o.concurrent.decrementAndGet();
            if (entered) o.occupied.remove(region);
        }
        o.paths.sample(region);
    }
    private void move(EntityEvent.EnteringSection event) {
        var o = current;
        if (o == null || !event.getEntity().getTags().contains("rf_live") || !event.didChunkChange()) return;
        if (Thread.currentThread() != o.owner) o.wrongOwner.incrementAndGet();
        o.moves.incrementAndGet();
    }
    private int report(MinecraftServer server) {
        int animals = 0, drops = 0, count = 0, minAge = Integer.MAX_VALUE, moved = 0;
        for (var e : server.overworld().getAllEntities()) {
            if (e.getTags().contains("rf_live") && e instanceof Animal) {
                animals++;
                if (e.getTags().contains("rf_cross") && (e.getBlockX() & 31) >= 16) moved++;
            }
            if (e.getTags().contains("rf_item") && e instanceof ItemEntity item) {
                drops++;
                count += item.getItem().getCount();
                minAge = Math.min(minAge, item.getAge());
            }
        }
        var o = current;
        var proof = o == null ? "" : " elapsed=" + (server.overworld().getGameTime() - o.started)
                + " events=" + o.events + " unique=" + o.last.size() + " overlap=" + o.peak
                + " localCollisions=" + o.collisions + " duplicates=" + o.duplicates + " gaps=" + o.gaps
                + " sectionMoves=" + o.moves + " wrongOwner=" + o.wrongOwner
                + " modItemTicks=" + o.modItemTicks + " modItemWrongOwner=" + o.modItemWrongOwner
                + " frictionDrops=" + o.frictionDrops.size() + " frictionCalls=" + o.frictionCalls
                + " frictionWrongOwner=" + o.frictionWrongOwner
                + " fluidDrops=" + o.fluidDrops.size() + " fluidCalls=" + o.fluidCalls
                + " fluidWrongOwner=" + o.fluidWrongOwner
                + " expires=" + o.expires + " expireWrongOwner=" + o.expireWrongOwner
                + " falls=" + o.falls + " extinguishes=" + o.extinguishes + " pushes=" + o.pushes
                + " ignitions=" + o.ignitions + " fireChecks=" + o.fireChecks + " fireWrongOwner=" + o.fireWrongOwner
                + " contacts=" + o.contacts + " contactWrongOwner=" + o.contactWrongOwner
                + " speeds=" + o.speeds + " speedWrongOwner=" + o.speedWrongOwner
                + " shapes=" + o.shapes + " shapeWrongOwner=" + o.shapeWrongOwner
                + " typeReads=" + o.typeReads + " typeWrongOwner=" + o.typeWrongOwner
                + " wades=" + o.wades + " wetChecks=" + o.wetChecks + " animalFriction=" + o.animalFriction
                + " travelWrongOwner=" + o.travelWrongOwner
                + " drownChecks=" + o.drownChecks + " drownWrongOwner=" + o.drownWrongOwner
                + " wetBreaths=" + o.wetBreaths + " dryBreaths=" + o.dryBreaths + " breathWrongOwner=" + o.breathWrongOwner
                + " wallChecks=" + o.wallChecks + " wallShapes=" + o.wallShapes + " wallWrongOwner=" + o.wallWrongOwner
                + " equips=" + o.equips + " unequips=" + o.unequips + " equipmentWrongOwner=" + o.equipmentWrongOwner
                + " attributeReads=" + o.attributeReads + " attributeEvents=" + o.attributeEvents
                + o.paths.report()
                + " swaps=" + o.swaps + " restores=" + o.restores
                + " limits=" + o.limits + " limitWrongOwner=" + o.limitWrongOwner
                + " propertyWrongOwner=" + o.propertyWrongOwner + MergeProbe.report()
                + " threads=" + new TreeSet<>(o.threads);
        System.out.println("RF_LIVE_RESULT animals=" + animals + " drops=" + drops + " itemCount=" + count
                + " minAge=" + minAge + " moved=" + moved + proof);
        return 1;
    }
}
