package dev.soil.runtime;

import dev.soil.contract.Bridge.Level;
import dev.soil.contract.Bridge.Position;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.*;
import org.bukkit.*;
import org.bukkit.block.*;

final class WorldView {
    private static final BlockFace[] FACES=BlockFace.values();
    private final GameApi api;
    private final Level original;
    private final NamespacedKey key;
    final World handle;
    private final WorldBorder border;
    WorldView(GameApi api,Level level) {
        this.api=api;
        this.original=level;
        key=Objects.requireNonNull(NamespacedKey.fromString(level.key()));
        handle=PluginAccess.proxy(World.class,"SoilWorld{"+level.key()+"}",this::call);
        border=PluginAccess.proxy(WorldBorder.class,"SoilBorder{"+level.key()+"}",this::border);
    }
    private Object border(Object target,Method m,Object[] a) throws Throwable {
        String name=m.getName();
        if (name.equals("getWorld")) return handle;
        api.owner();
        if (name.equals("isInside") || name.equals("isInBounds")) {
            var p=(Location)a[0];
            return p.getWorld()==handle && api.host.insideBorder(api.position(p));
        }
        var b=api.host.border(original.key());
        return switch (name) {
            case "getCenter" -> new Location(handle,b.x(),0,b.z());
            case "getSize" -> b.size();
            case "getDamageBuffer" -> b.damageBuffer();
            case "getDamageAmount" -> b.damageAmount();
            case "getWarningTime" -> b.warningTime();
            case "getWarningDistance" -> b.warningDistance();
            case "getMaxSize" -> b.maxSize();
            case "getMaxCenterCoordinate" -> b.maxCenter();
            default -> PluginAccess.fallback(target,m,a);
        };
    }
    private Level live() {
        api.owner();
        for (var level:api.host.levels()) if (level.id().equals(original.id())) return level;
        throw new IllegalStateException("World unloaded "+original.key());
    }
    private Position at(int x,int y,int z) { return new Position(original.key(),x,y,z,0,0); }
    private Object call(Object target,Method m,Object[] a) throws Throwable {
        String name=m.getName();
        switch(name) {
            case "getMetadata": case "hasMetadata": case "removeMetadata": case "setMetadata":
                return api.metadata.access(original.id(),name,a);
            case "getName": return original.name();
            case "getUID": return original.id();
            case "getKey": case "key": return key;
            case "getEnvironment": return switch (original.key()) {
                case "minecraft:overworld" -> World.Environment.NORMAL;
                case "minecraft:the_nether" -> World.Environment.NETHER;
                case "minecraft:the_end" -> World.Environment.THE_END;
                default -> World.Environment.CUSTOM;
            };
            case "getMinHeight": return original.minHeight();
            case "getMaxHeight": return original.maxHeight();
            case "getSeed": return original.seed();
            case "getGameTime": return live().time();
            case "getTime": return Math.floorMod(live().dayTime(),24000L);
            case "getFullTime": return live().dayTime();
            case "setTime": case "setFullTime": {
                var state=live();
                long t=(long)a[0];
                if (name.equals("setTime")) t=state.dayTime()+Math.floorMod(t-state.dayTime(),24000L);
                api.host.time(original.key(),t);
                return null;
            }
            case "getDifficulty": return Difficulty.valueOf(live().difficulty().toUpperCase(Locale.ROOT));
            case "getWorldBorder": return border;
            case "getSpawnLocation": return api.location(live().spawn());
            case "getViewDistance": return api.info.view();
            case "getSimulationDistance": return api.info.simulation();
            case "getPlayers": case "audiences":
                api.owner();
                return api.players().stream().filter(p->p.getWorld()==handle).toList();
            case "getEntitiesByClass": {
                api.owner();
                if (a[0]==org.bukkit.entity.EnderPearl.class)
                    return api.host.projectiles(original.key()).stream().map(api::entity).toList();
                if (a[0]==org.bukkit.entity.Player.class) return handle.getPlayers();
                return PluginAccess.fallback(target,m,a);
            }
            case "getBlockAt": {
                api.owner();
                if (a[0] instanceof Location pos) {
                    if (pos.getWorld()!=handle) throw new IllegalArgumentException("Different world");
                    pos.checkFinite();
                    return block(pos.getBlockX(),pos.getBlockY(),pos.getBlockZ());
                }
                return block((int)a[0],(int)a[1],(int)a[2]);
            }
            case "getChunkAtAsync": {
                if (m.isDefault()) return PluginAccess.fallback(target,m,a);
                int x=(int)a[0],z=(int)a[1];
                return api.requestChunk(original.key(),x,z,(boolean)a[2],()->chunk(x,z));
            }
            case "getChunkAt": case "isChunkLoaded": {
                api.owner();
                int cx,cz;
                if (a[0] instanceof Chunk chunk) {
                    if (chunk.getWorld()!=handle) return false;
                    cx=chunk.getX();cz=chunk.getZ();
                } else if (a[0] instanceof Location pos) {
                    if (pos.getWorld()!=handle) throw new IllegalArgumentException("Different world");
                    cx=pos.getBlockX()>>4;cz=pos.getBlockZ()>>4;
                } else if (a[0] instanceof Block block) {
                    if (block.getWorld()!=handle) throw new IllegalArgumentException("Different world");
                    cx=block.getX()>>4;cz=block.getZ()>>4;
                } else if (a[0] instanceof Long packed) {
                    cx=packed.intValue();cz=(int)(packed>>>32);
                } else {
                    cx=(int)a[0];cz=(int)a[1];
                }
                if (name.equals("isChunkLoaded")) return loaded(cx,cz);
                return chunk(cx,cz);
            }
        }
        return PluginAccess.fallback(target,m,a);
    }
    private boolean loaded(int cx,int cz) {
        return cx>=-1875000 && cx<1875000 && cz>=-1875000 && cz<1875000 &&
                api.host.loaded(at(cx<<4,original.minHeight(),cz<<4));
    }
    private Chunk chunk(int x,int z) {
        if (!loaded(x,z)) throw new IllegalStateException("Plugin requested unloaded chunk "+x+","+z+" in "+key);
        return PluginAccess.proxy(Chunk.class,"SoilChunk{"+key+" "+x+","+z+"}",(target,m,a)->{
            api.owner();
            return switch(m.getName()) {
                case "getX" -> x;
                case "getZ" -> z;
                case "getWorld" -> handle;
                case "isLoaded" -> loaded(x,z);
                case "isGenerated" -> true;
                case "getBlock" -> {
                    int bx=(int)a[0],by=(int)a[1],bz=(int)a[2];
                    if (bx<0 || bx>=16 || bz<0 || bz>=16 || by<original.minHeight() || by>=original.maxHeight())
                        throw new IllegalArgumentException("Position outside chunk");
                    yield block((x<<4)+bx,by,(z<<4)+bz);
                }
                default -> PluginAccess.fallback(target,m,a);
            };
        });
    }
    private Block block(int x,int y,int z) {
        return (Block)Proxy.newProxyInstance(WorldView.class.getClassLoader(),new Class<?>[]{Block.class},
                new BlockView(this,at(x,y,z)));
    }
    // The record is the immutable key. Comparing handles must never query a live block or load its chunk.
    private record BlockView(WorldView world,Position position) implements InvocationHandler {
        private static final Object[] EMPTY={};
        @Override public Object invoke(Object target,Method m,Object[] a) throws Throwable {
            int x=(int)position.x(),y=(int)position.y(),z=(int)position.z();
            if (m.getDeclaringClass()==Object.class) {
                return switch(m.getName()) {
                    case "equals" -> a[0] instanceof Block other && Proxy.isProxyClass(other.getClass()) &&
                            equals(Proxy.getInvocationHandler(other));
                    case "hashCode" -> hashCode();
                    default -> "SoilBlock{"+world.key+" "+x+","+y+","+z+"}";
                };
            }
            if (a==null) a=EMPTY;
            var api=world.api;
            Block b=(Block)target;
            api.owner();
            switch(m.getName()) {
                case "getMetadata": case "hasMetadata": case "removeMetadata": case "setMetadata":
                    return api.metadata.access(position,m.getName(),a);
                case "getX": return x;
                case "getY": return y;
                case "getZ": return z;
                case "getWorld": return world.handle;
                case "getLocation": return world.location(x,y,z,a);
                case "getChunk": return world.chunk(x>>4,z>>4);
                case "getType": return api.material(api.host.block(position));
                case "getBlockData": return api.blocks.live(api.host.blockState(position));
                case "setBlockData": {
                    var state=(org.bukkit.block.data.BlockData)a[0];
                    if (!api.host.setState(position,state.getAsString(),a.length==1 || (boolean)a[1]))
                        throw new IllegalStateException("Cannot update block at "+position);
                    return null;
                }
                case "isEmpty": return api.host.air(position);
                case "isLiquid": return api.host.liquid(position);
                case "getState": return world.state(b,api.host.blockState(position));
                case "getFace": {
                    Block other=Objects.requireNonNull((Block)a[0]);
                    if (other.getWorld()!=world.handle) return null;
                    long dx=(long)other.getX()-x,dy=(long)other.getY()-y,dz=(long)other.getZ()-z;
                    for (var face:FACES) if (face.getModX()==dx && face.getModY()==dy && face.getModZ()==dz)
                        return face;
                    return null;
                }
                case "getRelative": {
                    if (a[0] instanceof BlockFace face) {
                        int n=a.length>1 ? (int)a[1] : 1;
                        return world.block(x+n*face.getModX(),y+n*face.getModY(),z+n*face.getModZ());
                    }
                    return world.block(x+(int)a[0],y+(int)a[1],z+(int)a[2]);
                }
                case "setType": {
                    Material type=(Material)a[0];
                    if (!type.isBlock()) throw new IllegalArgumentException("Not a block "+type);
                    if (!api.host.setBlock(position,type.getKey().toString(),a.length==1 || (boolean)a[1]))
                        throw new IllegalStateException("Could not place "+type+" at "+b);
                    return null;
                }
                default: return PluginAccess.fallback(target,m,a);
            }
        }
    }
    private Location location(int x,int y,int z,Object[] args) {
        if (args.length==0) return new Location(handle,x,y,z);
        if (args[0]==null) return null;
        Location pos=(Location)args[0];
        pos.setWorld(handle);
        pos.setX(x);pos.setY(y);pos.setZ(z);pos.setYaw(0);pos.setPitch(0);
        return pos;
    }
    BlockState state(Block block,dev.soil.contract.Bridge.State snapshot) {
        // A modded block can expose its namespaced state even when Bukkit has no Material for it.
        return PluginAccess.proxy(BlockState.class,"SoilBlockState{"+snapshot.serialized()+"}",(target,m,a)->{
            api.owner();
            return switch(m.getName()) {
                case "getMetadata","hasMetadata","removeMetadata","setMetadata" ->
                        api.metadata.access(at(block.getX(),block.getY(),block.getZ()),m.getName(),a);
                case "getBlock" -> block;
                case "getWorld" -> handle;
                case "isPlaced" -> true;
                case "getX" -> block.getX();
                case "getY" -> block.getY();
                case "getZ" -> block.getZ();
                case "getLocation" -> location(block.getX(),block.getY(),block.getZ(),a);
                case "getType" -> api.blocks.live(snapshot).getMaterial();
                case "getBlockData" -> api.blocks.live(snapshot);
                case "getChunk" -> block.getChunk();
                default -> PluginAccess.fallback(target,m,a);
            };
        });
    }
}
