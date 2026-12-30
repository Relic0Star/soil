package dev.soil.runtime;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.*;
import java.util.logging.*;
import org.bukkit.event.*;
import org.bukkit.plugin.*;

/** Run the real listener scanner and HandlerList without a game or a plugin directory. */
final class EventRegistrationTest extends Events {
    private final Logger logger=Logger.getAnonymousLogger();
    private final Plugin plugin=PluginAccess.proxy(Plugin.class,"EventFixture",(proxy,method,args)->switch(method.getName()) {
        case "getName" -> "EventFixture";
        case "getLogger" -> logger;
        case "isEnabled" -> true;
        default -> throw new AssertionError(method);
    });
    boolean primary() { return true; }
    public Plugin getPlugin(String name) { return plugin.getName().equals(name) ? plugin : null; }
    public Plugin[] getPlugins() { return new Plugin[]{plugin}; }
    public boolean isPluginEnabled(String name) { return getPlugin(name)!=null; }
    public boolean isPluginEnabled(Plugin p) { return p==plugin; }
    public boolean isTransitiveDependency(PluginMeta child,PluginMeta parent) { throw new AssertionError(); }
    public void enablePlugin(Plugin p) { throw new AssertionError(); }
    public void disablePlugin(Plugin p) { throw new AssertionError(); }
    public void disablePlugins() { throw new AssertionError(); }

