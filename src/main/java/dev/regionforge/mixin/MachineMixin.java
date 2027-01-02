package dev.regionforge.mixin;

import dev.regionforge.RegionForge;
import dev.regionforge.runtime.Engine;
import dev.regionforge.runtime.MachineBatch;
import dev.regionforge.runtime.OperationHooks;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.List;

@Mixin(value = Level.class, remap = false)
abstract class MachineMixin {
    @Shadow @Final protected List<TickingBlockEntity> f_151512_; // blockEntityTickers
    @Unique private MachineBatch regionforge$machines;
    @Unique private MachineBatch regionforge$reusable;
    @Unique private Engine regionforge$observing;

    @Inject(method = "m_46463_", at = @At(value = "INVOKE", target = "Ljava/util/List;iterator()Ljava/util/Iterator;"))
    private void regionforge$beginMachines(CallbackInfo ci) {
        var engine = RegionForge.engine();
        regionforge$observing = engine != null && engine.operations.current() != null
                && (Object) this instanceof ServerLevel ? engine : null;
        if (engine != null && (Object) this instanceof ServerLevel world && engine.canBatchMachines(world, f_151512_.size())) {
            if (regionforge$reusable == null || !regionforge$reusable.belongsTo(engine)) {
                regionforge$reusable = new MachineBatch(engine, world);
            }
            regionforge$machines = regionforge$reusable;
            regionforge$machines.begin();
        } else {
            regionforge$machines = null;
            regionforge$reusable = null;
        }
    }

    @Redirect(method = "m_46463_", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/entity/TickingBlockEntity;m_142224_()V"))
    private void regionforge$runMachine(TickingBlockEntity ticker) {
        if (regionforge$machines != null) regionforge$machines.accept(ticker);
        else {
            if (regionforge$observing != null)
                OperationHooks.ticker(regionforge$observing, (ServerLevel) (Object) this, ticker, null);
            ticker.tick();
        }
    }

    @Inject(method = "m_46463_", at = @At(value = "FIELD", opcode = Opcodes.PUTFIELD, ordinal = 1,
            target = "Lnet/minecraft/world/level/Level;f_151504_:Z"))
    private void regionforge$endMachines(CallbackInfo ci) {
        var batch = regionforge$machines;
        regionforge$observing = null;
        regionforge$machines = null;
        if (batch != null) batch.flush();
    }
}
