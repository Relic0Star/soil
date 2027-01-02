package dev.soil.runtime;

import dev.soil.contract.Bridge.*;
import java.nio.file.*;
import java.util.*;
import org.bukkit.Bukkit;

/**
 * Optional, manual API probe. Only pass trusted, unmodified JARs. This invokes real Java code.
 * Successful startup here is not a substitute for a dedicated Forge session.
 */
public final class ProbePlugins {
    public static void main(String[] args) throws Exception {
        if (args.length<2) throw new IllegalArgumentException("ProbePlugins <output> <plugin.jar>...");
        var dir=Files.createTempDirectory(Path.of(args[0]),"probe-");
        Files.createDirectory(dir.resolve("plugins"));
        for (int i=1;i<args.length;i++) {
            var file=Path.of(args[i]).toRealPath();
            Files.copy(file,dir.resolve("plugins").resolve(file.getFileName()));
        }
        System.out.println("PROBE "+dir);
        var host=new BridgeTest(dir);
        var plugin=new PluginRuntime();
        try {
            plugin.start(host);
            plugin.ready();
            plugin.status().forEach(s->System.out.println("STATUS "+s));
            System.out.println("LABELS "+plugin.labels());
            var ip=java.net.InetAddress.getLoopbackAddress();
            var reason=java.util.concurrent.CompletableFuture.supplyAsync(()->plugin.preLogin(host.user,"SoilTester",ip)).get();
            if (reason!=null || plugin.login(host.user,ip)!=null) throw new IllegalStateException("Login denied "+reason);
            plugin.joined(host.user);
            for (int i=0;i<40;i++) { host.cycle(plugin);Thread.sleep(5); }
            var player=new Sender(host.user,host.messages::add,false);
            var console=new Sender(null,host.messages::add,true);
            for(String cmd:List.of("papi version","papi list","papi parse SoilTester Hello-%player_name%",
                    "vault-info","lp info","lp user SoilTester info","cjm help")) {
                String[] parts=cmd.split(" ");
                if (!plugin.labels().contains(parts[0])) continue;
                System.out.println("COMMAND "+cmd+" console="+plugin.command(console,parts[0],
                        Arrays.copyOfRange(parts,1,parts.length))+" user="+plugin.allowed(host.user,false,parts[0]));
            }
            if (plugin.labels().contains("papi")) plugin.command(player,"papi",new String[]{"version"});
            for (int i=0;i<80;i++) { host.cycle(plugin);Thread.sleep(5); }
            plugin.quit(host.user);
            System.out.println("SERVICES "+Bukkit.getServicesManager().getKnownServices());
            host.messages.forEach(s->System.out.println("RESULT "+s));
        } finally { plugin.close(); }
        System.out.println("PROBE CLOSED");
        Thread.getAllStackTraces().forEach((thread,frames)->{
            if (thread.isDaemon() || thread==Thread.currentThread()) return;
            System.out.println("LIVE "+thread.getName()+" "+thread.getContextClassLoader());
            for (var frame:frames) if (!frame.getClassName().startsWith("java.")) System.out.println("  "+frame);
        });
    }
}
