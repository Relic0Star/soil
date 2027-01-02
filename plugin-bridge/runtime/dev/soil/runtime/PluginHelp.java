package dev.soil.runtime;

import java.util.*;
import org.bukkit.command.*;
import org.bukkit.help.*;
import org.bukkit.plugin.Plugin;

final class PluginHelp implements HelpMap {
    private final Map<String,HelpTopic> topics=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<Class<?>,HelpTopicFactory<?>> factories=new LinkedHashMap<>();
    private final Map<Object,Plugin> owners=new IdentityHashMap<>();
    private final Map<HelpTopic,Command> generated=new IdentityHashMap<>();
    static Plugin currentPlugin() {
        var loader=Thread.currentThread().getContextClassLoader();
        return loader instanceof ExtensionLoader p ? p.getPlugin() : null;
    }
    private boolean active(HelpTopic topic) {
        var command=generated.get(topic);
        return command==null || command.isRegistered();
    }
    public HelpTopic getHelpTopic(String name) {
        var topic=topics.get(name);
        return active(topic) ? topic : null;
    }
    public Collection<HelpTopic> getHelpTopics() { return topics.values().stream().filter(this::active).toList(); }
    public void addTopic(HelpTopic topic) {
        if (topics.putIfAbsent(topic.getName(),topic)==null) owners.put(topic,currentPlugin());
    }
    public void clear() { topics.clear();generated.clear();owners.keySet().removeIf(HelpTopic.class::isInstance); }
    public void registerHelpTopicFactory(Class<?> type,HelpTopicFactory<?> factory) {
        if (!Command.class.isAssignableFrom(type) && !CommandExecutor.class.isAssignableFrom(type))
            throw new IllegalArgumentException("Expected a Command or CommandExecutor");
        factories.put(type,factory);
        owners.put(factory,currentPlugin());
    }
    public List<String> getIgnoredPlugins() { return List.of(); }
    @SuppressWarnings("unchecked")
    void add(Command command,Plugin plugin) {
        HelpTopic result=null;
        boolean handled=false;
        for(var e:factories.entrySet()) {
            if (e.getKey().isInstance(command) || (command instanceof PluginCommand pc && e.getKey().isInstance(pc.getExecutor()))) {
                result=((HelpTopicFactory<Command>)e.getValue()).createTopic(command);
                handled=true;
                break;
            }
        }
        if (!handled) result=new GenericCommandHelpTopic(command);
        if (result!=null && topics.putIfAbsent(result.getName(),result)==null) {
            owners.put(result,plugin);
            generated.put(result,command);
        }
    }
    void retire(Set<Command> commands) {
        topics.values().removeIf(t->{
            var command=generated.get(t);
            if (command==null || !commands.contains(command)) return false;
            generated.remove(t);
            owners.remove(t);
            return true;
        });
    }
    void remove(Plugin p) {
        generated.keySet().removeIf(t->owners.get(t)==p);
        topics.values().removeIf(t->owners.get(t)==p);
        factories.values().removeIf(f->owners.get(f)==p);
        owners.values().removeIf(v->v==p);
    }
}
