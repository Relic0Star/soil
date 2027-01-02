package dev.soil.runtime;

import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.plugin.Plugin;

/**
 * AuthMe owns accounts, validation and persistent state. A positive login belongs
 * to one live Player instance. A delayed event from a previous connection cannot
 * unlock a new connection with the same name or UUID.
 */
final class Authentication {
    private final PluginRuntime runtime;
    private final Plugin plugin;
    private final Object api;
    private final Method authenticated,unrestricted,loginPlayer,logoutPlayer;
    private final Class<?> login,logout;
    private final Set<Player> approved=ConcurrentHashMap.newKeySet();
    private final AtomicBoolean broken=new AtomicBoolean();
    Authentication(PluginRuntime runtime,Plugin plugin) throws ReflectiveOperationException {
        this.runtime=runtime;
        this.plugin=Objects.requireNonNull(plugin);
        var loader=plugin.getClass().getClassLoader();
        var type=Class.forName("fr.xephi.authme.api.v3.AuthMeApi",true,loader);
        api=Objects.requireNonNull(type.getMethod("getInstance").invoke(null),"AuthMe API unavailable");
        authenticated=type.getMethod("isAuthenticated",Player.class);
        unrestricted=type.getMethod("isUnrestricted",Player.class);
        login=loader.loadClass("fr.xephi.authme.events.LoginEvent");
        logout=loader.loadClass("fr.xephi.authme.events.LogoutEvent");
        loginPlayer=login.getMethod("getPlayer");
        logoutPlayer=logout.getMethod("getPlayer");
        prepareRegistrations(plugin,loader);
    }
    // Both pinned AuthMe builds resolve RegistrationMethod executors lazily through
    // the same injector. Simultaneous first registrations can race in register().
    // Create these services once on the owner thread, before admitting players.
    // Keep AuthMe's executor instances, async processing and storage unchanged.
    private static void prepareRegistrations(Plugin plugin,ClassLoader loader) throws ReflectiveOperationException {
        var field=plugin.getClass().getDeclaredField("injector");
        if (!field.trySetAccessible()) throw new IllegalAccessException("AuthMe injector unavailable");
        var injector=Objects.requireNonNull(field.get(plugin),"AuthMe injector unavailable");
        var singleton=field.getType().getMethod("getSingleton",Class.class);
        var kind=loader.loadClass("fr.xephi.authme.process.register.executors.RegistrationMethod");
        var executor=kind.getMethod("getExecutorClass");
        for (String name:List.of("PASSWORD_REGISTRATION","TWO_FACTOR_REGISTRATION","EMAIL_REGISTRATION","API_REGISTRATION")) {
            var method=kind.getField(name).get(null);
            var type=(Class<?>)executor.invoke(method);
            if (!type.isInstance(singleton.invoke(injector,type)))
                throw new IllegalStateException("Missing AuthMe registration service "+name);
        }
        PluginAccess.LOG.info("AuthMe registration services ready");
    }
    private void fail(Throwable reason) {
        if (broken.compareAndSet(false,true))
            PluginAccess.LOG.severe("AuthMe state unavailable. Blocking player actions until restart ("+
                    reason.getClass().getSimpleName()+")");
    }
    boolean ready() { return !broken.get() && plugin.isEnabled(); }
    boolean reader() { return ready() && Thread.currentThread().getContextClassLoader()==plugin.getClass().getClassLoader(); }
    void entered(Player player) {
        approved.remove(player);
        runtime.api.loginSnapshot(player,true);
        try {
            if (ready() && Boolean.TRUE.equals(unrestricted.invoke(api,player))) approved.add(player);
        } catch (ReflectiveOperationException | RuntimeException e) { fail(e); }
    }
    void event(Event event) {
        if (event.getClass()!=login && event.getClass()!=logout) return;
        try {
            boolean entering=event.getClass()==login;
            var player=(Player)(entering ? loginPlayer : logoutPlayer).invoke(event);
            if (player==null || runtime.api.current(player.getUniqueId())!=player) return;
            if (entering && ready() && Boolean.TRUE.equals(authenticated.invoke(api,player))) approved.add(player);
            else approved.remove(player);
            runtime.api.loginSnapshot(player,!approved.contains(player));
            // The pre-login gate discards hotbar packets before the server
            // thread sees them. A window content packet does not reset the
            // client's local selection. Never replay the rejected request.
            if (entering && approved.contains(player)) runtime.host.syncSelection(player.getUniqueId());
            runtime.host.inventorySync(player.getUniqueId());
            // AuthMe can update its cache before the synchronous event. Queue
            // both transitions after admission, even if locked() already changed.
            runtime.host.queueCommands(player.getUniqueId());
        } catch (ReflectiveOperationException | RuntimeException e) { fail(e); }
    }
    void left(Player player) { approved.remove(player); }
    boolean locked(UUID id) {
        if (!ready()) return true;
        var player=runtime.api.current(id);
        if (player==null || !approved.contains(player)) return true;
        try {
            return !Boolean.TRUE.equals(authenticated.invoke(api,player)) &&
                   !Boolean.TRUE.equals(unrestricted.invoke(api,player));
        } catch (ReflectiveOperationException | RuntimeException e) { fail(e);return true; }
    }
    boolean command(String line) {
        int end=line.indexOf(' ');
        String label=(end<0 ? line : line.substring(0,end)).toLowerCase(Locale.ROOT);
        return ready() && runtime.commands.authenticationCommand(plugin,label);
    }
}
