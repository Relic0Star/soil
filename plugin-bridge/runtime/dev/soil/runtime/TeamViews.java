package dev.soil.runtime;

import dev.soil.contract.Bridge.TeamInfo;
import java.lang.reflect.Method;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.scoreboard.*;

/** Owner-thread lookup of the native main scoreboard, with immutable team snapshots. */
final class TeamViews {
    private record Objective(String name,boolean readOnly,RenderType render) implements Criteria {
        public String getName() { return name; }
        public boolean isReadOnly() { return readOnly; }
        public RenderType getDefaultRenderType() { return render; }
    }
    static Criteria criteria(GameApi api,String name) {
        api.owner();
        var desc=api.host.objective(Objects.requireNonNull(name));
        return new Objective(name,desc.readOnly(),desc.hearts()?RenderType.HEARTS:RenderType.INTEGER);
    }
    private final GameApi api;
    final Scoreboard board;
    final ScoreboardManager manager;
    TeamViews(GameApi api) {
        this.api=api;
        board=PluginAccess.proxy(Scoreboard.class,"SoilScoreboard",this::lookup);
        manager=PluginAccess.proxy(ScoreboardManager.class,"SoilScoreboardManager",(target,m,a)->{
            if (m.getName().equals("getMainScoreboard")) return board;
            return PluginAccess.fallback(target,m,a);
        });
    }
    private Object lookup(Object target,Method method,Object[] a) throws Throwable {
        api.owner();
        return switch(method.getName()) {
            case "getPlayerTeam" -> {
                var entry=((OfflinePlayer)a[0]).getName();
                yield entry==null ? null : view(api.host.team(entry,true));
            }
            case "getEntryTeam" -> view(api.host.team((String)a[0],true));
            case "getTeam" -> view(api.host.team((String)a[0],false));
            case "getTeams" -> {
                var teams=new LinkedHashSet<Team>();
                for (var team:api.host.teams()) teams.add(view(team));
                yield Collections.unmodifiableSet(teams);
            }
            default -> PluginAccess.fallback(target,method,a);
        };
    }
    private static Component text(String json) { return GsonComponentSerializer.gson().deserialize(json); }
    private static String legacy(String json) { return LegacyComponentSerializer.legacySection().serialize(text(json)); }
    private Team view(TeamInfo team) {
        if (team==null) return null;
        return PluginAccess.proxy(Team.class,"SoilTeam{"+team.name()+"}",(target,m,a)->{
            if (a.length==1) {
                if (m.getName().equals("hasEntry")) return team.entries().contains(a[0]);
                if (m.getName().equals("hasPlayer")) {
                    var name=((OfflinePlayer)a[0]).getName();
                    return name!=null && team.entries().contains(name);
                }
                return PluginAccess.fallback(target,m,a);
            }
            return switch(m.getName()) {
                case "getName" -> team.name();
                case "getScoreboard" -> board;
                case "getEntries" -> team.entries();
                case "getSize" -> team.entries().size();
                case "getDisplayName" -> legacy(team.display());
                case "getPrefix" -> legacy(team.prefix());
                case "getSuffix" -> legacy(team.suffix());
                case "prefix" -> text(team.prefix());
                case "suffix" -> text(team.suffix());
                case "displayName" -> text(team.display());
                case "getColor" -> ChatColor.valueOf(team.color().toUpperCase(Locale.ROOT));
                case "color" -> NamedTextColor.NAMES.value(team.color());
                default -> PluginAccess.fallback(target,m,a);
            };
        });
    }
}
