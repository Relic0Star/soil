package dev.soil.runtime;

import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** Dynamic command changes on the same live command map used by InteractionTest. */
final class CommandBindingTest {
    private static final String PREFIX="soilfixture",NAME="bindingprobe",ALIAS="bindingalias";
    private static final List<String> LABELS=List.of(NAME,ALIAS,PREFIX+":"+NAME,PREFIX+":"+ALIAS);
    private final BridgeTest host;
    private final PluginRuntime runtime;
    private final PluginCommands map;
    private final Plugin owner;
    private final List<Probe> created=new ArrayList<>();

    private final class Probe extends Command implements PluginIdentifiableCommand {
        private final boolean permitted;
        private Runnable duringCheck;
        private int executions,completions;

        Probe(String description,boolean permitted) {
            super(NAME,description,"/"+NAME,List.of(ALIAS));
            this.permitted=permitted;
            created.add(this);
        }
        @Override public Plugin getPlugin() { return owner; }
        @Override public boolean testPermissionSilent(CommandSender sender) {
            var action=duringCheck;
            duringCheck=null;
            if (action!=null) action.run();
            return permitted;
        }
        @Override public boolean execute(CommandSender sender,String label,String[] args) {
            executions++;
            return true;
        }
        @Override public List<String> tabComplete(CommandSender sender,String label,String[] args) {
            completions++;
            return List.of(getDescription());
        }
    }