    private static class Shared extends Event implements Cancellable {
        private static final HandlerList handlers=new HandlerList();
        private static HandlerList getHandlerList() { return handlers; }
        public HandlerList getHandlers() { return handlers; }
        private boolean cancelled;
        public boolean isCancelled() { return cancelled; }
        public void setCancelled(boolean value) { cancelled=value; }
    }
    private static final class Child extends Shared {}
    private static final class Sibling extends Shared {}
    private static final class Separate extends Shared {
        private static final HandlerList handlers=new HandlerList();
        static HandlerList getHandlerList() { return handlers; }
        @Override public HandlerList getHandlers() { return handlers; }
    }
    private static final class InstanceAccessor extends Shared {
        HandlerList getHandlerList() { return Shared.handlers; }
    }
    private static final class WrongReturn extends Shared {
        static String getHandlerList() { return "invalid"; }
    }
    private static final class NullList extends Shared {
        static HandlerList getHandlerList() { return null; }
    }
    private static final class Failing extends Shared {
        static HandlerList getHandlerList() { throw new IllegalStateException("accessor failed"); }
    }
    private static final class Rejecting extends Shared {
        private static final HandlerList handlers=new HandlerList() {
            @Override public synchronized void register(RegisteredListener listener) {
                super.register(listener);
                throw new IllegalStateException("registration failed");
            }
        };
        static HandlerList getHandlerList() { return handlers; }
        @Override public HandlerList getHandlers() { return handlers; }
    }
    private static final class NotAnEvent {
        public static HandlerList getHandlerList() { throw new AssertionError("unrelated class was scanned"); }
    }
    private final List<String> seen=new ArrayList<>();
    private final class Annotated implements Listener {
        @EventHandler(priority=EventPriority.LOWEST)
        private void base(Shared e) { seen.add("base"); }
        @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true)
        private void child(Child e) { seen.add("child"); }
    }
    public static final class OptionalListener implements Listener {
        @EventHandler public void first(Shared e) {}
        @EventHandler private void optional(Child e) {}
    }
    private void missingOptionalEvent(Class<? extends Event> unavailable) throws Exception {
        // Define a real listener without its event class. Resolving its method
        // signatures must fail during discovery, before any handler is added.
        String name=OptionalListener.class.getName(),missing=unavailable.getName();
        byte[] bytes;
        try (var in=OptionalListener.class.getResourceAsStream("/"+name.replace('.','/')+".class")) {
            bytes=Objects.requireNonNull(in).readAllBytes();
        }
        Listener listener=new ClassLoader(getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String type,boolean resolve) throws ClassNotFoundException {
                if (type.equals(missing)) throw new ClassNotFoundException(type);
                return super.loadClass(type,resolve);
            }
            Listener create() throws ReflectiveOperationException {
                return (Listener)defineClass(name,bytes,0,bytes.length).getConstructor().newInstance();
            }
        }.create();
        var records=new ArrayList<LogRecord>();
        var capture=new Handler() {
            public void publish(LogRecord record) { records.add(record); }
            public void flush() {}
            public void close() {}
        };
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(capture);
        try { registerEvents(listener,plugin); }
        finally {
            logger.removeHandler(capture);
            logger.setUseParentHandlers(true);
        }
        require(records.size()==1 && records.get(0).getLevel()==Level.SEVERE &&
                records.get(0).getMessage().contains(name) && records.get(0).getMessage().contains(plugin.getName()) &&
                records.get(0).getThrown() instanceof NoClassDefFoundError failure &&
                failure.getMessage().replace('/','.').equals(missing),"missing optional event not diagnosed");
        require(Shared.handlers.getRegisteredListeners().length==0,"missing dependency left handlers behind");
    }
    private void invalidRegistrations(Listener listener) {
        EventExecutor executor=(l,e)->{};
        var loader=new SoilLoader();
        for (Runnable registration:List.<Runnable>of(
                ()->registerEvent(null,listener,EventPriority.NORMAL,executor,plugin),
                ()->registerEvent(Child.class,null,EventPriority.NORMAL,executor,plugin),
                ()->registerEvent(Child.class,listener,null,executor,plugin),
                ()->registerEvent(Child.class,listener,EventPriority.NORMAL,null,plugin,true),
                ()->registerEvent(Child.class,listener,EventPriority.NORMAL,executor,null),
                ()->registerEvents(null,plugin),()->registerEvents(listener,null),
                ()->loader.createRegisteredListeners(null,plugin),()->loader.createRegisteredListeners(listener,null))) {
            try {
                registration.run();
                throw new AssertionError("null registration accepted");
            } catch (IllegalArgumentException expected) {
                require(Shared.handlers.getRegisteredListeners().length==0,"null registration leaked a listener");
            }
        }
    }
    private int checks;
    private void require(boolean ok,String reason) {
        if (!ok) throw new AssertionError(reason);
        checks++;
    }
    private void fire(Event event,String... expected) {
        seen.clear();
        callEvent(event);
        require(seen.equals(List.of(expected)),event.getEventName()+" delivered to "+seen);
    }
    private void failedBatch() {
        // SoilLoader visits public methods before private declarations. This
        // forces the valid type first regardless of reflection's method order.
        var badAccessor=new Listener() {
            @EventHandler public void first(Shared e) { seen.add("leaked"); }
            @EventHandler private void second(Failing e) {}
        };
        try {
            registerEvents(badAccessor,plugin);
            throw new AssertionError("Accepted failing accessor");
        } catch (IllegalPluginAccessException expected) {
            require(expected.getCause() instanceof IllegalStateException,"lost batch accessor failure");
        }
        fire(new Shared());

        var rejected=new Listener() {
            @EventHandler public void first(Shared e) { seen.add("leaked"); }
            @EventHandler private void second(Rejecting e) { seen.add("rejected"); }
        };
        registerEvent(Shared.class,rejected,EventPriority.NORMAL,(l,e)->seen.add("existing"),plugin);
        try {
            registerEvents(rejected,plugin);
            throw new AssertionError("Accepted failing registration");
        } catch (IllegalStateException expected) {
            require("registration failed".equals(expected.getMessage()),"lost registration failure");
        }
        fire(new Shared(),"existing");
        fire(new Rejecting());
        try {
            registerEvent(Rejecting.class,rejected,EventPriority.NORMAL,(l,e)->seen.add("dynamic leak"),plugin);
            throw new AssertionError("Accepted failing dynamic registration");
        } catch (IllegalStateException expected) {
            require("registration failed".equals(expected.getMessage()),"lost dynamic registration failure");
        }
        fire(new Rejecting());
        fire(new Shared(),"existing");
        HandlerList.unregisterAll(rejected);
    }
    private void run() throws Exception {
        var annotated=new Annotated();
        var dynamic=new Listener(){};
        missingOptionalEvent(Shared.class);
        missingOptionalEvent(Child.class);
        invalidRegistrations(dynamic);
        failedBatch();
        registerEvents(annotated,plugin);
        EventExecutor cancel=(target,event)->{seen.add("cancel");((Child)event).setCancelled(true);};
        registerEvent(Child.class,dynamic,EventPriority.LOW,cancel,plugin);
        registerEvent(Child.class,dynamic,EventPriority.NORMAL,(l,e)->seen.add("active"),plugin,true);
        registerEvent(Separate.class,dynamic,EventPriority.NORMAL,(l,e)->seen.add("separate"),plugin);
        fire(new Shared(),"base");
        fire(new Sibling(),"base");
        fire(new Child(),"base","cancel");
        fire(new Separate(),"separate");
        require(Arrays.stream(Shared.handlers.getRegisteredListeners()).anyMatch(r->r.getExecutor()==cancel),
                "dynamic executor identity lost");
        HandlerList.unregisterAll(dynamic);
        fire(new Child(),"base","child");
        fire(new Separate());
        registerEvent(Child.class,dynamic,EventPriority.MONITOR,(l,e)->seen.add("again"),plugin);
        fire(new Child(),"base","child","again");
        HandlerList.unregisterAll(annotated);
        fire(new Child(),"again");
        fire(new Sibling());
        for (var malformed:List.of(Event.class,InstanceAccessor.class,WrongReturn.class,NullList.class)) {
            try {
                registerEvent(malformed,dynamic,EventPriority.NORMAL,(l,e)->seen.add("invalid"),plugin);
                throw new AssertionError("Accepted "+malformed);
            } catch (IllegalPluginAccessException expected) {
                require(expected.getMessage().contains(malformed.getName()),"missing event name");
            }
        }
        try {
            registerEvent(Failing.class,dynamic,EventPriority.NORMAL,cancel,plugin);
            throw new AssertionError("Failed accessor fell back to parent");
        } catch (IllegalPluginAccessException expected) {
            require(expected.getCause() instanceof IllegalStateException,"lost accessor failure");
        }
        // Plugins using reflection can pass an unchecked Class to registerEvent.
        @SuppressWarnings("unchecked") var foreign=(Class<? extends Event>)(Class<?>)NotAnEvent.class;
        try {
            registerEvent(foreign,dynamic,EventPriority.NORMAL,cancel,plugin);
            throw new AssertionError("Registered an unrelated class");
        } catch (IllegalPluginAccessException expected) {
            require(expected.getCause()==null,"unrelated class was inspected");
        }
        require(Shared.handlers.getRegisteredListeners().length==1,"malformed event leaked into parent list");
        HandlerList.unregisterAll(plugin);
        fire(new Child());
    }
    public static void main(String[] args) throws Exception {
        var test=new EventRegistrationTest();
        try { test.run(); }
        finally { HandlerList.unregisterAll(test.plugin); }
        System.out.println("PASS "+test.checks+" event registration and cancellation checks");
    }
}
