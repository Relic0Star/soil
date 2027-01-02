package dev.soil.forge;

import dev.soil.contract.Bridge;
import dev.soil.contract.Bridge.StackData;
import dev.soil.contract.Bridge.Storage;
import dev.soil.contract.Bridge.StorageType;
import dev.soil.forge.mixin.ChestHalves;
import dev.soil.forge.mixin.HopperTimer;
import dev.soil.forge.mixin.StorageLoot;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.items.VanillaHopperItemHandler;
import net.minecraftforge.items.wrapper.InvWrapper;
import org.slf4j.LoggerFactory;

/** Observe a supported proposal before either native endpoint is debited.
 * Forge owns every transfer, including cooldowns and partially consumed entities. */
final class NativeHoppers {
    private final ForgeHost host;
    private final Bridge runtime;
    private final Map<RandomizableContainerBlockEntity,ServerLevel> active=new IdentityHashMap<>();

    NativeHoppers(ForgeHost host,Bridge runtime) { this.host=host;this.runtime=runtime; }

    private static int cooldown(RandomizableContainerBlockEntity tile) {
        return tile instanceof HopperBlockEntity ? ((HopperTimer)tile).soil$cooldown() : 0;
    }
    private boolean hopper(ServerLevel level,HopperBlockEntity tile) {
        var state=tile.getBlockState();
        return state.is(Blocks.HOPPER) && tile.getType()==BlockEntityType.HOPPER &&
                host.vanillaBlock(state.getBlock()) && ForgeHost.vanillaTile(tile,state) &&
                NativeStorage.loaded(host,level,tile);
    }
    private RandomizableContainerBlockEntity neighbour(ServerLevel level,BlockPos at) {
        var chunk=level.getChunkSource().getChunkNow(at.getX()>>4,at.getZ()>>4);
        if (chunk==null) return null;
        var found=chunk.getBlockEntities().get(at);
        if (!(found instanceof RandomizableContainerBlockEntity tile) || !at.equals(tile.getBlockPos())) return null;
        if (tile.getClass()==HopperBlockEntity.class) return hopper(level,(HopperBlockEntity)tile) ? tile : null;
        return NativeStorage.storage(host,tile)!=null && NativeStorage.loadedIdentity(host,level,tile) ? tile : null;
    }
    private static boolean stalePair(RandomizableContainerBlockEntity near,Direction face,LazyOptional<?> actual) {
        if (!(near instanceof ChestBlockEntity chest)) return false;
        var state=chest.getBlockState();
        if (state.getValue(ChestBlock.TYPE)==ChestType.SINGLE) return false;
        var pair=(ChestHalves)((PacketHooks.CachedChest)chest).soil$resolvedPair(face,actual);
        if (pair==null) return false;
        var far=pair.soil$first()==chest ? pair.soil$second() : pair.soil$second()==chest ? pair.soil$first() : null;
        return far instanceof ChestBlockEntity old && old.getClass()==chest.getClass() && old.isRemoved() &&
                old.getLevel()==chest.getLevel() &&
                old.getBlockPos().equals(chest.getBlockPos().relative(ChestBlock.getConnectedDirection(state)));
    }
    record Endpoint(RandomizableContainerBlockEntity first,ChestBlockEntity second,Container slots,
                    BlockState state,BlockState otherState,int delay) {
        Endpoint(RandomizableContainerBlockEntity tile) { this(tile,null,tile,tile.getBlockState(),null,cooldown(tile)); }
        Endpoint(ChestBlockEntity right,ChestBlockEntity left) {
            this(right,left,new CompoundContainer(right,left),right.getBlockState(),left.getBlockState(),0);
        }
        boolean current(ForgeHost host,ServerLevel level) {
            return NativeStorage.loaded(host,level,first) && first.getBlockState()==state && cooldown(first)==delay &&
                    (second==null || NativeStorage.loaded(host,level,second) && second.getBlockState()==otherState);
        }
        boolean supported(IItemHandler actual) {
            if (actual==null) return true; // Forge falls back to the native Container.
            Class<?> expected=first instanceof HopperBlockEntity ? VanillaHopperItemHandler.class : InvWrapper.class;
            if (!(actual instanceof InvWrapper wrapper) || actual.getClass()!=expected) return false;
            var inv=wrapper.getInv();
            if (second==null) return inv==first;
            return inv instanceof ChestHalves pair && inv.getClass()==CompoundContainer.class &&
                    pair.soil$first()==first && pair.soil$second()==second;
        }
    }
    private Endpoint endpoint(ServerLevel level,RandomizableContainerBlockEntity tile) {
        if (((StorageLoot)tile).soil$pendingLoot()!=null) return null;
        if (!(tile instanceof ChestBlockEntity chest)) return new Endpoint(tile);
        var state=chest.getBlockState();
        var side=state.getValue(ChestBlock.TYPE);
        if (side==ChestType.SINGLE) return new Endpoint(tile);
        // Resolving even the touched half's capability can query its neighbour.
        // Check both loaded identities and loot tables before asking Forge.
        var pos=tile.getBlockPos().relative(ChestBlock.getConnectedDirection(state));
        if (!(neighbour(level,pos) instanceof ChestBlockEntity mate) || mate.getClass()!=chest.getClass() ||
                ((StorageLoot)mate).soil$pendingLoot()!=null) return null;
        var other=mate.getBlockState();
        if (other.getValue(ChestBlock.FACING)!=state.getValue(ChestBlock.FACING) ||
                other.getValue(ChestBlock.TYPE)!=(side==ChestType.RIGHT ? ChestType.LEFT : ChestType.RIGHT) ||
                !mate.getBlockPos().relative(ChestBlock.getConnectedDirection(other)).equals(chest.getBlockPos()))
            return null;
        return side==ChestType.RIGHT ? new Endpoint(chest,mate) : new Endpoint(mate,chest);
    }
    private record Snapshot(Endpoint end,Storage view) {
        boolean current(ForgeHost host,ServerLevel level) {
            if (!end.current(host,level) || end.slots.getContainerSize()!=view.items().size()) return false;
            for (int i=0;i<view.items().size();i++)
                if (!view.items().get(i).equals(host.stackData(end.slots.getItem(i)))) return false;
            return true;
        }
    }
    private Snapshot snapshot(ServerLevel level,Endpoint end) {
        var type=end.first instanceof HopperBlockEntity ? StorageType.HOPPER :
                end.first instanceof BarrelBlockEntity ? StorageType.BARREL : StorageType.CHEST;
        int size=end.slots.getContainerSize();
        var items=new ArrayList<StackData>(size);
        for (int i=0;i<size;i++) items.add(host.stackData(end.slots.getItem(i)));
        return new Snapshot(end,new Storage(NativeStorage.location(level,end.first,end.second),type,items));
    }

