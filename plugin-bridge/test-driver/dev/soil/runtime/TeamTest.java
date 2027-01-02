package dev.soil.runtime;

import dev.soil.contract.Bridge.TeamEdit;
import dev.soil.contract.Bridge.TeamInfo;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.ChatColor;
import org.bukkit.scoreboard.Scoreboard;
import static dev.soil.runtime.BridgeTest.rejectsSession;
import static org.bukkit.scoreboard.Team.Option.COLLISION_RULE;
import static org.bukkit.scoreboard.Team.OptionStatus.*;

/** Keep the host state separate from every Team snapshot returned to a plugin. */
final class TeamTest {
    private final BridgeTest host;
    private final Map<String,TeamInfo> teams=new LinkedHashMap<>();
    private long generation;

    TeamTest(BridgeTest host) {
        this.host=host;
        teams.put("SoilTeam",new TeamInfo("SoilTeam","\"Team\"","\"[Soil]\"","\"!\"","gold",Set.of("SoilTester")));
    }
    private void owner() {
        if (!host.primary()) throw new AssertionError("off-thread scoreboard");
    }
    TeamInfo lookup(String key,boolean entry) {
        owner();
        if (!entry) return teams.get(key);
        for (var team:teams.values()) if (team.entries().contains(key)) return team;
        return null;
    }
    List<TeamInfo> all() { owner();return List.copyOf(teams.values()); }
    TeamInfo register(String name) {
        owner();
        if (teams.containsKey(name)) throw new IllegalArgumentException("duplicate team");
        var display=GsonComponentSerializer.gson().serialize(Component.text(name));
        var team=new TeamInfo(name,display,"\"\"","\"\"","reset",Set.of(),++generation,true,"ALWAYS");
        teams.put(name,team);
        return team;
    }
    TeamInfo change(TeamInfo expected,TeamEdit edit,String value) {
        owner();
        var current=teams.get(expected.name());
        if (current==null || current.token()!=expected.token()) throw new IllegalStateException("stale team");
        var entries=new HashSet<>(current.entries());
        var prefix=current.prefix();
        var suffix=current.suffix();
        var color=current.color();
        var visible=current.seeFriendlyInvisibles();
        var collision=current.collision();
        switch (edit) {
            case ADD_ENTRY -> entries.add(value);
            case REMOVE_ENTRY -> { if (!entries.remove(value)) return null; }
            case FRIENDLY_INVISIBLES -> visible=Boolean.parseBoolean(value);
            case COLOR -> color=value;
            case COLLISION -> collision=value;
            case PREFIX -> prefix=value;
            case SUFFIX -> suffix=value;
            case UNREGISTER -> { teams.remove(current.name());return null; }
        }
        var next=new TeamInfo(current.name(),current.display(),prefix,suffix,color,entries,current.token(),visible,collision);
        teams.put(next.name(),next);
        return next;
    }
    private static boolean invalid(Runnable action) {
        try { action.run();return false; }
        catch (IllegalArgumentException expected) { return true; }
    }
    void run(Scoreboard board) throws Exception {
        String name="SoilProbe", entry="SoilGuest";
        var team=board.registerNewTeam(name);
        host.require(team.getName().equals(name) && team.getScoreboard()==board && teams.containsKey(name),
                "SCOREBOARD_REGISTER_NEW_TEAM");
        var original=teams.get(name);
        host.require(invalid(()->board.registerNewTeam(name)) && teams.get(name)==original &&
                board.getTeams().stream().anyMatch(t->name.equals(t.getName())),"duplicate registration preserves native team");
        host.require(CompletableFuture.supplyAsync(()->rejectsSession(()->board.registerNewTeam("AsyncTeam")) &&
                rejectsSession(()->board.getTeam(name)) && rejectsSession(()->team.addEntry(entry))).get(2,TimeUnit.SECONDS) &&
                !teams.containsKey("AsyncTeam") && teams.get(name)==original,"off-thread team access stops before host");

        var empty=board.getTeam(name);
        team.addEntry(entry);
        team.addEntry(entry);
        host.require(team.hasEntry(entry) && team.getSize()==1 && teams.get(name).entries().equals(Set.of(entry)) &&
                board.getEntryTeam(entry).getName().equals(name) && !empty.hasEntry(entry),"native team membership and old snapshot");
        team.setColor(ChatColor.GREEN);
        team.setCanSeeFriendlyInvisibles(false);
        team.setOption(COLLISION_RULE,NEVER);
        team.setPrefix(ChatColor.AQUA+"[Probe] ");
        team.setSuffix(" !");
        var snapshot=board.getTeam(name);
        var stored=teams.get(name);
        host.require(stored.color().equals("green") && !stored.seeFriendlyInvisibles() && stored.collision().equals("NEVER") &&
                team.getColor()==ChatColor.GREEN && !team.canSeeFriendlyInvisibles() && team.getOption(COLLISION_RULE)==NEVER &&
                snapshot.getPrefix().equals(ChatColor.AQUA+"[Probe] ") && snapshot.getSuffix().equals(" !") &&
                snapshot.getColor()==ChatColor.GREEN && snapshot.hasEntry(entry),"team formatting and native options");
        team.setOption(COLLISION_RULE,ALWAYS);
        team.setCanSeeFriendlyInvisibles(true);
        host.require(board.getTeam(name).getOption(COLLISION_RULE)==ALWAYS && board.getTeam(name).canSeeFriendlyInvisibles() &&
                snapshot.getOption(COLLISION_RULE)==NEVER && !snapshot.canSeeFriendlyInvisibles(),"team snapshots retain prior options");
        host.require(team.removeEntry(entry) && !team.removeEntry(entry) && !team.hasEntry(entry) &&
                board.getEntryTeam(entry)==null && snapshot.hasEntry(entry),"team removal updates only the writing view");
        team.unregister();
        host.require(board.getTeam(name)==null && !teams.containsKey(name),"unregister removes the native team");
        var replacement=board.registerNewTeam(name);
        var fresh=teams.get(name);
        host.require(fresh.token()!=original.token() && rejectsSession(()->snapshot.setColor(ChatColor.RED)) &&
                rejectsSession(()->team.addEntry(entry)) && rejectsSession(snapshot::unregister) && teams.get(name)==fresh &&
                !replacement.hasEntry(entry) && snapshot.getColor()==ChatColor.GREEN && snapshot.hasEntry(entry) &&
                snapshot.getPrefix().equals(ChatColor.AQUA+"[Probe] "),"recreated team refuses stale writes and retains old reads");

        var tooLong="x".repeat(32768);
        host.require(invalid(()->board.registerNewTeam(tooLong)) && invalid(()->replacement.addEntry(tooLong)) &&
                invalid(()->replacement.setPrefix(tooLong)) && invalid(()->replacement.setSuffix(tooLong)) &&
                invalid(()->replacement.setColor(ChatColor.BOLD)) && teams.get(name)==fresh,"invalid team writes leave host unchanged");
        replacement.unregister();
        var longName="SoilTeam_0123456789abcdef";
        var longer=board.registerNewTeam(longName);
        host.require(teams.containsKey(longName) && longer.getName().equals(longName),"team names can exceed sixteen characters");
        longer.unregister();
        host.require(teams.keySet().equals(Set.of("SoilTeam")),"scoreboard probe cleanup");
    }
}
