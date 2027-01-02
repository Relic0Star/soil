package dev.soil.runtime;

import java.io.*;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.objectweb.asm.*;

/**
 * Limited to the unsigned CMILib releases pinned by digest below.
 * Translate Spigot symbols at their call sites. Do not change plugin descriptors,
 * version/platform probes, authentication, licensing or JAR files.
 */
public final class CmiAccess {
    private static final StackWalker CALLER=StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final Map<String,String> BUILDS=Map.of(
            "1.5.9.6","e7fc2613353eb4691ddc9fbcd63018ba6cddcf4d2a2219ede02ee20c1d74b8c5",
            "1.5.9.9","6d3d3d73d04a1e70987bd899198971af6bbb5b34550e621f2df8a9cb7bee9862",
            "1.6.1.6","2d052a075d7d432cebcf80d9969a546f4418cf94d8b1a9e652cccebc0d84fefb");
    private static final String BRIDGE="dev/soil/runtime/CmiAccess", NATIVE="dev/soil/runtime/CmiNative";
    private static final String REFLECTIONS="net/Zrips/CMILib/Reflections";
    private static final String ITEMS="https://raw.githubusercontent.com/Zrips/CMILib/master/Translations/Items/items_";
    private static final Set<String> ITEM_DOWNLOADS=Set.of(ITEMS+"CN.yml",ITEMS+"ES.yml",ITEMS+"RU.yml");
    private static final String CMI_ROOT="https://raw.githubusercontent.com/Zrips/CMI/master/";
    private static final int MAX_TRANSLATION_BYTES=2*1024*1024;
    private static final String PLAYER="Lorg/bukkit/entity/Player;", ITEM="Lorg/bukkit/inventory/ItemStack;";
    private static final String OBJ="Ljava/lang/Object;", STR="Ljava/lang/String;", CLS="Ljava/lang/Class;";
    private static volatile GameApi api;
    private CmiAccess() {}
    static GameApi api() { return Objects.requireNonNull(api,"CMILib adapter inactive"); }
    static void detach(GameApi owner) { if (owner==api) api=null; }
    static boolean enable(Descriptor d,GameApi game) throws Exception {
        if (!d.key().equals("cmilib") || Boolean.getBoolean("soil.plugins.disableCmiAdapter")) return false;
        if (!d.meta().getMain().equals("net.Zrips.CMILib.CMILib") || !PluginLibraries.sha(d.jar()).equals(BUILDS.get(d.meta().getVersion()))) {
            PluginAccess.LOG.warning("Unknown CMILib build. The 1.20.1 adapter will not be applied");
            return false;
        }
        api=game;
        PluginAccess.LOG.info("CMILib "+d.meta().getVersion()+" adapter active (verified original JAR, Forge 1.20.1)");
        return true;
    }
    private static final Map<String,String> TYPES=Map.ofEntries(
        Map.entry("world.level.World","world.level.Level"),
        Map.entry("server.network.PlayerConnection","server.network.ServerGamePacketListenerImpl"),
        Map.entry("network.protocol.game.PacketPlayOutEntityTeleport","network.protocol.game.ClientboundTeleportEntityPacket"),
        Map.entry("world.entity.player.EntityHuman","world.entity.player.Player"),
        Map.entry("network.protocol.game.PacketPlayOutSpawnEntity","network.protocol.game.ClientboundAddEntityPacket"),
        Map.entry("network.protocol.game.PacketPlayOutEntityMetadata","network.protocol.game.ClientboundSetEntityDataPacket"),
        Map.entry("network.protocol.game.PacketPlayOutSetSlot","network.protocol.game.ClientboundContainerSetSlotPacket"),
        Map.entry("network.protocol.game.PacketPlayOutOpenWindow","network.protocol.game.ClientboundOpenScreenPacket"),
        Map.entry("network.protocol.game.PacketPlayOutPlayerListHeaderFooter","network.protocol.game.ClientboundTabListPacket"),
        Map.entry("world.inventory.Container","world.inventory.AbstractContainerMenu"),
        Map.entry("world.inventory.Containers","world.inventory.MenuType"),
        Map.entry("network.syncher.DataWatcher","network.syncher.SynchedEntityData"),
        Map.entry("server.AdvancementDataWorld","server.ServerAdvancementManager"),
        Map.entry("util.ChatDeserializer","util.GsonHelper"),
        Map.entry("advancements.Advancement$SerializedAdvancement","advancements.Advancement$Builder"),
        Map.entry("advancements.critereon.LootDeserializationContext","advancements.critereon.DeserializationContext"),
        Map.entry("server.level.WorldServer","server.level.ServerLevel"),
        Map.entry("world.level.dimension.DimensionManager","world.level.dimension.DimensionType"),
        Map.entry("core.BlockPosition","core.BlockPos"),
        Map.entry("network.chat.IChatBaseComponent","network.chat.Component"),
        Map.entry("network.chat.IChatBaseComponent$ChatSerializer","network.chat.Component$Serializer"),
        Map.entry("server.dedicated.PropertyManager","server.dedicated.DedicatedServerProperties"),
        Map.entry("nbt.NBTBase","nbt.Tag"),
        Map.entry("nbt.NBTTagCompound","nbt.CompoundTag"),
        Map.entry("nbt.NBTTagList","nbt.ListTag"),
        Map.entry("nbt.NBTTagString","nbt.StringTag"),
        Map.entry("nbt.MojangsonParser","nbt.TagParser"),
        Map.entry("world.entity.EntityLiving","world.entity.LivingEntity"),
        Map.entry("server.level.EntityPlayer","server.level.ServerPlayer"),
        Map.entry("locale.LocaleLanguage","locale.Language"),
        Map.entry("resources.MinecraftKey","resources.ResourceLocation"));
    static String nativeType(String name) { return TYPES.getOrDefault(name,name); }
    public static Class<?> lookup(String name,Class<?> caller) throws ClassNotFoundException {
        String nms="net.minecraft.",craft="org.bukkit.craftbukkit.v1_20_R1.";
        if (name.startsWith(nms)) {
            name=nms+nativeType(name.substring(nms.length()));
        } else if (name.startsWith(craft)) {
            name=switch (name.substring(craft.length())) {
                case "CraftServer" -> "org.bukkit.Server";
                case "CraftWorld" -> "org.bukkit.World";
                case "entity.CraftPlayer" -> "org.bukkit.entity.Player";
                case "entity.CraftEntity" -> "org.bukkit.entity.Entity";
                case "inventory.CraftItemStack" -> "dev.soil.runtime.CmiNative";
                default -> name;
            };
        }
        return Class.forName(name,true,caller.getClassLoader());
    }
    private static final class Symbols {
        static final Map<String,List<String>> MEMBERS=members();
    }
    private static Map<String,List<String>> members() {
        var result=new HashMap<String,List<String>>();
        try (var in=CmiAccess.class.getResourceAsStream("/META-INF/soil-adapters/cmilib/members.txt")) {
            if (in==null) throw new IOException("Missing Forge 1.20.1 symbol map");
            for (String s:new String(in.readAllBytes(),StandardCharsets.US_ASCII).lines().toList()) {
                String[] f=s.split(" ");
                result.computeIfAbsent(f[0]+"#"+f[1],k->new ArrayList<>()).add(f[2]);
            }
        } catch (IOException error) { throw new UncheckedIOException(error); }
        return Map.copyOf(result);
    }
    private static List<String> names(Class<?> type,String name) {
        return Symbols.MEMBERS.getOrDefault(type.getName()+"#"+name,List.of());
    }
    public static Method method(Class<?> type,String name,Class<?>[] args) throws NoSuchMethodException {
        if (type==dev.soil.runtime.v1_20_R1.ServerAdapter.class && name.equals("getServer") && args.length==0) {
            try { return Class.forName("dev.soil.runtime.CmiNative").getMethod("getServer"); }
            catch (ClassNotFoundException e) { throw new IllegalStateException(e); }
        }
        if (!type.getName().startsWith("net.minecraft.")) return type.getMethod(name,args);
        // These two names are not in the generated m_/f_ table. ListTag implements List.get.
        if (type.getName().equals("net.minecraft.nbt.ListTag") && name.equals("k") &&
                args.length==1 && args[0]==int.class) return type.getMethod("get",args);
        if (type.getName().equals("net.minecraft.network.syncher.SynchedEntityData") && name.equals("c") &&
                args.length==0) return type.getMethod("m_252804_");
        // Some implementations inherit a default method from an interface, e.g.
        // CompoundTag -> Tag.getAsString(). The concrete class has no entry for it.
        var queue=new ArrayDeque<Class<?>>();
        var visited=new HashSet<Class<?>>();
        queue.add(type);
        while (!queue.isEmpty()) {
            var t=queue.remove();
            if (!visited.add(t)) continue;
            if (t.getSuperclass()!=null) queue.add(t.getSuperclass());
            Collections.addAll(queue,t.getInterfaces());
            for (String symbol:names(t,name)) {
                if (!symbol.startsWith("m_")) continue;
                try { return type.getMethod(symbol,args); }
                catch (NoSuchMethodException next) { /* another overload */ }
            }
        }
        return type.getMethod(name,args);
    }
    public static Field field(Class<?> type,String name) throws NoSuchFieldException {
        if (type.getName().equals("net.minecraft.world.entity.EntityType")) {
            return type.getField(switch (name) {
                case "j" -> "f_268573_";
                case "ab" -> "f_271243_";
                case "ae" -> "f_268643_";
                case "aX" -> "f_268607_";
                default -> name;
            });
        }
        for (Class<?> t=type;t!=null;t=t.getSuperclass()) {
            for (String symbol:names(t,name)) {
                if (!symbol.startsWith("f_")) continue;
                if (t.getName().equals("net.minecraft.server.ServerAdvancementManager") && name.equals("c")) {
                    var field=t.getDeclaredField(symbol);
                    if (field.trySetAccessible()) return field;
                }
                try { return type.getField(symbol); }
                catch (NoSuchFieldException next) { /* retain the original lookup below */ }
            }
        }
        return type.getField(name);
    }
    public static Field declaredField(Class<?> type,String name) throws NoSuchFieldException {
        String field=switch (type.getName()+"#"+name) {
            case "net.minecraft.network.Connection#m" -> "f_129468_";
            case "net.minecraft.server.network.ServerGamePacketListenerImpl#h" -> "f_9742_";
            case "net.minecraft.network.protocol.game.ClientboundSetPassengersPacket#b" -> "f_133272_";
            case "net.minecraft.network.protocol.game.ClientboundSetPassengersPacket#c" -> "f_133273_";
            case "net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket#e" -> "f_133533_";
            case "net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket#f" -> "f_133534_";
            default -> name;
        };
        return type.getDeclaredField(field);
    }
    private static final class Modern {
        static final Material[] VALUES=Arrays.stream(Material.values()).filter(m->!m.isLegacy()).toArray(Material[]::new);
    }
    public static Material[] materials() { return Modern.VALUES.clone(); }

