package net.minecraft.world.level;

import net.minecraft.resources.ResourceKey;

public class Level {
    private final ResourceKey<Level> dimension = new ResourceKey<>("minecraft:overworld");
    public ResourceKey<Level> dimension() { return dimension; }
}
