package dev.soil.runtime;

import dev.soil.contract.Bridge.TeamEdit;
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
            case "registerNewTeam" -> view(api.host.registerTeam(TeamInfo.checkKey((String)a[0])));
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
        return PluginAccess.proxy(Team.class,"SoilTeam{"+team.name()+"}",new TeamView(team)::invoke);
    }
    private final class TeamView {
        private volatile TeamInfo current;
        private volatile boolean unregistered;
        TeamView(TeamInfo team) { current=team; }
        private Object update(TeamEdit edit,String value) {
            api.owner();
            var previous=current;
            if (unregistered || previous.token()==0) throw new IllegalStateException("Team is no longer writable");
            var next=api.host.changeTeam(previous,edit,value);
            if (edit==TeamEdit.UNREGISTER) { unregistered=true;return null; }
            if (edit==TeamEdit.REMOVE_ENTRY && next==null) return false;
            if (next==null || next.token()!=previous.token() || !next.name().equals(previous.name()))
                throw new IllegalStateException("Team replaced during update");
            current=next;
            return edit==TeamEdit.REMOVE_ENTRY ? Boolean.TRUE : null;
        }
        Object invoke(Object target,Method m,Object[] a) throws Throwable {
            var team=current;
            if (a.length!=0) {
                switch (m.getName()) {
                    case "hasEntry": return team.entries().contains(a[0]);
                    case "hasPlayer": {
                        var name=((OfflinePlayer)a[0]).getName();
                        return name!=null && team.entries().contains(name);
                    }
                    case "getOption":
                        if (a[0]!=Team.Option.COLLISION_RULE) break;
                        return switch(team.collision()) {
                            case "PUSH_OTHER_TEAMS" -> Team.OptionStatus.FOR_OTHER_TEAMS;
                            case "PUSH_OWN_TEAM" -> Team.OptionStatus.FOR_OWN_TEAM;
                            default -> Team.OptionStatus.valueOf(team.collision());
                        };
                    case "addEntry": return update(TeamEdit.ADD_ENTRY,TeamInfo.checkKey((String)a[0]));
                    case "removeEntry": return update(TeamEdit.REMOVE_ENTRY,TeamInfo.checkKey((String)a[0]));
                    case "setCanSeeFriendlyInvisibles": return update(TeamEdit.FRIENDLY_INVISIBLES,a[0].toString());
                    case "setColor": {
                        var color=(ChatColor)a[0];
                        if (color==null || (!color.isColor() && color!=ChatColor.RESET))
                            throw new IllegalArgumentException("Invalid team color");
                        return update(TeamEdit.COLOR,color.name().toLowerCase(Locale.ROOT));
                    }
                    case "setOption":
                        if (a[0]!=Team.Option.COLLISION_RULE ||
                                (a[1]!=Team.OptionStatus.ALWAYS && a[1]!=Team.OptionStatus.NEVER)) break;
                        return update(TeamEdit.COLLISION,((Team.OptionStatus)a[1]).name());
                    case "setPrefix": case "setSuffix": {
                        var value=(String)a[0];
                        if (value==null || value.length()>32767) throw new IllegalArgumentException("Invalid team text");
                        return update(m.getName().equals("setPrefix") ? TeamEdit.PREFIX : TeamEdit.SUFFIX,
                                Messages.json(Messages.legacy(value)));
                    }
                }
                return PluginAccess.fallback(target,m,a);
            }
            return switch(m.getName()) {
                case "getName" -> team.name();
                case "getScoreboard" -> unregistered ? null : board;
                case "unregister" -> update(TeamEdit.UNREGISTER,null);
                case "getEntries" -> team.entries();
                case "getSize" -> team.entries().size();
                case "canSeeFriendlyInvisibles" -> team.seeFriendlyInvisibles();
                case "hasColor" -> !team.color().equals("reset");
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
        }
    }
}