    public static BukkitTask publish(BukkitScheduler scheduler,Plugin owner,Runnable task,CompletableFuture<?> result) {
        try { return scheduler.runTask(owner,task); }
        catch (IllegalPluginAccessException denied) {
            if (!(scheduler instanceof Scheduler soil) || !soil.retiredReturn(owner) ||
                    !(owner.getClass().getClassLoader() instanceof ExtensionLoader loader) || loader.getPlugin()!=owner ||
                    !loader.verifiedVersionReturn(CALLER.walk(frames->frames.skip(1).limit(3).toList())) ||
                    !result.cancel(false)) throw denied;
            PluginAccess.LOG.info("CMI version reply cancelled after plugin disable");
            return null; // CMILib discards this handle and returns the cancelled future.
        }
    }

    public static boolean deferDisplayDestroy(Object display,Player viewer) {
        var game=api();
        if (game.host.primary()) return false;
        var caller=CALLER.getCallerClass();
        if (!(caller.getClassLoader() instanceof ExtensionLoader loader) || !loader.verifiedCmiDisplay(caller) ||
                !caller.isInstance(display)) throw new IllegalCallerException("Unverified display callback");
        game.send(()->{
            if (api!=game || !game.runtime.isPluginEnabled(loader.getPlugin()) ||
                    game.current(viewer.getUniqueId())!=viewer) return;
            try { PluginAccess.call(loader,()->caller.getMethod("destroy",Player.class).invoke(display,viewer)); }
            catch (Exception failure) { PluginAccess.error("CMI display removal",failure); }
        });
        return true;
    }

