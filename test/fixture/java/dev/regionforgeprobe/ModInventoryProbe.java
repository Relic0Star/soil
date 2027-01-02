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

/** Uses only the public sided Forge API of the actual installed storage blocks. */
final class ModInventoryProbe {
    private static final List<String> BLOCKS = List.of("sophisticatedstorage:barrel","mekanism:basic_bin",
            "ae2:sky_stone_chest","refinedstorage:interface","create:item_vault","farmersdelight:wooden_basket");
    private static final Direction FACE = Direction.UP;

    ModInventoryProbe() { MinecraftForge.EVENT_BUS.addListener(this::register); }

    private static boolean fixture(MinecraftServer server) {
        var name = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        return server.isDedicatedServer() && name != null && name.toString().startsWith("rf-modinventory-")
                && Files.isRegularFile(Path.of(".regionforge-test-only"), LinkOption.NOFOLLOW_LINKS);
    }

    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfmodinventory")
                .requires(s -> s.hasPermission(4) && fixture(s.getServer()))
                .then(Commands.literal("start").executes(c -> visit(c.getSource().getServer().overworld(),true)))
                .then(Commands.literal("verify").executes(c -> visit(c.getSource().getServer().overworld(),false))));
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }

    private record Sample(int lane, int kind, boolean changed) {
        BlockPos pos() {
            return new BlockPos((lane<2?-384:384)+(changed?11:2),80,(lane%2==0?-384:384)+2+2*kind);
        }
        String id() { return BLOCKS.get(kind); }
        String key() { return id()+" lane="+lane+" changed="+changed; }
        ItemStack cargo(int count) {
            var stack = new ItemStack(Items.AMETHYST_SHARD,count);
            stack.getOrCreateTag().putString("shipment",key());
            return stack;
        }
        void insert(IItemHandler handler, int amount) {
            require(handler.insertItem(0,cargo(amount),false).isEmpty(),"Rejected cargo "+key());
        }
        void check(IItemHandler handler, int amount) {
            require(handler.getSlots()>0 && handler.getSlots()<=256,"Invalid slots "+key());
            var first = handler.getStackInSlot(0);
            require(first.getCount()==amount && ItemStack.isSameItemSameTags(first,cargo(amount)),
                    "Expected "+amount+" in "+key()+" got "+first.save(new net.minecraft.nbt.CompoundTag()));
            for (int i=1;i<handler.getSlots();i++)
                require(handler.getStackInSlot(i).isEmpty(),"Extra cargo "+key());
        }
    }

    private static IItemHandler handler(BlockEntity block) {
        return block.getCapability(ForgeCapabilities.ITEM_HANDLER,FACE).resolve()
                .orElseThrow(() -> new IllegalStateException("No inventory on "+block.getBlockState()));
    }

    // The worker only sees scalar slot data. The owner decides how to apply its answer.
    private static int inspect(InventorySnapshot snapshot) {
        require(Thread.currentThread().getName().startsWith("RegionForge-Clock-"),"Inline planning");
        var slots = snapshot.slots();
        var first = slots.get(0);
        require(first.itemId().equals("minecraft:amethyst_shard") && first.variant()>0 && first.limit()>=first.count(),
                "Bad input");
        for (int i=1;i<slots.size();i++) require(slots.get(i).empty(),"Unexpected stack");
        return first.count();
    }

    private static int visit(ServerLevel level, boolean start) {
        var owner = level.getServer().getRunningThread();
        require(fixture(level.getServer()) && Thread.currentThread()==owner,"Wrong world or thread");
        int total = 0;
        for (int lane=0;lane<4;lane++) for (int kind=0;kind<BLOCKS.size();kind++) for (int change=0;change<2;change++) {
            var sample = new Sample(lane,kind,change!=0);
            var pos = sample.pos();
            var chunk = level.getChunkSource().getChunkNow(pos.getX()>>4,pos.getZ()>>4);
            var block = chunk==null?null:chunk.getBlockEntities().get(pos);
            require(block!=null && BuiltInRegistries.BLOCK.getKey(block.getBlockState().getBlock()).toString()
                    .equals(sample.id()),"Missing "+sample.key());
            var handler = handler(block);
            int initial = 7+lane;
            int amount = initial + (sample.changed()?1:3);
            if (!start) {
                sample.check(handler,amount);
                total += amount;
                System.out.println("RF_STORAGE_CHECK block="+sample.key()+" count="+amount+" slots="+handler.getSlots());
                continue;
            }
            for (int i=0;i<handler.getSlots();i++) require(handler.getStackInSlot(i).isEmpty(),"Occupied "+sample.key());
            sample.insert(handler,initial);
            sample.check(handler,initial);
            var ticket = RegionScheduler.planInventory(block,FACE,ModInventoryProbe::inspect,(target,count)->{
                require(Thread.currentThread()==owner && target==block && !sample.changed() && count==initial,
                        "Bad commit "+sample.key());
                var current = handler(target);
                sample.check(current,initial);
                sample.insert(current,3);
                sample.check(current,amount);
            });
            ticket.result().whenComplete((outcome,error)->System.out.println("RF_STORAGE_RESULT block="+sample.key()
                    +" outcome="+outcome+" owner="+(Thread.currentThread()==owner)+" error="+error));
            if (sample.changed()) sample.insert(handler,1);
        }
        if (!start) System.out.println("RF_STORAGE_AUDIT items="+total);
        return 1;
    }
}
