package check.interop;

import dev.soil.api.Soil;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

/** One regional test session. Reuse the inventory so only the window distinguishes the two replies. */
final class PreviewProbe {
    static final Set<String> COMMANDS=Set.of("previewlate","previewreplace","previewrelease","previewcurrent","previewdone");
    private static final Soil.Channel PREVIEW=new Soil.Channel("mod:soilregioncheck/preview",true);
    private static final Soil.Channel RELEASE=new Soil.Channel("mod:soilregioncheck/release",false);
    private final Thread owner=Thread.currentThread();
    final Player player;
    private final Soil.Endpoint endpoint;
    private final Inventory top;
    private InventoryView view;
    private CompletableFuture<byte[]> closing;
    private CompletableFuture<Void> cancellation,delivery;
    private int cancelled,delivered;
    private boolean released;

    static boolean available(Soil.Endpoint endpoint) {
        return endpoint.channels().containsAll(List.of(PREVIEW,RELEASE));
    }
    PreviewProbe(Player player,Soil.Endpoint endpoint) {
        context();
        this.player=player;
        this.endpoint=endpoint;
        top=Bukkit.createInventory(null,9,"Soil Preview");
        top.setItem(0,new ItemStack(Material.AMETHYST_SHARD,1));
    }
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static String text(byte[] value) { return new String(value,StandardCharsets.UTF_8); }

    private void context() {
        // Reject a worker before reading Bukkit state, even on the failure path.
        if (Thread.currentThread()!=owner || owner.getContextClassLoader()!=PreviewProbe.class.getClassLoader()
                || !Bukkit.isPrimaryThread()) throw new AssertionError("Wrong menu reply thread or plugin context");
    }
    private void slot(int amount) {
        var stack=top.getItem(0);
        if (stack==null || stack.getType()!=Material.AMETHYST_SHARD || stack.getAmount()!=amount)
            throw new AssertionError("Unexpected preview stack "+stack);
    }
    private void active(int amount) {
        if (view==null || Bukkit.getPlayer(player.getUniqueId())!=player || player.getOpenInventory()!=view ||
                view.getTopInventory()!=top || top.getSize()!=9 || !view.getTitle().equals("Soil Preview"))
            throw new AssertionError("Unexpected preview window");
        slot(amount);
    }
    private void open() {
        var previous=view;
        view=player.openInventory(top);
        if (view==previous) throw new AssertionError("Reused preview view");
        active(1);
    }
    private void cancelledOnce() {
        if (!closing.isCancelled() || !cancellation.isDone() || cancellation.isCompletedExceptionally() || cancelled!=1)
            throw new AssertionError("The previous window must cancel its request exactly once");
    }
    private void start() {
        open();
        closing=endpoint.requestForMenu(player.getUniqueId(),PREVIEW.address(),bytes("closing"));
        if (closing.isDone()) throw new AssertionError("Preview failed to defer");
        cancellation=closing.handle((data,error)->{
            context();
            if (!(error instanceof CancellationException) || data!=null || ++cancelled!=1)
                throw new AssertionError("Stale preview reply",error);
            return null;
        });
        player.sendMessage("WITNESS preview pending");
    }
    private void replace() {
        active(1);
        if (closing.isDone()) throw new AssertionError("Old preview settled before close");
        player.closeInventory();
        cancelledOnce();
        if (!top.getViewers().isEmpty()) throw new AssertionError("Old window still attached");
        slot(1);
        open();
        player.sendMessage("WITNESS preview replaced");
    }
    private void release() {
        cancelledOnce();
        active(1);
        if (released) throw new AssertionError("Duplicate preview release");
        try {
            if (!text(endpoint.call(RELEASE.address(),bytes("closing"))).equals("released"))
                throw new AssertionError("Missing delayed preview");
        } catch (Exception failure) { throw new IllegalStateException(failure); }
        released=true;
        player.sendMessage("WITNESS preview released");
    }
    private void current() {
        cancelledOnce();
        active(1);
        if (!released || delivery!=null) throw new AssertionError("Unexpected current preview");
        var result=endpoint.requestForMenu(player.getUniqueId(),PREVIEW.address(),bytes("current"));
        if (result.isDone()) throw new AssertionError("Current preview failed to defer");
        delivery=result.thenAccept(data->{
            context();
            cancelledOnce();
            active(1);
            if (!text(data).equals("preview=42") || ++delivered!=1) throw new AssertionError("Incorrect preview reply");
            top.setItem(0,new ItemStack(Material.AMETHYST_SHARD,42));
            active(42);
            player.sendMessage("WITNESS preview delivered");
        });
        // Preserve the failing stage for previewdone and surface errors even if the client times out.
        delivery.exceptionally(error->{
            Logger.getLogger(PreviewProbe.class.getName()).log(Level.SEVERE,"Regional preview failed",error);
            return null;
        });
    }
    private void done() {
        cancelledOnce();
        active(42);
        if (delivery==null || !delivery.isDone() || delivery.isCompletedExceptionally() || delivered!=1)
            throw new AssertionError("Expected exactly one preview delivery");
        player.closeInventory();
        if (!top.getViewers().isEmpty()) throw new AssertionError("Preview still open");
        slot(42);
        player.sendMessage("WITNESS preview complete");
    }
    void command(String command) {
        context();
        switch (command) {
            case "previewlate" -> start();
            case "previewreplace" -> replace();
            case "previewrelease" -> release();
            case "previewcurrent" -> current();
            case "previewdone" -> done();
            default -> throw new AssertionError("Unexpected preview command");
        }
    }
}