    public static void kitItem(PlayerInventory inventory,int slot,ItemStack item) {
        var game=api();
        game.owner();
        var caller=CALLER.getCallerClass();
        if (!(caller.getClassLoader() instanceof ExtensionLoader loader) || !loader.verifiedCmiKits(caller) ||
                !game.runtime.isPluginEnabled(loader.getPlugin()))
            throw new IllegalCallerException("Only the verified kit manager can split a kit stack");
        if (item==null || item.getAmount()<=item.getType().getMaxStackSize()) {
            inventory.setItem(slot,item);
            return;
        }
        var stack=game.encode(item);
        if (!(inventory.getHolder() instanceof Player player) || player.getInventory()!=inventory)
            throw new IllegalStateException("Retired kit inventory");
        PlayerStorage.splitKit(game,player,slot,stack);
    }

    // Only GUIListener's read-only scan in the pinned builds. CMILib
    // still checks its own marker and removes matching items via Bukkit.
    public static ItemStack[] iconCandidates(PlayerInventory inventory) {
        var game=api();
        game.owner();
        var caller=CALLER.getCallerClass();
        if (!(caller.getClassLoader() instanceof ExtensionLoader loader) || !loader.verifiedCmiGui(caller) ||
                !game.runtime.isPluginEnabled(loader.getPlugin()))
            throw new IllegalCallerException("Only the active CMILib GUI listener may scan icon candidates");
        if (!(inventory.getHolder() instanceof Player player) ||
                game.current(player.getUniqueId())!=player || player.getInventory()!=inventory)
            throw new IllegalStateException("Retired CMILib inventory");
        var id=player.getUniqueId();
        if (game.runtime.locked(id)) return new ItemStack[0];
        return PlayerStorage.readableContents(game,id);
    }

