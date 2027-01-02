package check.mod;

import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.GlowItemFrame;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.CommandEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Bind one upstream cancellation to the exact actor, entity and stack in each probe command. */
public final class EntityUseWitness {
    private static final Logger LOG=LoggerFactory.getLogger("SoilCheck");
    private static final String PREFIX="soilhello entityprobe ";
    private static final Vec3 ORIGIN=new Vec3(8.5,82,10.5);
    private static final BlockPos FRAME=new BlockPos(8,83,11);
    private static final Vec3 STAND=new Vec3(8.5,82,11.5);
    private static final Vec3 HIT=new Vec3(0,1.75,0);
    private final Predicate<ServerPlayer> isolated;
    private ServerPlayer owner;
    private ServerGamePacketListenerImpl connection;
    private int next;
    private Entity target;
    private ItemStack held;
    private int callbacks;
    private boolean rotationArmed;

    private record Step(String name,int marker,Class<? extends Entity> type,InteractionHand hand,Item item) {
        UUID id() { return UUID.fromString("00000000-0000-4000-8000-000000000"+marker); }
        boolean matches(ItemStack stack) {
            var tag=new CompoundTag();
            tag.putShort("soil_entity",(short)marker);
            if (item==Items.IRON_HELMET) tag.putInt("Damage",0);
            return stack.is(item) && stack.getCount()==(type==ItemFrame.class ? 3 : 1) && tag.equals(stack.getTag());
        }
    }
    private static final Step[] STEPS={
            new Step("frame",101,ItemFrame.class,InteractionHand.MAIN_HAND,Items.DIAMOND),
            new Step("glow",102,GlowItemFrame.class,InteractionHand.OFF_HAND,Items.EMERALD),
            new Step("stand",103,ArmorStand.class,InteractionHand.MAIN_HAND,Items.IRON_HELMET)
    };
    EntityUseWitness(Predicate<ServerPlayer> isolated) { this.isolated=isolated; }

    private boolean atFixture(ServerPlayer player) {
        return Boolean.getBoolean("soilcheck.clicks") && isolated.test(player) &&
                player.serverLevel().dimension()==Level.OVERWORLD && player.position().equals(ORIGIN) &&
                player.getInventory().selected==0 && !player.isUsingItem();
    }
    private boolean matches(Step step,ServerPlayer player,Entity entity,ItemStack stack) {
        if (entity==null || entity.getClass()!=step.type() || !entity.isAlive() ||
                entity.level()!=player.serverLevel() || player.serverLevel().getEntity(step.id())!=entity ||
                !entity.getTags().equals(Set.of("soil_entity_"+step.name())) || !step.matches(stack)) return false;
        var inventory=player.getInventory();
        int slot=step.hand()==InteractionHand.MAIN_HAND ? 0 : Inventory.SLOT_OFFHAND;
        for (int i=0;i<inventory.getContainerSize();i++)
            if (i==slot ? inventory.getItem(i)!=stack : !inventory.getItem(i).isEmpty()) return false;
        if (entity instanceof ItemFrame frame)
            return frame.getPos().equals(FRAME) && frame.getDirection()==Direction.NORTH &&
                    frame.getItem().isEmpty() && frame.getRotation()==0;
        var stand=(ArmorStand)entity;
        if (!stand.position().equals(STAND) || stand.isSmall() || stand.isMarker()) return false;
        for (var equipment:EquipmentSlot.values()) if (!stand.getItemBySlot(equipment).isEmpty()) return false;
        return true;
    }

