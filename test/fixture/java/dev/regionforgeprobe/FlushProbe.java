package dev.regionforgeprobe;

import dev.regionforge.core.FlushGroup;
import dev.regionforge.mixin.PendingStoreAccess;
import dev.regionforge.runtime.ChunkFlush;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.storage.LevelResource;

/** Synthetic mailbox with its own region files. Never use the world's cache or writer pool. */
final class FlushProbe {
    private record Pending(CompoundTag regionforge$data, CompletableFuture<Void> regionforge$result)
            implements PendingStoreAccess {
        Pending(ChunkPos pos, CompletableFuture<Void> reply) {
            this(new CompoundTag(),reply);
            regionforge$data.putInt("xPos",pos.x);
            regionforge$data.putInt("zPos",pos.z);
            regionforge$data.putString("Status","minecraft:full");
        }
    }

    private static final class ForeignPos extends ChunkPos {
        boolean armed, called;
        ForeignPos(int x) { super(x,0); }
        @Override public int hashCode() {
            if (!armed) return super.hashCode();
            called = true;
            throw new AssertionError("foreign hashCode");
        }
    }

    private static final class ForeignFuture extends CompletableFuture<Void> {
        boolean called;
        @Override public boolean isDone() {
            called = true;
            throw new AssertionError("foreign isDone");
        }
        boolean completed() { return super.isDone(); }
    }

    private static void pair(RegionFileStorage storage, FlushGroup pool, ChunkPos second,
                             CompletableFuture<Void> a, CompletableFuture<Void> b, boolean control) {
        var first = new ChunkPos(0,0);
        var left = new Pending(first,a);
        var right = new Pending(second,b);
        var queue = new LinkedHashMap<ChunkPos,Pending>();
        queue.put(first,left);
        queue.put(second,right);
        if (second instanceof ForeignPos pos) pos.armed = true;
        var entries = queue.entrySet().iterator();
        boolean claimed;
        try {
            claimed = ChunkFlush.drain(storage,queue,pool);
        } catch (AssertionError failure) {
            var remaining = queue.size()==1 ? queue.entrySet().iterator().next() : null;
            throw new AssertionError(failure.getMessage() + " remaining=" + queue.size()
                    + " onlySecond=" + (remaining!=null && remaining.getKey()==second && remaining.getValue()==right)
                    + " firstDone=" + a.isDone() + " secondDone=" + (b instanceof ForeignFuture f ? f.completed() : b.isDone()),failure);
        }
        if (control) {
            if (!claimed || !queue.isEmpty() || !a.isDone() || !b.isDone())
                throw new AssertionError("ordinary pair not completed");
            a.join();
            b.join();
            return;
        }
        if (claimed) throw new AssertionError("unsafe pair claimed");
        var one = entries.next();
        var two = entries.next();
        if (queue.size()!=2 || one.getKey()!=first || one.getValue()!=left
                || two.getKey()!=second || two.getValue()!=right) throw new AssertionError("queue changed");
        if (second instanceof ForeignPos pos && pos.called) throw new AssertionError("hashCode called");
        if (a.isDone() || (b instanceof ForeignFuture f ? f.called || f.completed() : b.isDone()))
            throw new AssertionError("future probed or completed");
    }

    private static void lateDuplicate(RegionFileStorage storage, FlushGroup pool) {
        var first = new CompletableFuture<Void>();
        var second = new CompletableFuture<Void>();
        var queue = new LinkedHashMap<ChunkPos,Pending>();
        for (int x : new int[]{0,32,64}) {
            var pos = new ChunkPos(x,0);
            queue.put(pos,new Pending(pos,x==32 ? second : first));
        }
        var entries = queue.entrySet().iterator();
        if (ChunkFlush.drain(storage,queue,pool) || queue.size()!=3 || first.isDone() || second.isDone())
            throw new AssertionError("claimed a valid prefix with a shared reply");
        for (int x : new int[]{0,32,64})
            if (entries.next().getKey().x!=x) throw new AssertionError("reordered queue");
    }