    // The pinned downloader opens its truncating output stream immediately
    // after openStream returns. Finish the network read before that point.
    public static InputStream openDownload(URL url) throws IOException {
        String address=url.toExternalForm();
        if (!ITEM_DOWNLOADS.contains(address) && !(address.startsWith(CMI_ROOT) &&
                address.substring(CMI_ROOT.length()).matches("Translations/Locale_(CN|CZ|DE|ES|FR|IT|JA|KO|LT|NO|PL|RU|SK|SL|TR|UA|ZH)[.]yml"+
                        "|Settings/DeathMessages/Locale_(CN|EN|ES|FR)[.]yml"))) return url.openStream();
        var connection=(HttpURLConnection)url.openConnection();
        try {
            connection.setConnectTimeout(1000);
            connection.setReadTimeout(1500);
            if (connection.getResponseCode()!=HttpURLConnection.HTTP_OK)
                throw new IOException("Unexpected item translation response");
            long expected=connection.getContentLengthLong();
            if (expected>MAX_TRANSLATION_BYTES) throw new IOException("Oversized item translation");
            try (var in=connection.getInputStream()) {
                byte[] data=in.readNBytes(MAX_TRANSLATION_BYTES+1);
                if (data.length==0 || data.length>MAX_TRANSLATION_BYTES || (expected>=0 && data.length!=expected))
                    throw new IOException("Invalid item translation length");
                return new ByteArrayInputStream(data);
            }
        } finally {
            connection.disconnect();
        }
    }

