package dev.soil.runtime;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarFile;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;

/** Resolve verified 1.20.1 bindings. Never transform the plugin entry point or version checks. */
final class CmiNms extends Remapper {
    static final String BINDING="com.Zrips.CMI.NBT.v1_20_R1";
    static final String COMMANDS="com.Zrips.CMI.Containers.CommandReg";
    static final String DISPLAY="com.Zrips.CMI.Modules.Display.CMIDisplay";
    static final String KITS="com.Zrips.CMI.Modules.Kits.KitsManager";
    private static final String VERSION="com.Zrips.CMI.commands.list.version";
    private static final String BUBBLE="com.Zrips.CMI.Modules.Chat.CMIChatBubble";
    private static final String TAB="com.Zrips.CMI.Modules.TabList.TabListManager";
    private static final String HEADER="com.Zrips.CMI.Modules.TabList.TabListHeaderFooterHandler";
    private static final String SCHEDULER="net/Zrips/CMILib/Version/Schedulers/CMIScheduler";
    private static final String PACKETS="com.Zrips.CMI.Modules.Packets.PacketInjector";
    private static final String DOWNLOAD="com.Zrips.CMI.utils.FileDownloader";
    private static final Map<String,String> DIGESTS=Map.of(
            VERSION,"89d1455e4fb84725a60da23007b59a196778ee8c25acd188e83b59b5f0a70afd",
            BINDING,"bddc8ec29ab2b98f41ab263bc79021fb350adb07a203765de4243a10ea432138",
            COMMANDS,"067c27ff6b12dcda43e411776a2e209938b50e1da1a0e5b60b944c014d593168",
            DISPLAY,"3daba65a108c0e2f1573e07d5505bfc41da007ddfc154195c6f32c7f7bd05926",
            KITS,"a7d11c63a47d8030867aa6284f77e4df8231a7c9a1bb80c6708984ef9dd31f27",
            BUBBLE,"69df26c98ab3a596f6534672eccc472599e0bf89541c5fb07ea4519f22652b8d",
            TAB,"62a980914a56bc7655f13e508ee7c9cdd55f6265de77174b0e6a6f4d70f748ec",
            HEADER,"aca88d688ad243cce80bcdd5c7ca33bb43b632b2c055a7b19289cd857643e452",
            DOWNLOAD,"74c5d08caea5d725f506954d4ef33c5ee6cbb92c490eec48ecb60149d617f3e3",
            PACKETS,"7ddc42598511217b87854734b1db60e91d25e03a4439149db89df39318584386");
    static boolean target(String name) { return DIGESTS.containsKey(name); }
    private static final String NMS="net/minecraft/";
    private static final String CRAFT="org/bukkit/craftbukkit/v1_20_R1/";
    // CMILib's optional calls back into its consumer. Do not import its class path.
    private static final Set<String> IMPORTS=Set.of("CMI","Containers.CMIUser","Containers.Snd","PlayerManager",
            "Modules.Skin.CMISkin","Modules.Skin.SkinManager","Modules.BungeeCord.BungeeCordManager",
            "Modules.Placeholders.Placeholder","Modules.SpecializedCommands.SpecializedCommandManager");
    static boolean shared(String name) {
        return name.startsWith("com.Zrips.CMI.") && IMPORTS.contains(name.substring("com.Zrips.CMI.".length()));
    }
    static boolean candidate(Descriptor d) {
        return !d.paper() && d.name().equals("CMI") && "9.7.6.5".equals(d.meta().getVersion()) &&
                d.meta().getMain().equals("com.Zrips.CMI.CMI") && d.required().contains("cmilib") &&
                !Boolean.getBoolean("soil.plugins.disableCmiAdapter");
    }
    static boolean verifiedBinding(Descriptor d) throws IOException {
        try (var jar=new JarFile(d.jar().toFile(),true,JarFile.OPEN_READ,JarFile.runtimeVersion())) {
            var entry=jar.getJarEntry(BINDING.replace('.','/')+".class");
            if (entry==null || entry.getSize()<0 || entry.getSize()>1_048_576) return false;
            try (var in=jar.getInputStream(entry)) {
                byte[] bytes=in.readNBytes(1_048_577);
                return entry.getCodeSigners()==null && verified(BINDING,bytes);
            }
        }
    }
    private static boolean verified(String name,byte[] bytes) {
        String digest=DIGESTS.get(name);
        try {
            return digest.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    static boolean verifiedVersion(Descriptor d,String name,byte[] bytes) {
        return VERSION.equals(name) && candidate(d) && verified(name,bytes);
    }
    static byte[] adapt(Descriptor d,String name,byte[] bytes) {
        if (VERSION.equals(name) || !target(name) || !candidate(d) || !verified(name,bytes)) return bytes;
        var reader=new ClassReader(bytes);
        var writer=new ClassWriter(reader,HEADER.equals(name) ? ClassWriter.COMPUTE_MAXS : 0);
        if (COMMANDS.equals(name)) reader.accept(commandMap(writer),0);
        else if (BUBBLE.equals(name) || TAB.equals(name)) reader.accept(displayTasks(writer,BUBBLE.equals(name)),0);
        else if (DOWNLOAD.equals(name) || KITS.equals(name)) reader.accept(calls(writer,name),0);
        else reader.accept(new ClassRemapper(BINDING.equals(name) ? writer : calls(writer,name),new CmiNms()),0);
        return writer.toByteArray();
    }
    // These two callbacks mutate displays or player list names. Keep the plugin's task owner,
    // delay, period and cancellation, and leave network and database workers alone.
    private static ClassVisitor displayTasks(ClassWriter writer,boolean bubble) {
        return new ClassVisitor(Opcodes.ASM9,writer) {
            private int redirected;
            @Override public MethodVisitor visitMethod(int access,String name,String desc,String sig,String[] exceptions) {
                var out=super.visitMethod(access,name,desc,sig,exceptions);
                if (bubble ? !name.equals("lambda$3") || !desc.equals("(Ljava/lang/Void;)V")
                        : !name.equals("updateTabListAsync") || !desc.equals("(Lorg/bukkit/entity/Player;)V")) return out;
                return new MethodVisitor(Opcodes.ASM9,out) {
                    @Override public void visitMethodInsn(int op,String owner,String method,String descriptor,boolean itf) {
                        if (op==Opcodes.INVOKESTATIC && owner.equals(SCHEDULER) && (bubble ?
                                method.equals("runTimerAsync") && descriptor.equals("(Lorg/bukkit/plugin/java/JavaPlugin;Ljava/lang/Runnable;JJ)Lnet/Zrips/CMILib/Version/Schedulers/CMITask;") :
                                method.equals("runTaskAsynchronously") && descriptor.equals("(Ljava/lang/Runnable;)Ljava/util/concurrent/CompletableFuture;"))) {
                            method=bubble ? "scheduleSyncRepeatingTask" : "runTask";
                            redirected++;
                        }
                        super.visitMethodInsn(op,owner,method,descriptor,itf);
                    }
                };
            }
            @Override public void visitEnd() {
                if (redirected!=1) throw new IllegalStateException("Unexpected CMI display scheduler");
                super.visitEnd();
            }
        };
    }
    private static ClassVisitor calls(ClassWriter writer,String binding) {
        boolean download=DOWNLOAD.equals(binding);
        boolean kits=KITS.equals(binding);
        boolean header=HEADER.equals(binding);
        return new ClassVisitor(Opcodes.ASM9,writer) {
            @Override public MethodVisitor visitMethod(int access,String name,String desc,String sig,String[] exceptions) {
                var out=super.visitMethod(access,name,desc,sig,exceptions);
                if (kits && (!name.equals("giveKit") ||
                        !desc.equals("(Lorg/bukkit/entity/Player;Lcom/Zrips/CMI/Modules/Kits/Kit;Z)V"))) return out;
                if (DISPLAY.equals(binding) && name.equals("<init>")) out=displayConstructor(out);
                if (header && name.equals("sendPacket") && desc.equals("(Lorg/bukkit/entity/Player;Ljava/lang/Object;)V"))
                    out=headerPlayer(out);
                if (DISPLAY.equals(binding) && name.equals("destroy") && desc.equals("(Lorg/bukkit/entity/Player;)V"))
                    out=displayDestroy(out);
                if (download && (!name.equals("lambda$1") || !desc.equals("(Ljava/lang/String;Ljava/lang/String;)V"))) return out;
                return new MethodVisitor(Opcodes.ASM9,out) {
                    @Override public void visitMethodInsn(int op,String owner,String method,String descriptor,boolean itf) {
                        if (header && op==Opcodes.INVOKESTATIC && owner.equals("java/lang/Class") &&
                                method.equals("forName") && descriptor.equals("(Ljava/lang/String;)Ljava/lang/Class;")) {
                            super.visitLdcInsn(Type.getObjectType(HEADER.replace('.','/')));
                            super.visitMethodInsn(op,"dev/soil/runtime/CmiAccess","lookup",
                                    "(Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/Class;",false);
                            return;
                        }
                        if (DISPLAY.equals(binding) && name.equals("addAsPassenger") &&
                                op==Opcodes.INVOKEVIRTUAL && owner.equals("net/Zrips/CMILib/Reflections") &&
                                method.equals("getEntityHandle") && descriptor.equals("(Lorg/bukkit/entity/Entity;)Ljava/lang/Object;")) {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,"dev/soil/runtime/CmiNative","displayVehicle",
                                    "(Ljava/lang/Object;Lorg/bukkit/entity/Entity;)Ljava/lang/Object;",false);
                            return;
                        }
                        if (kits && op==Opcodes.INVOKEINTERFACE && owner.equals("org/bukkit/inventory/PlayerInventory") &&
                                method.equals("setItem") && descriptor.equals("(ILorg/bukkit/inventory/ItemStack;)V")) {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,"dev/soil/runtime/CmiAccess","kitItem",
                                    "(L"+owner+";"+descriptor.substring(1),false);
                            return;
                        }
                        if (download && op==Opcodes.INVOKEVIRTUAL && owner.equals("java/net/URL") &&
                                method.equals("openStream") && descriptor.equals("()Ljava/io/InputStream;")) {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,"dev/soil/runtime/CmiAccess","openDownload",
                                    "(Ljava/net/URL;)Ljava/io/InputStream;",false);
                            return;
                        }
                        if (!download && !kits && op==Opcodes.INVOKEVIRTUAL && owner.equals("java/lang/Class")) {
                            String target=switch (method) {
                                case "getField" -> "field";
                                case "getDeclaredField" -> "declaredField";
                                case "getMethod" -> "method";
                                default -> null;
                            };
                            if (target!=null) {
                                boolean tab=header && method.equals("getMethod");
                                super.visitMethodInsn(Opcodes.INVOKESTATIC,tab ? "dev/soil/runtime/CmiNative" :
                                        "dev/soil/runtime/CmiAccess",tab ? "tabMethod" : target,
                                        "(Ljava/lang/Class;"+descriptor.substring(1),false);
                                return;
                            }
                        }
                        super.visitMethodInsn(op,owner,method,descriptor,itf);
                    }
                };
            }
        };
    }
    // Adapt only the cached CraftPlayer getter. The plugin still formats and sends its own packet.
    private static MethodVisitor headerPlayer(MethodVisitor out) {
        return new MethodVisitor(Opcodes.ASM9,out) {
            private boolean handle,adapted;
            @Override public void visitFieldInsn(int op,String owner,String name,String desc) {
                handle=op==Opcodes.GETFIELD && name.equals("getHandle") && owner.equals(HEADER.replace('.','/'));
                super.visitFieldInsn(op,owner,name,desc);
            }
            @Override public void visitMethodInsn(int op,String owner,String method,String desc,boolean itf) {
                if (handle && op==Opcodes.INVOKEVIRTUAL && owner.equals("java/lang/reflect/Method") &&
                        method.equals("invoke") && desc.equals("(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;")) {
                    super.visitInsn(Opcodes.POP);
                    super.visitTypeInsn(Opcodes.CHECKCAST,"org/bukkit/entity/Player");
                    super.visitMethodInsn(Opcodes.INVOKESTATIC,"dev/soil/runtime/CmiNative","player",
                            "(Ljava/lang/Object;Lorg/bukkit/entity/Player;)Ljava/lang/Object;",false);
                    handle=false;
                    adapted=true;
                    return;
                }
                super.visitMethodInsn(op,owner,method,desc,itf);
            }
            @Override public void visitEnd() {
                if (!adapted) throw new IllegalStateException("Missing CMI tab player binding");
                super.visitEnd();
            }
        };
    }
    // Only the pinned constructor's zero-argument CraftWorld and CraftEntity lookups.
    // Keep creation, positioning, packet recipients and destruction in the plugin.
    private static MethodVisitor displayConstructor(MethodVisitor out) {
        return new MethodVisitor(Opcodes.ASM9,out) {
            private boolean lookup,invoke;
            private int resolved;
            @Override public void visitLdcInsn(Object value) {
                lookup="getHandle".equals(value) || "getBukkitEntity".equals(value);
                super.visitLdcInsn(value);
            }
            @Override public void visitMethodInsn(int op,String owner,String name,String desc,boolean itf) {
                if (lookup && op==Opcodes.INVOKESTATIC && owner.equals("dev/soil/runtime/CmiAccess") && name.equals("method") &&
                        desc.equals("(Ljava/lang/Class;Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;")) {
                    super.visitInsn(Opcodes.POP2); // parameter types, method name
                    super.visitInsn(Opcodes.POP);  // declaring class
                    lookup=false;
                    invoke=true;
                    return;
                }
                if (invoke && op==Opcodes.INVOKEVIRTUAL && owner.equals("java/lang/reflect/Method") && name.equals("invoke") &&
                        desc.equals("(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;")) {
                    super.visitInsn(Opcodes.POP); // empty argument array
                    super.visitMethodInsn(Opcodes.INVOKESTATIC,"dev/soil/runtime/CmiNative","displayHandle",
                            "(Ljava/lang/Object;)Ljava/lang/Object;",false);
                    invoke=false;
                    resolved++;
                    return;
                }
                super.visitMethodInsn(op,owner,name,desc,itf);
            }
            @Override public void visitEnd() {
                if (lookup || invoke || resolved!=6) throw new IllegalStateException("Unexpected CMI display constructor");
                super.visitEnd();
            }
        };
    }
    private static MethodVisitor displayDestroy(MethodVisitor out) {
        return new MethodVisitor(Opcodes.ASM9,out) {
            @Override public void visitCode() {
                super.visitCode();
                var owner=new Label();
                super.visitVarInsn(Opcodes.ALOAD,0);
                super.visitVarInsn(Opcodes.ALOAD,1);
                super.visitMethodInsn(Opcodes.INVOKESTATIC,"dev/soil/runtime/CmiAccess","deferDisplayDestroy",
                        "(Ljava/lang/Object;Lorg/bukkit/entity/Player;)Z",false);
                super.visitJumpInsn(Opcodes.IFEQ,owner);
                super.visitInsn(Opcodes.RETURN);
                super.visitLabel(owner);
                super.visitFrame(Opcodes.F_SAME,0,null,0,null);
            }
        };
    }
    private static ClassVisitor commandMap(ClassWriter writer) {
        // Paper exposes the real command map. There is no CraftServer.commandMap field on Soil.
        return new ClassVisitor(Opcodes.ASM9,writer) {
            @Override public MethodVisitor visitMethod(int access,String name,String desc,String sig,String[] exceptions) {
                var out=super.visitMethod(access,name,desc,sig,exceptions);
                if (!name.equals("getCommandMap") || !desc.equals("()Lorg/bukkit/command/CommandMap;") ||
                        (access&Opcodes.ACC_STATIC)==0) return out;
                out.visitCode();
                out.visitMethodInsn(Opcodes.INVOKESTATIC,"org/bukkit/Bukkit",name,desc,false);
                out.visitInsn(Opcodes.ARETURN);
                out.visitMaxs(1,0);
                out.visitEnd();
                return null;
            }
        };
    }
    @Override public String map(String type) {
        if (type.startsWith(CRAFT)) {
            return switch (type.substring(CRAFT.length())) {
                case "inventory/CraftItemStack" -> "dev/soil/runtime/CmiNative";
                case "entity/CraftPlayer" -> "org/bukkit/entity/Player";
                case "entity/CraftEntity" -> "org/bukkit/entity/Entity";
                case "CraftServer" -> "org/bukkit/Server";
                case "CraftWorld" -> "org/bukkit/World";
                default -> type;
            };
        }
        if (!type.startsWith(NMS)) return type;
        var name=type.substring(NMS.length());
        String mapped=switch (name) {
            case "nbt/NBTTagDouble" -> "nbt/DoubleTag";
            case "nbt/NBTTagFloat" -> "nbt/FloatTag";
            case "nbt/NBTCompressedStreamTools" -> "nbt/NbtIo";
            case "world/entity/decoration/EntityArmorStand" -> "world/entity/decoration/ArmorStand";
            case "world/entity/monster/EntitySlime" -> "world/entity/monster/Slime";
            case "world/entity/item/EntityItem" -> "world/entity/item/ItemEntity";
            case "world/entity/EntityTypes" -> "world/entity/EntityType";
            case "world/entity/EnumItemSlot" -> "world/entity/EquipmentSlot";
            case "world/effect/MobEffect" -> "world/effect/MobEffectInstance";
            case "world/effect/MobEffectList" -> "world/effect/MobEffect";
            case "world/level/IBlockAccess" -> "world/level/BlockGetter";
            case "world/level/block/state/IBlockData" -> "world/level/block/state/BlockState";
            case "world/level/RayTrace" -> "world/level/ClipContext";
            case "world/level/RayTrace$BlockCollisionOption" -> "world/level/ClipContext$Block";
            case "world/level/RayTrace$FluidCollisionOption" -> "world/level/ClipContext$Fluid";
            case "world/phys/Vec3D" -> "world/phys/Vec3";
            case "world/phys/AxisAlignedBB" -> "world/phys/AABB";
            case "world/phys/MovingObjectPosition" -> "world/phys/HitResult";
            case "world/phys/MovingObjectPositionBlock" -> "world/phys/BlockHitResult";
            case "core/Vector3f" -> "core/Rotations";
            case "core/EnumDirection$EnumAxis" -> "core/Direction$Axis";
            case "core/particles/ParticleParam" -> "core/particles/ParticleOptions";
            case "network/NetworkManager" -> "network/Connection";
            case "network/protocol/EnumProtocolDirection" -> "network/protocol/PacketFlow";
            case "network/protocol/game/PacketPlayOutEntityDestroy" -> "network/protocol/game/ClientboundRemoveEntitiesPacket";
            case "network/protocol/game/PacketPlayOutMount" -> "network/protocol/game/ClientboundSetPassengersPacket";
            case "network/protocol/game/PacketPlayOutEntityVelocity" -> "network/protocol/game/ClientboundSetEntityMotionPacket";
            case "network/protocol/game/PacketPlayOutEntityEquipment" -> "network/protocol/game/ClientboundSetEquipmentPacket";
            case "network/protocol/game/PacketPlayOutScoreboardTeam" -> "network/protocol/game/ClientboundSetPlayerTeamPacket";
            case "network/protocol/game/PacketPlayOutWorldParticles" -> "network/protocol/game/ClientboundLevelParticlesPacket";
            default -> CmiAccess.nativeType(name.replace('/','.')).replace('.','/');
        };
        return NMS+mapped;
    }
    @Override public String mapMethodName(String owner,String name,String desc) {
        if (!owner.startsWith(NMS+"nbt/") && !owner.equals(NMS+"world/item/ItemStack")) return name;
        // Exact Forge 47.4.32 SRG overloads from the installed MCP mappings.
        return switch (owner.substring(owner.lastIndexOf('/')+1)+"."+name+desc) {
            case "NBTCompressedStreamTools.a(Ljava/io/InputStream;)Lnet/minecraft/nbt/NBTTagCompound;" -> "m_128939_";
            case "NBTCompressedStreamTools.a(Lnet/minecraft/nbt/NBTTagCompound;Ljava/io/OutputStream;)V" -> "m_128947_";
            case "NBTTagCompound.a(Ljava/lang/String;B)V" -> "m_128344_";
            case "NBTTagCompound.a(Ljava/lang/String;I)V" -> "m_128405_";
            case "NBTTagCompound.a(Ljava/lang/String;J)V" -> "m_128356_";
            case "NBTTagCompound.a(Ljava/lang/String;Ljava/lang/String;)V" -> "m_128359_";
            case "NBTTagCompound.a(Ljava/lang/String;Lnet/minecraft/nbt/NBTBase;)Lnet/minecraft/nbt/NBTBase;" -> "m_128365_";
            case "NBTTagCompound.a(Ljava/lang/String;S)V" -> "m_128376_";
            case "NBTTagCompound.c(Ljava/lang/String;I)Lnet/minecraft/nbt/NBTTagList;" -> "m_128437_";
            case "NBTTagCompound.e(Ljava/lang/String;)Z" -> "m_128441_";
            case "NBTTagCompound.f(Ljava/lang/String;)B" -> "m_128445_";
            case "NBTTagCompound.h(Ljava/lang/String;)I" -> "m_128451_";
            case "NBTTagCompound.i(Ljava/lang/String;)J" -> "m_128454_";
            case "NBTTagCompound.l(Ljava/lang/String;)Ljava/lang/String;" -> "m_128461_";
            case "NBTTagCompound.p(Ljava/lang/String;)Lnet/minecraft/nbt/NBTTagCompound;" -> "m_128469_";
            case "NBTTagCompound.r(Ljava/lang/String;)V" -> "m_128473_";
            case "NBTTagDouble.a(D)Lnet/minecraft/nbt/NBTTagDouble;" -> "m_128500_";
            case "NBTTagFloat.a(F)Lnet/minecraft/nbt/NBTTagFloat;" -> "m_128566_";
            case "NBTTagList.a(I)Lnet/minecraft/nbt/NBTTagCompound;" -> "m_128728_";
            case "NBTTagList.a(ILnet/minecraft/nbt/NBTBase;)Z" -> "m_7615_";
            case "NBTTagString.a(Ljava/lang/String;)Lnet/minecraft/nbt/NBTTagString;" -> "m_129297_";
            case "ItemStack.c(Lnet/minecraft/nbt/NBTTagCompound;)V" -> "m_41751_";
            case "ItemStack.v()Lnet/minecraft/nbt/NBTTagCompound;" -> "m_41783_";
            default -> name;
        };
    }
}
