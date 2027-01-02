package dev.soil.forge.mixin;

import dev.soil.forge.BreakDrops;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Both the delayed tick and the immediate destroyAndAck path in Forge 47.4.32. */
@Mixin(value=ServerPlayerGameMode.class,remap=false)
abstract class PlayerBreakMixin {
    @Redirect(method={"m_7712_()V","m_215116_(Lnet/minecraft/core/BlockPos;ILjava/lang/String;)V"},
            at=@At(value="INVOKE",target="Lnet/minecraft/server/level/ServerPlayerGameMode;"+
                    "m_9280_(Lnet/minecraft/core/BlockPos;)Z"),require=2,allow=2)
    private boolean soil$destroy(ServerPlayerGameMode mode,BlockPos pos) {
        return BreakDrops.destroy(mode,pos);
    }

    @Redirect(method="m_9280_(Lnet/minecraft/core/BlockPos;)Z",at=@At(value="INVOKE",target=
            "Lnet/minecraftforge/common/ForgeHooks;onBlockBreakEvent(Lnet/minecraft/world/level/Level;"+
            "Lnet/minecraft/world/level/GameType;Lnet/minecraft/server/level/ServerPlayer;"+
            "Lnet/minecraft/core/BlockPos;)I"),require=1,allow=1)
    private int soil$postBreak(Level level,GameType type,ServerPlayer player,BlockPos pos) {
        return BreakDrops.post(level,type,player,pos);
    }

    @Redirect(method="m_9280_(Lnet/minecraft/core/BlockPos;)Z",at=@At(value="INVOKE",target=
            "Lnet/minecraft/world/level/block/Block;m_6240_(Lnet/minecraft/world/level/Level;"+
            "Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/core/BlockPos;"+
            "Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/entity/BlockEntity;"+
            "Lnet/minecraft/world/item/ItemStack;)V"),require=1,allow=1)
    private void soil$harvest(Block block,Level level,Player player,BlockPos pos,BlockState state,
                              BlockEntity entity,ItemStack tool) {
        BreakDrops.harvest(block,level,player,pos,state,entity,tool);
    }
}
