package dev.regionforgeprobe;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.event.RegisterCommandsEvent;

/** Fixed test loads only. The installed crusher owns its recipe, progress and output. */
final class MachinePowerProbe {
    private final BlockEntity[] lastSeen = new BlockEntity[4];

    MachinePowerProbe() { MinecraftForge.EVENT_BUS.addListener(this::register); }

    private static boolean fixture(MinecraftServer server) {
        var name = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        return server.isDedicatedServer() && name != null && name.toString().matches("rf-mekmachine-[a-z0-9-]{1,30}")
                && Files.isRegularFile(Path.of(".regionforge-test-only"), LinkOption.NOFOLLOW_LINKS);
    }

    private void register(RegisterCommandsEvent event) {
        var command = Commands.literal("rfmekmachine").requires(s -> s.hasPermission(4) && fixture(s.getServer()));
        for (String action : List.of("feed","pulse","inspect","detached","reloaded","resume"))
            command.then(Commands.literal(action).executes(c -> {
                try {
                    return visit(c.getSource().getServer(),action);
                } catch (RuntimeException error) {
                    System.out.println("RF_MEK_MACHINE_FAILED action="+action+" error="+error);
                    throw error;
                }
            }));
        event.getDispatcher().register(command);
    }

    private static void require(boolean ok, String detail) {
        if (!ok) throw new IllegalStateException("Crusher probe: "+detail);
    }

    private int visit(MinecraftServer server, String action) {
        require(fixture(server) && server.getRunningThread()==Thread.currentThread(),"Wrong world or thread");
        var level = server.overworld();
        if (action.equals("detached")) {
            int removed = 0, unloaded = 0;
            for (var original : lastSeen) {
                require(original!=null,"Missing pre-unload observation");
                var pos = original.getBlockPos();
                if (original.isRemoved()) removed++;
                if (level.getChunkSource().getChunkNow(pos.getX()>>4,pos.getZ()>>4)==null) unloaded++;
            }
            System.out.println("RF_MEK_DETACHED removed="+removed+" unloaded="+unloaded+" tick="+level.getGameTime());
            return removed==lastSeen.length && unloaded==lastSeen.length ? 1 : 0;
        }
        for (int lane=0;lane<4;lane++) {
            var pos = new BlockPos((lane<2?-384:384)+8,80,(lane%2==0?-384:384)+8);
            var chunk = level.getChunkSource().getChunkNow(pos.getX()>>4,pos.getZ()>>4);
            var block = chunk==null?null:chunk.getBlockEntities().get(pos);
            require(block!=null && !block.isRemoved() && BuiltInRegistries.BLOCK.getKey(block.getBlockState().getBlock())
                    .toString().equals("mekanism:crusher"),"Missing crusher at "+pos);
            if (action.equals("inspect")) lastSeen[lane] = block;
            if (action.equals("reloaded")) {
                require(lastSeen[lane]!=null && lastSeen[lane].isRemoved() && lastSeen[lane]!=block,
                        "Pre-unload crusher still attached or reused at "+pos);
                lastSeen[lane] = null;
            }
            var energy = block.getCapability(ForgeCapabilities.ENERGY,Direction.UP).resolve().orElseThrow();
            // The unsided view is read-only and includes input, output and battery slots.
            var inventory = block.getCapability(ForgeCapabilities.ITEM_HANDLER,null).resolve().orElseThrow();
            require(inventory.getSlots()==3 && inventory.getStackInSlot(2).isEmpty(),"Unexpected slots at "+pos);
            var sandstone = new ItemStack(Items.SANDSTONE,2);
            sandstone.getOrCreateTag().putString("shipment","crusher-"+lane);
            int before = energy.getEnergyStored();
            if (action.equals("feed")) {
                require(before==0 && inventory.getStackInSlot(0).isEmpty() && inventory.getStackInSlot(1).isEmpty(),
                        "Occupied at "+pos);
                var top = block.getCapability(ForgeCapabilities.ITEM_HANDLER,Direction.UP).resolve().orElseThrow();
                require(top.insertItem(0,sandstone.copy(),false).isEmpty(),"Rejected input at "+pos);
            }
            int pulse = switch (action) { case "pulse" -> 5010; case "resume" -> 3200; default -> 0; };
            if (pulse>0) {
                require(energy.canReceive() && energy.receiveEnergy(pulse,true)==pulse && energy.getEnergyStored()==before,
                        "Invalid FE simulation at "+pos);
                require(energy.receiveEnergy(pulse,false)==pulse && energy.getEnergyStored()==before+pulse,
                        "Incorrect FE acceptance at "+pos);
            }
            var input = inventory.getStackInSlot(0);
            var output = inventory.getStackInSlot(1);
            require(input.isEmpty() || ItemStack.isSameItemSameTags(input,sandstone),"Wrong shipment at "+pos);
            require(output.isEmpty() || ItemStack.isSameItemSameTags(output,new ItemStack(Items.SAND)),"Wrong output at "+pos);
            var data = block.saveWithoutMetadata();
            require(data.contains("progress"),"Missing progress at "+pos);
            System.out.println("RF_MEK_MACHINE lane="+lane+" tick="+level.getGameTime()+" input="+input.getCount()
                    +" output="+output.getCount()+" progress="+data.getInt("progress")+" fe="+energy.getEnergyStored());
        }
        return 1;
    }
}