    // A full or incompatible first slot need not be the slot Forge selects.
    // Never call a mod handler speculatively or guess beyond an ambiguous candidate.
    private StackData offer(Container source,Container destination,IItemHandler other,boolean push) {
        for (int i=0;i<source.getContainerSize();i++) {
            var stack=source.getItem(i);
            if (stack.isEmpty()) continue;
            // Skip a provably incompatible opaque slot; it cannot pre-empt a
            // later ordinary candidate. Do not copy or simulate the opaque item.
            if (!possible(destination,stack)) continue;
            var data=host.stackData(stack);
            if (data.nativeOnly() || data.amount()>stack.getMaxStackSize()) return null;
            var one=push || other==null ? stack.copyWithCount(1) : other.extractItem(i,1,true);
            if (one.isEmpty()) continue;
            for (int j=0;j<destination.getContainerSize();j++) {
                var dest=destination.getItem(j);
                if (!dest.isEmpty() && dest.getItem()!=one.getItem()) continue;
                if (push && other!=null ? !other.insertItem(j,one,true).isEmpty() :
                        !accepts(destination,j,dest,one,other!=null)) continue;
                var proposed=new StackData(data.key(),1,data.tag());
                if (!proposed.equals(host.stackData(one)) || !MenuCounts.fits(host,data,1) ||
                        !MenuCounts.fits(host,data,data.amount()-1)) return null;
                if (!dest.isEmpty() && !MenuCounts.fits(host,host.stackData(dest),dest.getCount()+1)) return null;
                return proposed;
            }
        }
        return null;
    }
    private static boolean possible(Container destination,ItemStack stack) {
        for (int i=0;i<destination.getContainerSize();i++) {
            var dest=destination.getItem(i);
            if (dest.isEmpty() || dest.getItem()==stack.getItem() &&
                    dest.getCount()<Math.min(dest.getMaxStackSize(),destination.getMaxStackSize())) return true;
        }
        return false;
    }
    private static boolean accepts(Container destination,int slot,ItemStack dest,ItemStack one,
                                   boolean capability) {
        return destination.canPlaceItem(slot,one) && (dest.isEmpty() ||
                dest.getCount()<Math.min(destination.getMaxStackSize(),dest.getMaxStackSize()) &&
                        (capability ? ItemHandlerHelper.canItemStacksStack(dest,one) : ItemStack.isSameItemSameTags(dest,one)));
    }

