package dev.soil.runtime;

import java.util.*;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.Plugin;

/** Filter a per-player snapshot of the roots already granted by the host. */
final class CommandTreeTest implements Listener {
    private static final List<String> ROOTS=List.of("list","help","minecraft:list","soilhello","mod:inspect");
    private static final Set<String> ALL=Set.copyOf(ROOTS);
    private static final Class<PlayerCommandSendEvent> TYPE=PlayerCommandSendEvent.class;
    private final BridgeTest host;
    private final PluginRuntime runtime;
    private final Plugin plugin;
    private final Set<String> input=new LinkedHashSet<>(ROOTS);
    private record Visit(PlayerCommandSendEvent event,boolean op,Set<String> initial) {}
    private final List<Visit> visits=new ArrayList<>();
    private Consumer<PlayerCommandSendEvent> next;

    static void run(BridgeTest host,PluginRuntime runtime) {
        new CommandTreeTest(host,runtime).exercise();
    }
    private CommandTreeTest(BridgeTest host,PluginRuntime runtime) {
        this.host=host;
        this.runtime=runtime;
        plugin=Objects.requireNonNull(runtime.getPlugin("SoilWelcome"));
    }
    private void register() {
        runtime.registerEvent(TYPE,this,EventPriority.LOWEST,(listener,event)->{
            var e=(PlayerCommandSendEvent)event;
            visits.add(new Visit(e,e.getPlayer().isOp(),Set.copyOf(e.getCommands())));
            // Consume the callback once so a missing recursion guard fails the count.
            var callback=next;next=null;
            if (callback!=null) callback.accept(e);
        },plugin);
        host.require(runtime.interestedInCommandSend(),"command tree listener activates delivery");
    }
    private Set<String> query() {
        var result=runtime.visibleCommands(host.user,input);
        host.require(ROOTS.equals(List.copyOf(input)),"host labels and their order remain unchanged");
        return result;
    }
    private Set<String> fire(Set<String> expected,Consumer<PlayerCommandSendEvent> change) {
        // Bukkit.getPlayer would refresh the cached user before the bridge sees the request.
        var player=Objects.requireNonNull(runtime.api.current(host.user));
        int before=visits.size();
        next=change;
        Set<String> result;
        try { result=query(); } finally { next=null; }
        // Assertions belong outside the event manager's listener failure boundary.
        host.require(visits.size()==before+1,"one dispatch per command tree");
        var visit=visits.get(before);
        host.require(visit.event().getPlayer()==player && !visit.event().isAsynchronous() && visit.initial().equals(ALL),
                "each listener starts with the current player's granted roots");
        host.require(expected.equals(result),"expected visible roots "+expected+", got "+result);
        return result;
    }
    private void noListeners() {
        int before=visits.size();
        host.require(!runtime.interestedInCommandSend() && ALL.equals(query()) && visits.size()==before,
                "no listeners leaves the command tree unchanged");
    }
    private void operatorChanges() {
        var player=Objects.requireNonNull(runtime.api.current(host.user));
        int before=visits.size();
        try {
            for (boolean op:List.of(false,true,false)) {
                host.userOp=op;
                fire(ALL,null);
            }
        } finally { host.userOp=false; }
        var changes=visits.subList(before,visits.size());
        host.require(changes.stream().map(Visit::op).toList().equals(List.of(false,true,false)) &&
                changes.stream().allMatch(visit->visit.event().getPlayer()==player) && !player.isOp(),
                "the same login observes host promotion and demotion on entry to each command filter");
    }
    private void filters() {
        var later=new Listener(){};
        var order=new ArrayList<String>();
        var retained=new ArrayList<Collection<String>>();
        var expected=Set.of("help","soilhello","mod:inspect");
        Set<String> result;
        try {
            runtime.registerEvent(TYPE,later,EventPriority.HIGH,(listener,event)->{
                var names=((PlayerCommandSendEvent)event).getCommands();
                if (!names.contains("list") && names.contains("minecraft:list")) order.add("high");
                for (var it=names.iterator();it.hasNext();) if (it.next().equals("minecraft:list")) it.remove();
                retained.add(names);
            },plugin);
            result=fire(expected,e->{if (e.getCommands().remove("list")) order.add("low");});
        } finally { HandlerList.unregisterAll(later); }
        host.require(order.equals(List.of("low","high")) && retained.size()==1,
                "later listener sees prior deletion and can remove a namespaced root by iterator");
        try { retained.get(0).clear(); }
        catch (UnsupportedOperationException | IllegalStateException expired) {}
        host.require(result.equals(expected) && ROOTS.equals(List.copyOf(input)),
                "a retained event collection cannot rewrite the result or the caller's set");
        fire(Set.of(),e->e.getCommands().clear());
        fire(Set.of("list","help","minecraft:list","mod:inspect"),e->{
            var names=e.getCommands();
            names.remove("soilhello");
            // An implementation may also reject additions at the collection boundary.
            try { names.add("minecraft:op"); } catch (UnsupportedOperationException ignored) {}
            try { names.addAll(List.of("soiladmincheck","mod:admin")); } catch (UnsupportedOperationException ignored) {}
        });
        fire(ALL,null);
    }
    private void failure() {
        var injected=new IllegalStateException("expected command filter failure");
        var logged=new ArrayList<String>();
        var previous=PluginAccess.LOG.getFilter();
        PluginAccess.LOG.setFilter(record->{
            if (record.getThrown()==null || PluginAccess.root(record.getThrown())!=injected)
                return previous==null || previous.isLoggable(record);
            logged.add(record.getMessage());
            return false;
        });
        try { fire(Set.of(),e->{e.getCommands().remove("list");throw injected;}); }
        finally { PluginAccess.LOG.setFilter(previous); }
        host.require(logged.size()==1 && logged.get(0).contains(plugin.getName()+" "+TYPE.getSimpleName()),
                "failed filter logged once with plugin and event");
        fire(ALL,null);
    }
    private void registrations() {
        var later=new Listener(){};
        var calls=new ArrayList<String>();
        EventExecutor filter=(listener,event)->{
            calls.add("high");
            ((PlayerCommandSendEvent)event).getCommands().clear();
        };
        Runnable install=()->runtime.registerEvent(TYPE,later,EventPriority.HIGH,filter,plugin);
        try {
            install.run();
            fire(ALL,e->{HandlerList.unregisterAll(later);install.run();});
            host.require(calls.isEmpty(),"retired registration skipped during the current dispatch");
            fire(Set.of(),null);
            host.require(calls.equals(List.of("high")),"replacement filter runs once on the next tree");
        } finally { HandlerList.unregisterAll(later); }
    }
    private void reentry() {
        var nested=new ArrayList<Set<String>>();
        fire(ALL,e->nested.add(runtime.visibleCommands(host.user,input)));
        fire(ALL,e->{
            HandlerList.unregisterAll(this);
            nested.add(runtime.visibleCommands(host.user,input));
        });
        host.require(nested.equals(List.of(Set.of(),Set.of())),"recursive refresh denied even after the last listener leaves");
        noListeners();
        register();
        fire(ALL,null);
    }
    private void sessions() {
        var previous=Bukkit.getPlayer(host.user);
        var replaced=new ArrayList<Boolean>();
        fire(Set.of(),e->{
            runtime.quit(host.user);
            var fresh=Bukkit.getPlayer(host.user);
            replaced.add(fresh!=null && fresh!=previous && !previous.isOnline());
        });
        host.require(replaced.equals(List.of(true)),"a new session with the same UUID invalidates the old tree");
        fire(ALL,null);
        fire(Set.of(),e->runtime.quit(host.user));
        int before=visits.size();
        host.require(runtime.api.current(host.user)==null && query().isEmpty() && visits.size()==before &&
                runtime.api.current(host.user)==null,"a late command tree cannot recreate a retired session");
        host.require(Bukkit.getPlayer(host.user)!=null,"explicitly start the next login after the stale tree was rejected");
        fire(ALL,null);
    }
    private void diagnostics() {
        var name=TYPE.getSimpleName();
        var text="event="+name+" registered=0 dispatched="+visits.size()+" cancelled=0 failed=1 lastTick=";
        var json="\"event\":\""+name+"\",\"registered\":0,\"dispatched\":"+visits.size()+",\"cancelled\":0,\"failed\":1,";
        host.require(runtime.diagnostics(new String[]{"events"}).stream().filter(row->row.startsWith(text)).count()==1 &&
                runtime.diagnostics(new String[]{"events","json"}).stream().filter(row->row.contains(json)).count()==1,
                "command send counters exclude bypasses and count failed dispatch once");
    }
    private void exercise() {
        try {
            noListeners();
            register();
            operatorChanges();
            filters();
            failure();
            registrations();
            reentry();
            sessions();
            runtime.disablePlugin(plugin);
            try { noListeners(); }
            finally { runtime.enablePlugin(plugin); }
            host.require(plugin.isEnabled(),"fixture plugin enabled again");
            noListeners();
            diagnostics();
        } finally { HandlerList.unregisterAll(this); }
    }
}
