package dev.regionforge.runtime;

import dev.regionforge.api.EnergySnapshot;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.energy.IEnergyStorage;

import java.util.function.BooleanSupplier;

/** Only the owner keeps the sided capability and its resolved storage. */
final class EnergyBinding {
    private final BlockEntity target;
    private final Direction face;
    private final LazyOptional<IEnergyStorage> capability;
    private final IEnergyStorage storage;
    private LazyOptional<IEnergyStorage> view;

    EnergyBinding(BlockEntity target, Direction face, BooleanSupplier open) {
        this.target = target;
        this.face = face;
        capability = open.getAsBoolean() ? target.getCapability(ForgeCapabilities.ENERGY,face) : LazyOptional.empty();
        view = capability;
        storage = readable(open) ? capability.resolve().orElse(null) : null;
    }

    private boolean valid() {
        return capability.isPresent() && view.isPresent();
    }

    boolean present() {
        return storage != null && valid();
    }

    private boolean readable(BooleanSupplier open) {
        return open.getAsBoolean() && valid();
    }

    // A getter can replace the provider without invalidating the old optional.
    // A fresh optional is fine if both views still refer to the same storage.
    private boolean refresh(BooleanSupplier open) {
        if (!readable(open)) return false;
        var next = target.getCapability(ForgeCapabilities.ENERGY,face);
        if (!readable(open) || !next.isPresent() || next.resolve().orElse(null) != storage
                || !readable(open) || !next.isPresent()) return false;
        view = next;
        return true;
    }

    EnergySnapshot capture(BooleanSupplier open) {
        if (storage == null || !readable(open)) return null;
        int stored = storage.getEnergyStored();
        if (!refresh(open)) return null;
        int capacity = storage.getMaxEnergyStored();
        if (!refresh(open)) return null;
        boolean canReceive = storage.canReceive();
        if (!refresh(open)) return null;
        boolean canExtract = storage.canExtract();
        if (!refresh(open)) return null;
        return new EnergySnapshot(stored,capacity,canReceive,canExtract);
    }

    boolean matches(EnergySnapshot snapshot, BooleanSupplier open) {
        // Once stale, no further provider callback is safe or necessary.
        return refresh(open) && storage.getEnergyStored() == snapshot.stored()
                && refresh(open) && storage.getMaxEnergyStored() == snapshot.capacity()
                && refresh(open) && storage.canReceive() == snapshot.canReceive()
                && refresh(open) && storage.canExtract() == snapshot.canExtract()
                && refresh(open);
    }
}
