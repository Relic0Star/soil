package dev.soil.runtime;

import java.io.*;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.bukkit.Material;
import org.objectweb.asm.*;

/**
 * Limited to the public, unsigned CMILib releases in test/common-plugins.json.
 * Translate Spigot symbols at their call sites. Do not change plugin descriptors,
 * version/platform probes, authentication, licensing or JAR files.
 */
public final class CmiAccess {
    private static final Map<String,String> BUILDS=Map.of(
            "1.5.9.6","e7fc2613353eb4691ddc9fbcd63018ba6cddcf4d2a2219ede02ee20c1d74b8c5",
            "1.6.1.6","2d052a075d7d432cebcf80d9969a546f4418cf94d8b1a9e652cccebc0d84fefb");
    private static final String BRIDGE="dev/soil/runtime/CmiAccess", NATIVE="dev/soil/runtime/CmiNative";
    private static final String REFLECTIONS="net/Zrips/CMILib/Reflections";
    private static final String ITEMS="https://raw.githubusercontent.com/Zrips/CMILib/master/Translations/Items/items_";
    private static final Set<String> ITEM_DOWNLOADS=Set.of(ITEMS+"CN.yml",ITEMS+"ES.yml",ITEMS+"RU.yml");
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
    public static Class<?> lookup(String name,Class<?> caller) throws ClassNotFoundException {
        String nms="net.minecraft.",craft="org.bukkit.craftbukkit.v1_20_R1.";
        if (name.startsWith(nms)) {
            var mapped=TYPES.get(name.substring(nms.length()));
            if (mapped!=null) name=nms+mapped;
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
    private static final class Modern {
        static final Material[] VALUES=Arrays.stream(Material.values()).filter(m->!m.isLegacy()).toArray(Material[]::new);
    }
    public static Material[] materials() { return Modern.VALUES.clone(); }

    // The pinned downloader opens its truncating output stream immediately
    // after openStream returns. Finish the network read before that point.
    public static InputStream openDownload(URL url) throws IOException {
        if (!ITEM_DOWNLOADS.contains(url.toExternalForm())) return url.openStream();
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

    static byte[] adapt(byte[] bytes) {
        var reader=new ClassReader(bytes);
        if (!reader.getClassName().startsWith("net/Zrips/CMILib/")) return bytes;
        var writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);
        var adapter=new ClassVisitor(Opcodes.ASM9,writer) {
            boolean changed;
            @Override public MethodVisitor visitMethod(int access,String name,String descriptor,String signature,String[] ex) {
                var sink=super.visitMethod(access,name,descriptor,signature,ex);
                boolean download=reader.getClassName().equals("net/Zrips/CMILib/FileDownloader") &&
                        name.equals("lambda$downloadUsingStream$0") && descriptor.equals("("+STR+STR+"Z)V");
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
                        if (download && opcode==Opcodes.INVOKEVIRTUAL && owner.equals("java/net/URL") &&
                                method.equals("openStream") && desc.equals("()Ljava/io/InputStream;")) {
                            redirect(BRIDGE,"openDownload","(Ljava/net/URL;)Ljava/io/InputStream;");
                            return;
                        }
                        if (owner.equals("java/lang/Class")) {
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
        return adapter.changed ? writer.toByteArray() : bytes;
    }
}
