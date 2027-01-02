package check.welcome;

import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.permissions.PermissionAttachment;

/** Revoke a single attachment while the first command tree is being filtered. */
final class CommandPermissionProbe implements Listener {
    private static final UUID TESTER=UUID.fromString("5bdfd81d-9077-31af-9659-2b9583d43cf0");
    private static final String SECRET="soil.secret";
    private static final String QUALIFIED_LIST="soilwelcome:list";
    private static final List<String> ADMIN=List.of("soiladmincheck","soilwelcome:soiladmincheck");
    private static final List<String> PUBLIC=List.of("list","help","soilhello","shellotest",
            "soilwelcome:soilhello","soilwelcome:shellotest");
    private final Welcome plugin;
    private final Player player;
    private PermissionAttachment grant;
    private int calls;
    private boolean revoked;

    private CommandPermissionProbe(Welcome plugin,Player player) {
        this.plugin=plugin;
        this.player=player;
    }
    private static void require(boolean ok,String detail) {
        if (!ok) throw new AssertionError("Command permission probe "+detail);
    }
    private static final class DeniedList extends Command implements PluginIdentifiableCommand {
        private final Welcome owner;
        private int executions;
        DeniedList(Welcome owner) { super("list");this.owner=owner; }
        @Override public Welcome getPlugin() { return owner; }
        @Override public boolean testPermissionSilent(CommandSender sender) { return false; }
        @Override public boolean execute(CommandSender sender,String label,String[] args) {
            executions++;
            throw new AssertionError("Denied Bukkit list executed");
        }
    }
    private static CommandMap commands() {
        // The fixture compiles against Spigot. The runtime exposes Paper's Server.getCommandMap().
        try { return (CommandMap)Server.class.getMethod("getCommandMap").invoke(Bukkit.getServer()); }
        catch (ReflectiveOperationException e) { throw new AssertionError("Missing command map",e); }
    }
    static void install(Welcome plugin) {
        require(Boolean.getBoolean("soilcheck.clicks") && Bukkit.isPrimaryThread() && !Bukkit.getOnlineMode() &&
                "127.0.0.1".equals(Bukkit.getIp()),"expected disposable loopback server");
        // Register on each enable, alongside the normal commands. Registering even briefly
        // in the event would force a second tree at tick end. Disable removes this owner.
        var map=commands();
        var denied=new DeniedList(plugin);
        require(map.getCommand("list")==null && map.getCommand(QUALIFIED_LIST)==null &&
                map.register(plugin.getName(),denied) && map.getCommand("list")==denied &&
                map.getCommand(QUALIFIED_LIST)==denied,"expected both Bukkit list bindings");
    }
    private void checkCollision() {
        var map=commands();
        require(map.getCommand("list") instanceof DeniedList denied && denied.isRegistered() &&
                denied.getPlugin()==plugin && map.getCommand(QUALIFIED_LIST)==denied &&
                !denied.testPermissionSilent(player) && !Bukkit.dispatchCommand(player,"list") &&
                !Bukkit.dispatchCommand(player,QUALIFIED_LIST) && denied.executions==0,
                "Bukkit list must remain bound and denied");
    }
    private void witness(String detail) { plugin.getLogger().info("WITNESS command permission "+detail); }
    private void ordinarySession() {
        require(Bukkit.isPrimaryThread() && !player.isOp() && Bukkit.getPlayer(TESTER)==player &&
                player.isOnline() && !player.isOp(),"expected the same non-operator session");
    }
    static void start(Welcome plugin,Player player) {
        require(Boolean.getBoolean("soilcheck.clicks") && !Bukkit.getOnlineMode() &&
                "127.0.0.1".equals(Bukkit.getIp()) && TESTER.equals(player.getUniqueId()) &&
                "SoilTester".equals(player.getName()),"expected disposable loopback fixture");
        new CommandPermissionProbe(plugin,player).exercise();
    }
    private void revoke() {
        if (grant==null) return;
        player.removeAttachment(grant);
        grant=null;
    }
    private void exercise() {
        ordinarySession();
        var command=plugin.getCommand(ADMIN.get(0));
        require(command!=null && command==Bukkit.getPluginCommand(ADMIN.get(1)) && SECRET.equals(command.getPermission()) &&
                !player.hasPermission(SECRET) && !command.testPermissionSilent(player),"expected protected welcome command");
        player.sendMessage("SoilTreePerm begin");
        try {
            grant=player.addAttachment(plugin,SECRET,true);
            require(grant!=null && player.hasPermission(SECRET) && command.testPermissionSilent(player),"temporary grant");
            ordinarySession();
            witness("granted");
            Bukkit.getPluginManager().registerEvents(this,plugin);
            player.updateCommands();
            require(calls==1 && revoked && grant==null,"expected one synchronous revocation");
        } finally {
            try { HandlerList.unregisterAll(this); }
            finally { revoke(); }
        }
        for (var handler:PlayerCommandSendEvent.getHandlerList().getRegisteredListeners())
            require(handler.getListener()!=this,"listener left installed");
        ordinarySession();
        require(!player.hasPermission(SECRET) && !command.testPermissionSilent(player),"permission remained effective");
        checkCollision();
        for (var label:ADMIN) {
            require(!Bukkit.dispatchCommand(player,label),"dispatch allowed after revocation: "+label);
            witness("denied "+label);
        }
        witness("clean");
        player.sendMessage("SoilTreePerm clean");
    }

    @EventHandler public void filter(PlayerCommandSendEvent event) {
        if (event.getPlayer()!=player) return;
        require(++calls==1 && !event.isAsynchronous() && grant!=null && player.hasPermission(SECRET),"unexpected callback");
        ordinarySession();
        var roots=new TreeSet<>(event.getCommands());
        require(roots.containsAll(ADMIN) && roots.containsAll(PUBLIC) && !roots.contains(QUALIFIED_LIST),
                "expected authorized roots, public roots and only the native list");
        witness("roots "+String.join(" ",roots));
        checkCollision();
        witness("collision denied list "+QUALIFIED_LIST);
        // Never edit getCommands() or send a second tree. The bridge must recheck both labels.
        var original=grant;
        revoke();
        ordinarySession();
        require(!player.hasPermission(SECRET) && player.getEffectivePermissions().stream()
                .noneMatch(info->info.getAttachment()==original),"attachment survived removal");
        witness("revoked");
        player.sendMessage("SoilTreePerm revoked");
        revoked=true;
    }
}