    // Merely observe the existing command. Bukkit must also arm its no-callback check.
    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public void command(CommandEvent event) {
        var parsed=event.getParseResults();
        String line=parsed.getReader().getString();
        if (!line.startsWith(PREFIX)) return;
        var source=parsed.getContext().getSource();
        if (!(source.getEntity() instanceof ServerPlayer player) || source.source!=player) return;
        if (owner==null) {
            if (line.equals(PREFIX+"setup") && atFixture(player) && source.getLevel()==player.serverLevel() &&
                    player.getInventory().isEmpty()) {
                owner=player;
                connection=player.connection;
            }
            return;
        }
        if (owner!=player || player.connection!=connection) return;
        if (line.equals(PREFIX+"cleanup") || line.equals(PREFIX+"verify")) {
            reset();
            return;
        }
        if (line.equals(PREFIX+"glowturn guard") && next==2 && target==null && atFixture(player) &&
                source.getLevel()==player.serverLevel() && player.getInventory().isEmpty()) rotationArmed=true;
        if (line.equals(PREFIX+"check")) rotationArmed=false;
        // The check follows the interaction on the same connection. Keep the
        // exact target and stack armed until then so a second hook is visible.
        if (target!=null) {
            if (!line.equals(PREFIX+"check")) return;
            if (callbacks==1) next++;
            else LOG.info("SOIL_ENTITY_USE_FORGE {} FAILED expected one callback, got {}",STEPS[next].name(),callbacks);
            disarm();
            return;
        }
        if (next>=STEPS.length || !line.equals(PREFIX+STEPS[next].name()+" forge") ||
                !atFixture(player) || source.getLevel()!=player.serverLevel()) return;
        var step=STEPS[next];
        var entity=player.serverLevel().getEntity(step.id());
        var stack=player.getItemInHand(step.hand());
        if (!matches(step,player,entity,stack)) return;
        target=entity;
        held=stack;
    }
    // During an off-hand rotation, try the same occupied frame with the empty main hand.
    boolean nestedRotation(ServerPlayer player) {
        var glow=STEPS[1];
        if (!rotationArmed || owner!=player || connection!=player.connection || !atFixture(player) ||
                !player.getInventory().isEmpty() || !(player.serverLevel().getEntity(glow.id()) instanceof GlowItemFrame frame) ||
                frame.getClass()!=glow.type() || !frame.isAlive() || !frame.getPos().equals(FRAME) ||
                frame.getDirection()!=Direction.NORTH || !frame.getTags().equals(Set.of("soil_entity_glow")) ||
                !glow.matches(frame.getItem()) || frame.getRotation()!=0)
            throw new AssertionError("Unexpected frame reentry fixture");
        rotationArmed=false;
        var result=frame.interact(player,InteractionHand.MAIN_HAND);
        boolean blocked=result==InteractionResult.FAIL;
        if ((!blocked && result!=InteractionResult.CONSUME) || frame.getRotation()!=(blocked ? 0 : 1) ||
                player.serverLevel().getEntity(glow.id())!=frame || !glow.matches(frame.getItem()) ||
                !player.getInventory().isEmpty()) throw new AssertionError("Unexpected nested frame result");
        LOG.info("SOIL_FRAME_NESTED_{}",blocked ? "BLOCKED" : "ROTATED");
        return blocked;
    }
    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public void interact(PlayerInteractEvent.EntityInteract event) {
        if (event.getTarget() instanceof ItemFrame) cancel(event,event.getTarget());
    }
    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public void precise(PlayerInteractEvent.EntityInteractSpecific event) {
        if (event.getTarget() instanceof ArmorStand && HIT.equals(event.getLocalPos())) cancel(event,event.getTarget());
    }
    private void cancel(PlayerInteractEvent event,Entity entity) {
        if (target!=entity || owner!=event.getEntity() || owner.connection!=connection ||
                event.isCanceled() || !atFixture(owner)) return;
        var step=STEPS[next];
        if (event.getHand()!=step.hand() || event.getItemStack()!=held || !matches(step,owner,entity,held)) return;
        event.setCancellationResult(InteractionResult.PASS);
        event.setCanceled(true);
        callbacks++;
        LOG.info("SOIL_ENTITY_USE_FORGE {} cancelled={} result={}",step.name(),event.isCanceled(),event.getCancellationResult());
    }
    private void disarm() { target=null;held=null;callbacks=0; }
    private void reset() { disarm();owner=null;connection=null;next=0;rotationArmed=false; }
    @SubscribeEvent public void replacement(PlayerEvent.Clone event) {
        if (event.getOriginal()==owner) reset();
    }
    @SubscribeEvent public void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity()==owner) reset();
    }
    @SubscribeEvent public void stopped(ServerStoppedEvent event) { reset(); }
}