    static byte[] adapt(byte[] bytes,boolean versionReplies) {
        var reader=new ClassReader(bytes);
        if (!reader.getClassName().startsWith("net/Zrips/CMILib/")) return bytes;
        var writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);
        boolean bukkit=versionReplies && reader.getClassName().equals("net/Zrips/CMILib/Version/Schedulers/CMIBukkitImpl");
        var adapter=new ClassVisitor(Opcodes.ASM9,writer) {
            int publications;
            boolean changed;
            @Override public MethodVisitor visitMethod(int access,String name,String descriptor,String signature,String[] ex) {
                var sink=super.visitMethod(access,name,descriptor,signature,ex);
                boolean publish=bukkit && name.equals("runTask") && (access&Opcodes.ACC_STATIC)==0 &&
                        descriptor.equals("(Lorg/bukkit/plugin/java/JavaPlugin;Ljava/lang/Runnable;)Ljava/util/concurrent/CompletableFuture;");
                boolean download=reader.getClassName().equals("net/Zrips/CMILib/FileDownloader") &&
                        name.equals("lambda$downloadUsingStream$0") && descriptor.equals("("+STR+STR+"Z)V");
                boolean fieldWrite=reader.getClassName().equals(REFLECTIONS) && name.equals("setValue") &&
                        descriptor.equals("("+OBJ+STR+OBJ+")V");
                boolean icons=reader.getClassName().equals("net/Zrips/CMILib/GUI/GUIListener") &&
                        name.equals("clearIconItems") && descriptor.equals("("+PLAYER+")V") &&
                        (access&Opcodes.ACC_STATIC)!=0;
                // Bridge at the API entry point so a plugin depending on CMILib
                // sees exactly the same conversion as CMILib's own callers.
                if (reader.getClassName().equals(REFLECTIONS) && (access&Opcodes.ACC_STATIC)==0) {
                    String alias=null;
                    if (name.equals("getPlayerHandle") && descriptor.equals("("+PLAYER+")"+OBJ)) alias="player";
                    if (name.equals("getItemMinecraftName") && descriptor.equals("("+ITEM+")"+STR)) alias="itemName";
                    if (name.equals("setSkullTexture") && descriptor.equals("("+ITEM+STR+STR+")"+ITEM)) alias="texture";
                    if (alias!=null) {
                        changed=true;
                        int count=Type.getArgumentTypes(descriptor).length+1;
                        sink.visitCode();
                        for (int i=0;i<count;i++) sink.visitVarInsn(Opcodes.ALOAD,i);
                        sink.visitMethodInsn(Opcodes.INVOKESTATIC,NATIVE,alias,"("+OBJ+descriptor.substring(1),false);
                        sink.visitInsn(Opcodes.ARETURN);
                        sink.visitMaxs(count,count);
                        sink.visitEnd();
                        return null;
                    }
                }
                return new MethodVisitor(Opcodes.ASM9,sink) {
                    void redirect(String owner,String name,String desc) {
                        changed=true;
                        super.visitMethodInsn(Opcodes.INVOKESTATIC,owner,name,desc,false);
                    }
                    @Override public void visitMethodInsn(int opcode,String owner,String method,String desc,boolean itf) {
                        if (publish && opcode==Opcodes.INVOKEINTERFACE && owner.equals("org/bukkit/scheduler/BukkitScheduler") &&
                                method.equals("runTask") && desc.equals("(Lorg/bukkit/plugin/Plugin;Ljava/lang/Runnable;)Lorg/bukkit/scheduler/BukkitTask;")) {
                            publications++;
                            // Slot 3 is the reply future in the pinned CMILib 1.5.9.9 overload.
                            super.visitVarInsn(Opcodes.ALOAD,3);
                            redirect(BRIDGE,"publish","(L"+owner+";Lorg/bukkit/plugin/Plugin;Ljava/lang/Runnable;"+
                                    "Ljava/util/concurrent/CompletableFuture;)Lorg/bukkit/scheduler/BukkitTask;");
                            return;
                        }
                        if (icons && opcode==Opcodes.INVOKEINTERFACE && owner.equals("org/bukkit/inventory/PlayerInventory") &&
                                method.equals("getContents") && desc.equals("()["+ITEM)) {
                            redirect(BRIDGE,"iconCandidates","(L"+owner+";)["+ITEM);
                            return;
                        }
                        if (download && opcode==Opcodes.INVOKEVIRTUAL && owner.equals("java/net/URL") &&
                                method.equals("openStream") && desc.equals("()Ljava/io/InputStream;")) {
                            redirect(BRIDGE,"openDownload","(Ljava/net/URL;)Ljava/io/InputStream;");
                            return;
                        }
                        if (owner.equals("java/lang/Class")) {
                            if (fieldWrite && method.equals("getDeclaredField")) {
                                redirect(BRIDGE,"declaredField","("+CLS+desc.substring(1));
                                return;
                            }
                            if (method.equals("forName") && desc.equals("("+STR+")"+CLS)) {
                                super.visitLdcInsn(Type.getObjectType(reader.getClassName()));
                                redirect(BRIDGE,"lookup","("+STR+CLS+")"+CLS);
                                return;
                            }
                            if (method.equals("getMethod") || method.equals("getField")) {
                                redirect(BRIDGE,method.equals("getMethod")?"method":"field","("+CLS+desc.substring(1));
                                return;
                            }
                        }
                        if (owner.equals("org/bukkit/Material") && method.equals("values") && desc.equals("()[Lorg/bukkit/Material;")) {
                            redirect(BRIDGE,"materials",desc);
                            return;
                        }
                        super.visitMethodInsn(opcode,owner,method,desc,itf);
                    }
                };
            }
        };
        reader.accept(adapter,0);
        if (bukkit && adapter.publications!=1) return bytes;
        return adapter.changed ? writer.toByteArray() : bytes;
    }
}
