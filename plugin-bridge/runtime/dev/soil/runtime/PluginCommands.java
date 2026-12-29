package dev.soil.runtime;

import java.util.*;
import org.bukkit.Location;
import org.bukkit.command.*;
import org.bukkit.plugin.Plugin;

/** Stable owner and namespace for plugin commands, with the same permission check for suggestions. */
final class PluginCommands extends SimpleCommandMap {
    private final PluginRuntime runtime;
    private record Entry(Plugin owner,Command command) {}
    private final Map<String,Entry> commands=new LinkedHashMap<>();
    private static final Set<String> RESERVED=Set.of("soilplugins","soil:plugins");
    PluginCommands(PluginRuntime runtime,org.bukkit.Server server) {
        super(server);
        knownCommands.clear();
        this.runtime=runtime;
    }
    private static String key(String label) { return label.toLowerCase(Locale.ROOT); }
    private static String simple(String input) {
        String label=key(input.trim());
        if (label.isEmpty() || label.length()>96 || label.indexOf(':')>=0 ||
                label.chars().anyMatch(c->Character.isWhitespace(c) || Character.isISOControl(c)))
            throw new IllegalArgumentException("Invalid command label "+input);
        return label;
    }
    public void registerAll(String prefix,List<Command> list) {
        for (Command command:list) register(prefix,command);
    }
    public boolean register(String prefix,Command command) { return register(command.getName(),prefix,command); }
    public boolean register(String name,String prefix,Command command) {
        if (runtime==null) return false; // Skip the unrelated defaults in the parent constructor.
        runtime.owner();
        Plugin owner=command instanceof PluginIdentifiableCommand identifiable ? identifiable.getPlugin() :
                Thread.currentThread().getContextClassLoader() instanceof ExtensionLoader loader ? loader.getPlugin() :
                command.getClass().getClassLoader() instanceof ExtensionLoader loader ? loader.getPlugin() : null;
        if (owner==null || runtime.getPlugin(owner.getName())!=owner)
            throw new IllegalArgumentException("A command must have a loaded plugin owner");
        String namespace=simple(prefix);
        if (!namespace.matches("[a-z0-9_.-]+") || Set.of("minecraft","bukkit","soil","forge").contains(namespace))
            throw new IllegalArgumentException("Reserved namespace: "+prefix);
        String label=simple(name);
        Set<String> names=new LinkedHashSet<>();
        names.add(label);
        for (String alias:command.getAliases()) names.add(simple(alias));
        var entry=new Entry(owner,command);
        if (commands.containsKey(namespace+":"+label)) return false;
        boolean plain=!commands.containsKey(label) && !RESERVED.contains(label);
        command.setLabel(plain ? label : namespace+":"+label);
        if (!command.register(this)) return false;
        for (String alias:names) {
            if (!RESERVED.contains(alias)) commands.putIfAbsent(alias,entry);
            commands.putIfAbsent(namespace+":"+alias,entry);
        }
        for (String alias:names) {
            if (commands.get(alias)==entry) knownCommands.put(alias,command);
            if (commands.get(namespace+":"+alias)==entry) knownCommands.put(namespace+":"+alias,command);
        }
        runtime.api.help.add(command,owner);
        runtime.dirty=true;
        return plain;
    }
    void remove(Plugin p) {
        Set<Command> removed=Collections.newSetFromMap(new IdentityHashMap<>());
        commands.values().removeIf(e->{
            if (p!=null && e.owner!=p) return false;
            removed.add(e.command);
            return true;
        });
        if (!removed.isEmpty()) {
            runtime.dirty=true;
            knownCommands.values().removeIf(removed::contains);
        }
        removed.forEach(c->c.unregister(this));
    }
    public void clearCommands() { runtime.owner(); remove(null); }
    public Command getCommand(String name) {
        Entry e=commands.get(key(name));
        return e==null ? null : e.command;
    }
    public Map<String,Command> getKnownCommands() {
        var result=new LinkedHashMap<String,Command>();
        commands.forEach((k,e)->result.put(k,e.command));
        return Collections.unmodifiableMap(result);
    }
    Set<String> labels() {
        var result=new TreeSet<>(RESERVED);
        commands.forEach((k,e)->{ if (e.owner.isEnabled()) result.add(k); });
        return Collections.unmodifiableSet(result);
    }
    private static final Set<String> AUTH_COMMANDS=Set.of("login","register","email","captcha","totp","2fa");
    boolean authenticationCommand(Plugin auth,String label) {
        var e=commands.get(key(label));
        return e!=null && e.owner==auth && AUTH_COMMANDS.contains(key(e.command.getName()));
    }
    boolean allowed(CommandSender from,String label) {
        if (RESERVED.contains(key(label))) return from.hasPermission("soil.plugins");
        var e=commands.get(key(label));
        return e!=null && e.owner.isEnabled() && e.command.testPermissionSilent(from);
    }
    boolean execute(CommandSender from,String label,String[] args) {
        runtime.owner();
        if (!runtime.mayExecute(from,label) || !allowed(from,label)) return false;
        if (RESERVED.contains(key(label))) {
            runtime.diagnostics(args).forEach(from::sendMessage);
            return true;
        }
        Entry e=commands.get(key(label));
        try {
            PluginAccess.call(e.owner,()->e.command.execute(from,label,args));
            return true;
        } catch (Throwable t) {
            PluginAccess.error(e.owner.getName()+" command /"+label,t);
            from.sendMessage("Command failed. See the server log.");
            return false;
        }
    }
    List<String> complete(CommandSender from,String label,String[] args,Location pos) {
        runtime.owner();
        if (!runtime.mayExecute(from,label) || !allowed(from,label)) return List.of();
        if (RESERVED.contains(key(label))) {
            if (args.length==1) return List.of("channels","nodes","permission").stream().filter(s->s.startsWith(key(args[0]))).toList();
            if ((args.length==2 && args[0].equalsIgnoreCase("nodes")) ||
                    (args.length==3 && args[0].equalsIgnoreCase("permission"))) {
                String prefix=key(args[args.length-1]);
                return runtime.host.permissionLinks().stream().flatMap(n->java.util.stream.Stream.of(n.plugin(),n.forge()))
                        .filter(n->key(n).startsWith(prefix)).distinct().limit(64).sorted().toList();
            }
            if (args.length==2 && args[0].equalsIgnoreCase("permission"))
                return runtime.api.players().stream().map(p->p.getName()).filter(n->key(n).startsWith(key(args[1]))).sorted().toList();
            return List.of();
        }
        Entry e=commands.get(key(label));
        try {
            var result=PluginAccess.call(e.owner,()->pos==null ? e.command.tabComplete(from,label,args) :
                    e.command.tabComplete(from,label,args,pos));
            return result==null ? List.of() : result.stream().filter(Objects::nonNull).limit(256).toList();
        } catch (Throwable t) {
            PluginAccess.error(e.owner.getName()+" suggestions /"+label,t);
            return List.of();
        }
    }
    public boolean dispatch(CommandSender from,String line) {
        String[] parts=line.trim().split(" +");
        return execute(from,parts[0],Arrays.copyOfRange(parts,1,parts.length));
    }
    public List<String> tabComplete(CommandSender from,String line) { return tabComplete(from,line,null); }
    public List<String> tabComplete(CommandSender from,String line,Location pos) {
        String[] parts=line.split(" +",-1);
        if (parts.length==1) return labels().stream().filter(l->l.startsWith(key(line))&&allowed(from,l)).toList();
        return complete(from,parts[0],Arrays.copyOfRange(parts,1,parts.length),pos);
    }
}
