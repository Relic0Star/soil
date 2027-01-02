package dev.regionforgeprobe;

import dev.regionforge.api.InventorySnapshot;
import dev.regionforge.api.RegionScheduler;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.items.IItemHandler;

/** Compare a slot-specific insert with a handler that routes across slots. */
final class PartialInventoryProbe {
    private static final String ROUTED = "sophisticatedstorage:barrel";
    private static final List<String> BLOCKS = List.of("farmersdelight:wooden_basket","ae2:sky_stone_chest",
            "create:item_vault",ROUTED);

    PartialInventoryProbe() { MinecraftForge.EVENT_BUS.addListener(this::register); }

    private static boolean fixture(MinecraftServer server) {
        var name = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        return server.isDedicatedServer() && name != null && name.toString().startsWith("rf-inventoryremainder-")
                && Files.isRegularFile(Path.of(".regionforge-test-only"), LinkOption.NOFOLLOW_LINKS);
    }

    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfpartialinventory")
                .requires(s -> s.hasPermission(4) && fixture(s.getServer()))
                .then(Commands.literal("start").executes(c -> visit(c.getSource().getServer().overworld(),true)))
                .then(Commands.literal("verify").executes(c -> visit(c.getSource().getServer().overworld(),false))));
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }

    private static IItemHandler handler(BlockEntity block) {
        return block.getCapability(ForgeCapabilities.ITEM_HANDLER,Direction.UP).resolve().orElseThrow();
    }

    private static int plan(InventorySnapshot snapshot) {
        require(Thread.currentThread().getName().startsWith("RegionForge-Clock-"),"Inline planning");
        var target = snapshot.slots().get(0);
        var source = snapshot.slots().get(1);
        require(target.itemId().equals("minecraft:amethyst_shard") && target.variant() > 0
                && target.count() == 62 && target.limit() == 64,"Unexpected target "+target);
        int space = target.limit() - target.count();
        // Predict the real insertion. Only the routing barrel starts with an empty second slot.
        if (source.empty()) return Math.max(0,4 - space - source.limit());
        require(target.variant() == source.variant() && source.count() == 4,"Unexpected source "+source);
        return source.count() - space;
    }

    private record Sample(String key, boolean routed) {
        ItemStack cargo(int count) {
            var stack = new ItemStack(Items.AMETHYST_SHARD,count);
            stack.getOrCreateTag().putString("shipment",key);
            return stack;
        }
        void check(ItemStack stack, int count) {
            require(count == 0 ? stack.isEmpty() : stack.getCount() == count
                    && ItemStack.isSameItemSameTags(stack,cargo(count)),"Expected "+count+" in "+key+", got "+stack);
        }
        void check(IItemHandler inventory, int target, int source) {
            check(inventory.getStackInSlot(0),target);
            check(inventory.getStackInSlot(1),source);
            for (int i=2;i<inventory.getSlots();i++) check(inventory.getStackInSlot(i),0);
        }
        void transfer(IItemHandler inventory, ItemStack held) {
            int source = routed ? 0 : 4;
            int expected = routed ? 0 : 2;
            check(inventory,62,source);
            var preview = routed ? held : inventory.extractItem(1,4,true);
            check(preview,4);
            // The locked barrel simulates only slot 0 but routes a real insert across both slots.
            var simulated = inventory.insertItem(0,preview,true);
            check(simulated,2);
            check(preview,4);
            check(inventory,62,source);

            var offer = routed ? held : inventory.extractItem(1,4,false);
            check(offer,4);
            var remainder = inventory.insertItem(0,offer,false);
            check(remainder,expected);
            int returned = remainder.getCount();
            if (!routed) {
                check(inventory,64,0);
                require(inventory.insertItem(1,remainder,false).isEmpty(),"Lost remainder "+key);
            }
            check(inventory,64,2);
            System.out.println("RF_REMAINDER_INSERT "+key+" routed="+routed+" simulated="+simulated.getCount()
                    +" returned="+returned);
        }
    }

    private static int visit(ServerLevel level, boolean start) {
        var owner = level.getServer().getRunningThread();
        require(Thread.currentThread() == owner && fixture(level.getServer()),"Wrong world or thread");
        for (int lane=0;lane<4;lane++) for (int kind=0;kind<BLOCKS.size();kind++) {
            String id = BLOCKS.get(kind);
            var sample = new Sample("block="+id+" lane="+lane,id.equals(ROUTED));
            var pos = new BlockPos((lane<2?-384:384)+4,80,(lane%2==0?-384:384)+3+3*kind);
            try {
                sample(level,owner,start,id,sample,pos);
            } catch (RuntimeException | AssertionError | LinkageError ex) {
                System.out.println("RF_REMAINDER_FAILED "+sample.key()+" pos="+pos+" start="+start+" error="+ex);
                throw ex;
            }
        }
        return 1;
    }

    private static void sample(ServerLevel level, Thread owner, boolean start, String id, Sample sample, BlockPos pos) {
        var chunk = level.getChunkSource().getChunkNow(pos.getX()>>4,pos.getZ()>>4);
        var block = chunk == null ? null : chunk.getBlockEntities().get(pos);
        require(block != null && BuiltInRegistries.BLOCK.getKey(block.getBlockState().getBlock()).toString()
                .equals(id),"Missing "+sample.key());
        var inventory = handler(block);
        if (!start) {
            sample.check(inventory,64,2);
            System.out.println("RF_REMAINDER_CHECK "+sample.key()+" target="+inventory.getStackInSlot(0).getCount()
                    +" source="+inventory.getStackInSlot(1).getCount());
            return;
        }
        sample.check(inventory,0,0);
        var seedLeft = inventory.insertItem(0,sample.cargo(62),false);
        // The barrel would merge into slot 0 while seeding slot 1. Hold its offer on the owner.
        var held = sample.routed() ? sample.cargo(4) : ItemStack.EMPTY;
        var offerLeft = sample.routed() ? ItemStack.EMPTY : inventory.insertItem(1,sample.cargo(4),false);
        System.out.println("RF_REMAINDER_SEED "+sample.key()+" handler="+inventory.getClass().getName()
                +" limit="+inventory.getSlotLimit(0)+" seedLeft="+seedLeft.getCount()+" offerLeft="+offerLeft.getCount()
                +" target="+inventory.getStackInSlot(0).getCount()+" source="+inventory.getStackInSlot(1).getCount());
        require(seedLeft.isEmpty() && offerLeft.isEmpty(),"Seed rejected "+sample.key());
        sample.check(inventory,62,sample.routed() ? 0 : 4);
        var ticket = RegionScheduler.planInventory(block,Direction.UP,PartialInventoryProbe::plan,(current,left)->{
            require(Thread.currentThread() == owner && current == block && left == (sample.routed() ? 0 : 2),
                    "Bad commit "+sample.key()+" left="+left);
            sample.transfer(handler(current),held);
        });
        ticket.result().whenComplete((outcome,error)->System.out.println("RF_REMAINDER_JOB "+sample.key()
                +" outcome="+outcome+" owner="+(Thread.currentThread()==owner)+" error="+error));
    }
}
