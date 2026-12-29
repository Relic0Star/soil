package dev.soil.runtime;

import dev.soil.contract.Bridge.StackData;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Compiled and remapped against the installed Forge server, only called from
 * the verified CMILib adapter. Conversion always works on a detached stack. */
public final class CmiNative {
    private CmiNative() {}
    private static GameApi api() { return CmiAccess.api(); }
    public static MinecraftServer getServer() {
        api().owner();
        return Objects.requireNonNull(ServerLifecycleHooks.getCurrentServer());
    }
    public static Object player(Object source,Player player) {
        var server=getServer();
        if (api().current(player.getUniqueId())!=player) throw new IllegalStateException("Retired player");
        return Objects.requireNonNull(server.getPlayerList().getPlayer(player.getUniqueId()));
    }
    public static net.minecraft.world.item.ItemStack asNMSCopy(ItemStack input) {
        if (input==null || input.getType().isAir()) return net.minecraft.world.item.ItemStack.EMPTY;
        var key=new ResourceLocation(input.getType().getKey().toString());
        var item=BuiltInRegistries.ITEM.getOptional(key).orElseThrow();
        var result=new net.minecraft.world.item.ItemStack(item,input.getAmount());
        String tag=api().items.tag(input);
        if (!tag.isEmpty()) {
            try { result.setTag(TagParser.parseTag(tag)); }
            catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) { throw new IllegalArgumentException(e); }
        }
        return result;
    }
    public static ItemStack asBukkitCopy(net.minecraft.world.item.ItemStack stack) {
        if (stack==null || stack.isEmpty()) return new ItemStack(org.bukkit.Material.AIR);
        return api().stack(new StackData(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),stack.getCount(),
                stack.hasTag() ? stack.getTag().toString() : ""));
    }
    public static ItemStack asCraftMirror(net.minecraft.world.item.ItemStack stack) { return asBukkitCopy(stack); }
    public static ItemStack texture(Object source,ItemStack stack,String name,String value) {
        if (value==null || value.isEmpty()) return stack;
        if (value.length()>32768) throw new IllegalArgumentException("Oversized profile property");
        var copy=asNMSCopy(stack);
        var owner=new CompoundTag();
        var properties=new CompoundTag();
        var textures=new ListTag();
        var texture=new CompoundTag();
        texture.putString("Value",value);
        textures.add(texture);
        properties.put("textures",textures);
        owner.put("Properties",properties);
        owner.putUUID("Id",UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)));
        if (name!=null && !name.isBlank()) owner.putString("Name",name);
        copy.getOrCreateTag().put("SkullOwner",owner);
        return asBukkitCopy(copy);
    }
    public static String itemName(Object source,ItemStack stack) {
        var nativeItem=asNMSCopy(stack);
        return net.minecraft.locale.Language.getInstance().getOrDefault(nativeItem.getDescriptionId());
    }
}