    // A listener may replace a tile or split a double chest before a nested transfer.
    private boolean occupied(ServerLevel level,BlockPos at) {
        if (active.isEmpty()) return false;
        for (var entry:active.entrySet())
            if (entry.getValue()==level && at.equals(entry.getKey().getBlockPos())) return true;
        return false;
    }
    private boolean busy(ServerLevel level,HopperBlockEntity self) {
        return active.containsKey(self) || occupied(level,self.getBlockPos());
    }
    boolean denyMove(ServerLevel level,HopperBlockEntity self,boolean push) {
        boolean listening=runtime.interestedInHopperMove();
        if (!listening && active.isEmpty()) return false;
        if (busy(level,self)) return true;
        if (!hopper(level,self)) return false;
        var face=push ? self.getBlockState().getValue(HopperBlock.FACING) : Direction.UP;
        var at=self.getBlockPos().relative(face);
        if (!active.isEmpty()) {
            if (occupied(level,at)) return true;
            var state=SoilPlugins.loadedBlock(level,at);
            if (state!=null && (state.is(Blocks.CHEST) || state.is(Blocks.TRAPPED_CHEST)) &&
                    state.getValue(ChestBlock.TYPE)!=ChestType.SINGLE &&
                    occupied(level,at.relative(ChestBlock.getConnectedDirection(state)))) return true;
            if (!listening) return false;
        }
        // A mod can call suckInItems directly without the usual tick eligibility checks.
        if (!self.getBlockState().getValue(HopperBlock.ENABLED) || cooldown(self)>0) return false;
        var neighbour=neighbour(level,at);
        if (neighbour==null) return false;
        if (active.containsKey(neighbour)) return true;
        var adjacent=endpoint(level,neighbour);
        var far=adjacent==null || adjacent.second==null ? null :
                adjacent.first==neighbour ? adjacent.second : adjacent.first;
        if (far!=null && active.containsKey(far)) return true;
        active.put(self,level);
        active.put(neighbour,level);
        if (far!=null) active.put(far,level);
        try {
            var side=face.getOpposite();
            if (adjacent==null) return stalePair(neighbour,side,null);
            var hopper=new Endpoint(self);
            var capability=neighbour.getCapability(ForgeCapabilities.ITEM_HANDLER,side);
            var other=capability.resolve().orElse(null);
            if (!adjacent.supported(other)) return stalePair(neighbour,side,capability);
            if (!adjacent.current(host,level) || !hopper.current(host,level)) return true;
            var source=push ? hopper : adjacent;
            var destination=push ? adjacent : hopper;
            var offered=offer(source.slots,destination.slots,other,push);
            if (!source.current(host,level) || !destination.current(host,level)) return true;
            if (offered==null) return false;
            var from=snapshot(level,source);
            var to=snapshot(level,destination);
            var input=new Bridge.HopperMove(from.view(),to.view(),offered,push);
            boolean allow=host.withStorage(from.view(),source,()->host.withStorage(to.view(),destination,
                    ()->runtime.hopperMove(input)));
            return !allow || !from.current(host,level) || !to.current(host,level) ||
                    neighbour.getCapability(ForgeCapabilities.ITEM_HANDLER,side)!=capability ||
                    capability.orElse(null)!=other || !adjacent.supported(other) ||
                    !offered.equals(offer(source.slots,destination.slots,other,push)) ||
                    !source.current(host,level) || !destination.current(host,level);
        } catch (RuntimeException | LinkageError failure) {
            LoggerFactory.getLogger("SoilPlugins").warn("Native hopper move failed",failure);
            return true;
        } finally {
            active.remove(self);
            active.remove(neighbour);
            if (far!=null) active.remove(far);
        }
    }

