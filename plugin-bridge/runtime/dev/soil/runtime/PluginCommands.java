package dev.soil.runtime;

import java.util.*;
import org.bukkit.Location;
import org.bukkit.command.*;
import org.bukkit.plugin.Plugin;

/** Stable owner and namespace for plugin commands, with the same permission check for suggestions. */
final class PluginCommands extends SimpleCommandMap {
    private final PluginRuntime runtime;
    private record Entry(Plugin owner,Command command,String namespace,String primary,boolean plain,Set<String> aliases) {}
    // One snapshot per qualified primary, in registration order. Cleanup can then
    // restore displaced aliases without registering commands or help topics again.
    private final Map<String,Entry> registrations=new LinkedHashMap<>();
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
        Set<String> aliases=new LinkedHashSet<>();
        for (String alias:command.getAliases()) aliases.add(simple(alias));
        aliases.remove(label);
        String qualified=namespace+":"+label;
        // A plugin can unregister, rename and re-register the same instance
        // without an intervening lookup. Retire its old labels and help while
        // the object is still detached, before register() makes it live again.
        prune();
        if (registrations.containsKey(qualified)) return false;
        Entry current=lookup(label);
        boolean plain=!RESERVED.contains(label) && (current==null || !label.equals(current.primary));
        var entry=new Entry(owner,command,namespace,label,plain,aliases);
        command.setLabel(plain ? label : qualified);
        if (!command.register(this)) return false;
        registrations.put(qualified,entry);
        index(entry);
        runtime.api.help.add(command,owner);
        runtime.dirty=true;
        return plain;
    }
    private void index(Entry entry) {
        // The primary label and help topic were fixed at registration. Only
        // aliases can recover a plain binding when another owner leaves.
        if (entry.plain) bind(entry.primary,entry);
        bind(entry.namespace+":"+entry.primary,entry);
        for (String alias:entry.aliases) {
            if (!RESERVED.contains(alias) && !commands.containsKey(alias)) bind(alias,entry);
            String qualified=entry.namespace+":"+alias;
            if (!commands.containsKey(qualified)) bind(qualified,entry);
        }
    }
    private void bind(String key,Entry entry) {
        commands.put(key,entry);
        knownCommands.put(key,entry.command);
    }
    // Command.unregister(map) clears the command's private field without
    // calling the map. Retire all of its labels before resolving a replacement.
    private Entry lookup(String name) {
        Entry e=commands.get(name);
        if (e==null || e.command.isRegistered()) return e;
        if (!runtime.primary()) return null;
        prune();
        return commands.get(name);
    }
    void prune() {
        if (!runtime.primary()) return;
        for (var e:registrations.values()) if (!e.command.isRegistered()) {
            retire(null,true);
            return;
        }
    }
    void remove(Plugin p) { retire(p,false); }
    private void retire(Plugin p,boolean onlyDetached) {
        Set<Command> removed=Collections.newSetFromMap(new IdentityHashMap<>());
        registrations.values().removeIf(e->{
            if (onlyDetached ? e.command.isRegistered() : p!=null && e.owner!=p) return false;
            removed.add(e.command);
            return true;
        });
        if (!removed.isEmpty()) {
            runtime.dirty=true;
            commands.clear();
            knownCommands.clear();
            registrations.values().forEach(this::index);
            runtime.api.help.retire(removed);
        }
        if (!onlyDetached) removed.forEach(c->c.unregister(this));
    }
    public void clearCommands() { runtime.owner(); remove(null); }
    public Command getCommand(String name) {
        Entry e=lookup(key(name));
        return e==null ? null : e.command;
    }
    public Collection<Command> getCommands() { return getKnownCommands().values(); }
    public Map<String,Command> getKnownCommands() {
        prune();
        var result=new LinkedHashMap<String,Command>();
        commands.forEach((k,e)->{ if (e.command.isRegistered()) result.put(k,e.command); });
        return Collections.unmodifiableMap(result);
    }
    Set<String> labels() {
        prune();
        var result=new TreeSet<>(RESERVED);
        commands.forEach((k,e)->{ if (e.owner.isEnabled() && e.command.isRegistered()) result.add(k); });
        return Collections.unmodifiableSet(result);
    }
    private static final Set<String> AUTH_COMMANDS=Set.of("login","register","email","captcha","totp","2fa");
    boolean authenticationCommand(Plugin auth,String label) {
        var e=lookup(key(label));
        return e!=null && e.owner==auth && AUTH_COMMANDS.contains(key(e.command.getName()));
    }
    boolean allowed(CommandSender from,String label) {
        if (RESERVED.contains(key(label))) return from.hasPermission("soil.plugins");
        String name=key(label);
        var e=lookup(name);
        // A permission provider can re-enter the command map. Its answer
        // belongs to this exact binding, never a replacement under the same key.
        return e!=null && e.owner.isEnabled() && e.command.testPermissionSilent(from) &&
                e.owner.isEnabled() && lookup(name)==e;
    }
    private boolean available(CommandSender from,String label) {
        return runtime.mayExecute(from,label) && allowed(from,label) && runtime.mayExecute(from,label);
    }
    boolean execute(CommandSender from,String label,String[] args) {
        runtime.owner();
        if (!available(from,label)) return false;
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
        if (!available(from,label)) return List.of();
        if (RESERVED.contains(key(label))) {
            if (args.length==1) return List.of("channels","chunks","events","nodes","permission").stream()
                    .filter(s->s.startsWith(key(args[0]))).toList();
            if (args.length==2 && args[0].equalsIgnoreCase("events") && "json".startsWith(key(args[1])))
                return List.of("json");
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
        if (parts.length==1) return labels().stream().filter(l->l.startsWith(key(line))&&available(from,l)).toList();
        return complete(from,parts[0],Arrays.copyOfRange(parts,1,parts.length),pos);
    }
}
