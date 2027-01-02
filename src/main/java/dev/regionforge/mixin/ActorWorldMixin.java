package dev.regionforge.mixin;

import static dev.regionforge.core.HandoffOperation.*;
import dev.regionforge.RegionForge;
import dev.regionforge.runtime.ActorTicks;
import dev.regionforge.runtime.LivePhase;
import dev.regionforge.runtime.OperationHooks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.*;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.entity.EntityTickList;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import java.util.function.Consumer;

@Mixin(value = ServerLevel.class, remap = false)
abstract class ActorWorldMixin {
    @Shadow private boolean m_8872_(Entity entity) { throw new AssertionError(); }
    @Shadow private void m_8662_(Entity vehicle, Entity passenger) { throw new AssertionError(); }

    // A Forge callback can attach a passenger after the visit was admitted.
    // Hand off the whole passenger subtree, including the vanilla validity checks.
    @Redirect(method = "m_8647_", require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/server/level/ServerLevel;m_8662_(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;)V"))
    private void regionforge$ride(ServerLevel level, Entity vehicle, Entity passenger) {
        var scope = LivePhase.scope();
        if (scope == null) m_8662_(vehicle, passenger);
        else {
            scope.check(level);
            scope.ownerActor(PASSENGER_TICK, () -> m_8662_(vehicle, passenger));
        }
    }

    @Redirect(method = "m_8793_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/entity/EntityTickList;m_156910_(Ljava/util/function/Consumer;)V"))
    private void regionforge$visitEntities(EntityTickList list, Consumer<Entity> visitor) {
        var engine = RegionForge.engine();
        var level = (ServerLevel) (Object) this;
        if (engine != null && engine.canTickEntities(level)) ActorTicks.tick(engine, level, list, visitor);
        else list.forEach(visitor);
    }

    @Inject(method = "m_8647_", at = @At("HEAD"))
    private void regionforge$actualTick(Entity entity, CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope != null) scope.record(entity);
        OperationHooks.entity((ServerLevel) (Object) this, entity, scope);
    }

    @Inject(method = "m_214171_", at = @At("HEAD"), cancellable = true)
    private void regionforge$gameEvent(GameEvent event, Vec3 pos, GameEvent.Context context, CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        var world = (ServerLevel) (Object) this;
        scope.check(world);
        scope.perform(GAME_EVENT, () -> world.gameEvent(event, pos, context));
        ci.cancel();
    }

    @Inject(method = "m_8872_", at = @At("HEAD"), cancellable = true)
    private void regionforge$spawn(Entity entity, CallbackInfoReturnable<Boolean> cir) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        scope.check((ServerLevel) (Object) this);
        cir.setReturnValue(scope.call(ENTITY_ADD, () -> m_8872_(entity)));
    }

    @Inject(method = "m_7605_", at = @At("HEAD"), cancellable = true)
    private void regionforge$entityEvent(Entity entity, byte event, CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        var world = (ServerLevel) (Object) this;
        scope.check(world);
        scope.perform(ENTITY_EVENT, () -> world.broadcastEntityEvent(entity, event));
        ci.cancel();
    }

    @Inject(method = "m_5898_", at = @At("HEAD"), cancellable = true)
    private void regionforge$levelEvent(Player player, int event, BlockPos pos, int data, CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        var world = (ServerLevel) (Object) this;
        scope.check(world);
        scope.perform(LEVEL_EVENT, () -> world.levelEvent(player, event, pos, data));
        ci.cancel();
    }

    @Inject(method = "m_262808_", at = @At("HEAD"), cancellable = true)
    private void regionforge$playSound(Player player, double x, double y, double z, Holder<SoundEvent> sound,
                                      SoundSource source, float volume, float pitch, long seed, CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        var world = (ServerLevel) (Object) this;
        scope.check(world);
        scope.perform(SOUND, () -> world.playSeededSound(player, x, y, z, sound, source, volume, pitch, seed));
        ci.cancel();
    }

    @Inject(method = "m_213890_", at = @At("HEAD"), cancellable = true)
    private void regionforge$playAt(Player player, Entity entity, Holder<SoundEvent> sound,
                                   SoundSource source, float volume, float pitch, long seed, CallbackInfo ci) {
        var scope = LivePhase.scope();
        if (scope == null) return;
        var world = (ServerLevel) (Object) this;
        scope.check(world);
        scope.perform(SOUND, () -> world.playSeededSound(player, entity, sound, source, volume, pitch, seed));
        ci.cancel();
    }
}
