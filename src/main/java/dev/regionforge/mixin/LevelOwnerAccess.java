package dev.regionforge.mixin;

import net.minecraft.world.level.Level;
import net.minecraft.util.RandomSource;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = Level.class, remap = false)
public interface LevelOwnerAccess {
    @Accessor("f_46435_") int regionforge$getTickState();
    @Accessor("f_46435_") void regionforge$setTickState(int state);
    @Accessor("f_46423_") Thread regionforge$getLevelThread();
    @Mutable @Accessor("f_46423_") void regionforge$setLevelThread(Thread thread);
    @Mutable @Accessor("f_46441_") void regionforge$setRandom(RandomSource random);
}
