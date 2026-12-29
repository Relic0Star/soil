package example.placeholders;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public final class RulesTest {
    private static int checks;
    private static void check(boolean value) {
        if (!value) throw new AssertionError("Check "+(checks+1));
        checks++;
    }
    private static void reject(String... lines) {
        try { Rules.parse(List.of(lines));throw new AssertionError("Accepted bad configuration"); }
        catch (IOException expected) { checks++; }
    }
    public static void main(String[] args) throws Exception {
        Path base=Files.createTempDirectory(Path.of(args[0]),"placeholder-test-");
        Path file=base.resolve("permissions.properties");
        try {
            check(Rules.read(base).equals(Map.of("where","soilwhere.position")));
            Files.writeString(file,"# Ignore this\n check_b = test.permission\n");
            check(Rules.read(base).equals(Map.of("check_b","test.permission")));
            check(Files.readString(file).startsWith("# Ignore this"));
            Files.writeString(file,"#".repeat(16385));
            try { Rules.read(base);throw new AssertionError("Accepted an oversized file"); }
            catch (IOException expected) { checks++; }
        } finally { Files.deleteIfExists(file);Files.delete(base); }
        check(Rules.parse(List.of(" "," # none ")).isEmpty());
        reject("blank");reject("name=");reject("=test.node");reject("node=test.*");
        reject("x=test.first","x=test.second");reject("Upper=soil.command");reject("a=soil.bad.extra=1");
        reject("x=bad..permission");reject("x=nogroup");reject("x".repeat(33)+"=test.node");
        reject("n=x."+"n".repeat(191));
        var rows=new ArrayList<String>();
        for (int i=0;i<64;i++) rows.add("alias_"+i+"=test.permission");
        check(Rules.parse(rows).size()==64);
        rows.add("another=test.permission");
        reject(rows.toArray(String[]::new));
        UUID id=UUID.randomUUID(),other=UUID.randomUUID();
        var calls=new AtomicInteger();
        var grants=new AtomicBoolean(true);
        var warnings=new AtomicInteger();
        var input=new HashMap<>(Map.of("view","soil.allowed","bad","test.missing"));
        var display=new Rules(input,(player,node)->{
            calls.incrementAndGet();
            if (node.equals("test.missing")) throw new IllegalStateException("provider offline");
            return player.equals(id)&&node.equals("soil.allowed")&&grants.get();
        },error->warnings.incrementAndGet());
        input.clear();
        check(display.size()==2);
        check(display.display("not_listed",()->id)==null);
        check(display.display("soil.allowed",()->id)==null);
        check(display.display(null,()->id)==null);
        check(display.display("x".repeat(33),()->id)==null);
        check(display.display("view",()->null).equals("false"));
        check(calls.get()==0);
        check(display.display("VIEW",()->id).equals("true"));
        check(display.display("view",()->other).equals("false"));
        grants.set(false);
        check(display.display("view",()->id).equals("false"));
        grants.set(true);
        check(display.display("view",()->id).equals("true"));
        var answer=CompletableFuture.supplyAsync(()->display.display("view",()->{
            throw new AssertionError("Accessed a player on a worker");
        }));
        check(answer.get(5,TimeUnit.SECONDS).equals("false"));
        check(calls.get()==4);
        check(display.display("bad",()->id).equals("false"));
        check(display.display("bad",()->id).equals("false"));
        check(warnings.get()==1);
        display.close();
        check(display.display("view",()->{throw new AssertionError("Read after close");}).equals("false"));
        check(calls.get()==6);
        System.out.println("PASS "+checks+" SoilPlaceholders checks");
    }
}
