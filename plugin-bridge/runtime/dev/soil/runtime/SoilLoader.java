package dev.soil.runtime;

import java.io.File;
import java.lang.reflect.*;
import java.util.*;
import java.util.logging.Level;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.event.*;
import org.bukkit.plugin.*;

/** Service provider used by the Paper 1.20.1 JavaPlugin constructor. */
public final class SoilLoader implements PluginLoader {
    public Plugin loadPlugin(File file) throws InvalidPluginException {
        throw new InvalidPluginException("Soil scans plugins on server startup. Restart to change plugins.");
    }
    public PluginDescriptionFile getPluginDescription(File file) throws InvalidDescriptionException {
        try { return Descriptor.read(file.toPath()).meta(); }
        catch (Exception e) { throw new InvalidDescriptionException(e); }
    }
    public Pattern[] getPluginFileFilters() { return new Pattern[]{Pattern.compile("(?i)\\.jar$")}; }
    public void enablePlugin(Plugin plugin) { Bukkit.getPluginManager().enablePlugin(plugin); }
    public void disablePlugin(Plugin plugin) { Bukkit.getPluginManager().disablePlugin(plugin); }
    public Map<Class<? extends Event>,Set<RegisteredListener>> createRegisteredListeners(Listener listener,Plugin plugin) {
        if (plugin==null) throw new IllegalArgumentException("Plugin cannot be null");
        if (listener==null) throw new IllegalArgumentException("Listener cannot be null");
        var result=new LinkedHashMap<Class<? extends Event>,Set<RegisteredListener>>();
        Set<Method> all=new LinkedHashSet<>();
        try {
            Collections.addAll(all,listener.getClass().getMethods());
            Collections.addAll(all,listener.getClass().getDeclaredMethods());
        } catch (NoClassDefFoundError missing) {
            // A signature may refer to an absent optional plugin. Bukkit skips
            // this listener, leaving other registrations and onEnable intact.
            plugin.getLogger().log(Level.SEVERE,"Could not register listener "+listener.getClass().getName()+
                    " for "+plugin.getName()+": missing class "+missing.getMessage(),missing);
            return result;
        }
        for (Method method:all) {
            var handler=method.getAnnotation(EventHandler.class);
            if (handler==null || method.isSynthetic() || method.isBridge()) continue;
            if (method.getParameterCount()!=1 || !Event.class.isAssignableFrom(method.getParameterTypes()[0]) ||
                !method.trySetAccessible()) {
                plugin.getLogger().warning("Skipping invalid @EventHandler "+method);
                continue;
            }
            var eventType=method.getParameterTypes()[0].asSubclass(Event.class);
            EventExecutor executor=(target,event) -> {
                if (!eventType.isInstance(event)) return;
                try { method.invoke(target,event); }
                catch (InvocationTargetException ex) {
                    PluginAccess.fatal(ex.getCause());
                    throw new EventException(ex.getCause());
                } catch (ReflectiveOperationException ex) { throw new EventException(ex); }
            };
            result.computeIfAbsent(eventType,unused->new LinkedHashSet<>()).add(
                new RegisteredListener(listener,executor,handler.priority(),plugin,handler.ignoreCancelled()));
        }
        return result;
    }
}
