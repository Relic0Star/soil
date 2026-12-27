package dev.regionforge.mixin;

import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = Villager.class, remap = false)
public interface VillagerStateAccess {
    @Accessor("f_35373_") int regionforge$merchantTimer();
    @Accessor("f_35375_") Player regionforge$lastCustomer();
}
