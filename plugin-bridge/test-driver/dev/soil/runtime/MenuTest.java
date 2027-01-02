package dev.soil.runtime;

import dev.soil.contract.Bridge;
import dev.soil.contract.Bridge.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionData;
import org.bukkit.potion.PotionType;

/** Drive the real Bukkit views and events against BridgeTest's in-memory native window. */
final class MenuTest implements Listener {
    private static final int SIZE=27;
    private static final String TITLE="Soil shop";
    private static final StackData DIAMONDS=new StackData("minecraft:diamond",7,"");
    private static final StackData STONE=new StackData("minecraft:stone",3,"");
    private static final StackData APPLES=new StackData("minecraft:apple",2,"");
    private static final StackData EMERALDS=new StackData("minecraft:emerald",5,"");
    private static final class Holder implements InventoryHolder {
        Inventory inventory;
        @Override public Inventory getInventory() { return inventory; }
    }
    private final BridgeTest host;
    private final Bridge bridge;
    private final Player player;
    private boolean cancel,reenter;
    private boolean openingAir;
    private int opens,closes,clicks,drags;
    private InventoryView opened,closed;
    private InventoryClickEvent click;
    private InventoryDragEvent drag;
    private Consumer<InventoryView> onOpen;
    private Consumer<InventoryClickEvent> onClick;
    private Consumer<InventoryDragEvent> onDrag;
    private Runnable onClose;
    private Throwable openFailure,closeFailure;

