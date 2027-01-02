package check.welcome;

import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** Only the isolated SoilTester runs this sequence, from the existing soilhello command. */
final class ExperienceProbe {
    private record State(int level,int total,float bar) {
        static State read(Player player) {
            return new State(player.getLevel(),player.getTotalExperience(),player.getExp());
        }
        void apply(Player player) {
            player.setExp(bar);
            player.setLevel(level);
            player.setTotalExperience(total);
        }
    }

    private static final List<String> STEPS=List.of("seed","progress","level","total","zero","one","invalid");
    private static ExperienceProbe active;
    private final Welcome plugin;
    private final Player player;
    private final State original;
    private int next;
    private String pending;

    private ExperienceProbe(Welcome plugin,Player player) {
        this.plugin=plugin;
        this.player=player;
        original=State.read(player);
    }

    static void command(Welcome plugin,Player player,String action) {
        if (!Boolean.getBoolean("soilcheck.clicks") || !Bukkit.isPrimaryThread() ||
                !player.getName().equals("SoilTester") || Bukkit.getPlayer(player.getUniqueId())!=player)
            throw new AssertionError("Unexpected experience probe session");
        if (action.equals("seed") && active==null) active=new ExperienceProbe(plugin,player);
        if (active==null || active.plugin!=plugin || active.player!=player)
            throw new AssertionError("Missing experience probe session");
        active.step(action);
    }

    private void check(State expected) {
        if (!Bukkit.isPrimaryThread() || Bukkit.getPlayer(player.getUniqueId())!=player)
            throw new AssertionError("Retired experience probe session");
        var actual=State.read(player);
        if (!actual.equals(expected)) throw new AssertionError("Expected "+expected+" but got "+actual);
    }

    private void reject(State before,Runnable setter) {
        try { setter.run(); }
        catch (IllegalArgumentException expected) { check(before);return; }
        throw new AssertionError("Invalid experience setter was accepted");
    }

    private void step(String action) {
        // The client also issues restore from its failure path, even if a step never settled.
        boolean restore=action.equals("restore");
        if (!restore) {
            if (pending!=null || next>=STEPS.size() || !STEPS.get(next).equals(action))
                throw new AssertionError("Out of order experience step "+action);
            next++;
        }
        pending=action;
        var before=State.read(player);
        var expected=switch (action) {
            case "seed" -> {
                var seed=new State(7,original.total==431 ? 432 : 431,0.25f);
                seed.apply(player);
                yield seed;
            }
            case "progress" -> {
                // This is not an integer number of points at level seven.
                player.setExp(13f/37f);
                yield new State(before.level,before.total,13f/37f);
            }
            case "level" -> {
                player.setLevel(19);
                yield new State(19,before.total,before.bar);
            }
            case "total" -> {
                int total=original.total==991 ? 992 : 991;
                player.setTotalExperience(total);
                yield new State(before.level,total,before.bar);
            }
            case "zero","one" -> {
                float bar=action.equals("zero") ? 0f : 1f;
                player.setExp(bar);
                yield new State(before.level,before.total,bar);
            }
            case "invalid" -> {
                for (float bad:new float[]{Math.nextDown(0f),Math.nextUp(1f),Float.NaN,
                        Float.NEGATIVE_INFINITY,Float.POSITIVE_INFINITY})
                    reject(before,()->player.setExp(bad));
                reject(before,()->player.setLevel(-1));
                reject(before,()->player.setTotalExperience(-1));
                yield before;
            }
            case "restore" -> {
                original.apply(player);
                yield original;
            }
            default -> throw new AssertionError("Unknown experience step "+action);
        };
        check(expected);
        // Keep the wire observation open across several player ticks. This also catches an
        // immediate plugin packet followed by a second, automatic native synchronization.
        Bukkit.getScheduler().runTaskLater(plugin,()->{
            if (active!=this || !action.equals(pending)) return;
            check(expected);
            pending=null;
            if (restore) active=null;
            plugin.getLogger().info("WITNESS experience "+action+" "+expected.level+" "+expected.total+" "+expected.bar);
            player.sendMessage("SoilXP settled "+action);
        },3L);
    }
}
