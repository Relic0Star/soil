package dev.soil.runtime;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.BiConsumer;

/** Resolve the whole graph before opening a plugin. File system enumeration order is irrelevant. */
final class PluginGraph {
    private PluginGraph() {}
    static List<Descriptor> resolve(Path dir,BiConsumer<String,String> reject) throws IOException {
        return resolve(dir,reject,()->{});
    }
    static List<Descriptor> resolve(Path dir,BiConsumer<String,String> reject,Runnable requireAuth) throws IOException {
        var scanned=new ArrayList<Descriptor>();
        try(var paths=Files.list(dir)) {
            for(var file:paths.filter(p->Descriptor.key(p.getFileName().toString()).endsWith(".jar")).sorted().toList()) {
                try {
                    var d=Descriptor.read(file);
                    // Record the login provider before graph validation can remove a duplicate or blocked node.
                    if (d.key().equals("authme")) requireAuth.run();
                    var data=dir.resolve(d.name());
                    if (Files.exists(data,LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(data,LinkOption.NOFOLLOW_LINKS))
                        throw new IOException("Plugin data must be a regular directory");
                    scanned.add(d);
                } catch (Throwable e) {
                    PluginAccess.fatal(e);
                    String fileName=file.getFileName().toString();
                    if (Descriptor.key(fileName).matches("authme(?:-[0-9].*)?[.]jar")) requireAuth.run();
                    reject.accept(fileName,PluginAccess.root(e).toString());
                }
            }
        }
        scanned.sort(Comparator.comparing((Descriptor d)->!d.early()).thenComparing(Descriptor::key));
        var providers=new HashMap<String,Descriptor>();
        var conflicts=new HashSet<Descriptor>();
        for (var d:scanned) {
            var names=new TreeSet<>(d.aliases());
            names.add(d.key());
            for(var key:names) {
                var other=providers.putIfAbsent(key,d);
                if (other!=null && other!=d) { conflicts.add(other);conflicts.add(d); }
            }
        }
        scanned.removeIf(d->{
            if (!conflicts.contains(d)) return false;
            reject.accept(d.jar().getFileName().toString(),"Duplicate plugin name or provider: "+d.name());
            return true;
        });
        providers.values().removeIf(conflicts::contains);
        boolean changed;
        do {
            changed=false;
            for(var it=scanned.iterator();it.hasNext();) {
                var d=it.next();
                for (String target:new TreeSet<>(d.required())) {
                    var dep=providers.get(target);
                    if (dep!=null && dep!=d && (!d.early() || dep.early())) continue;
                    reject.accept(d.name(),dep==null ? "Missing dependency "+target :
                        dep==d ? "Self dependency" : "STARTUP requires POSTWORLD dependency "+target);
                    providers.values().removeIf(v->v==d);
                    it.remove();
                    changed=true;
                    break;
                }
            }
        } while(changed);
        var hard=new LinkedHashMap<Descriptor,Set<Descriptor>>();
        var soft=new LinkedHashMap<Descriptor,Set<Descriptor>>();
        for (var d:scanned) { hard.put(d,new HashSet<>());soft.put(d,new HashSet<>()); }
        for (var d:scanned) {
            for (var name:d.after()) {
                var other=providers.get(name);
                if (other!=null && other!=d && !(d.early() && !other.early()))
                    (d.required().contains(name) ? hard : soft).get(d).add(other);
            }
            for (var name:d.before()) {
                var other=providers.get(name);
                if (other!=null && other!=d && !(!d.early() && other.early()))
                    (d.required().contains(name) ? hard : soft).get(other).add(d);
            }
        }
        var result=new ArrayList<Descriptor>();
        while(!hard.isEmpty()) {
            Descriptor next=null;
            for(var entry:hard.entrySet()) {
                if (!entry.getValue().isEmpty()) continue;
                if (next==null) next=entry.getKey();
                if (soft.get(entry.getKey()).isEmpty()) { next=entry.getKey();break; }
            }
            if (next==null) {
                for (var d:hard.keySet()) reject.accept(d.name(),"Dependency cycle or blocked by a dependency cycle");
                break;
            }
            if (!soft.get(next).isEmpty()) PluginAccess.LOG.warning("Ignoring soft dependency cycle at "+next.name());
            result.add(next);
            hard.remove(next);
            soft.remove(next);
            for (var edges:hard.values()) edges.remove(next);
            for (var edges:soft.values()) edges.remove(next);
        }
        return result;
    }
}