    MenuTest(BridgeTest host,Bridge bridge) {
        this.host=host;
        this.bridge=bridge;
        player=Objects.requireNonNull(Bukkit.getPlayer(host.user));
    }
    private static boolean air(ItemStack item) { return item!=null && item.getType()==Material.AIR; }
    @EventHandler public void open(InventoryOpenEvent event) {
        opens++;
        opened=event.getView();
        openingAir=false;
        openingAir=air(opened.getCursor());
        var action=onOpen;
        onOpen=null;
        try { if (action!=null) action.accept(opened); }
        catch (Throwable t) { openFailure=t; }
        if (cancel) event.setCancelled(true);
    }
    @EventHandler public void click(InventoryClickEvent event) {
        clicks++;
        click=event;
        if (cancel) event.setCancelled(true);
        var action=onClick;
        onClick=null;
        if (action!=null) action.accept(event);
    }
    @EventHandler public void drag(InventoryDragEvent event) {
        drags++;
        drag=event;
        if (cancel) event.setCancelled(true);
        var action=onDrag;
        onDrag=null;
        if (action!=null) action.accept(event);
    }
    @EventHandler public void close(InventoryCloseEvent event) {
        closes++;
        closed=event.getView();
        try {
            var action=onClose;
            onClose=null;
            if (action!=null) action.run();
            if (!reenter) return;
            reenter=false;
            host.require(player.getOpenInventory()==closed && event.getPlayer()==player &&
                    event.getInventory()==closed.getTopInventory(),"same GUI during close");
            closed.close();
            player.closeInventory();
        } catch (Throwable t) { closeFailure=t; } // Event dispatch isolates listener failures.
    }
    private void potionMetadata() {
        for (var type:List.of(Material.POTION,Material.SPLASH_POTION,Material.LINGERING_POTION,Material.TIPPED_ARROW))
            host.require(new ItemStack(type).getItemMeta() instanceof PotionMeta,"POTION_META_TYPE "+type);
        var stone=new ItemStack(Material.STONE).getItemMeta();
        host.require(stone!=null && !(stone instanceof PotionMeta),"stone has ordinary item metadata");
        var factory=Bukkit.getItemFactory();
        var converted=factory.asMetaFor(stone,Material.POTION);
        host.require(converted instanceof PotionMeta,"converting stone metadata to potion metadata");
        var potion=(PotionMeta)converted;
        var extended=new PotionData(PotionType.FIRE_RESISTANCE,true,false);
        potion.setBasePotionData(extended);
        var copy=potion.clone();
        host.require(copy!=potion && extended.equals(copy.getBasePotionData()),"potion clone retains base and duration");
        var water=new PotionData(PotionType.WATER);
        copy.setBasePotionData(water);
        host.require(water.equals(copy.getBasePotionData()) && extended.equals(potion.getBasePotionData()),
                "changing the clone leaves the original potion intact");
        var plain=factory.asMetaFor(potion,Material.STONE);
        host.require(plain!=null && !(plain instanceof PotionMeta),"converting potion metadata back to stone");
    }
    private Inventory create() {
        for (int size=9;size<=54;size+=9) {
            var inv=Bukkit.createInventory(null,size);
            host.require(inv.getSize()==size && inv.getType()==InventoryType.CHEST &&
                    inv.getHolder()==null && inv.isEmpty(),"empty chest with "+size+" slots");
        }
        for (int size:List.of(0,8,10,63)) {
            try { Bukkit.createInventory(null,size);throw new AssertionError("accepted chest size "+size); }
            catch (IllegalArgumentException expected) { host.require(true,"invalid chest size rejected"); }
        }
        var holder=new Holder();
        var top=Bukkit.createInventory(holder,SIZE,TITLE);
        holder.inventory=top;
        host.require(top.getHolder()==holder && holder.getInventory()==top && top.getViewers().isEmpty(),
                "custom holder and empty viewer list before opening");
        top.setItem(0,new ItemStack(Material.DIAMOND,63));
        host.require(top.addItem(new ItemStack(Material.DIAMOND,3)).isEmpty() &&
                top.getItem(0).getAmount()==64 && top.getItem(1).getAmount()==2,"GUI merges then splits stacks");
        var pair=new ItemStack(Material.DIAMOND,2);
        host.require(top.contains(pair,1) && !top.contains(pair,2) && top.containsAtLeast(pair,66),
                "exact GUI stack counts differ from aggregate item counts");
        host.require(top.removeItem(new ItemStack(Material.DIAMOND,66)).isEmpty() && top.isEmpty(),
                "GUI removes across slots");
        var full=new ItemStack[SIZE-1];
        Arrays.fill(full,new ItemStack(Material.STONE,64));
        top.setContents(full);
        var left=top.addItem(new ItemStack(Material.DIAMOND,64),new ItemStack(Material.APPLE,2));
        host.require(left.keySet().equals(Set.of(1)) && left.get(1).getType()==Material.APPLE &&
                left.get(1).getAmount()==2 && top.firstEmpty()==-1,"GUI leftovers use the original request index");
        top.clear();
        top.setItem(SIZE-1,new ItemStack(Material.DIAMOND,7));
        top.getItem(SIZE-1).setAmount(1);
        host.require(top.getItem(SIZE-1).getAmount()==7,"retrieved GUI stacks are detached");
        return top;
    }
    private InventoryView open(Inventory top) {
        cancel=true;
        host.require(player.openInventory(top)==null && opens==1 && openingAir && host.menuOpens==0 &&
                host.window==null && top.getViewers().isEmpty(),"the first pending view has an AIR cursor before cancellation");
        cancel=false;
        var view=player.openInventory(top);
        host.require(view!=null && opened==view && opens==2 && host.menuOpens==1 && host.window!=null &&
                view==player.getOpenInventory() && view.getTopInventory()==top &&
                view.getBottomInventory()==player.getInventory() && view.getPlayer()==player &&
                top.getViewers().equals(List.of(player)),"the event, player and plugin share one open view");
        host.require(openingAir && air(player.getItemOnCursor()) && air(view.getCursor()) &&
                top.getItem(0)==null && view.getItem(0)==null,"the open event and active cursor expose AIR while empty slots stay null");
        host.require(view.getType()==InventoryType.CHEST && TITLE.equals(view.getTitle()) &&
                host.window.title().contains(TITLE) && host.window.slots().size()==SIZE &&
                host.window.slots().get(SIZE-1).equals(DIAMONDS),"title and initial native contents");
        host.items(host.user,Map.of(9,STONE,0,APPLES));
        host.require(view.getItem(SIZE).getType()==Material.STONE && view.convertSlot(SIZE+26)==35 &&
                view.getItem(SIZE+27).getType()==Material.APPLE && view.convertSlot(SIZE+35)==8,
                "GUI raw slots expose storage before the hotbar");
        view.setItem(SIZE+35,new ItemStack(Material.APPLE,2));
        host.require(host.item(host.user,8).equals(APPLES),"bottom writes address the mapped player slot");
        top.setItem(3,new ItemStack(Material.STONE,3));
        host.require(host.window.slots().get(3).equals(STONE),"live top writes reach the native window");
        view.setItem(3,null);
        host.require(top.getItem(3)==null && host.window.slots().get(3).amount()==0,"clearing a GUI slot");
        return view;
    }
    private MenuClick pickup(long token) {
        return new MenuClick(host.user,token,SIZE-1,0,"PICKUP",StackData.EMPTY,DIAMONDS,StackData.EMPTY,false);
    }
    private MenuDrag spread(long token) {
        var one=new StackData("minecraft:diamond",1,"");
        return new MenuDrag(host.user,token,true,new StackData("minecraft:diamond",4,""),
                new StackData("minecraft:diamond",2,""),Map.of(0,one,SIZE+1,one));
    }
    private void actions(InventoryView view) throws Exception {
        var window=host.window;
        long token=window.token();
        int before=host.menuWrites;
        cancel=true;
        host.require(!bridge.menuClick(pickup(token)) && clicks==1 && click.isCancelled() &&
                click.getView()==view && click.getWhoClicked()==player && click.getClickedInventory()==view.getTopInventory() &&
                click.getRawSlot()==SIZE-1 && click.getSlot()==SIZE-1 && click.getClick()==ClickType.LEFT &&
                click.getAction()==InventoryAction.PICKUP_ALL && click.getCurrentItem().getAmount()==7 && air(click.getCursor()),
                "cancelled pickup exposes the current item and blocks native handling");
        host.require(window.slots().get(SIZE-1).equals(DIAMONDS) && host.cursor.amount()==0 &&
                host.menuWrites==before,"cancelled click leaves slots and cursor unchanged");
        cancel=false;
        var shift=new MenuClick(host.user,token,SIZE,0,"QUICK_MOVE",StackData.EMPTY,STONE,StackData.EMPTY,false);
        host.require(bridge.menuClick(shift) && clicks==2 && click.getClickedInventory()==player.getInventory() &&
                click.getRawSlot()==SIZE && click.getSlot()==9 && click.getClick()==ClickType.SHIFT_LEFT &&
                click.getAction()==InventoryAction.MOVE_TO_OTHER_INVENTORY,"allowed shift click uses the bottom slot");
        var empty=new MenuClick(host.user,token,0,0,"PICKUP",StackData.EMPTY,StackData.EMPTY,StackData.EMPTY,false);
        host.require(bridge.menuClick(empty) && clicks==3 && click.getAction()==InventoryAction.NOTHING &&
                click.getCurrentItem()==null && air(click.getCursor()),"an empty-slot click has a null item and a non-null AIR cursor");
        var bundle=new StackData("minecraft:bundle",1,"");
        for (var special:List.of(new MenuClick(host.user,token,0,1,"PICKUP",bundle,STONE,StackData.EMPTY,false),
                new MenuClick(host.user,token,0,1,"PICKUP",StackData.EMPTY,bundle,StackData.EMPTY,false))) {
            var event=MenuClicks.event(view,special);
            host.require(event!=null && event.getClick()==ClickType.RIGHT && event.getAction()==InventoryAction.UNKNOWN,
                    "bundle secondary use remains cancellable without promising an ordinary transfer");
        }
        var dragInput=spread(token);
        view.setCursor(new ItemStack(Material.DIAMOND,4));
        host.require(host.cursor.equals(dragInput.before()) && view.getCursor().getAmount()==4,"native GUI cursor");
        cancel=true;
        host.require(!bridge.menuDrag(dragInput) && drags==1 && drag.isCancelled() && drag.getView()==view &&
                drag.getType()==DragType.SINGLE && drag.getRawSlots().equals(Set.of(0,SIZE+1)) &&
                drag.getOldCursor().getAmount()==4 && drag.getCursor().getAmount()==2 &&
                drag.getNewItems().get(SIZE+1).getAmount()==1,"right drag includes both inventories and both cursors");
        try { drag.getRawSlots().remove(0);throw new AssertionError("mutable drag slot set"); }
        catch (UnsupportedOperationException expected) {
            host.require(drag.getRawSlots().equals(Set.of(0,SIZE+1)) && drag.getNewItems().containsKey(0),
                    "drag raw slots cannot be removed from the proposed changes");
        }
        host.require(host.cursor.equals(dragInput.before()) && window.slots().get(0).amount()==0 &&
                host.item(host.user,10).amount()==0 && host.menuWrites==before,"cancelled drag is atomic");
        cancel=false;
        onDrag=event->event.setCursor(new ItemStack(Material.DIAMOND,3));
        host.require(!bridge.menuDrag(dragInput) && drags==2 && !drag.isCancelled() &&
                drag.getCursor().getAmount()==3 && host.cursor.equals(dragInput.before()) &&
                host.menuWrites==before,"replacing the proposed drag cursor vetoes vanilla distribution");
        onDrag=event->event.getNewItems().get(SIZE+1).setAmount(2);
        host.require(!bridge.menuDrag(dragInput) && drags==3 && !drag.isCancelled() &&
                host.cursor.equals(dragInput.before()) && host.menuWrites==before &&
                host.item(host.user,10).amount()==0 && window.slots().get(0).amount()==0,
                "a changed preview stack cannot approve a different native distribution");
        for (String operation:List.of("cancel","replace","throw")) {
            int previous=drags;
            var equal=new ItemStack(Material.DIAMOND,dragInput.after().amount());
            var cursor=new ItemStack(equal) {
                boolean read;
                @Override public int getAmount() {
                    if (!read) {
                        read=true;
                        switch (operation) {
                            case "replace" -> drag.setCursor(equal);
                            case "cancel" -> drag.setCancelled(true);
                            case "throw" -> throw new AssertionError("expected cursor getter failure");
                        }
                    }
                    return super.getAmount();
                }
            };
            onDrag=event->event.setCursor(cursor);
            boolean allowed=bridge.menuDrag(dragInput);
            host.require(cursor.read && drags==previous+1 && !allowed &&
                    drag.isCancelled()==operation.equals("cancel") &&
                    drag.getCursor()==(operation.equals("replace") ? equal : cursor) &&
                    host.cursor.equals(dragInput.before()) && host.menuWrites==before &&
                    window.slots().get(0).amount()==0 && host.item(host.user,10).amount()==0,
                    operation+" during cursor encoding rejects the drag without writes");
        }
        host.require(bridge.menuDrag(dragInput) && drags==7 && !drag.isCancelled(),"uncancelled drag is allowed");
        // In production vanilla applies the accepted action, then publishes the resulting top slots.
        window.slots().set(0,dragInput.changes().get(0));
        host.items(host.user,Map.of(10,dragInput.changes().get(SIZE+1)));
        host.cursor=dragInput.after();
        bridge.menuChanged(host.user,token,List.copyOf(window.slots()));
        host.require(view.getItem(0).getAmount()==1 && view.getItem(SIZE+1).getAmount()==1 &&
                view.getCursor().getAmount()==2,"native changes are visible through the live view");
        var one=dragInput.changes().get(0);
        var exhausted=new MenuDrag(host.user,token,true,dragInput.after(),StackData.EMPTY,Map.of(1,one,2,one));
        cancel=true;
        host.require(!bridge.menuDrag(exhausted) && drags==8 && drag.getCursor()==null && drag.getOldCursor().getAmount()==2 &&
                view.getItem(1)==null && view.getCursor().getAmount()==2,"a drag may propose a null cursor when it distributes every item");
        cancel=false;
        var top=view.getTopInventory();
        host.require(CompletableFuture.supplyAsync(()->BridgeTest.rejectsSession(()->view.setItem(0,null)) &&
                BridgeTest.rejectsSession(()->bridge.menuClick(shift)) &&
                BridgeTest.rejectsSession(()->player.openInventory(top)))
                .get(3,TimeUnit.SECONDS) && clicks==3 && opens==2 && host.window==window &&
                window.slots().get(0).amount()==1,"worker cannot mutate, dispatch or open a GUI");
    }
    private InventoryView reopen(Inventory top,InventoryView first) {
        var old=host.window;
        reenter=true;
        first.close();
        if (closeFailure!=null) throw new AssertionError("GUI close listener",closeFailure);
        host.require(closes==1 && closed==first && host.menuCloses==1 && host.window==null &&
                top.getViewers().isEmpty(),"recursive close retires the native window exactly once");
        host.require(BridgeTest.rejectsSession(first::getTopInventory) &&
                BridgeTest.rejectsSession(()->first.setItem(0,null)),"a closed view is unusable");
        var second=player.openInventory(top);
        var current=host.window;
        host.require(second!=null && second!=first && current.token()!=old.token() &&
                current.inventory()==old.inventory() && current.slots().get(0).amount()==1,
                "reopening retains the inventory and assigns a new window token");
        int previous=host.menuWrites;
        bridge.menuChanged(host.user,old.token(),Collections.nCopies(SIZE,StackData.EMPTY));
        bridge.menuClosed(host.user,old.token(),List.copyOf(old.slots()));
        host.require(!bridge.menuClick(pickup(old.token())) && !bridge.menuDrag(spread(old.token())) &&
                BridgeTest.rejectsSession(first::close) && clicks==3 && drags==8 && closes==1 &&
                host.menuWrites==previous && host.window==current && player.getOpenInventory()==second &&
                top.getItem(0).getAmount()==1,"retired callbacks cannot reach a reopened inventory");
        return second;
    }
    private void listenerReplacement(Plugin plugin) {
        var manager=Bukkit.getPluginManager();
        var earlier=new Listener(){};
        var later=new Listener(){};
        var started=new ArrayList<Event>();
        var delivered=new ArrayList<Event>();
        EventExecutor record=(listener,event)->delivered.add(event);
        Runnable register=()->manager.registerEvent(InventoryClickEvent.class,later,EventPriority.HIGHEST,record,plugin);
        try {
            manager.registerEvent(InventoryClickEvent.class,earlier,EventPriority.LOWEST,(listener,event)->{
                started.add(event);
                if (started.size()==1) {
                    HandlerList.unregisterAll(later);
                    register.run(); // Same listener and executor, different registration.
                }
            },plugin);
            register.run();
            var input=pickup(host.window.token());
            host.require(bridge.menuClick(input) && started.size()==1 && started.get(0)==click && delivered.isEmpty(),
                    "neither the removed registration nor its replacement receives an in-progress click");
            host.require(bridge.menuClick(input) && started.size()==2 && started.get(1)==click &&
                    started.get(0)!=click && delivered.size()==1 && delivered.get(0)==click,
                    "the replacement listener receives the following click exactly once");
        } finally {
            HandlerList.unregisterAll(earlier);
            HandlerList.unregisterAll(later);
        }
    }
    private InventoryView nativeCloseSnapshot(InventoryView view) {
        var window=host.window;
        var top=view.getTopInventory();
        int before=closes,writes=host.menuWrites;
        // A native action can close the window before it has sent a menuChanged callback.
        window.slots().set(0,StackData.EMPTY);
        window.slots().set(1,APPLES);
        var finalSlots=List.copyOf(window.slots());
        host.require(top.getItem(0).getType()==Material.DIAMOND && top.getItem(1)==null,
                "the native change has not yet reached Bukkit");
        onClose=()->host.require(closed==view && closed.getItem(0)==null && closed.getItem(1).getType()==Material.APPLE &&
                top.getItem(1).getAmount()==2,"the close callback observes the final native removal and insertion");
        host.closeMenu(host.user,window.token());
        if (closeFailure!=null) throw new AssertionError("native close snapshot listener",closeFailure);
        host.require(closes==before+1 && onClose==null && host.window==null && top.getItem(0)==null &&
                top.getItem(1).getAmount()==2,"the final snapshot survives retirement without a separate change event");
        var next=player.openInventory(top);
        host.require(next!=null && next!=view && host.window.token()!=window.token() &&
                host.window.slots().equals(finalSlots) && next.getItem(0)==null && next.getItem(1).getAmount()==2 &&
                host.menuWrites==writes,"reopening starts from the complete final snapshot without corrective writes");
        return next;
    }
    private InventoryView replace(InventoryView current) {
        var old=host.window;
        var original=current.getTopInventory();
        var next=Bukkit.createInventory(null,SIZE,"Replacement");
        var beforeOpens=opens;
        var beforeCloses=closes;
        int nativeOpens=host.menuOpens,nativeCloses=host.menuCloses;
        current.setCursor(new ItemStack(Material.STONE,3));
        onOpen=pending->{
            host.require(pending!=current && pending.getTopInventory()==next && player.getOpenInventory()==pending,
                    "the opening event exposes its own pending view through the player");
            host.require(BridgeTest.rejectsSession(current::getCursor) &&
                    BridgeTest.rejectsSession(()->current.setCursor(new ItemStack(Material.DIAMOND,7))) &&
                    BridgeTest.rejectsSession(current::close),"the previous view cannot read, write or close the pending cursor");
            pending.setCursor(new ItemStack(Material.APPLE,2));
            var staged=pending.getCursor();
            host.require(staged!=null && staged.getType()==Material.APPLE && staged.getAmount()==2 &&
                    player.getOpenInventory()==pending && host.cursor.equals(STONE),"pending cursor writes stay isolated");
        };
        cancel=true;
        var denied=player.openInventory(next);
        if (openFailure!=null) throw new AssertionError("replacement open listener",openFailure);
        host.require(denied==null && onOpen==null && opens==beforeOpens+1 && opened!=current &&
                BridgeTest.rejectsSession(opened::getTopInventory) && next.getViewers().isEmpty() &&
                original.getViewers().equals(List.of(player)) && player.getOpenInventory()==current &&
                host.window==old && host.menuOpens==nativeOpens && host.menuCloses==nativeCloses &&
                closes==beforeCloses,"cancelling a replacement keeps the existing native window and view");
        host.require(openingAir && host.cursor.equals(STONE) &&
                current.getCursor().getType()==Material.STONE && player.getItemOnCursor().getAmount()==3,
                "a replacement starts with AIR and its cancelled cursor write cannot affect the previous window");
        current.setCursor(null);
        cancel=false;
        int previous=clicks;
        onClick=event->{
            event.setCurrentItem(new ItemStack(Material.APPLE,2));
            event.getView().setCursor(new ItemStack(Material.STONE,3));
            event.setCancelled(true);
        };
        host.require(!bridge.menuClick(pickup(old.token())) && clicks==previous+1 && click.isCancelled() &&
                old.slots().get(SIZE-1).equals(APPLES) && original.getItem(SIZE-1).getType()==Material.APPLE &&
                host.cursor.equals(STONE),"explicit listener writes survive cancellation of the native click");
        current.setCursor(null);
        original.setItem(SIZE-1,new ItemStack(Material.DIAMOND,7));
        int writes=host.menuWrites;
        // The new top is detached while the previous view closes. Its first host snapshot must include this edit.
        onClose=()->next.setItem(0,new ItemStack(Material.DIAMOND,7));
        onClick=event->event.getWhoClicked().openInventory(next);
        boolean allowed=bridge.menuClick(pickup(old.token()));
        if (closeFailure!=null) throw new AssertionError("GUI replacement close listener",closeFailure);
        host.require(!allowed && clicks==previous+2 && !click.isCancelled() && closed==current && openingAir &&
                closes==beforeCloses+1 && host.menuCloses==nativeCloses+1 && host.menuOpens==nativeOpens+1 &&
                host.window!=null && host.window.token()!=old.token() && host.window.inventory()!=old.inventory() &&
                original.getViewers().isEmpty() && next.getViewers().equals(List.of(player)) &&
                player.getOpenInventory()==opened && opened.getTopInventory()==next &&
                BridgeTest.rejectsSession(current::close),"a click that switches windows cannot continue on the new GUI");
        host.require(host.window.slots().get(0).equals(DIAMONDS) && next.getItem(0).getAmount()==7 &&
                host.menuWrites==writes,"the initial replacement snapshot includes the prior close listener's edits");
        return opened;
    }
    private void atomicWrites(Inventory top) {
        var window=host.window;
        var original=List.copyOf(window.slots());
        int writes=host.menuWrites;
        var apple=new ItemStack(Material.APPLE,2);
        try {
            top.setContents(new ItemStack[]{apple,new ItemStack(Material.DIAMOND,65)});
            throw new AssertionError("accepted an oversized GUI slot");
        } catch (IllegalArgumentException expected) {
            host.require(host.menuWrites==writes && window.slots().equals(original) &&
                    top.getItem(0).getType()==Material.DIAMOND,"a later invalid stack prevents every earlier slot write");
        }
        for (var foreign:List.of(new StackData("soiltest:gear",1,""),new StackData("minecraft:diamond",4,"",true))) {
            window.slots().set(SIZE-1,foreign);
            var snapshot=List.copyOf(window.slots());
            bridge.menuChanged(host.user,window.token(),snapshot);
            for (Runnable change:List.<Runnable>of(()->top.setStorageContents(new ItemStack[]{apple}),top::clear)) {
                try { change.run();throw new AssertionError("overwrote native-only GUI contents"); }
                catch (UnsupportedOperationException expected) {
                    host.require(window.slots().equals(snapshot) && host.menuWrites==writes &&
                            top.getItem(0).getType()==Material.DIAMOND && top.getItem(0).getAmount()==7,
                            "an unrepresentable last slot rejects the entire GUI batch before publishing any change");
                }
            }
            try { top.getItem(SIZE-1);throw new AssertionError("lost the native-only last slot"); }
            catch (UnsupportedOperationException expected) { host.require(true,"native-only last slot remains protected"); }
        }
        Collections.copy(window.slots(),original);
        bridge.menuChanged(host.user,window.token(),original);
        host.menuListener=()->{
            host.menuListener=null;
            host.require(top.getItem(0).getType()==Material.APPLE,"native listener observes the completed write");
            top.setItem(0,new ItemStack(Material.DIAMOND,7));
        };
        try { top.setItem(0,apple); }
        finally { host.menuListener=null; }
        host.require(host.menuWrites==writes+2 && window.slots().equals(original) &&
                top.getItem(0).getType()==Material.DIAMOND,"the outer GUI write cannot overwrite a nested listener edit");
    }
    private void nestedSlotWrites(InventoryView view) {
        var top=view.getTopInventory();
        var original=List.copyOf(host.window.slots());
        var diamond=new ItemStack(Material.DIAMOND,2);
        for (String operation:List.of("top","bottom","single","contents","add","remove",
                "pendingSingle","pendingAdd","pendingErase","pendingTop")) {
            int raw=operation.equals("bottom") ? SIZE+35 : 0;
            var previous=view.getItem(raw);
            boolean erase=operation.equals("pendingErase");
            var stack=new ItemStack(erase ? Material.DIAMOND : Material.STONE,erase ? 7 : 3) {
                boolean changed;
                @Override public int getAmount() {
                    if (!changed) {
                        changed=true;
                        if (operation.startsWith("pending")) {
                            host.window.slots().set(raw,EMERALDS);
                            host.menuDirty=true;
                        } else view.setItem(raw,new ItemStack(Material.EMERALD,5));
                    }
                    return super.getAmount();
                }
            };
            boolean rejected=BridgeTest.rejectsSession(()->{
                switch (operation) {
                    case "single","pendingSingle" -> top.setItem(0,stack);
                    case "contents" -> top.setContents(new ItemStack[]{diamond,stack});
                    case "add","pendingAdd" -> top.addItem(diamond,stack);
                    case "pendingErase" -> top.remove(stack);
                    case "remove" -> top.removeItem(diamond,stack);
                    default -> view.setItem(raw,stack);
                }
            });
            var expected=new ArrayList<>(original);
            if (raw==0) expected.set(0,EMERALDS);
            host.require(stack.changed && rejected!=erase && host.window.slots().equals(expected) &&
                    (raw==0 || host.item(host.user,8).equals(EMERALDS)) && view.getItem(raw).getAmount()==5,
                    "MENU_REENTRY "+operation);
            view.setItem(raw,previous);
            host.require(host.window.slots().equals(original),"ordinary GUI write after "+operation);
        }
        var prior=host.cursor;
        var stack=new ItemStack(Material.STONE,3) {
            @Override public int getAmount() {
                host.cursor=EMERALDS;
                return super.getAmount();
            }
        };
        host.require(BridgeTest.rejectsSession(()->view.setCursor(stack)) && host.cursor==EMERALDS,
                "MENU_REENTRY nativeCursor");
        host.cursor=prior;
    }
    private InventoryView reopenDuringWrite(InventoryView view) {
        var top=view.getTopInventory();
        for (int raw:List.of(SIZE+35,0)) {
            var old=view;
            long token=host.window.token();
            Supplier<StackData> slot=()->raw<SIZE ? host.window.slots().get(raw) : host.item(host.user,8);
            var before=slot.get();
            var original=old.getItem(raw);
            var stale=new ItemStack(Material.STONE,3) {
                boolean read;
                InventoryView next;
                @Override public int getAmount() {
                    if (!read) {
                        read=true;
                        old.close();
                        next=Objects.requireNonNull(player.openInventory(top));
                        next.setItem(raw,new ItemStack(Material.EMERALD,5));
                    }
                    return super.getAmount();
                }
            };
            boolean rejected=BridgeTest.rejectsSession(()->old.setItem(raw,stale));
            view=stale.next;
            host.require(stale.read && view!=null && view!=old && closed==old && player.getOpenInventory()==view &&
                    view.getTopInventory()==top && host.window!=null && host.window.token()!=token,
                    "reading the stack reopened the same inventory for raw slot "+raw);
            host.require(slot.get().equals(EMERALDS) && rejected && view.getItem(raw).getType()==Material.EMERALD,
                    "the retired view cannot overwrite the replacement's raw slot "+raw);
            view.setItem(raw,original);
            host.require(slot.get().equals(before),"the replacement can still write raw slot "+raw);
        }
        return view;
    }
    private void closedDuringOpen() {
        var top=Bukkit.createInventory(null,9,"Interrupted opening");
        top.setItem(0,new ItemStack(Material.DIAMOND,7));
        top.setItem(4,new ItemStack(Material.IRON_INGOT,6));
        int before=closes,nativeCloses=host.menuCloses,writes=host.menuWrites;
        host.openingMenu=()->{
            host.require(host.window==null,"the previous chest closes before native window allocation");
            top.setItem(1,new ItemStack(Material.APPLE,2));
            host.require(host.menuWrites==writes,"a detached edit has no native destination yet");
        };
        host.nativeMenuOpened=()->{
            var window=host.window;
            host.require(host.menuActive(host.user,window.token()) && window.slots().get(0).equals(DIAMONDS) &&
                    window.slots().get(1).equals(StackData.EMPTY),"Forge Open starts from the captured native snapshot");
            window.slots().set(0,StackData.EMPTY);
            window.slots().set(2,STONE);
            bridge.menuChanged(host.user,window.token(),List.copyOf(window.slots()));
            host.require(top.getItem(0)==null && top.getItem(1).getType()==Material.APPLE &&
                    top.getItem(2).getType()==Material.STONE,"the pending native snapshot preserves independent plugin edits");
            top.setItem(3,new ItemStack(Material.EMERALD,5));
            host.require(window.slots().get(3).equals(EMERALDS),"writes during Forge Open reach the allocated window immediately");
            // This last removal is published only by closeMenu's finalSlots callback.
            window.slots().set(4,StackData.EMPTY);
            host.closeMenu(host.user,window.token());
        };
        InventoryView denied;
        try { denied=player.openInventory(top); }
        finally { host.openingMenu=null;host.nativeMenuOpened=null; }
        host.require(denied==null && host.window==null && host.menuCloses==nativeCloses+1 && closes==before &&
                top.getViewers().isEmpty() && BridgeTest.rejectsSession(opened::getTopInventory),
                "a native close during open retires the pending view without a fictitious Bukkit close");
        host.require(top.getItem(0)==null && top.getItem(4)==null && top.getItem(1).getAmount()==2 &&
                top.getItem(2).getAmount()==3 && top.getItem(3).getAmount()==5,
                "both native removals and the independent opening edits survive the aborted open");
        var recovered=player.openInventory(top);
        host.require(recovered!=null && recovered.getTopInventory()==top && closes==before &&
                host.window.slots().equals(List.of(StackData.EMPTY,APPLES,STONE,EMERALDS,StackData.EMPTY,
                        StackData.EMPTY,StackData.EMPTY,StackData.EMPTY,StackData.EMPTY)),
                "reopening cannot restore either item removed from the aborted window");
        recovered.close();
        host.require(closes==before+1 && closed==recovered && host.window==null,"only the accepted view emits a close");
    }
    private InventoryView openingEdits(InventoryView current) {
        var top=current.getTopInventory();
        current.close();
        closedDuringOpen();
        var writes=host.menuWrites;
        host.openingMenu=()->{
            host.require(host.window==null,"detached top edit before native allocation");
            top.setItem(1,new ItemStack(Material.APPLE,2));
        };
        host.nativeMenuOpened=()->{
            var window=host.window;
            host.require(window.slots().get(1).equals(StackData.EMPTY) && host.menuWrites==writes,
                    "the initial native copy predates the detached edit");
            window.slots().set(2,STONE);
            bridge.menuChanged(host.user,window.token(),List.copyOf(window.slots()));
            host.menuListener=()->{
                host.menuListener=null;
                host.require(window.slots().get(1).equals(APPLES) && top.getItem(1).getType()==Material.APPLE &&
                        top.getItem(2).getType()==Material.STONE,"the listener observes the merged opening edits");
                top.setItem(1,new ItemStack(Material.EMERALD,5));
                host.require(window.slots().get(1).equals(EMERALDS),"the nested edit reaches the pending window immediately");
            };
        };
        InventoryView next;
        try { next=player.openInventory(top); }
        finally { host.openingMenu=null;host.nativeMenuOpened=null;host.menuListener=null; }
        host.require(next!=null && next.getTopInventory()==top && host.menuWrites==writes+2 &&
                next.getItem(1).getType()==Material.EMERALD && next.getItem(1).getAmount()==5 &&
                next.getItem(2).getType()==Material.STONE &&
                host.window.slots().subList(0,3).equals(List.of(DIAMONDS,EMERALDS,STONE)),
                "a nested listener edit wins over the original detached write in both inventories");
        return next;
    }
    private void retire(InventoryView view) {
        var current=host.window;
        var top=view.getTopInventory();
        int beforeCloses=closes;
        bridge.quit(host.user);
        host.require(!player.isOnline() && top.getViewers().isEmpty() && BridgeTest.rejectsSession(view::getTopInventory) &&
                host.window==null && closes==beforeCloses+1 && closed==view,
                "quit retires the GUI without waiting for a late native close");
        int afterQuit=closes,previousClicks=clicks,previousDrags=drags,writes=host.menuWrites;
        var stale=Collections.nCopies(SIZE,StackData.EMPTY);
        bridge.menuChanged(host.user,current.token(),stale);
        bridge.menuClosed(host.user,current.token(),stale);
        host.require(!bridge.menuClick(pickup(current.token())) && !bridge.menuDrag(spread(current.token())) &&
                closes==afterQuit && clicks==previousClicks && drags==previousDrags && host.menuWrites==writes &&
                top.getItem(0).getAmount()==7 && BridgeTest.rejectsSession(view::close) &&
                BridgeTest.rejectsSession(()->player.openInventory(top)),
                "late native events and the logged-out player cannot revive a menu");
        var next=Objects.requireNonNull(Bukkit.getPlayer(host.user));
        var fresh=next.openInventory(top);
        var replacement=host.window;
        bridge.menuChanged(host.user,current.token(),stale);
        bridge.menuClosed(host.user,current.token(),stale);
        host.require(next!=player && fresh!=null && host.window==replacement && replacement.token()!=current.token() &&
                !bridge.menuClick(pickup(current.token())) && !bridge.menuDrag(spread(current.token())) &&
                clicks==previousClicks && drags==previousDrags && closes==afterQuit && next.getOpenInventory()==fresh &&
                BridgeTest.rejectsSession(()->view.setItem(0,null)) && top.getItem(0).getAmount()==7 &&
                replacement.slots().get(0).equals(DIAMONDS),"delayed old-login callbacks cannot modify the new GUI");
        fresh.close();
    }
    /** The second player uses BridgeTest's normal storage. Both native windows point to one top. */
    private static final class SharedOpenHost extends BridgeTest {
        final UUID first=new UUID(0,42);
        final Map<UUID,Window> windows=new HashMap<>();
        private final List<StackData> firstStorage=new ArrayList<>(Collections.nCopies(41,StackData.EMPTY));
        final Bridge bridge;
        Consumer<Window> onFirstOpen,onSecondOpen;
        Runnable nativeChestClose;

