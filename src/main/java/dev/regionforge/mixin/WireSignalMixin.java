package dev.regionforge.mixin;

import dev.regionforge.runtime.DimensionTicks;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.RedStoneWireBlock;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

/**
 * The vanilla block singleton temporarily mutes its own power when evaluating
 * neighbouring sources. A dimension worker must never mute another dimension.
 * Keep vanilla writes in serial mode. Restore the calling thread on failure.
 */
@Mixin(value = RedStoneWireBlock.class, remap = false)
abstract class WireSignalMixin {
    @Shadow private boolean f_55508_;
    @Unique private static final ThreadLocal<RedStoneWireBlock> REGIONFORGE_MUTED = new ThreadLocal<>();

    @Redirect(method = "m_55527_", at = @At(value = "FIELD", opcode = Opcodes.PUTFIELD,
            target = "Lnet/minecraft/world/level/block/RedStoneWireBlock;f_55508_:Z"), require = 2)
    private void regionforge$mute(RedStoneWireBlock wire, boolean value) {
        if (!DimensionTicks.isParallel()) f_55508_ = value;
    }

    @Redirect(method = "m_55527_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;m_277086_(Lnet/minecraft/core/BlockPos;)I"))
    private int regionforge$externalPower(Level level, BlockPos pos) {
        if (!DimensionTicks.isParallel()) return level.getBestNeighborSignal(pos);
        var previous = REGIONFORGE_MUTED.get();
        REGIONFORGE_MUTED.set((RedStoneWireBlock) (Object) this);
        try { return level.getBestNeighborSignal(pos); }
        finally {
            if (previous == null) REGIONFORGE_MUTED.remove();
            else REGIONFORGE_MUTED.set(previous);
        }
    }

    @Redirect(method = {"m_6376_", "m_6378_", "m_7899_"}, at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
            target = "Lnet/minecraft/world/level/block/RedStoneWireBlock;f_55508_:Z"), require = 3)
    private boolean regionforge$signal(RedStoneWireBlock wire) {
        return f_55508_ && (!DimensionTicks.isParallel() || REGIONFORGE_MUTED.get() != wire);
    }
}
