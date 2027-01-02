package dev.soil.runtime;

import dev.soil.contract.Bridge.StackData;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.*;
import net.minecraft.network.syncher.*;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Display;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.joml.Quaternionf;
import org.joml.Vector3f;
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
    public static java.lang.reflect.Method tabMethod(Class<?> type,String name,Class<?>[] args) throws NoSuchMethodException {
        if (type==Player.class && name.equals("getHandle") && args.length==0)
            return CmiNative.class.getMethod("player",Object.class,Player.class);
        return CmiAccess.method(type,name,args);
    }
    private static final StackWalker CALLER=StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final Map<String,EntityDataAccessor<?>> DISPLAY_KEYS=new HashMap<>();
    public static Object displayVehicle(Object source,org.bukkit.entity.Entity vehicle) {
        if (!(vehicle instanceof Player rider)) throw new UnsupportedOperationException("Non-player display vehicle");
        return player(source,rider);
    }
    public static Object displayHandle(Object receiver) {
        var game=api();
        game.owner();
        var caller=CALLER.getCallerClass();
        if (!(caller.getClassLoader() instanceof ExtensionLoader loader) || !loader.verifiedCmiDisplay(caller) ||
                !game.runtime.isPluginEnabled(loader.getPlugin()))
            throw new IllegalCallerException("Only the verified display constructor can resolve display handles");
        if (receiver instanceof org.bukkit.World world && game.world(world.getKey())==world) {
            var key=ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,new ResourceLocation(world.getKey().toString()));
            return Objects.requireNonNull(getServer().getLevel(key),"Display world unloaded");
        }
        if (receiver instanceof Display.TextDisplay text && text.getClass()==Display.TextDisplay.class &&
                text.level() instanceof ServerLevel level && level.getEntity(text.getId())==null && !text.isRemoved()) {
            return PluginAccess.proxy(org.bukkit.entity.TextDisplay.class,"CMI packet display",
                    (target,method,args)->{
                        game.owner();
                        if (api()!=game || !game.runtime.isPluginEnabled(loader.getPlugin()) ||
                                level.getEntity(text.getId())!=null)
                            throw new IllegalStateException("Retired or world-owned display");
                        return display(text,method.getName(),args);
                    });
        }
        throw new UnsupportedOperationException("Expected a detached text display or its active world");
    }
    // Forge 47.4.32's own entity data accessors. Verify the serializer before use.
    @SuppressWarnings("unchecked")
    private static <T> EntityDataAccessor<T> key(Class<?> owner,String field,EntityDataSerializer<T> serializer)
            throws ReflectiveOperationException {
        var accessor=DISPLAY_KEYS.get(field);
        if (accessor==null) {
            var f=owner.getDeclaredField(field);
            if (!f.trySetAccessible()) throw new IllegalAccessException(field);
            accessor=(EntityDataAccessor<?>)f.get(null);
            DISPLAY_KEYS.put(field,accessor);
        }
        if (accessor.getSerializer()!=serializer) throw new IllegalStateException("Unexpected display field "+field);
        return (EntityDataAccessor<T>)accessor;
    }
    private static Object display(Display.TextDisplay text,String method,Object[] args) throws ReflectiveOperationException {
        var data=text.getEntityData();
        var type=Display.TextDisplay.class;
        switch (method) {
            case "getEntityId": return text.getId();
            case "getUniqueId": return text.getUUID();
            case "getType": return org.bukkit.entity.EntityType.TEXT_DISPLAY;
            case "isValid": return !text.isRemoved();
            case "isDead": return text.isRemoved();
            case "leaveVehicle": return false;
            case "remove": text.discard();return null;
        }
        if (text.isRemoved()) throw new IllegalStateException("Removed display");
        switch (method) {
            case "getTransformation": case "setTransformation": {
                var translation=key(Display.class,"f_268598_",EntityDataSerializers.VECTOR3);
                var scale=key(Display.class,"f_268489_",EntityDataSerializers.VECTOR3);
                var left=key(Display.class,"f_268693_",EntityDataSerializers.QUATERNION);
                var right=key(Display.class,"f_268713_",EntityDataSerializers.QUATERNION);
                if (args.length==0) return new org.bukkit.util.Transformation(new Vector3f(data.get(translation)),
                        new Quaternionf(data.get(left)),new Vector3f(data.get(scale)),new Quaternionf(data.get(right)));
                var value=(org.bukkit.util.Transformation)args[0];
                data.set(translation,new Vector3f(value.getTranslation()));
                data.set(left,new Quaternionf(value.getLeftRotation()));
                data.set(scale,new Vector3f(value.getScale()));
                data.set(right,new Quaternionf(value.getRightRotation()));
                return null;
            }
            case "setText": {
                String value=Objects.requireNonNullElse((String)args[0],"");
                if (value.length()>65535) throw new IllegalArgumentException("Oversized display text");
                var component=net.minecraft.network.chat.Component.Serializer.fromJson(Messages.json(Messages.legacy(value)));
                data.set(key(type,"f_268542_",EntityDataSerializers.COMPONENT),Objects.requireNonNull(component));
                return null;
            }
            case "setTextOpacity": data.set(key(type,"f_268481_",EntityDataSerializers.BYTE),(byte)args[0]);return null;
            case "setLineWidth": data.set(key(type,"f_268476_",EntityDataSerializers.INT),(int)args[0]);return null;
            case "setBackgroundColor":
                var color=(org.bukkit.Color)args[0];
                data.set(key(type,"f_268494_",EntityDataSerializers.INT),color==null ? Display.TextDisplay.INITIAL_BACKGROUND : color.asARGB());
                return null;
            case "setShadowed": {
                var flags=key(type,"f_268636_",EntityDataSerializers.BYTE);
                int mask=Display.TextDisplay.FLAG_SHADOW;
                data.set(flags,(byte)((boolean)args[0] ? data.get(flags)|mask : data.get(flags)&~mask));
                return null;
            }
            case "setBillboard": {
                var mode=Display.BillboardConstraints.valueOf(((org.bukkit.entity.Display.Billboard)args[0]).name());
                data.set(key(Display.class,"f_268593_",EntityDataSerializers.BYTE),(byte)mode.ordinal());
                return null;
            }
            case "setViewRange": data.set(key(Display.class,"f_268421_",EntityDataSerializers.FLOAT),(float)args[0]);return null;
            default: throw new UnsupportedOperationException("Packet TextDisplay."+method);
        }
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
