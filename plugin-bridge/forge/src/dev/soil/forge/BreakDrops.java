package dev.soil.forge;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.event.level.BlockEvent.BreakEvent;

/** A decision belongs to one native destroyBlock invocation, never to the next
 * event at a coordinate. A nested invocation gets an independent scope. */
public final class BreakDrops {
    private static final ThreadLocal<BreakDrops> ACTIVE=new ThreadLocal<>();
    private final ServerPlayerGameMode mode;
    private final BlockPos pos;
    private ServerPlayer player;
    private Level level;
    private BreakEvent event;
    private ItemStack harvest;
    private boolean posting,ambiguous,suppress;

    private BreakDrops(ServerPlayerGameMode mode,BlockPos pos) {
        this.mode=mode;
        this.pos=pos;
    }

    public static boolean destroy(ServerPlayerGameMode mode,BlockPos pos) {
        if (!PacketHooks.trackBreak()) return mode.destroyBlock(pos);
        var outer=ACTIVE.get();
        ACTIVE.set(new BreakDrops(mode,pos));
        try { return mode.destroyBlock(pos); }
        finally {
            if (outer==null) ACTIVE.remove();
            else ACTIVE.set(outer);
        }
    }

    public static int post(Level level,GameType type,ServerPlayer player,BlockPos pos) {
        var scope=ACTIVE.get();
        if (scope==null || player.gameMode!=scope.mode || pos!=scope.pos)
            return ForgeHooks.onBlockBreakEvent(level,type,player,pos);
        // A mod may call destroyBlock directly with the outer arguments.
        if (scope.player!=null) {
            scope.ambiguous=true;
            return ForgeHooks.onBlockBreakEvent(level,type,player,pos);
        }
        scope.level=level;
        scope.player=player;
        scope.posting=true;
        try { return ForgeHooks.onBlockBreakEvent(level,type,player,pos); }
        finally { scope.posting=false; }
    }

    static void observe(BreakEvent event) {
        var scope=ACTIVE.get();
        if (scope==null || !scope.posting || scope.player!=event.getPlayer() ||
                scope.level!=event.getLevel() || scope.pos!=event.getPos()) return;
        if (scope.event!=null) scope.ambiguous=true;
        else scope.event=event;
    }

    static void suppress(BreakEvent event) {
        var scope=ACTIVE.get();
        if (scope!=null && scope.posting && scope.event==event && !event.getState().hasBlockEntity())
            scope.suppress=true;
    }

    public static void harvest(Block block,Level level,Player player,BlockPos pos,BlockState state,
                               BlockEntity entity,ItemStack tool) {
        var scope=ACTIVE.get();
        if (scope==null || !scope.suppress || scope.ambiguous || scope.posting || scope.event.isCanceled() ||
                level!=scope.level || player!=scope.player || pos!=scope.pos || state!=scope.event.getState() ||
                entity!=null || state.getBlock()!=block) {
            block.playerDestroy(level,player,pos,state,entity,tool);
            return;
        }
        scope.suppress=false;
        scope.harvest=tool;
        try { block.playerDestroy(level,player,pos,state,entity,tool); }
        finally { scope.harvest=null; }
    }

    public static List<ItemStack> drops(BlockState state,ServerLevel level,BlockPos pos,BlockEntity entity,
                                         Entity actor,ItemStack tool) {
        var scope=ACTIVE.get();
        boolean skip=scope!=null && scope.harvest!=null && scope.harvest==tool && !scope.ambiguous &&
                scope.level==level && scope.player==actor && scope.pos==pos && entity==null &&
                scope.event.getState()==state;
        // Consume before loot hooks run. Even a veto must keep those hooks,
        // tool wear, statistics, experience and spawnAfterBreak on their native path.
        if (skip) scope.harvest=null;
        var loot=Block.getDrops(state,level,pos,entity,actor,tool);
        return skip ? List.of() : loot;
    }
}
