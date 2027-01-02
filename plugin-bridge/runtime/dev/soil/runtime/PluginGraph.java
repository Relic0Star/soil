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
        return resolveDescriptors(scanned,reject);
    }

    private static List<Descriptor> resolveDescriptors(List<Descriptor> scanned,BiConsumer<String,String> reject) {
        scanned.sort(Comparator.comparing((Descriptor d)->!d.early()).thenComparing(Descriptor::key));
        var nodes=new ArrayList<Node>();
        var providers=new HashMap<String,Node>();
        var conflicts=new HashSet<Node>();
        for (var d:scanned) {
            var node=new Node(d,nodes.size());
            nodes.add(node);
            var names=new TreeSet<>(d.aliases());
            names.add(d.key());
            for(var key:names) {
                var other=providers.putIfAbsent(key,node);
                if (other!=null) { conflicts.add(other);conflicts.add(node); }
            }
        }
        nodes.removeIf(node->{
            if (!conflicts.contains(node)) return false;
            var d=node.info;
            reject.accept(d.jar().getFileName().toString(),"Duplicate plugin name or provider: "+d.name());
            return true;
        });
        providers.values().removeIf(conflicts::contains);
        for (var node:nodes) {
            var d=node.info;
            for (String target:new TreeSet<>(d.required())) {
                var dep=providers.get(target);
                if (dep==null || dep==node || (d.early() && !dep.info.early())) {
                    node.failure=dep==null ? "Missing dependency "+target :
                        dep==node ? "Self dependency" : "STARTUP requires POSTWORLD dependency "+target;
                    break;
                }
                // Required presence is independent of Paper's BEFORE/AFTER load direction.
                dep.requiredBy.putIfAbsent(node,target);
            }
        }
        discardFailures(nodes,reject);
        for (var node:nodes) {
            var d=node.info;
            for (var name:d.after()) {
                var other=providers.get(name);
                if (other!=null && other.failure==null && other!=node && !(d.early() && !other.info.early()))
                    (d.required().contains(name) ? node.hard : node.soft).add(other);
            }
            for (var name:d.before()) {
                var other=providers.get(name);
                // Bukkit loadbefore is always a hint. Only Paper can require a reverse edge.
                if (other!=null && other.failure==null && other!=node && !(!d.early() && other.info.early()))
                    (d.paper() && d.required().contains(name) ? other.hard : other.soft).add(node);
            }
        }
        return order(nodes,reject);
    }

    private static final class Node {
        final Descriptor info;
        final int rank;
        final Map<Node,String> requiredBy=new LinkedHashMap<>();
        final Set<Node> hard=new HashSet<>(),soft=new HashSet<>(),users=new LinkedHashSet<>();
        int component;
        boolean ordered;
        String failure;
        Node(Descriptor info,int rank) { this.info=info;this.rank=rank; }
    }

    private static void discardFailures(List<Node> nodes,BiConsumer<String,String> reject) {
        var failed=new ArrayDeque<Node>();
        for (var node:nodes) if (node.failure!=null) failed.add(node);
        while (!failed.isEmpty()) {
            var node=failed.remove();
            reject.accept(node.info.name(),node.failure);
            node.requiredBy.forEach((user,name)->{
                if (user.failure==null) {
                    user.failure="Missing dependency "+name;
                    failed.add(user);
                }
            });
        }
        nodes.removeIf(node->node.failure!=null);
    }

    // An ordering edge can point from a Paper client to its provider. Only
    // cycle members failed here. Propagate via requiredBy, not load order.
    private static void discardHardCycles(List<Node> nodes,BiConsumer<String,String> reject) {
        for (var node:nodes) for (var dep:node.hard) dep.users.add(node);
        components(nodes,false);
        for (var node:nodes) for (var dep:node.hard) {
            if (dep.component==node.component) {
                node.failure="Dependency cycle";
                break;
            }
        }
        discardFailures(nodes,reject);
        for (var node:nodes) {
            node.users.removeIf(dep->dep.failure!=null);
            node.hard.removeIf(dep->dep.failure!=null);
            node.soft.removeIf(dep->dep.failure!=null);
        }
    }

    private static List<Descriptor> order(List<Node> nodes,BiConsumer<String,String> reject) {
        discardHardCycles(nodes,reject);
        for (var node:nodes) for (var dep:node.soft) dep.users.add(node);
        // Break a soft cycle in the current phase before advancing to POSTWORLD.
        var phase=Comparator.comparing((Node n)->!n.info.early());
        var rank=Comparator.comparingInt((Node n)->n.rank);
        var ready=new TreeSet<>(rank);
        var optional=new TreeSet<>(phase.thenComparingInt(n->n.component).thenComparing(rank));
        components(nodes,true);
        for (var node:nodes) if (node.hard.isEmpty()) (node.soft.isEmpty()?ready:optional).add(node);
        var sorted=new ArrayList<Descriptor>();
        while (!ready.isEmpty() || !optional.isEmpty()) {
            boolean stalled=ready.isEmpty() || (!optional.isEmpty() && phase.compare(optional.first(),ready.first())<0);
            var next=stalled?optional.pollFirst():ready.pollFirst();
            if (!next.soft.isEmpty()) PluginAccess.LOG.warning("Ignoring soft dependency cycle at "+next.info.name());
            sorted.add(next.info);
            next.ordered=true;
            for (var user:next.users) {
                if (user.ordered) continue;
                user.hard.remove(next);
                user.soft.remove(next);
                if (!user.hard.isEmpty()) continue;
                if (user.soft.isEmpty()) {
                    optional.remove(user);
                    ready.add(user);
                } else optional.add(user);
            }
        }
        return sorted;
    }

    // Iterative Kosaraju. Dependents are linked in stable phase/name order.
    // A consumer outside a cycle must never win the tie just because its name
    // sorts before the mutually dependent providers. Visit each edge twice.
    private static void components(List<Node> nodes,boolean includeSoft) {
        record Visit(Node node,Iterator<Node> users) {}
        for (var node:nodes) node.component=0;
        var seen=new HashSet<Node>();
        var finish=new ArrayDeque<Node>();
        var path=new ArrayDeque<Visit>();
        for (int i=nodes.size()-1;i>=0;i--) {
            var root=nodes.get(i);
            if (!seen.add(root)) continue;
            path.push(new Visit(root,root.users.iterator()));
            while (!path.isEmpty()) {
                var top=path.peek();
                if (!top.users().hasNext()) finish.push(path.pop().node());
                else {
                    var user=top.users().next();
                    if (seen.add(user)) path.push(new Visit(user,user.users.iterator()));
                }
            }
        }
        int id=0;
        var work=new ArrayDeque<Node>();
        for (var root:finish) {
            if (root.component!=0) continue;
            root.component=++id;
            work.add(root);
            while (!work.isEmpty()) {
                var node=work.remove();
                var groups=includeSoft ? List.of(node.hard,node.soft) : List.of(node.hard);
                for (var edges:groups) for (var dep:edges) {
                    if (dep.component!=0) continue;
                    dep.component=id;
                    work.add(dep);
                }
            }
        }
    }
}
