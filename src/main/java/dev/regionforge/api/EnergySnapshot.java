package dev.regionforge.api;

/**
 * Detached readings from one side of a Forge energy provider, in FE.
 * Values are reported as supplied. The flags describe direction support,
 * not a guarantee that a particular amount can be transferred.
 */
public record EnergySnapshot(int stored, int capacity, boolean canReceive, boolean canExtract) {}
