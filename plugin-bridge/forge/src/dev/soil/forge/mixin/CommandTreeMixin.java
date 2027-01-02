package dev.soil.forge.mixin;

import com.mojang.brigadier.tree.RootCommandNode;
import dev.soil.forge.PacketHooks;
import java.util.Map;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

/** Only the command tree built for this client, never the live dispatcher. */
@Mixin(value=Commands.class,remap=false)
abstract class CommandTreeMixin {
    @Inject(method="m_82095_(Lnet/minecraft/server/level/ServerPlayer;)V",
            at=@At("HEAD"),cancellable=true,require=1,allow=1)
    private void soil$beforeCommands(ServerPlayer player,CallbackInfo ci) {
        if (PacketHooks.skipCommandTree(player)) ci.cancel();
    }

    // Forge 47.4.32 builds the permission-filtered packet root in local 3.
    // Keep that exact object so redirects such as execute run still point to it.
    @Inject(method="m_82095_(Lnet/minecraft/server/level/ServerPlayer;)V",
            at=@At(value="INVOKE",shift=At.Shift.AFTER,target=
                    "Lnet/minecraftforge/server/command/CommandHelper;mergeCommandNode("+
                    "Lcom/mojang/brigadier/tree/CommandNode;Lcom/mojang/brigadier/tree/CommandNode;"+
                    "Ljava/util/Map;Ljava/lang/Object;Lcom/mojang/brigadier/Command;Ljava/util/function/Function;)V"),
            locals=LocalCapture.CAPTURE_FAILHARD,cancellable=true,require=1,allow=1)
    private void soil$filterCommands(ServerPlayer player,CallbackInfo ci,Map<?,?> mapped,RootCommandNode<?> root) {
        if (PacketHooks.filterCommandTree(player,root)) ci.cancel();
    }
}
