package dev.soil.forge.mixin;

import dev.soil.forge.PacketHooks;
import java.util.List;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.SleepStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Exclude ignored awake players only from the level's sleep census. Vanilla
 * still requires a real deep sleeper, even if everyone has opted out. */
@Mixin(value=SleepStatus.class,remap=false)
abstract class SleepStatusMixin {
    @ModifyVariable(method="m_144007_(Ljava/util/List;)Z",at=@At("HEAD"),argsOnly=true,ordinal=0,require=1,allow=1)
    private List<ServerPlayer> soil$participants(List<ServerPlayer> players) {
        return PacketHooks.sleepParticipants(players);
    }
}
