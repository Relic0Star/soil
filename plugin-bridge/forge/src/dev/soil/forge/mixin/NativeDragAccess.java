package dev.soil.forge.mixin;

import java.util.Set;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Exposes the menu's live quick-craft state and its own reset operation. */
@Mixin(value=AbstractContainerMenu.class,remap=false)
public interface NativeDragAccess {
    @Accessor("f_38845_")
    int soil$quickType();

    @Accessor("f_38846_")
    int soil$quickStatus();

    @Accessor("f_38847_")
    Set<Slot> soil$quickSlots();

    @Invoker("m_38951_")
    void soil$resetDrag();
}