    static void run(BridgeTest host,PluginRuntime runtime) {
        new CommandBindingTest(host,runtime).exercise();
    }
    private CommandBindingTest(BridgeTest host,PluginRuntime runtime) {
        this.host=host;
        this.runtime=runtime;
        map=runtime.commands;
        owner=Objects.requireNonNull(runtime.getPlugin("SoilWelcome"));
    }
    private Probe install(String description) {
        var command=new Probe(description,true);
        host.require(map.register(PREFIX,command) && command.isRegistered(),"register "+description);
        var known=map.getKnownCommands();
        host.require(LABELS.stream().allMatch(label->map.getCommand(label)==command && known.get(label)==command)
                && runtime.labels().containsAll(LABELS),"all labels belong to "+description);
        var topic=Bukkit.getHelpMap().getHelpTopic("/"+NAME);
        host.require(topic!=null && description.equals(topic.getShortText()),"current help for "+description);
        return command;
    }
    private void unregister(Probe command,Player player) {
        int executions=command.executions,completions=command.completions;
        host.require(command.unregister(map) && !command.isRegistered(),"direct command unregister");
        for (var label:LABELS) {
            host.require(map.getCommand(label)==null && !map.getKnownCommands().containsKey(label)
                    && !runtime.labels().contains(label),"retired label "+label);
            host.require(!map.dispatch(player,label) && map.tabComplete(player,label+" ").isEmpty()
                    && !map.tabComplete(player,label).contains(label),"retired dispatch and suggestions "+label);
        }
        host.require(command.executions==executions && command.completions==completions,
                "retired command received no callbacks");
        host.require(Bukkit.getHelpMap().getHelpTopic("/"+NAME)==null,"retired command help removed");
    }
    private void renameInPlace(Player player) {
        var command=install("before rename");
        String name="renamedprobe",alias="renamedalias";
        // No map or help lookup between unregister and register. A lookup could sweep the old entry.
        host.require(command.unregister(map) && command.setName(name),"rename detached command");
        command.setAliases(List.of(alias));
        command.setDescription("after rename");
        host.require(map.register(PREFIX,command) && command.isRegistered(),"rebind the same command object");

        var known=map.getKnownCommands();
        var labels=runtime.labels();
        for (var label:LABELS) {
            host.require(map.getCommand(label)==null && !known.containsKey(label) && !labels.contains(label),
                    "same-object rename retired "+label);
            host.require(!runtime.allowed(host.user,false,label) && !map.dispatch(player,label) &&
                    map.tabComplete(player,label+" ").isEmpty() && !map.tabComplete(player,label).contains(label),
                    "old name cannot authorize, execute or complete after rename "+label);
        }
        host.require(command.executions==0 && command.completions==0,"old names never reach the renamed command");
        var topic=Bukkit.getHelpMap().getHelpTopic("/"+name);
        host.require(Bukkit.getHelpMap().getHelpTopic("/"+NAME)==null && topic!=null &&
                "after rename".equals(topic.getShortText()),"only the renamed command has help");
        var current=List.of(name,alias,PREFIX+":"+name,PREFIX+":"+alias);
        for (var label:current) {
            host.require(map.getCommand(label)==command && known.get(label)==command && labels.contains(label) &&
                    runtime.allowed(host.user,false,label) && map.dispatch(player,label) &&
                    map.tabComplete(player,label+" ").equals(List.of("after rename")),"renamed binding "+label);
        }
        host.require(command.executions==current.size() && command.completions==current.size(),
                "every new binding reaches the same object once");
        host.require(command.unregister(map) && map.getCommand(name)==null &&
                Bukkit.getHelpMap().getHelpTopic("/"+name)==null,"remove the renamed command and help");
    }
    private void replaceDuringCheck(Player player,boolean execution) {
        String operation=execution ? "execution" : "completion";
        var old=install("old "+operation);
        var denied=new Probe("denied "+operation,false);
        old.duringCheck=()->{
            old.unregister(map);
            // Register immediately, without another lookup to sweep the retired command.
            map.register(PREFIX,denied);
        };
        boolean rejected=execution ? !map.dispatch(player,ALIAS+" value") :
                map.tabComplete(player,PREFIX+":"+NAME+" v").isEmpty();
        // Assert outside the permission callback so a caught failure cannot pass as a denial.
        host.require(old.duringCheck==null && !old.isRegistered() && denied.isRegistered() &&
                LABELS.stream().allMatch(label->map.getCommand(label)==denied),"replacement during "+operation);
        host.require(rejected && old.executions==0 && old.completions==0 &&
                denied.executions==0 && denied.completions==0,"no inherited authorization for "+operation);
        host.require(!runtime.allowed(host.user,false,NAME) && map.tabComplete(player,ALIAS).isEmpty(),
                "replacement still denies a fresh lookup");
        unregister(denied,player);
    }
    private void exercise() {
        var original=map.getKnownCommands();
        var topics=List.copyOf(Bukkit.getHelpMap().getHelpTopics());
        var player=Objects.requireNonNull(Bukkit.getPlayer(host.user));
        try {
            var old=install("original");
            host.require(map.dispatch(player,NAME) && old.executions==1 &&
                    map.tabComplete(player,ALIAS+" ").equals(List.of("original")) && old.completions==1,
                    "original primary and alias work before unregister");
            unregister(old,player);
            var fresh=install("replacement");
            host.require(map.dispatch(player,PREFIX+":"+ALIAS) && fresh.executions==1 &&
                    map.tabComplete(player,PREFIX+":"+NAME+" ").equals(List.of("replacement")) &&
                    fresh.completions==1 && old.executions==1 && old.completions==1,
                    "same-prefix re-registration reaches only the new command");
            unregister(fresh,player);
            renameInPlace(player);
            replaceDuringCheck(player,true);
            replaceDuringCheck(player,false);

            var root=install("session");
            host.require(map.tabComplete(player,NAME).equals(List.of(NAME)),"current session sees root");
            runtime.quit(host.user);
            var next=Objects.requireNonNull(Bukkit.getPlayer(host.user));
            host.require(next!=player && !player.isOnline() && next.isOnline(),"new login for the same UUID");
            for (var label:LABELS)
                host.require(map.tabComplete(player,label).isEmpty() &&
                        map.tabComplete(next,label).equals(List.of(label)),"session-bound root completion "+label);
            unregister(root,next);
            host.require(map.getKnownCommands().equals(original) &&
                    List.copyOf(Bukkit.getHelpMap().getHelpTopics()).equals(topics),"unrelated commands and help preserved");
        } finally {
            for (var command:created) if (command.isRegistered()) command.unregister(map);
        }
    }
}