    private static void boundary(RegionFileStorage storage, FlushGroup pool, int count) {
        var owner = Thread.currentThread();
        var queue = new LinkedHashMap<ChunkPos,Pending>();
        var delivered = new ArrayList<ChunkPos>();
        for (int i=0;i<count;i++) {
            var pos = new ChunkPos(i-1,1);
            var reply = new CompletableFuture<Void>();
            reply.thenRun(()->{ if (Thread.currentThread()==owner) delivered.add(pos); });
            queue.put(pos,new Pending(pos,reply));
        }
        var expected = new ArrayList<>(queue.keySet());
        var tail = new ForeignPos(33);
        var pending = new Pending(tail,new CompletableFuture<>());
        queue.put(tail,pending);
        tail.armed = true;
        boolean full = count==FlushGroup.LIMIT;
        if (ChunkFlush.drain(storage,queue,pool)!=full || tail.called || pending.regionforge$result().isDone())
            throw new AssertionError("wrong limit or tail touched");
        var left = queue.entrySet().iterator();
        if (full) {
            if (!delivered.equals(expected)) throw new AssertionError("missing or reordered owner replies");
        } else {
            if (!delivered.isEmpty()) throw new AssertionError("rejected prefix delivered");
            for (var pos : expected) {
                var entry = left.next();
                if (entry.getKey()!=pos || entry.getValue().regionforge$result().isDone())
                    throw new AssertionError("prefix changed");
            }
        }
        var last = left.next();
        if (last.getKey()!=tail || last.getValue()!=pending || left.hasNext()) throw new AssertionError("tail changed");
    }

    static int run(MinecraftServer server) {
        var world = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        var results = Path.of("test-results");
        if (Thread.currentThread()!=server.getRunningThread() || !server.isDedicatedServer()
                || !"127.0.0.1".equals(server.getLocalIp()) || world==null
                || !world.toString().matches("rf-flushcheck-[a-z0-9-]{1,30}")
                || !Files.isRegularFile(Path.of(".regionforge-test-only"),LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(results,LinkOption.NOFOLLOW_LINKS)) return 0;
        try {
            var folder = Files.createTempDirectory(results,"flush-");
            var ctor = RegionFileStorage.class.getDeclaredConstructor(Path.class,boolean.class);
            if (!ctor.trySetAccessible()) throw new IllegalStateException("Test storage constructor unavailable");
            var ordinary = new ChunkPos(32,0);
            try (var storage = ctor.newInstance(folder,true);
                 var pool = new FlushGroup(2,Thread.currentThread().getThreadGroup())) {
                if (FlushGroup.LIMIT!=32) throw new AssertionError("unexpected flush limit");
                pair(storage,pool,new ForeignPos(32),new CompletableFuture<>(),new CompletableFuture<>(),false);
                pair(storage,pool,ordinary,new CompletableFuture<>(),new ForeignFuture(),false);
                var shared = new CompletableFuture<Void>();
                pair(storage,pool,ordinary,shared,shared,false);
                lateDuplicate(storage,pool);
                boundary(storage,pool,FlushGroup.LIMIT-1);
                try (var files = Files.list(folder)) {
                    if (files.findAny().isPresent()) throw new AssertionError("rejected batch opened a region");
                }
                pair(storage,pool,ordinary,new CompletableFuture<>(),new CompletableFuture<>(),true);
                boundary(storage,pool,FlushGroup.LIMIT);
                storage.flush();
            }
            try (var reopened = ctor.newInstance(folder,true)) {
                if (reopened.read(new ChunkPos(33,0))!=null) throw new AssertionError("tail written");
                var positions = new ArrayList<>(java.util.List.of(new ChunkPos(0,0),ordinary));
                for (int i=0;i<FlushGroup.LIMIT;i++) positions.add(new ChunkPos(i-1,1));
                for (var pos : positions)
                    if (!new Pending(pos,new CompletableFuture<>()).regionforge$data().equals(reopened.read(pos)))
                        throw new AssertionError("wrong stored chunk " + pos);
            }
            System.out.println("RF_FLUSH_CHECK_OK rejected=5 written=34 reopened=34");
            return 1;
        } catch (Exception | AssertionError failure) {
            System.out.println("RF_FLUSH_CHECK_FAILED " + failure);
            return 0;
        }
    }
}
