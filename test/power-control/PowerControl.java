package dev.regionforgeprobe;

import net.minecraftforge.fml.common.Mod;

/** Forge control only. The two command classes come unchanged from the remapped test probe. */
@Mod("rfpowercontrol")
public final class PowerControl {
    public PowerControl() {
        new MachinePowerProbe();
        new StorageNetworkProbe();
    }
}
