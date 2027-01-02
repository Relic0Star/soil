package dev.soil.worldedit;

import com.sk89q.jnbt.CompoundTag;
import com.sk89q.jnbt.NBTInputStream;
import com.sk89q.jnbt.NBTOutputStream;
import com.sk89q.worldedit.blocks.BaseItemStack;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.bukkit.adapter.BukkitImplAdapter;
import com.sk89q.worldedit.entity.BaseEntity;
import com.sk89q.worldedit.internal.wna.WorldNativeAccess;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.registry.state.*;
import com.sk89q.worldedit.util.Direction;
import com.sk89q.worldedit.util.SideEffect;
import com.sk89q.worldedit.util.SideEffectSet;
import com.sk89q.worldedit.util.formatting.text.Component;
import com.sk89q.worldedit.util.formatting.text.TextComponent;
import com.sk89q.worldedit.world.DataFixer;
import com.sk89q.worldedit.world.block.*;
import com.sk89q.worldedit.world.item.ItemType;
import dev.soil.runtime.WorldEditAccess;
import java.io.*;
import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Optional WorldEdit 7.2.20 adapter for loaded vanilla blocks on Forge 1.20.1.
 * The plugin loader checks both the explicit opt-in and the plugin digest.
 */
public final class SoilAdapter implements BukkitImplAdapter {
    private final WorldEditAccess access=new WorldEditAccess();

    private static UnsupportedOperationException unsupported(String what) {
        return new UnsupportedOperationException("Soil/WorldEdit does not support "+what);
    }
    private static CompoundTag read(byte[] bytes) {
        if (bytes==null) return null;
        try (var in=new NBTInputStream(new ByteArrayInputStream(bytes))) {
            return (CompoundTag)in.readNamedTag().getTag();
        } catch(IOException e) { throw new UncheckedIOException(e); }
    }
    private static byte[] write(CompoundTag tag) {
        if (tag==null) return null;
        var bytes=new ByteArrayOutputStream();
        try (var out=new NBTOutputStream(bytes)) { out.writeNamedTag("",tag); }
        catch(IOException e) { throw new UncheckedIOException(e); }
        return bytes.toByteArray();
    }
    @Override public DataFixer getDataFixer() {
        return new DataFixer() {
            @SuppressWarnings("unchecked")
            public <T> T fixUp(FixType<T> type,T object,int version) {
                if (version==Bukkit.getUnsafe().getDataVersion()) return object;
                if (type==FixTypes.BLOCK_STATE) return (T)access.fixKey("BLOCK_STATE",(String)object,version);
                if (type==FixTypes.ITEM_TYPE) return (T)access.fixKey("ITEM_TYPE",(String)object,version);
                if (type==FixTypes.BIOME) return (T)access.fixKey("BIOME",(String)object,version);
                String key=type==FixTypes.BLOCK_ENTITY ? "BLOCK_ENTITY" : type==FixTypes.ENTITY ? "ENTITY" :
                        type==FixTypes.CHUNK ? "CHUNK" : null;
                if (key==null) throw unsupported("unknown data conversion");
                return (T)read(access.fixNbt(key,write((CompoundTag)object),version));
            }
        };
    }
    @Override public BlockState getBlock(Location at) { return BukkitAdapter.adapt(at.getBlock().getBlockData()); }
    @Override public BaseBlock getFullBlock(Location at) {
        var block=getBlock(at);
        var tile=read(access.tile(at));
        return tile==null ? block.toBaseBlock() : block.toBaseBlock(tile);
    }
    @Override public Map<String,? extends Property<?>> getProperties(BlockType block) {
        var result=new LinkedHashMap<String,Property<?>>();
        access.properties(block.getId()).forEach((key,entry)->{
            var values=entry.subList(1,entry.size());
            result.put(key,switch(entry.get(0)) {
                case "integer" -> new IntegerProperty(key,values.stream().map(Integer::valueOf).toList());
                case "boolean" -> new BooleanProperty(key,values.stream().map(Boolean::valueOf).toList());
                case "direction" -> new DirectionalProperty(key,values.stream()
                        .map(v->Direction.valueOf(v.toUpperCase(Locale.ROOT))).toList());
                case "enum" -> new EnumProperty(key,values);
                default -> throw unsupported("block property "+key);
            });
        });
        return Collections.unmodifiableMap(result);
    }
    @Override public OptionalInt getInternalBlockStateId(BlockData data) {
        return OptionalInt.of(access.id(data.getAsString()));
    }
    @Override public OptionalInt getInternalBlockStateId(BlockState state) {
        return OptionalInt.of(access.id(state.getAsString()));
    }
    @Override public Component getRichBlockName(BlockType block) { return TextComponent.of(block.getId()); }
    @Override public Component getRichItemName(ItemType item) { return TextComponent.of(item.getId()); }
    @Override public Component getRichItemName(BaseItemStack item) { return getRichItemName(item.getType()); }
    @Override public ItemStack adapt(BaseItemStack stack) {
        return access.item(new ItemStack(BukkitAdapter.adapt(stack.getType()),stack.getAmount()),write(stack.getNbtData()));
    }
    @Override public BaseItemStack adapt(ItemStack stack) {
        return new BaseItemStack(BukkitAdapter.asItemType(stack.getType()),read(access.item(stack)),stack.getAmount());
    }
    @Override public BaseEntity getEntity(Entity entity) { throw unsupported("entity copying"); }
    @Override public Entity createEntity(Location at,BaseEntity entity) { throw unsupported("entity creation"); }
    @Override public void sendFakeNBT(Player player,BlockVector3 pos,CompoundTag tag) { throw unsupported("client-only NBT"); }
    @Override public void sendFakeOP(Player player) { throw unsupported("client-only permissions"); }
    private static Location at(World world,BlockVector3 v) {
        return new Location(world,v.getBlockX(),v.getBlockY(),v.getBlockZ());
    }
    @Override public boolean canPlaceAt(World world,BlockVector3 pos,BlockState state) {
        return access.canPlace(at(world,pos),state.getAsString());
    }
    @Override public Set<SideEffect> getSupportedSideEffects() {
        return Set.of(SideEffect.LIGHTING,SideEffect.UPDATE,SideEffect.NEIGHBORS);
    }
    @Override public WorldNativeAccess<?,?,?> createWorldNativeAccess(World world) { return new Native(world); }

