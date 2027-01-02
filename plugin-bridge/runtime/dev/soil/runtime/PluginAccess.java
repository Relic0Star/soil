package dev.soil.runtime;

import java.lang.reflect.*;
import java.util.concurrent.Callable;
import java.util.logging.*;
import org.bukkit.plugin.Plugin;

/** Always restore the previous context loader, including nested service and event calls. */
final class PluginAccess {
    static final Logger LOG=Logger.getLogger("SoilPlugins");
    private PluginAccess() {}
    static <T> T call(ClassLoader loader, Callable<T> action) throws Exception {
        Thread thread=Thread.currentThread();
        ClassLoader previous=thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(loader);
            return action.call();
        } finally { thread.setContextClassLoader(previous); }
    }
    static <T> T call(Plugin plugin, Callable<T> action) throws Exception {
        return call(plugin.getClass().getClassLoader(),action);
    }
    static Throwable root(Throwable t) {
        while ((t instanceof InvocationTargetException || t instanceof ExceptionInInitializerError ||
                t instanceof java.util.concurrent.CompletionException || t instanceof org.bukkit.event.EventException)
                && t.getCause()!=null && t.getCause()!=t) t=t.getCause();
        return t;
    }
    static void fatal(Throwable t) {
        if (root(t) instanceof VirtualMachineError fatal) throw fatal;
        if (root(t) instanceof ThreadDeath death) throw death;
    }
    static void error(String phase,Throwable t) {
        fatal(t);
        LOG.log(Level.SEVERE,phase+": "+root(t),t);
    }
    static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try { return method.invoke(target,args); }
        catch (InvocationTargetException e) { throw e.getCause(); }
    }
    @FunctionalInterface interface Adapter {
        Object call(Object proxy,Method method,Object[] args) throws Throwable;
    }
    static <T> T proxy(Class<T> type,String description,Adapter adapter) {
        return type.cast(Proxy.newProxyInstance(PluginAccess.class.getClassLoader(),new Class<?>[]{type},
            (target,method,args) -> {
                if (method.getDeclaringClass()==Object.class) {
                    return switch(method.getName()) {
                        case "equals" -> target==args[0];
                        case "hashCode" -> System.identityHashCode(target);
                        default -> description;
                    };
                }
                return adapter.call(target,method,args==null ? EMPTY : args);
            }));
    }
    private static final Object[] EMPTY={};
    static Object fallback(Object target,Method method,Object[] args) throws Throwable {
        if (method.isDefault()) return InvocationHandler.invokeDefault(target,method,args);
        throw new UnsupportedOperationException("Soil does not implement "+method.toGenericString());
    }
}
