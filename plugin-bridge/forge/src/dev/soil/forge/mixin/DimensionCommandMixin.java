package dev.soil.forge.mixin;

import dev.soil.forge.PacketHooks;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Forge 47.4.32 sends the native permission level before both world changes. */
@Mixin(value=ServerPlayer.class,remap=false)
abstract class DimensionCommandMixin {
    @Unique private static final String PERMISSIONS="Lnet/minecraft/server/players/PlayerList;"+
            "m_11289_(Lnet/minecraft/server/level/ServerPlayer;)V";

    @Inject(method="m_8999_(Lnet/minecraft/server/level/ServerLevel;DDDFF)V",
            at=@At(value="INVOKE",target=PERMISSIONS),require=1,allow=1)
    private void soil$teleportCommands(CallbackInfo ci) {
        PacketHooks.deferCommands((ServerPlayer)(Object)this);
    }

    @Inject(method="changeDimension(Lnet/minecraft/server/level/ServerLevel;"+
            "Lnet/minecraftforge/common/util/ITeleporter;)Lnet/minecraft/world/entity/Entity;",
            at=@At(value="INVOKE",target=PERMISSIONS),require=1,allow=1)
    private void soil$portalCommands(CallbackInfoReturnable<Entity> cir) {
        PacketHooks.deferCommands((ServerPlayer)(Object)this);
    }
}