    // Use a single authoritative write for block state and NBT, including inventory
    // cleanup and rollback. Never expose a mutable native chunk to the plugin.
    private final class Native implements WorldNativeAccess<World,BlockState,Location> {
        private final World world;
        private Native(World world) { this.world=world; }
        @Override public <B extends BlockStateHolder<B>> boolean setBlock(BlockVector3 pos,B block,SideEffectSet effects) {
            return access.write(at(world,pos),block.toImmutableState().getAsString(),
                    write(block.toBaseBlock().getNbtData()),effects.shouldApply(SideEffect.NEIGHBORS));
        }
        @Override public void applySideEffects(BlockVector3 pos,BlockState old,SideEffectSet effects) {
            access.notify(at(world,pos),effects.shouldApply(SideEffect.NEIGHBORS));
        }
        public World getChunk(int x,int z) {
            if (!world.isChunkLoaded(x,z)) throw unsupported("access to unloaded chunks");
            return world;
        }
        public BlockState toNative(BlockState block) { return block; }
        public Location getPosition(int x,int y,int z) { return new Location(world,x,y,z); }
        public BlockState getBlockState(World w,Location p) { return getBlock(p); }
        public BlockState setBlockState(World w,Location p,BlockState state) {
            var previous=getBlock(p);
            access.write(p,state.getAsString(),null,false);
            return previous;
        }
        public BlockState getValidBlockForPosition(BlockState block,Location p) {
            if (!access.canPlace(p,block.getAsString())) throw unsupported("invalid placement at "+p);
            return block;
        }
        public boolean updateTileEntity(Location p,CompoundTag tag) {
            return access.write(p,getBlock(p).getAsString(),write(tag),false);
        }
        public void notifyBlockUpdate(World w,Location p,BlockState before,BlockState after) { access.notify(p,false); }
        public void markBlockChanged(World w,Location p) { access.notify(p,false); }
        public void notifyNeighbors(Location p,BlockState before,BlockState after) { access.notify(p,true); }
        public void updateNeighbors(Location p,BlockState before,BlockState after,int limit) { access.notify(p,true); }
        // These low-level phases are performed together by ServerLevel.setBlock. They
        // cannot run independently without double-firing hooks or guessing chunk state.
        public boolean isChunkTicking(World w) { throw unsupported("direct ticking chunk access"); }
        public void onBlockStateChange(Location p,BlockState before,BlockState after) { throw unsupported("split state updates"); }
        public void updateLightingForBlock(Location p) { throw unsupported("split lighting updates"); }
    }
}