        SharedOpenHost(BridgeTest host,Bridge bridge) {
            super(host.base);
            this.bridge=bridge;
        }
        @Override public List<UUID> online() { return List.of(first,user); }
        @Override public User user(UUID id) {
            if (!first.equals(id)) return super.user(id);
            return new User(id,"FirstViewer",false,super.user(user).position(),19,0,20,20,"survival","127.0.0.1");
        }
        @Override public StackData item(UUID id,int slot) {
            if (!first.equals(id)) return super.item(id,slot);
            if (!primary()) throw new AssertionError("off-thread first viewer read");
            return firstStorage.get(slot);
        }
        @Override public void items(UUID id,Map<Integer,StackData> changes) {
            if (!first.equals(id)) { super.items(id,changes);return; }
            if (!primary()) throw new AssertionError("off-thread first viewer write");
            changes.forEach(firstStorage::set);
        }
        @Override public boolean openMenu(UUID id,long token,long inventory,String title,List<StackData> contents) {
            if (nativeChestClose!=null) {
                var close=nativeChestClose;
                nativeChestClose=null;
                close.run();
                contents=bridge.menuInitial(id,token,contents);
                if (contents==null) return false;
            }
            var existing=windows.get(first);
            if (!primary() || windows.containsKey(id) || existing!=null && existing.inventory()!=inventory)
                throw new AssertionError("invalid shared window");
            if (existing!=null && !contents.equals(existing.slots()))
                throw new AssertionError("the second opening snapshot differs from the shared native top");
            var slots=existing==null ? new ArrayList<>(contents) : existing.slots();
            var opened=new Window(token,inventory,title,slots);
            windows.put(id,opened);
            if (id.equals(first) && onFirstOpen!=null) {
                var callback=onFirstOpen;
                onFirstOpen=null;
                callback.accept(opened);
            }
            if (id.equals(user) && onSecondOpen!=null) {
                var callback=onSecondOpen;
                onSecondOpen=null;
                callback.accept(opened);
            }
            // Forge reconciles once more after its Open listeners return, unless a listener closed this window.
            if (menuActive(id,token)) bridge.menuChanged(id,token,List.copyOf(slots));
            return menuActive(id,token);
        }
        @Override public boolean menuActive(UUID id,long token) {
            var current=windows.get(id);
            return primary() && current!=null && current.token()==token;
        }
        @Override public void menuItems(UUID id,long token,List<StackData> expected,Map<Integer,StackData> changes,Runnable publish) {
            if (!menuActive(id,token)) throw new AssertionError("stale shared write");
            for (int slot:changes.keySet()) if (!windows.get(id).slots().get(slot).equals(expected.get(slot)))
                throw new AssertionError("Stale shared menu target "+slot);
            changes.forEach(windows.get(id).slots()::set);
            publish.run();
        }
        @Override public void closeMenu(UUID id,long token) {
            if (!menuActive(id,token)) throw new AssertionError("stale shared close");
            var closed=windows.remove(id);
            bridge.menuClosed(id,token,List.copyOf(closed.slots()));
        }
    }
    private void withSharedHost(BiConsumer<GameApi,SharedOpenHost> scenario) {
        var runtime=(PluginRuntime)bridge;
        var priorApi=runtime.api;
        var priorHost=runtime.host;
        var shared=new SharedOpenHost(host,bridge);
        // Reuse the enabled plugin and dispatcher, with isolated sessions and native storage for this case.
        try {
            runtime.host=shared;
            var api=new GameApi(runtime);
            runtime.api=api;
            try {
                scenario.accept(api,shared);
            } finally { api.clear(); }
        } finally {
            runtime.api=priorApi;
            runtime.host=priorHost;
        }
    }
    private void sharedOpening(GameApi api,SharedOpenHost shared) {
        var a=api.player(shared.first);
        var b=api.player(shared.user);
        var top=api.server.createInventory(null,9,"Shared opening");
        var first=a.openInventory(top);
        var empty=Collections.nCopies(9,StackData.EMPTY);
        var apple=new StackData("minecraft:apple",1,"");
        host.require(first!=null && top.isEmpty() && top.getViewers().equals(List.of(a)) &&
                shared.windows.get(shared.first).slots().equals(empty),"A starts with an empty shared inventory");
        shared.onSecondOpen=second->{
            host.require(second.slots()==shared.windows.get(shared.first).slots() && second.slots().equals(empty) &&
                    top.getItem(0)==null,"B's native open starts with the same empty top");
            top.setItem(0,new ItemStack(Material.APPLE));
            host.require(second.slots().get(0).equals(apple) && first.getItem(0).getAmount()==1,
                    "a plugin write while A is active reaches B's opening window");
            a.closeInventory();
            host.require(!shared.windows.containsKey(shared.first) && shared.menuActive(shared.user,second.token()) &&
                    top.getItem(0).getType()==Material.APPLE,"closing A leaves the shared apple available to B");
            var removed=second.slots().set(0,StackData.EMPTY);
            host.require(removed.equals(apple) && shared.item(shared.user,0).equals(StackData.EMPTY),
                    "B takes the only apple from the native top");
            shared.items(shared.user,Map.of(0,removed));
            bridge.menuChanged(shared.user,second.token(),List.copyOf(second.slots()));
        };
        var second=b.openInventory(top);
        host.require(second!=null && shared.onSecondOpen==null && top.getViewers().equals(List.of(b)) &&
                second.getItem(0)==null && top.isEmpty() && shared.windows.get(shared.user).slots().equals(empty) &&
                shared.item(shared.user,0).equals(apple),"B's opening must not replay a shared item already taken");
        second.close();
        host.require(top.isEmpty() && top.getViewers().isEmpty() && shared.windows.isEmpty(),
                "closing the last viewer keeps the shared top empty");
        var reopened=b.openInventory(top);
        host.require(reopened!=null && reopened!=second && reopened.getItem(0)==null && top.isEmpty() &&
                shared.windows.get(shared.user).slots().equals(empty) && shared.item(shared.user,0).equals(apple) &&
                Arrays.stream(b.getInventory().getContents()).filter(Objects::nonNull).count()==1,
                "after reopening the only apple remains in B's inventory");
        reopened.close();
    }
    private void nestedSharedOpening(GameApi api,SharedOpenHost shared) {
        var a=api.player(shared.first);
        var b=api.player(shared.user);
        var top=api.server.createInventory(null,9,"Nested shared opening");
        var apple=new StackData("minecraft:apple",1,"");
        var expected=new ArrayList<>(Collections.nCopies(9,StackData.EMPTY));
        expected.set(0,apple);
        top.setItem(0,new ItemStack(Material.APPLE));
        a.getInventory().setItem(0,new ItemStack(Material.APPLE));
        host.require(shared.item(shared.first,0).equals(apple) && b.getInventory().isEmpty(),
                "A brings one apple in addition to the one already in the shared top");
        shared.onSecondOpen=inner->{
            var outer=shared.windows.get(shared.first);
            host.require(outer!=null && inner.slots()==outer.slots() && inner.slots().equals(expected),
                    "B opens the same native top while A is still opening it");
            // Native removeItemNoUpdate does not notify either opening view. Only B's close publishes the debit.
            var taken=inner.slots().set(0,StackData.EMPTY);
            shared.items(shared.user,Map.of(0,taken));
            shared.closeMenu(shared.user,inner.token());
        };
        shared.onFirstOpen=outer->{
            host.require(outer.slots().equals(expected) && b.openInventory(top)==null &&
                    shared.onSecondOpen==null && shared.windows.keySet().equals(Set.of(shared.first)) &&
                    outer.slots().get(0).equals(StackData.EMPTY) && top.isEmpty() && shared.item(shared.user,0).equals(apple),
                    "B's nested close settles the silent removal while only A remains attached");
            var deposit=shared.item(shared.first,0);
            shared.items(shared.first,Map.of(0,StackData.EMPTY));
            outer.slots().set(0,deposit);
            // Native setItem notifies A now. The host will also send the final snapshot on return from Open.
            bridge.menuChanged(shared.first,outer.token(),List.copyOf(outer.slots()));
        };
        var view=a.openInventory(top);
        host.require(view!=null && shared.onFirstOpen==null && top.getViewers().equals(List.of(a)) &&
                shared.windows.get(shared.first).slots().equals(expected) && view.getItem(0)!=null &&
                view.getItem(0).getType()==Material.APPLE && view.getItem(0).getAmount()==1 &&
                a.getInventory().isEmpty() && shared.item(shared.user,0).equals(apple),
                "the outer opening keeps A's identical deposit after B took the original apple");
        view.close();
        var reopened=a.openInventory(top);
        host.require(reopened!=null && reopened!=view && shared.windows.get(shared.first).slots().equals(expected) &&
                reopened.getItem(0).getType()==Material.APPLE && reopened.getItem(0).getAmount()==1 &&
                a.getInventory().isEmpty() && shared.item(shared.user,0).equals(apple) &&
                Arrays.stream(b.getInventory().getContents()).filter(Objects::nonNull).mapToInt(ItemStack::getAmount).sum()==1,
                "both apples survive reopening, one in the top and one in B's inventory");
        reopened.close();
    }
    private void chestThenSharedOpening(GameApi api,SharedOpenHost shared) {
        var a=api.player(shared.first);
        var b=api.player(shared.user);
        var top=api.server.createInventory(null,9,"Chest then shared opening");
        var apple=new StackData("minecraft:apple",1,"");
        shared.nativeChestClose=()->top.setItem(0,new ItemStack(Material.APPLE));
        shared.onFirstOpen=outer->{
            host.require(outer.slots().get(0).equals(apple),"Forge Open must see the previous chest close edit");
            var second=b.openInventory(top);
            host.require(second!=null && second.getItem(0).getAmount()==1 &&
                    shared.windows.get(shared.user).slots()==outer.slots(),"B opens the updated native container");
            second.close();
        };
        var first=a.openInventory(top);
        host.require(first!=null && first.getItem(0).getType()==Material.APPLE &&
                shared.windows.get(shared.first).slots().get(0).equals(apple) && b.getInventory().isEmpty(),
                "the only apple remains in A's top after B closes");
        first.close();
        host.require(top.getItem(0).getAmount()==1 && top.getViewers().isEmpty() && shared.windows.isEmpty(),
                "closing A preserves the detached chest edit");
    }
    void run() throws Exception {
        var manager=Bukkit.getPluginManager();
        var plugin=Objects.requireNonNull(manager.getPlugin("SoilWelcome"));
        manager.registerEvents(this,plugin);
        try {
            PluginAccess.call(plugin,()->{
                potionMetadata();
                var top=create();
                var view=open(top);
                actions(view);
                var reopened=reopen(top,view);
                listenerReplacement(plugin);
                var replacement=replace(nativeCloseSnapshot(reopened));
                atomicWrites(replacement.getTopInventory());
                nestedSlotWrites(replacement);
                replacement=reopenDuringWrite(replacement);
                retire(openingEdits(replacement));
                return null;
            });
        } finally { HandlerList.unregisterAll(this); }
        new MenuMessageTest(host,bridge,plugin).run();
        PluginAccess.call(plugin,()->{
            withSharedHost(this::sharedOpening);
            withSharedHost(this::nestedSharedOpening);
            withSharedHost(this::chestThenSharedOpening);
            return null;
        });
    }
}
