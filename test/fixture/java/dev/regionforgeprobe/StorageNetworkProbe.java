package dev.regionforgeprobe;

import com.mojang.authlib.GameProfile;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.RegisterCommandsEvent;

/** Supplies finite FE and places replacement cables. Only Refined Storage moves cargo. */
final class StorageNetworkProbe {
    StorageNetworkProbe() { MinecraftForge.EVENT_BUS.addListener(this::register); }

    private static boolean fixture(MinecraftServer server) {
        var name = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        return server.isDedicatedServer() && name != null && name.toString().matches("rf-network-[a-z0-9-]{1,30}")
                && Files.isRegularFile(Path.of(".regionforge-test-only"), LinkOption.NOFOLLOW_LINKS);
    }

    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rfnetwork")
                .requires(s -> s.hasPermission(4) && fixture(s.getServer()))
                .then(Commands.literal("reconnect").executes(c -> {
                    try { return reconnect(c.getSource().getServer()); }
                    catch (RuntimeException | AssertionError | LinkageError ex) {
                        System.out.println("RF_NETWORK_RECONNECT_FAILED error=" + ex);
                        throw ex;
                    }
                }))
                .then(Commands.literal("read").executes(c -> power(c.getSource().getServer(), 0)))
                .then(Commands.literal("pulse").executes(c -> power(c.getSource().getServer(), 1400)))
                .then(Commands.literal("charge").executes(c -> power(c.getSource().getServer(), 24000))));
    }

    private static ServerLevel world(MinecraftServer server) {
        if (!fixture(server) || Thread.currentThread() != server.getRunningThread())
            throw new IllegalStateException("Wrong test world or thread");
        return server.overworld();
    }

    private static BlockEntity controller(ServerLevel level, int lane) {
        var pos = new BlockPos((lane < 2 ? -384 : 384) + 15, 82, (lane % 2 == 0 ? -384 : 384) + 4);
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        var block = chunk == null ? null : chunk.getBlockEntities().get(pos);
        if (block == null || !BuiltInRegistries.BLOCK.getKey(block.getBlockState().getBlock()).toString()
                .equals("refinedstorage:controller"))
            throw new IllegalStateException("Missing normal controller at " + pos);
        return block;
    }

    // Refined Storage discovers the new node on Forge's player placement event.
    private static int reconnect(MinecraftServer server) {
        var level = world(server);
        var cable = ResourceLocation.fromNamespaceAndPath("refinedstorage", "cable");
        Player placer = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "[RFNetwork]"));
        for (int lane = 0; lane < 4; lane++) {
            var pos = controller(level, lane).getBlockPos();
            var gap = pos.below();
            if (!level.isLoaded(gap.east()) || !level.isEmptyBlock(gap))
                throw new IllegalStateException("Missing cable gap at " + gap);
            var face = new Vec3(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
            placer.setPos(face.x, face.y - 3.5, face.z);
            var stack = new ItemStack(BuiltInRegistries.ITEM.get(cable));
            placer.setItemInHand(InteractionHand.MAIN_HAND, stack);
            var hit = new BlockHitResult(face, Direction.DOWN, pos, false);
            var result = stack.useOn(new UseOnContext(placer, InteractionHand.MAIN_HAND, hit));
            var placed = BuiltInRegistries.BLOCK.getKey(level.getBlockState(gap).getBlock());
            if (!result.consumesAction() || !stack.isEmpty() || !cable.equals(placed))
                throw new IllegalStateException("Cable placement failed at " + gap + " result=" + result);
            System.out.println("RF_NETWORK_PLACED lane=" + lane + " x=" + gap.getX() + " y=" + gap.getY()
                    + " z=" + gap.getZ() + " block=" + placed);
        }
        return 1;
    }

    private static int power(MinecraftServer server, int amount) {
        var level = world(server);
        for (int lane = 0; lane < 4; lane++) {
            var block = controller(level, lane);
            var pos = block.getBlockPos();
            var energy = block.getCapability(ForgeCapabilities.ENERGY, Direction.UP).resolve()
                    .orElseThrow(() -> new IllegalStateException("No energy capability at " + pos));
            int before = energy.getEnergyStored();
            if (amount > 0 && (before != 0 || !energy.canReceive() || energy.receiveEnergy(amount, true) != amount
                    || energy.getEnergyStored() != before || energy.receiveEnergy(amount, false) != amount))
                throw new IllegalStateException("Unexpected FE acceptance at " + pos);
            int stored = energy.getEnergyStored();
            if (stored != before + amount || stored < 0 || stored > energy.getMaxEnergyStored())
                throw new IllegalStateException("Unexpected FE balance at " + pos);
            System.out.println("RF_NETWORK_ENERGY lane=" + lane + " before=" + before + " stored=" + stored);
        }
        return 1;
    }
}
