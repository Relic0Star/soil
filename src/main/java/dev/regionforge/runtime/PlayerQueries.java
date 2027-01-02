package dev.regionforge.runtime;

import dev.regionforge.RegionForge;
import dev.regionforge.core.GoalRange;
import dev.regionforge.mixin.GoalAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

/**
 * Preserve EntityGetter.getNearestEntity order, including equal distances.
 * No per-world player cache: a player can cross a boundary during this very
 * tick. Only used at specific vanilla AI call sites, without third-party mods.
 */
public final class PlayerQueries {
    private PlayerQueries() {}

    public static Player nearest(Level world, TargetingConditions test, LivingEntity mob,
                                 double x, double y, double z, boolean attack) {
        var engine = RegionForge.engine();
        if (engine==null || !engine.goalFilter() || world.getClass()!=ServerLevel.class
                || mob==null || world.players().size()<4 || test.getClass()!=TargetingConditions.class
                || (attack && ((GoalAccess)test).regionforge$selector()!=null))
            return world.getNearestPlayer(test,mob,x,y,z);
        double edge=GoalRange.edge(((GoalAccess)test).regionforge$range());
        if (!Double.isFinite(edge)) return world.getNearestPlayer(test,mob,x,y,z);
        // Range is measured from the mob's feet. The ranking point supplied
        // by a goal can be a different position (e.g. the mob's eyes).
        double mx=mob.getX(), my=mob.getY(), mz=mob.getZ();
        Player chosen=null;
        double best=-1.0;
        int skipped=0;
        for (Player p : world.players()) {
            // Reject across X/Z before reading the remaining coordinates.
            // Keep the padded cube so visibility and target callbacks stay unchanged.
            if (p.getClass()==ServerPlayer.class &&
                    (GoalRange.outsideAxis(edge,mx-p.getX()) || GoalRange.outsideAxis(edge,mz-p.getZ())
                            || GoalRange.outsideAxis(edge,my-p.getY()))) {
                skipped++;
                continue;
            }
            if (!test.test(mob,p)) continue;
            double distance=p.distanceToSqr(x,y,z);
            if (best==-1.0 || distance<best) { best=distance; chosen=p; }
        }
        engine.goalQuery(skipped);
        return chosen;
    }
}