    private static boolean inReach(HopperBlockEntity hopper,ItemEntity item) {
        var p=hopper.getBlockPos();
        var box=item.getBoundingBox().move(-p.getX(),-p.getY(),-p.getZ());
        return Shapes.joinIsNotEmpty(Shapes.create(box),hopper.getSuckShape(),BooleanOp.AND);
    }
    private static boolean room(HopperBlockEntity hopper,ItemStack stack) {
        for (int i=0;i<hopper.getContainerSize();i++) {
            var dest=hopper.getItem(i);
            if (dest.isEmpty() || dest.getCount()<Math.min(dest.getMaxStackSize(),hopper.getMaxStackSize()) &&
                    ItemStack.isSameItemSameTags(stack,dest)) return true;
        }
        return false;
    }
    boolean denyPickup(ServerLevel level,HopperBlockEntity self,ItemEntity entity) {
        // A previous candidate can remove or power the hopper and unregister
        // the last listener while vanilla is iterating an already-built list.
        if (busy(level,self) || !NativeStorage.loadedIdentity(host,level,self) ||
                !self.getBlockState().is(Blocks.HOPPER) || !self.getBlockState().getValue(HopperBlock.ENABLED) ||
                cooldown(self)>0 || entity.level()!=level || !entity.isAlive() || !inReach(self,entity)) return true;
        if (!runtime.interestedInHopperPickup() || entity.getClass()!=ItemEntity.class || !hopper(level,self) ||
                !(entity instanceof PacketHooks.PickupSource source)) return false;
        var stack=entity.getItem();
        if (stack.isEmpty() || !room(self,stack)) return false;
        active.put(self,level);
        try {
            var data=host.stackData(stack);
            if (data.nativeOnly() || data.amount()>stack.getMaxStackSize()) return false;
            var item=ForgeHost.snapshot(entity);
            var position=entity.position();
            var before=snapshot(level,new Endpoint(self));
            var input=new Bridge.HopperPickup(before.view(),item,data,source.soil$pickupDelay(),
                    source.soil$pickupTarget(),source.soil$pickupThrower());
            boolean allow=host.withStorage(before.view(),before.end(),()->runtime.hopperPickup(input));
            return !allow || !before.current(host,level) || entity.level()!=level || !entity.isAlive() ||
                    level.getEntity(item.id())!=entity || !entity.getUUID().equals(item.id()) ||
                    !position.equals(entity.position()) || !inReach(self,entity) ||
                    entity.getItem()!=stack || !data.equals(host.stackData(stack)) ||
                    source.soil$pickupDelay()!=input.delay() || !Objects.equals(input.owner(),source.soil$pickupTarget()) ||
                    !Objects.equals(input.thrower(),source.soil$pickupThrower()) || !room(self,stack);
        } catch (RuntimeException | LinkageError failure) {
            LoggerFactory.getLogger("SoilPlugins").warn("Native hopper pickup failed",failure);
            return true;
        } finally { active.remove(self); }
    }
}
