package dev.soil.runtime;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.Predicate;
import java.util.logging.Logger;

/**
 * The pinned Bukkit provider runs its first automatic translation refresh in
 * its own worker pool. Track only that job, never user saves or manual commands.
 * Upstream catches per-file IOExceptions and still writes lastRefresh, so publish
 * a complete set before letting it update the timestamp and reload its cache.
 */
public final class LuckPermsDownloads {
    private static final ThreadLocal<Batch> CURRENT=new ThreadLocal<>();
    private final Path repository;
    private final Set<Batch> jobs=new HashSet<>();
    private final List<Runnable> waiting=new ArrayList<>();
    private boolean ready,stopped;

    LuckPermsDownloads(Path repository) { this.repository=repository.toAbsolutePath().normalize(); }

    synchronized void open() { stopped=false; }

    // Defer only the automatic HTTP job until the worlds and plugins are ready.
    // Scheduling and execution still belong to the provider's original scheduler.
    void submit(Runnable enqueue) {
        synchronized(this) {
            if (stopped) return;
            if (!ready) { waiting.add(enqueue); return; }
        }
        enqueue.run();
    }

    void ready() {
        List<Runnable> pending;
        synchronized(this) {
            ready=true;
            pending=List.copyOf(waiting);
            waiting.clear();
        }
        for (var enqueue:pending) submit(enqueue);
    }

    synchronized Runnable wrap(Runnable job) {
        if (stopped) return ()->{};
        var batch=new Batch(repository);
        jobs.add(batch);
        return ()->{
            var parent=CURRENT.get();
            try {
                if (batch.cancelled) return;
                CURRENT.set(batch);
                job.run();
            } finally {
                if (parent==null) CURRENT.remove(); else CURRENT.set(parent);
                synchronized(this) { jobs.remove(batch); }
                batch.discard();
            }
        };
    }

    void stop() {
        List<Batch> pending;
        synchronized(this) {
            stopped=true;
            waiting.clear();
            pending=List.copyOf(jobs);
            jobs.clear();
        }
        if (!pending.isEmpty()) Logger.getLogger("Soil.LuckPerms").info("Stopping automatic translation refresh");
        for (var batch:pending) batch.cancel();
    }

    // Called just after OkHttp creates the call, before execute can block.
    public static void track(Runnable cancel) {
        var batch=CURRENT.get();
        if (batch!=null) batch.track(cancel);
    }

    public static Predicate<Path> defer(Predicate<Path> erase,List<?> languages) {
        var batch=CURRENT.get();
        if (batch==null) return erase;
        batch.check();
        batch.expected=languages.size();
        // Only replace files for which a complete new translation is available.
        return file->false;
    }

    public static long copy(InputStream input,Path target,CopyOption... options) throws IOException {
        var batch=CURRENT.get();
        if (batch==null) return Files.copy(input,target,options);
        batch.check();
        Path out=target.toAbsolutePath().normalize();
        if (!batch.repository.equals(out.getParent()) || !out.getFileName().toString().endsWith(".properties")
                || Files.isSymbolicLink(batch.repository) || batch.files.containsKey(out))
            throw new IOException("Unexpected translation destination");
        Path part=Files.createTempFile(batch.repository,".soil-translations-",".part");
        try {
            long count=Files.copy(input,part,StandardCopyOption.REPLACE_EXISTING);
            batch.check();
            batch.files.put(out,part);
            return count;
        } finally {
            if (!batch.files.containsKey(out)) Files.deleteIfExists(part);
        }
    }

    // The original automatic refresh catches Exception. A cancellation exits
    // before writeLastRefreshTime; the next start still sees an expired cache.
    public static void publish() throws IOException {
        var batch=CURRENT.get();
        if (batch==null) return;
        batch.beginCommit();
        for (var target:batch.files.keySet()) {
            if (Files.exists(target,LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isRegularFile(target,LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Unsafe translation destination");
        }
        for (var file:batch.files.entrySet()) {
            try {
                Files.move(file.getValue(),file.getKey(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            } catch(AtomicMoveNotSupportedException unsupported) {
                Files.move(file.getValue(),file.getKey(),StandardCopyOption.REPLACE_EXISTING);
            }
        }
        batch.files.clear();
    }

    private static final class Batch {
        final Path repository;
        final Map<Path,Path> files=new LinkedHashMap<>();
        int expected;
        volatile boolean cancelled;
        private Runnable active;
        Batch(Path repository) { this.repository=repository; }
        void check() { if (cancelled) throw new CancellationException("Plugin stopping"); }
        synchronized void track(Runnable cancel) { check(); active=cancel; }
        void cancel() {
            Runnable current;
            synchronized (this) { cancelled=true; current=active; active=null; }
            if (current!=null) current.run();
        }
        synchronized void beginCommit() {
            check();
            active=null;
            if (expected<1 || files.size()!=expected) {
                Logger.getLogger("Soil.LuckPerms").warning("Incomplete translation download. Keeping the previous cache for the next start.");
                throw new CancellationException("Incomplete translations");
            }
        }
        void discard() {
            for (var file:files.values()) {
                try { Files.deleteIfExists(file); }
                catch(IOException e) { Logger.getLogger("Soil.LuckPerms").warning("Cannot remove temporary translation file: "+file); }
            }
        }
    }
}
