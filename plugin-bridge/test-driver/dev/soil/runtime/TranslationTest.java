package dev.soil.runtime;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Predicate;

/** Deterministic tests for cancellation and publication. Never contacts an external server. */
final class TranslationTest {
    private static int checks;
    private static void check(boolean ok) {
        checks++;
        if (!ok) throw new AssertionError("translation check "+checks);
    }
    private static final Predicate<Path> LANGUAGE=p->p.toString().endsWith(".properties");
    private static void copy(Path out,String data) {
        try {
            var in=new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8));
            check(LuckPermsDownloads.copy(in,out,StandardCopyOption.REPLACE_EXISTING)==data.length());
        } catch(IOException e) { throw new UncheckedIOException(e); }
    }
    private static String read(Path file) {
        try { return Files.readString(file); }
        catch(IOException e) { throw new UncheckedIOException(e); }
    }
    private static void begin(Path target) {
        var allow=LuckPermsDownloads.defer(LANGUAGE,List.of("en","zh"));
        check(!allow.test(target));
    }
    private static void finish() {
        try { LuckPermsDownloads.publish(); }
        catch(IOException e) { throw new UncheckedIOException(e); }
    }
    private static void cancelled(Runnable action) {
        try { action.run(); throw new AssertionError("Expected cancelled refresh"); }
        catch(CancellationException expected) { checks++; }
    }
    public static void main(String[] args) throws Exception {
        var root=Files.createTempDirectory(Path.of(args[0]),"translation-test-");
        var en=root.resolve("en_US.properties");
        var zh=root.resolve("zh_CN.properties");
        var status=root.resolve("status.json");
        Files.writeString(en,"old-en");
        Files.writeString(zh,"old-zh");
        Files.writeString(status,"previous");
        var gate=new LuckPermsDownloads(root);
        var starts=new AtomicInteger();
        gate.submit(starts::incrementAndGet);
        check(starts.get()==0);
        gate.stop();
        gate.ready();
        check(starts.get()==0);
        gate.open();
        gate.submit(starts::incrementAndGet);
        gate.ready();
        gate.ready();
        check(starts.get()==1);
        gate.submit(starts::incrementAndGet);
        check(starts.get()==2);
        gate.stop();
        gate.submit(starts::incrementAndGet);
        gate.open();
        gate.submit(starts::incrementAndGet);
        check(starts.get()==3);
        var downloads=new LuckPermsDownloads(root);
        var latch=new CountDownLatch(1);
        var released=new CountDownLatch(1);
        var signals=new AtomicInteger();
        var unrelated=new AtomicInteger();
        var called=new AtomicBoolean();
        var queued=downloads.wrap(()->called.set(true));
        var job=downloads.wrap(()->{
            begin(en);
            copy(en,"partial");
            check(read(en).equals("old-en"));
            LuckPermsDownloads.track(unrelated::incrementAndGet);
            LuckPermsDownloads.track(()->{signals.incrementAndGet();released.countDown();});
            latch.countDown();
            try { check(released.await(5,TimeUnit.SECONDS)); }
            catch(InterruptedException e) { throw new AssertionError(e); }
            cancelled(()->LuckPermsDownloads.track(unrelated::incrementAndGet));
            cancelled(TranslationTest::finish);
        });
        var worker=Executors.newSingleThreadExecutor();
        try {
            var running=worker.submit(job);
            check(latch.await(5,TimeUnit.SECONDS));
            LuckPermsDownloads.track(unrelated::incrementAndGet);
            downloads.stop();
            downloads.stop();
            running.get(5,TimeUnit.SECONDS);
            check(signals.get()==1 && unrelated.get()==0);
            check(read(en).equals("old-en") && read(zh).equals("old-zh"));
            check(read(status).equals("previous"));
            worker.submit(()->check(LuckPermsDownloads.defer(LANGUAGE,List.of())==LANGUAGE)).get();
            downloads.wrap(()->called.set(true)).run();
            downloads.open();
            queued.run();
            check(!called.get());
        } finally {
            released.countDown();
            worker.shutdownNow();
            check(worker.awaitTermination(5,TimeUnit.SECONDS));
        }
        // Duplicate names and non-language destinations must never be published.
        downloads.wrap(()->{
            begin(en);
            copy(en,"first");
            for (Path target:List.of(status,en,root.resolve("other/en_US.properties"))) {
                try { copy(target,"bad"); throw new AssertionError("unexpected destination"); }
                catch(UncheckedIOException expected) { check(expected.getMessage().contains("destination")); }
            }
            cancelled(TranslationTest::finish);
        }).run();
        check(read(status).equals("previous") && read(en).equals("old-en"));
        // A failed refresh must not advance status or destroy the previous cache.
        downloads.wrap(()->{
            begin(en);
            copy(en,"incomplete");
            cancelled(TranslationTest::finish);
        }).run();
        check(read(en).equals("old-en") && read(zh).equals("old-zh"));
        check(read(status).equals("previous"));
        downloads.wrap(()->{
            begin(zh);
            copy(zh,"new-zh");
            copy(en,"new-en");
            check(read(zh).equals("old-zh"));
            finish();
        }).run();
        check(read(en).equals("new-en") && read(zh).equals("new-zh"));
        check(read(status).equals("previous"));
        // The ordinary API, including a manual language install, stays synchronous.
        check(LuckPermsDownloads.defer(LANGUAGE,List.of())==LANGUAGE);
        copy(zh,"manual");
        check(read(zh).equals("manual"));
        try {
            downloads.wrap(()->{
                begin(en);
                copy(en,"broken");
                throw new IllegalArgumentException("fixture");
            }).run();
            throw new AssertionError("suppressed plugin failure");
        } catch(IllegalArgumentException expected) { check(expected.getMessage().equals("fixture")); }
        check(read(en).equals("new-en"));
        check(LuckPermsDownloads.defer(LANGUAGE,List.of())==LANGUAGE);
        try(var files=Files.list(root)) { check(files.count()==3); }
        System.out.println("PASS "+checks+" automatic translation, cancellation and cache checks");
    }
}
