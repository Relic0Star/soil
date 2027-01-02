package dev.soil.runtime;

import dev.soil.api.Soil;
import dev.soil.contract.Bridge;
import java.util.*;
import java.util.concurrent.*;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.Plugin;

/** Menu lifetimes cross the real channel queue, including its deferred reply mailbox. */
final class MenuMessageTest {
    private enum CloseReply { VALUE, FAILURE, NULL }
    private static final byte[] EMPTY=new byte[0];
    private final BridgeTest host;
    private final Bridge bridge;
    private final Player player;
    private final Plugin receiver;
    private final ClassLoader senderLoader;
    private final Soil.Endpoint sender,peer;
    private final String echo,slow,closing;
    private final Inventory top;
    private int echoes;
    private boolean closedInHandler;
    private CompletableFuture<byte[]> response;

    MenuMessageTest(BridgeTest host,Bridge bridge,Plugin owner) throws Exception {
        this.host=host;
        this.bridge=bridge;
        player=Objects.requireNonNull(Bukkit.getPlayer(host.user));
        receiver=Objects.requireNonNull(Bukkit.getPluginManager().getPlugin("SoilSpigot"));
        senderLoader=owner.getClass().getClassLoader();
        sender=Soil.plugin(owner);
        peer=Soil.plugin(receiver);
        echo=peer.address()+"/menu_echo";
        slow=peer.address()+"/menu_slow";
        closing=peer.address()+"/menu_close";
        top=PluginAccess.call(owner,()->Bukkit.createInventory(null,9,"Messages"));
    }
    private CompletableFuture<byte[]> request(String route,byte[] data) {
        return sender.requestForMenu(host.user,route,data);
    }
    private static boolean failed(CompletableFuture<?> result,Class<? extends Throwable> reason) {
        return result.isCompletedExceptionally() && result.handle((v,t)->reason.isInstance(t)).getNow(false);
    }
    private CompletableFuture<Boolean> cancellation(CompletableFuture<byte[]> result) {
        return result.handle((v,t)->t instanceof CancellationException && host.primary() &&
                Thread.currentThread().getContextClassLoader()==senderLoader);
    }
    private InventoryView open() {
        return Objects.requireNonNull(player.openInventory(top),"message test menu");
    }
    private void delivery() throws Exception {
        host.require(failed(request(echo,EMPTY),IllegalStateException.class) && bridge.channelsIdle(),
                "a plugin without an active menu receives an already-failed future");
        open();
        host.require(failed(peer.requestForMenu(host.user,echo,EMPTY),IllegalStateException.class) &&
                bridge.channelsIdle(),"the receiving plugin cannot borrow another plugin's GUI");
        // Only the worker probe is synchronized here. Never await a queued reply on the owner.
        var worker=CompletableFuture.supplyAsync(()->BridgeTest.rejectsSession(()->request(echo,EMPTY)));
        host.require(worker.get(3,TimeUnit.SECONDS) && bridge.channelsIdle(),
                "worker submission throws synchronously before reaching the queue");
        byte[] data={7};
        var reply=request(echo,data);
        var delivered=reply.thenApply(bytes->host.primary() && bytes[0]==7 &&
                Thread.currentThread().getContextClassLoader()==senderLoader);
        data[0]=99;
        host.require(!reply.isDone() && echoes==0 && !bridge.channelsIdle(),"menu requests wait for the next tick");
        host.cycle(bridge);
        host.require(delivered.getNow(false) && echoes==1 && bridge.channelsIdle(),
                "the next tick delivers a copied request under the sender loader");
        var deferred=startReply();
        var onSender=deferred.thenApply(bytes->host.primary() && Thread.currentThread().getContextClassLoader()==senderLoader);
        byte[] answer={23};
        response.complete(answer);
        answer[0]=42;
        host.require(!deferred.isDone() && !bridge.channelsIdle(),"a ready mailbox still waits for a tick");
        host.cycle(bridge);
        host.require(onSender.getNow(false) && Arrays.equals(deferred.getNow(null),new byte[]{23}) && bridge.channelsIdle(),
                "deferred menu delivery copies the response and releases its reservation");
    }
    private CompletableFuture<byte[]> startReply() throws Exception {
        response=null;
        var pending=request(slow,EMPTY);
        host.cycle(bridge);
        host.require(response!=null && !pending.isDone() && !bridge.channelsIdle(),"deferred responder started");
        return pending;
    }
    private void closeFullQueue() throws Exception {
        var queued=new ArrayList<CompletableFuture<byte[]>>();
        var payload=new byte[Soil.MAX_BYTES];
        for (int i=0;i<64;i++) queued.add(request(echo,payload));
        host.require(failed(sender.request(echo,new byte[1]),RejectedExecutionException.class) &&
                failed(request(echo,new byte[1]),RejectedExecutionException.class),
                "ordinary and menu requests share the four MiB payload budget");
        while (queued.size()<1024) queued.add(request(echo,EMPTY));
        host.require(queued.stream().noneMatch(Future::isDone) &&
                failed(sender.request(echo,EMPTY),RejectedExecutionException.class) &&
                failed(request(echo,EMPTY),RejectedExecutionException.class),"zero-byte menu requests count toward the queue limit");
        var observed=cancellation(queued.get(0));
        var previous=Thread.currentThread().getContextClassLoader();
        var closer=receiver.getClass().getClassLoader();
        boolean restored=PluginAccess.call(receiver,()->{
            player.closeInventory();
            return Thread.currentThread().getContextClassLoader()==closer;
        });
        host.require(closer!=senderLoader && observed.getNow(false) && restored &&
                Thread.currentThread().getContextClassLoader()==previous,"cancellation switches loaders and restores the closer");
        host.require(queued.stream().allMatch(Future::isCancelled) && bridge.channelsIdle() && echoes==1,
                "close immediately frees all request and byte charges without executing a handler");
    }
    private void replaceAndClose() throws Exception {
        var old=open();
        var late=startReply();
        var cancelled=cancellation(late);
        var next=open();
        host.require(next!=old && next.getTopInventory()==top && late.isCancelled() && cancelled.getNow(false) &&
                bridge.channelsIdle(),"reopening the same inventory immediately frees the old deferred reply");
        response.complete(new byte[]{90});
        var fresh=request(echo,new byte[]{11});
        host.cycle(bridge);
        host.require(late.isCancelled() && Arrays.equals(fresh.getNow(null),new byte[]{11}) &&
                echoes==2 && bridge.channelsIdle(),"a late result cannot replace the new window's reply");

        var ready=startReply();
        response.complete(new byte[]{12});
        var ordinary=sender.request(echo,new byte[]{13});
        next.close();
        host.require(ready.isCancelled() && !ordinary.isDone(),"close cancels a ready reply but leaves unrelated work queued");
        host.cycle(bridge);
        host.require(ready.isCancelled() && Arrays.equals(ordinary.getNow(null),new byte[]{13}) &&
                echoes==3 && bridge.channelsIdle(),"ordinary traffic survives the source menu closing");

        for (var outcome:CloseReply.values()) {
            open();
            closedInHandler=false;
            var inFlight=request(closing,new byte[]{(byte)outcome.ordinal()});
            var observed=cancellation(inFlight);
            host.cycle(bridge);
            host.require(closedInHandler && host.window==null && inFlight.isCancelled() && observed.getNow(false) &&
                    bridge.channelsIdle(),"closing in the handler cancels under the sender loader even for "+outcome);
        }
    }
    void run() throws Exception {
        try (var sync=peer.listen("menu_echo",(origin,data)->{
                 host.require(host.primary() && origin.equals(sender.address()) &&
                         Thread.currentThread().getContextClassLoader()==receiver.getClass().getClassLoader(),
                         "the receiver sees the sending plugin identity on the owner thread");
                 echoes++;
                 return data;
             });
             var async=peer.listenAsync("menu_slow",(origin,data)->{
                 response=new CompletableFuture<>();
                 return response;
             });
             var close=peer.listen("menu_close",(origin,data)->{
                 var outcome=CloseReply.values()[data[0]];
                 player.closeInventory();
                 closedInHandler=true;
                 return switch (outcome) {
                     case VALUE -> new byte[]{17};
                     case FAILURE -> throw new IllegalStateException("failure after closing menu");
                     case NULL -> null;
                 };
             })) {
            delivery();
            closeFullQueue();
            replaceAndClose();
        } finally {
            if (host.window!=null) player.closeInventory();
        }
    }
}
